package com.aisla.app

import android.app.Activity
import androidx.core.content.ContextCompat
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.aisla.core.SignGloss
import com.aisla.core.T5Translator
import java.util.concurrent.Executors

/**
 * The "signs -> sentence" captions on the Inference screen (layout inf_sentence_strip.xml, drawn
 * over the top of the picture area so the picture keeps its size).
 * Every sure 4 s take adds its sign's stand-in word (SignGloss) to the gloss; the gloss is then
 * translated by the T5 (loaded on first use, ~1 s). ⌫ removes the last word, Clear starts over.
 * Live mode never adds words (it would add one every 0.3 s).
 */
class SentenceStrip(private val activity: Activity, private val root: View) : AutoCloseable {

    private val undoView: View = root.findViewById(R.id.sentenceUndo)
    private val clearView: View = root.findViewById(R.id.sentenceClear)
    private val glossView: TextView = root.findViewById(R.id.sentenceGloss)
    private val sentenceView: TextView = root.findViewById(R.id.sentenceText)
    private val noteView: TextView = root.findViewById(R.id.sentenceNote)
    private val ui = Handler(Looper.getMainLooper())
    private val exec = Executors.newSingleThreadExecutor()
    @Volatile private var translator: T5Translator? = null
    @Volatile private var loadError: String? = null
    private var request = 0                       // main thread: drops stale translations
    private val words = ArrayList<String>()       // main thread

    /** The gloss built so far, e.g. "ME HAPPY". */
    val gloss: String get() = words.joinToString(" ")

    init {
        undoView.setOnClickListener {
            if (words.isNotEmpty()) {
                words.removeAt(words.size - 1)
                note("")
                update()
            }
        }
        clearView.setOnClickListener {
            words.clear()
            note("")
            update()
        }
        // The strip stays one slim row until something happens (the picture area needs the room);
        // tapping it shows which sign gives which word.
        glossView.setOnClickListener {
            note(if (noteView.text.toString() == LEGEND) "" else LEGEND)
        }
        update()
    }

    companion object {
        val LEGEND = "One 4 s take per sign: " + SignGloss.MAP.entries.joinToString(" · ") { "${it.key} = ${it.value}" }
    }

    /** A 4 s take's answer. [sure] = confident and enough hand / glove data (the screen's own rule). */
    fun onSign(signClass: String, sure: Boolean) {
        val w = SignGloss.word(signClass)
        when {
            w == null && signClass in SignGloss.NO_WORD -> note("$signClass is a letter for the camera/glove test: not added to the sentence.")
            w == null && signClass in SignGloss.NOT_IN_T5 -> note("$signClass: the sentence model does not know this word yet, not added.")
            w == null -> note("$signClass has no word yet.")
            !sure -> note("Not added: the model was not sure about $signClass. Try the sign again.")
            else -> {
                words += w
                note("Added $w ($signClass).")
                update()
            }
        }
    }

    private fun note(s: String) {
        noteView.text = s
        noteView.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Empty: a small pill in the corner. With words: full width, with ⌫ and Clear. */
    private fun setExpanded(on: Boolean) {
        root.layoutParams = root.layoutParams.apply {
            width = if (on) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
        }
        glossView.layoutParams = (glossView.layoutParams as LinearLayout.LayoutParams).apply {
            width = if (on) 0 else ViewGroup.LayoutParams.WRAP_CONTENT
            weight = if (on) 1f else 0f
        }
        undoView.visibility = if (on) View.VISIBLE else View.GONE
        clearView.visibility = if (on) View.VISIBLE else View.GONE
        sentenceView.visibility = if (on) View.VISIBLE else View.GONE
    }

    private fun update() {
        if (words.isEmpty()) {
            setExpanded(false)
            glossView.text = "Signs → sentence  ⓘ"
            request++
            return
        }
        setExpanded(true)
        glossView.text = gloss
        sentenceView.text = "…"
        val g = gloss
        val my = ++request
        exec.execute {
            val text = try {
                val t = translator ?: synchronized(this) {
                    translator ?: T5Assets.load(activity.applicationContext).translator.also { translator = it }
                }
                t.translate(g).text
            } catch (e: Throwable) {
                loadError = "${e.javaClass.simpleName}: ${e.message}"
                null
            }
            ui.post {
                if (my != request || activity.isDestroyed) return@post
                if (text != null) {
                    sentenceView.text = text
                    sentenceView.setTextColor(ContextCompat.getColor(activity, R.color.app_stage_text))
                } else {
                    sentenceView.text = "T5 not available ($loadError)"
                    sentenceView.setTextColor(ContextCompat.getColor(activity, R.color.app_stage_error))
                }
            }
        }
    }

    override fun close() {
        exec.execute { translator?.close(); translator = null }
        exec.shutdown()
    }
}

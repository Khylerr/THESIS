package com.aisla.app

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.aisla.core.T5Tokenizer
import com.aisla.core.T5Translator
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Test the T5 gloss -> sentence model on its own: no glove, no camera, no sign model.
 * Type a gloss (or tap one of the 20 training glosses) and see the sentence, timing and,
 * for the training glosses, whether it matches the training sentence. "Run all 20" scores them.
 *
 * Model files (assets, from models/t5_onnx): encoder_int8.onnx, decoder_int8.onnx, t5_vocab.txt.
 * The Kotlin tokenizer + decoding are checked against Python by :core T5Test.
 */
class T5Activity : AppCompatActivity() {

    /** The 20 glosses of FSL_T5_Project/gloss_dataset_sample.csv with their training sentences. */
    internal data class Sample(val group: String, val gloss: String, val sentence: String)

    companion object {
        internal val SAMPLES = listOf(
            Sample("Greetings", "HELLO", "Hello."),
            Sample("Greetings", "HELLO HOW YOU", "Hello, how are you?"),
            Sample("Greetings", "GOOD MORNING", "Good morning."),
            Sample("Greetings", "THANK YOU", "Thank you."),
            Sample("Greetings", "SEE YOU TOMORROW", "See you tomorrow."),
            Sample("Emotion & person", "MOTHER HAPPY", "Mother is happy."),
            Sample("Emotion & person", "FATHER TIRED TODAY", "Father is tired today."),
            Sample("Emotion & person", "FRIEND SAD", "My friend is sad."),
            Sample("Emotion & person", "ME FEEL GOOD", "I feel good."),
            Sample("Emotion & person", "SISTER EXCITED NOW", "My sister is excited right now."),
            Sample("Time & place", "ME WANT GO HOME", "I want to go home."),
            Sample("Time & place", "FATHER GO WORK NOW", "Father is going to work now."),
            Sample("Time & place", "MOTHER STAY HOME TODAY", "Mother is staying home today."),
            Sample("Time & place", "FRIEND GO SCHOOL TOMORROW", "My friend will go to school tomorrow."),
            Sample("Time & place", "ME GO HOSPITAL YESTERDAY", "I went to the hospital yesterday."),
            Sample("Compound phrases", "HELLO FRIEND HOW YOU", "Hello my friend, how are you?"),
            Sample("Compound phrases", "MOTHER TIRED GO HOME", "Mother is tired and going home."),
            Sample("Compound phrases", "TODAY ME HAPPY SEE YOU", "Today I am happy to see you."),
            Sample("Compound phrases", "FATHER GO STORE NOW", "Father is going to the store now."),
            Sample("Compound phrases", "TOMORROW ME GO SCHOOL", "Tomorrow I will go to school."),
        )

        internal fun normGloss(s: String) = s.trim().replace(Regex("\\s+"), " ").uppercase(Locale.ROOT)
    }

    private lateinit var input: EditText
    private lateinit var btnTranslate: TextView
    private lateinit var btnRunAll: TextView
    private lateinit var stopSwitch: SwitchCompat
    private lateinit var output: TextView
    private lateinit var check: TextView
    private lateinit var detail: TextView
    private lateinit var modelInfo: TextView
    private lateinit var score: TextView
    private val rowResult = HashMap<String, TextView>()

    private val ui = Handler(Looper.getMainLooper())
    private val exec = Executors.newSingleThreadExecutor()
    @Volatile private var translator: T5Translator? = null
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_t5)
        val root = findViewById<View>(R.id.t5Root)
        val pad = root.paddingLeft
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(pad + b.left, pad + b.top, pad + b.right, pad + b.bottom)
            insets
        }
        input = findViewById(R.id.t5Input)
        btnTranslate = findViewById(R.id.t5Translate)
        btnRunAll = findViewById(R.id.t5RunAll)
        stopSwitch = findViewById(R.id.t5StopSwitch)
        output = findViewById(R.id.t5Output)
        check = findViewById(R.id.t5Check)
        detail = findViewById(R.id.t5Detail)
        modelInfo = findViewById(R.id.t5ModelInfo)
        score = findViewById(R.id.t5Score)

        findViewById<View>(R.id.t5Back).setOnClickListener { finish() }
        findViewById<View>(R.id.t5Clear).setOnClickListener {
            input.setText("")
            output.text = "—"
            check.visibility = View.GONE
            detail.text = ""
        }
        btnTranslate.setOnClickListener { translateInput() }
        input.setOnEditorActionListener { _, id, ev ->
            if (id == EditorInfo.IME_ACTION_GO || (ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)) {
                translateInput(); true
            } else false
        }
        btnRunAll.setOnClickListener { runAll() }
        stopSwitch.setOnCheckedChangeListener { _, _ ->
            // results on screen were made with the other setting
            rowResult.values.forEach { it.visibility = View.GONE }
            score.visibility = View.GONE
        }
        buildSampleList()
        loadModel()
    }

    override fun onDestroy() {
        super.onDestroy()
        exec.execute { translator?.close(); translator = null }
        exec.shutdown()
    }

    private fun loadModel() {
        output.text = "Loading the model…"
        exec.execute {
            val t0 = System.nanoTime()
            val msg = try {
                val tok = assets.open("t5_vocab.txt").bufferedReader(Charsets.UTF_8).use { T5Tokenizer.load(it) }
                val enc = assets.open("encoder_int8.onnx").use { it.readBytes() }
                val dec = assets.open("decoder_int8.onnx").use { it.readBytes() }
                translator = T5Translator(tok, enc, dec)
                val mb = (enc.size + dec.size) / 1e6
                null to String.format(Locale.US, "T5-small · int8 ONNX · %.0f MB · loaded in %.1f s", mb, (System.nanoTime() - t0) / 1e9)
            } catch (e: Throwable) {
                "Could not load the T5 model: ${e.javaClass.simpleName}: ${e.message}" to "T5-small · not loaded"
            }
            ui.post {
                if (isDestroyed) return@post
                modelInfo.text = msg.second
                if (msg.first != null) {
                    output.text = msg.first
                } else {
                    output.text = "—"
                    btnTranslate.isEnabled = true
                    btnRunAll.isEnabled = true
                }
            }
        }
    }

    private fun buildSampleList() {
        val list = findViewById<LinearLayout>(R.id.t5Samples)
        val dp = resources.displayMetrics.density
        var group = ""
        for (s in SAMPLES) {
            if (s.group != group) {
                group = s.group
                list.addView(TextView(this).apply {
                    text = group
                    setTextColor(ContextCompat.getColor(context, R.color.inf_text2))
                    textSize = 13f
                    setPadding(0, (12 * dp).toInt(), 0, (4 * dp).toInt())
                })
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.inf_card_click)
                isClickable = true
                isFocusable = true
                minimumHeight = (48 * dp).toInt()
                setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { bottomMargin = (6 * dp).toInt() }
                contentDescription = "Translate ${s.gloss}"
                setOnClickListener {
                    input.setText(s.gloss)
                    input.setSelection(s.gloss.length)
                    translateInput()
                }
            }
            row.addView(TextView(this).apply {
                text = s.gloss
                setTextColor(ContextCompat.getColor(context, R.color.inf_text))
                textSize = 15f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            row.addView(TextView(this).apply {
                text = "→ ${s.sentence}"
                setTextColor(ContextCompat.getColor(context, R.color.inf_text2))
                textSize = 13f
            })
            val res = TextView(this).apply { textSize = 13f; visibility = View.GONE }
            row.addView(res)
            rowResult[s.gloss] = res
            list.addView(row)
        }
    }

    private fun hideKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun setBusy(b: Boolean) {
        busy = b
        val ready = translator != null && !b
        btnTranslate.isEnabled = ready
        btnRunAll.isEnabled = ready
        btnTranslate.text = if (b) "Working…" else "Translate"
    }

    private fun translateInput() {
        val tr = translator ?: return
        if (busy) return
        val gloss = normGloss(input.text.toString())
        if (gloss.isEmpty()) { output.text = "Type a gloss first."; return }
        hideKeyboard()
        val stop = stopSwitch.isChecked
        setBusy(true)
        exec.execute {
            val r = runCatching { tr.translate(gloss, stopAtSentenceEnd = stop) }
            ui.post {
                if (isDestroyed) return@post
                setBusy(false)
                r.onSuccess { showResult(gloss, it) }
                    .onFailure { output.text = "Error: ${it.javaClass.simpleName}: ${it.message}" }
            }
        }
    }

    private fun showResult(gloss: String, r: T5Translator.Result) {
        output.text = r.text.ifEmpty { "(empty)" }
        val sample = SAMPLES.firstOrNull { it.gloss == gloss }
        if (sample != null) {
            val ok = r.text == sample.sentence
            check.visibility = View.VISIBLE
            check.text = if (ok) "✓ matches the training sentence" else "✗ training sentence: ${sample.sentence}"
            check.setTextColor(ContextCompat.getColor(this, if (ok) R.color.inf_ok else R.color.inf_bad))
            showRow(sample, r.text)
        } else {
            check.visibility = View.VISIBLE
            check.text = "Not one of the 20 training glosses: the model has never seen this."
            check.setTextColor(ContextCompat.getColor(this, R.color.inf_warn))
        }
        val tokens = r.inputIds.joinToString(" ") { translator?.tokenizer?.piece(it) ?: "?" }
        detail.text = String.format(
            Locale.US, "%.0f ms (encoder %.0f + decoder %.0f) · %d tokens out · stop: %s\ntokens in: %s",
            r.totalMs, r.encoderMs, r.decoderMs, r.outputIds.size, r.stoppedBy, tokens,
        )
    }

    private fun showRow(s: Sample, text: String) {
        val v = rowResult[s.gloss] ?: return
        val ok = text == s.sentence
        v.visibility = View.VISIBLE
        v.text = (if (ok) "✓ " else "✗ ") + text.ifEmpty { "(empty)" }
        v.setTextColor(ContextCompat.getColor(this, if (ok) R.color.inf_ok else R.color.inf_bad))
    }

    private fun runAll() {
        val tr = translator ?: return
        if (busy) return
        hideKeyboard()
        val stop = stopSwitch.isChecked
        setBusy(true)
        btnRunAll.text = "Running…"
        score.visibility = View.VISIBLE
        score.text = "Running 0 / ${SAMPLES.size}…"
        exec.execute {
            var right = 0
            var ms = 0.0
            for ((i, s) in SAMPLES.withIndex()) {
                val r = runCatching { tr.translate(s.gloss, stopAtSentenceEnd = stop) }.getOrNull()
                if (r != null) { ms += r.totalMs; if (r.text == s.sentence) right++ }
                val done = i + 1
                val okSoFar = right
                ui.post {
                    if (isDestroyed) return@post
                    showRow(s, r?.text ?: "(error)")
                    score.text = "Running $done / ${SAMPLES.size}… $okSoFar exact so far"
                }
            }
            val total = right
            val avg = ms / SAMPLES.size
            ui.post {
                if (isDestroyed) return@post
                setBusy(false)
                btnRunAll.text = "Run all 20"
                score.text = String.format(
                    Locale.US, "%d / %d exactly match the training sentence · %.0f ms average · stop rule %s",
                    total, SAMPLES.size, avg, if (stop) "on" else "off",
                )
                score.setTextColor(ContextCompat.getColor(this, if (total == SAMPLES.size) R.color.inf_ok else R.color.inf_text))
            }
        }
    }
}

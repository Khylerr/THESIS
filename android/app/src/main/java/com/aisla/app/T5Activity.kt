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
 * Type a gloss (or tap one of the 20 training glosses / 5 held-out glosses of the training
 * notebook TestT5Small.ipynb) and see the sentence, timing and whether it matches the reference.
 * "Run all" scores both groups. Like the notebook, glosses with words outside its vocab_words are
 * rejected; the translator adds the notebook's prefix (T5Translator.PREFIX).
 *
 * Model files (assets, from models/t5_onnx): encoder_int8.onnx, decoder_int8.onnx, t5_vocab.txt.
 * The Kotlin tokenizer + decoding are checked against Python by :core T5Test.
 */
class T5Activity : AppCompatActivity() {

    /** A gloss with its reference sentence. trained = one of the 20 training pairs (notebook cell 1). */
    internal data class Sample(val group: String, val gloss: String, val sentence: String, val trained: Boolean = true)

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
            // The notebook's held-out set (cell 8): known words in combinations it never saw.
            Sample(HELD_OUT, "HELLO MOTHER HOW YOU", "Hello mother, how are you?", trained = false),
            Sample(HELD_OUT, "FATHER HAPPY TODAY", "Father is happy today.", trained = false),
            Sample(HELD_OUT, "SISTER WANT GO HOME", "My sister wants to go home.", trained = false),
            Sample(HELD_OUT, "GOOD MORNING FRIEND", "Good morning my friend.", trained = false),
            Sample(HELD_OUT, "TOMORROW ME GO HOSPITAL", "Tomorrow I will go to the hospital.", trained = false),
        )
        private const val HELD_OUT = "Unseen combinations (the notebook's held-out test)"

        /** The notebook's vocab_words (cell 7): glosses with any other word are rejected, like there. */
        internal val VOCAB = setOf(
            "HELLO", "HOW", "YOU", "GOOD", "MORNING", "THANK", "SEE", "TOMORROW",
            "MOTHER", "HAPPY", "FATHER", "TIRED", "TODAY", "FRIEND", "SAD",
            "ME", "FEEL", "SISTER", "EXCITED", "NOW", "WANT", "GO", "HOME",
            "WORK", "STAY", "SCHOOL", "YESTERDAY", "HOSPITAL", "STORE", "BUT",
        )

        /** The word pad: the same 30 words as [VOCAB], grouped roughly in gloss order. */
        internal val WORD_GROUPS = listOf(
            "People" to listOf("ME", "YOU", "MOTHER", "FATHER", "SISTER", "FRIEND"),
            "Greet" to listOf("HELLO", "HOW", "GOOD", "MORNING", "THANK", "SEE"),
            "Feel" to listOf("HAPPY", "SAD", "TIRED", "EXCITED", "FEEL"),
            "Do" to listOf("GO", "WANT", "STAY", "BUT"),
            "Place" to listOf("HOME", "SCHOOL", "WORK", "HOSPITAL", "STORE"),
            "Time" to listOf("NOW", "TODAY", "TOMORROW", "YESTERDAY"),
        )

        internal fun normGloss(s: String) = s.trim().replace(Regex("\\s+"), " ").uppercase(Locale.ROOT)

        /** Gloss text after tapping [word] (appended with one space). */
        internal fun addWord(current: String, word: String): String {
            val t = normGloss(current)
            return if (t.isEmpty()) word else "$t $word"
        }

        /** Gloss text after the ⌫ button (last word removed). */
        internal fun removeLastWord(current: String): String {
            val t = normGloss(current)
            val i = t.lastIndexOf(' ')
            return if (i < 0) "" else t.substring(0, i)
        }

        /** The notebook's validate_and_translate_gloss checks: null = OK, else the reason it is rejected. */
        internal fun rejectReason(gloss: String): String? {
            val t = gloss.trim()
            if (t.isEmpty()) return "Rejected: empty input."
            if (!Regex("[A-Za-z0-9]").containsMatchIn(t)) return "Rejected: only punctuation or symbols."
            val oov = t.split(Regex("\\s+")).filter { Regex("^[A-Za-z0-9]+$").matches(it) }
                .map { it.uppercase(Locale.ROOT) }.filter { it !in VOCAB }.distinct()
            if (oov.isNotEmpty()) return "Rejected: the model doesn't know ${oov.joinToString(", ")}."
            return null
        }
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
        findViewById<View>(R.id.t5Backspace).setOnClickListener {
            setInput(removeLastWord(input.text.toString()))
        }
        btnRunAll.setOnClickListener { runAll() }
        buildWordPad()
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
                null to String.format(Locale.US, "T5-small v2 · int8 ONNX · %.0f MB · loaded in %.1f s", mb, (System.nanoTime() - t0) / 1e9)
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

    private fun setInput(text: String) {
        input.setText(text)
        input.setSelection(text.length)
    }

    /** One chip per vocab word (tap = add it to the gloss), with a small label before each group. */
    private fun buildWordPad() {
        val pad = findViewById<WordFlowLayout>(R.id.t5Words)
        val dp = resources.displayMetrics.density
        val h = (40 * dp).toInt()
        for ((group, words) in WORD_GROUPS) {
            pad.addView(TextView(this).apply {
                text = group.uppercase(Locale.ROOT)
                tag = WordFlowLayout.KEEP_WITH_NEXT
                setTextColor(ContextCompat.getColor(context, R.color.inf_text2))
                textSize = 10f
                letterSpacing = 0.08f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = android.view.Gravity.CENTER_VERTICAL
                height = h
                setPadding((2 * dp).toInt(), 0, (2 * dp).toInt(), 0)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            for (w in words) {
                pad.addView(TextView(this).apply {
                    text = w
                    tag = "word:$w"
                    setBackgroundResource(R.drawable.inf_chip)
                    setTextColor(ContextCompat.getColor(context, R.color.inf_text))
                    textSize = 14f
                    gravity = android.view.Gravity.CENTER
                    height = h
                    setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
                    isClickable = true
                    isFocusable = true
                    contentDescription = "Add $w"
                    setOnClickListener { setInput(addWord(input.text.toString(), w)) }
                })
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
        hideKeyboard()
        val reject = rejectReason(gloss)
        if (reject != null) {
            output.text = "—"
            check.visibility = View.VISIBLE
            check.text = "$reject Known words: ${VOCAB.sorted().joinToString(" ")}"
            check.setTextColor(ContextCompat.getColor(this, R.color.inf_warn))
            detail.text = ""
            return
        }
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
            val what = if (sample.trained) "training sentence" else "notebook's expected sentence"
            check.visibility = View.VISIBLE
            check.text = if (ok) "✓ matches the $what" else "✗ $what: ${sample.sentence}"
            check.setTextColor(ContextCompat.getColor(this, if (ok) R.color.inf_ok else R.color.inf_bad))
            showRow(sample, r.text)
        } else {
            check.visibility = View.VISIBLE
            check.text = "Known words, but not one of the 20 training glosses: check the sentence yourself."
            check.setTextColor(ContextCompat.getColor(this, R.color.inf_warn))
        }
        val tr = translator
        val tokens = if (tr == null) "" else
            "[prefix] " + r.inputIds.drop(tr.prefixTokens).joinToString(" ") { tr.tokenizer.piece(it) }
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
            var rightTrained = 0
            var rightUnseen = 0
            var ms = 0.0
            for ((i, s) in SAMPLES.withIndex()) {
                val r = runCatching { tr.translate(s.gloss, stopAtSentenceEnd = stop) }.getOrNull()
                if (r != null) {
                    ms += r.totalMs
                    if (r.text == s.sentence) { if (s.trained) rightTrained++ else rightUnseen++ }
                }
                val done = i + 1
                ui.post {
                    if (isDestroyed) return@post
                    showRow(s, r?.text ?: "(error)")
                    score.text = "Running $done / ${SAMPLES.size}…"
                }
            }
            val nTrained = SAMPLES.count { it.trained }
            val nUnseen = SAMPLES.size - nTrained
            val (okT, okU) = rightTrained to rightUnseen
            val avg = ms / SAMPLES.size
            ui.post {
                if (isDestroyed) return@post
                setBusy(false)
                btnRunAll.text = "Run all"
                score.text = String.format(
                    Locale.US, "Training glosses: %d / %d exact\nUnseen combinations: %d / %d exact\n%.0f ms average · safety stop %s",
                    okT, nTrained, okU, nUnseen, avg, if (stop) "on" else "off",
                )
                score.setTextColor(ContextCompat.getColor(this, if (okT == nTrained) R.color.inf_ok else R.color.inf_bad))
            }
        }
    }
}

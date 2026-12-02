package com.aisla.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.TextView
import com.aisla.core.SignGloss
import com.aisla.core.SignDecision
import com.aisla.core.SignModel
import com.aisla.core.SignWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration

/**
 * The signs -> sentence strip on the Inference screen (SentenceStrip + SignGloss), fed with real
 * model outputs from shared/golden/sign_model. The T5 itself can't run under Robolectric (native
 * onnxruntime); the sentences are checked by :core T5Test.signGlossExamplesTranslate.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class SentenceStripTest {

    private val outDir = File(System.getProperty("screens.dir") ?: "build/inference_screens").apply { mkdirs() }
    private val goldenDir = File(System.getProperty("golden.dir") ?: "../../shared/golden")

    private fun idle(ms: Long = 350) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun text(a: InferenceActivity, id: Int) = a.findViewById<TextView>(id).text.toString()

    @Test
    fun everySignHasAWordTheT5Knows() {
        val classes = File(goldenDir, "../models").listFiles { f -> f.name.endsWith(".aislm") }.orEmpty()
            .flatMap { SignModel.parse(it.readBytes()).classes }.toSet()
        assertTrue("no sign models found", classes.isNotEmpty())
        assertTrue("I, J and Ñ are in the models", classes.containsAll(SignGloss.NO_WORD))
        assertTrue("Sorry is in the models", classes.containsAll(SignGloss.NOT_IN_T5))
        for (c in SignGloss.NOT_IN_T5) assertFalse("$c is a T5 word now: give it a word", c.uppercase() in T5Activity.VOCAB)
        for (c in classes) {
            val w = SignGloss.word(c)
            if (c in SignGloss.NO_WORD || c in SignGloss.NOT_IN_T5) { assertEquals("$c must have no word", null, w); continue }
            assertTrue("$c has no word", w != null)
            for (word in w!!.split(" ")) assertTrue("$c -> $w: $word is not a T5 word", word in T5Activity.VOCAB)
        }
        assertEquals("one word per sign", SignGloss.MAP.size, SignGloss.MAP.values.toSet().size)
        for ((_, gloss) in SignGloss.EXAMPLES) assertEquals(gloss, null, T5Activity.rejectReason(gloss))
    }

    @Test
    fun sureTakesAddWordsNotSureAndLiveDoNot() {
        val a = Robolectric.buildActivity(InferenceActivity::class.java).setup().get()
        idle()
        val buf = ByteBuffer.wrap(File(goldenDir, "sign_model/inputs.f32").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val cases = File(goldenDir, "sign_model/cases.txt").readLines().filter { it.isNotEmpty() }.map { it.substringAfter(' ') }
        val xs = List(cases.size) { Array(120) { DoubleArray(79) { buf.float.toDouble() } } }
        val m = a.models.first { it.id == "multimodal_raw" }
        a.selectModel(m)
        idle()
        fun take(case: String, fromTake: Boolean = true, hand: Double = 1.0) {
            val win = SignWindow.Window(xs[cases.indexOf(case)], 110, hand, 1.0)
            val res = SignDecision.Result(m.predict(win.x), SignDecision.Used.BOTH, win.handValidFrac, win.gloveValidFrac, 1, 1)
            a.showOutcome(InferenceActivity.Outcome(res, 3.0, m, usedCam = true, usedGlove = true, fromTake = fromTake))
            idle(50)
        }
        val sureCase = "phone_take_home_glove_calibrated"
        val sureLabel = File(goldenDir, "sign_model/multimodal_raw_expected.csv").readLines()
            .first { it.startsWith("$sureCase,") }.substringAfterLast(',')
        val word = SignGloss.word(sureLabel)!!

        assertEquals("Signs → sentence  ⓘ", text(a, R.id.sentenceGloss))
        assertEquals(View.GONE, a.findViewById<View>(R.id.sentenceNote).visibility)
        a.findViewById<View>(R.id.sentenceGloss).performClick(); idle(50)   // shows the sign words
        assertEquals(SentenceStrip.LEGEND, text(a, R.id.sentenceNote))
        a.findViewById<View>(R.id.sentenceGloss).performClick(); idle(50)
        assertEquals(View.GONE, a.findViewById<View>(R.id.sentenceNote).visibility)
        take(sureCase, fromTake = false)                          // live: never adds
        assertEquals("", a.sentence.gloss)
        take(sureCase)                                            // sure take: adds
        assertEquals(word, a.sentence.gloss)
        assertEquals(word, text(a, R.id.sentenceGloss))
        assertTrue(text(a, R.id.sentenceNote).startsWith("Added $word"))
        assertEquals(View.VISIBLE, a.findViewById<View>(R.id.sentenceText).visibility)
        take(sureCase)
        assertEquals("$word $word", a.sentence.gloss)
        take("training_like_means")                               // below 60 %: not added
        assertEquals("$word $word", a.sentence.gloss)
        assertTrue(text(a, R.id.sentenceNote).startsWith("Not added"))
        take(sureCase, hand = 0.3)                                // too little hand: not added
        assertEquals("$word $word", a.sentence.gloss)

        a.findViewById<View>(R.id.sentenceUndo).performClick(); idle(50)
        assertEquals(word, a.sentence.gloss)
        val v = a.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        FileOutputStream(File(outDir, "10_sentence_strip.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        a.findViewById<View>(R.id.sentenceClear).performClick(); idle(50)
        assertEquals("", a.sentence.gloss)
        assertEquals(View.GONE, a.findViewById<View>(R.id.sentenceText).visibility)
    }
}

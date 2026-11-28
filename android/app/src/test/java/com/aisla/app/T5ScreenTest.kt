package com.aisla.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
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
import java.time.Duration

/**
 * The T5 screen's layout on the JVM (Robolectric). The model itself cannot run here (the
 * onnxruntime-android native library is for phones); the translation is checked by :core T5Test.
 * Writes app/build/inference_screens/t5_*.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class T5ScreenTest {

    private val outDir = File(System.getProperty("screens.dir") ?: "build/inference_screens").apply { mkdirs() }

    private fun idle(ms: Long = 350) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun shot(a: T5Activity, name: String) {
        val v = a.window.decorView
        assertTrue("screen not laid out", v.width > 0 && v.height > 0)
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun listsTheTwentyTrainingGlossesAndTapFillsTheInput() {
        val a = Robolectric.buildActivity(T5Activity::class.java).setup().get()
        idle()
        assertEquals(25, T5Activity.SAMPLES.size)
        assertEquals(20, T5Activity.SAMPLES.count { it.trained })
        assertEquals(25, T5Activity.SAMPLES.map { it.gloss }.toSet().size)

        // 25 rows + 5 group headings
        val list = a.findViewById<LinearLayout>(R.id.t5Samples)
        val rows = (0 until list.childCount).map { list.getChildAt(it) }.filterIsInstance<LinearLayout>()
        assertEquals(25, rows.size)
        assertEquals(30, list.childCount)
        assertEquals("ME WANT GO HOME", (rows[10].getChildAt(0) as TextView).text.toString())
        shot(a, "t5_screen")

        rows[10].performClick()
        idle()
        assertEquals("ME WANT GO HOME", a.findViewById<EditText>(R.id.t5Input).text.toString())
        assertEquals(View.VISIBLE, a.findViewById<View>(R.id.t5StopSwitch).visibility)
    }

    @Test
    fun glossIsNormalizedLikeTheTrainingData() {
        assertEquals("ME WANT GO HOME", T5Activity.normGloss("  me   want go HOME \n"))
    }

    @Test
    fun wordPadBuildsTheGlossByTapping() {
        // the pad has exactly the 30 vocab words, each once
        val padWords = T5Activity.WORD_GROUPS.flatMap { it.second }
        assertEquals(30, padWords.size)
        assertEquals(T5Activity.VOCAB, padWords.toSet())

        val a = Robolectric.buildActivity(T5Activity::class.java).setup().get()
        idle()
        val pad = a.findViewById<View>(R.id.t5Words)
        fun tap(w: String) { pad.findViewWithTag<View>("word:$w").performClick(); idle(50) }
        val input = a.findViewById<EditText>(R.id.t5Input)
        for (w in listOf("TOMORROW", "ME", "GO", "SCHOOL")) tap(w)
        assertEquals("TOMORROW ME GO SCHOOL", input.text.toString())
        a.findViewById<View>(R.id.t5Backspace).performClick(); idle(50)
        assertEquals("TOMORROW ME GO", input.text.toString())
        tap("HOSPITAL")
        assertEquals("TOMORROW ME GO HOSPITAL", input.text.toString())
        assertTrue("the pad must wrap onto several rows", pad.height > 3 * pad.findViewWithTag<View>("word:ME").height)
        shot(a, "t5_word_pad")

        assertEquals("", T5Activity.removeLastWord("HELLO"))
        assertEquals("HELLO", T5Activity.addWord("  hello ", "HELLO").substringBefore(' '))
    }

    /** Same results as the notebook's validate_and_translate_gloss (cell 7). */
    @Test
    fun validationRejectsLikeTheNotebook() {
        assertEquals("Rejected: empty input.", T5Activity.rejectReason(""))
        assertEquals("Rejected: only punctuation or symbols.", T5Activity.rejectReason("??? !!!"))
        assertEquals("Rejected: the model doesn't know BUT2.", T5Activity.rejectReason("ME BUT2"))
        assertEquals(
            "Rejected: the model doesn't know MY, DOG, RUN, OUTSIDE, WINDY.",
            T5Activity.rejectReason("MY DOG HAPPY RUN OUTSIDE WINDY TODAY"),
        )
        assertEquals(null, T5Activity.rejectReason("HELLO HELLO HELLO FRIEND HOW YOU YOU YOU"))
        assertEquals(null, T5Activity.rejectReason("YESTERDAY ME GO SCHOOL TOMORROW"))
        // every word of every listed gloss is in the vocabulary
        for (s in T5Activity.SAMPLES) assertEquals(s.gloss, null, T5Activity.rejectReason(s.gloss))
    }
}

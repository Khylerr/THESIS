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
        assertEquals(20, T5Activity.SAMPLES.size)
        assertEquals(20, T5Activity.SAMPLES.map { it.gloss }.toSet().size)

        // 20 rows + 4 group headings
        val list = a.findViewById<LinearLayout>(R.id.t5Samples)
        val rows = (0 until list.childCount).map { list.getChildAt(it) }.filterIsInstance<LinearLayout>()
        assertEquals(20, rows.size)
        assertEquals(24, list.childCount)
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
}

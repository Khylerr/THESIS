package com.aisla.app

import android.Manifest
import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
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
 * The take recorder screen ("Record data") on the JVM (Robolectric): no phone, camera or glove.
 * The camera permission is never granted here, so MediaPipe (native code) is never loaded.
 * Checks the layout and the status display only; what a take records is covered by :core tests.
 * Writes app/build/inference_screens/rec_*.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class MainScreenTest {

    private val outDir = File(System.getProperty("screens.dir") ?: "build/inference_screens").apply { mkdirs() }
    private val bt = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

    @Before
    fun noCalibration() {
        AppSession.flexCal = null   // AppSession outlives a test
    }

    private fun grant(vararg permissions: String) {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(*permissions)
    }

    private fun idle(ms: Long = 350) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun launch(): MainActivity {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        return a
    }

    private fun text(a: Activity, id: Int) = a.findViewById<TextView>(id).text.toString()
    private fun visible(a: Activity, id: Int) = a.findViewById<View>(id).visibility == View.VISIBLE
    private fun chipTitle(a: Activity, chip: Int) = a.findViewById<View>(chip).findViewById<TextView>(R.id.chipTitle).text.toString()
    private fun chipStatus(a: Activity, chip: Int) = a.findViewById<View>(chip).findViewById<TextView>(R.id.chipStatus).text.toString()

    private fun shot(a: Activity, name: String) {
        val v = a.window.decorView
        assertTrue("screen not laid out", v.width > 0 && v.height > 0)
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun startsWithoutPermissionsAndShowsTheChips() {
        val a = launch()                                   // no camera, no Bluetooth permission
        assertEquals("Record data", text(a, R.id.appTitle))
        assertTrue(visible(a, R.id.appBack))

        assertEquals(
            listOf("Camera", "Hand", "Speed", "Glove", "Calibration", "Sync"),
            listOf(R.id.chipCamera, R.id.chipHand, R.id.chipSpeed, R.id.chipGlove, R.id.chipCal, R.id.chipSync).map { chipTitle(a, it) },
        )
        assertEquals("no permission", chipStatus(a, R.id.chipCamera))
        assertEquals("Right hand not found", chipStatus(a, R.id.chipHand))
        assertEquals("no frames yet", chipStatus(a, R.id.chipSpeed))
        assertEquals("no permission", chipStatus(a, R.id.chipGlove))
        assertEquals("not done, press Calibrate", chipStatus(a, R.id.chipCal))
        assertEquals("no glove data", chipStatus(a, R.id.chipSync))
        // dot + words: the chip also reads as one sentence
        assertEquals("Camera: no permission", a.findViewById<View>(R.id.chipCamera).contentDescription.toString())

        // the take settings start as before
        assertEquals("S01", a.findViewById<EditText>(R.id.editSigner).text.toString())
        assertEquals("hello,thank-you,home", a.findViewById<EditText>(R.id.editSigns).text.toString())
        assertEquals("15", a.findViewById<EditText>(R.id.editReps).text.toString())
        assertEquals("Right", text(a, R.id.btnHand))

        // one main button: Start take; Keep / Redo only while a take is reviewed
        assertTrue(visible(a, R.id.btnStart))
        assertEquals("Start take", text(a, R.id.btnStart))
        assertFalse(visible(a, R.id.reviewRow))
        assertFalse(a.findViewById<View>(R.id.btnKeep).isEnabled)
        assertFalse(a.findViewById<View>(R.id.btnRedo).isEnabled)
        shot(a, "rec_light")
    }

    @Test
    fun gloveChipWithBluetoothAllowedSaysNotConnected() {
        grant(*bt)                                         // camera still not allowed
        val a = launch()
        idle(1200)                                         // the permission wording is refreshed once a second
        val status = chipStatus(a, R.id.chipGlove)
        assertTrue(status, status in setOf("not connected", "looking for the glove", "Bluetooth is off", "connecting"))
        assertEquals("no permission", chipStatus(a, R.id.chipCamera))
        assertEquals("no glove data", chipStatus(a, R.id.chipSync))
    }

    @Test
    fun handChipFollowsTheGloveHandButton() {
        val a = launch()
        a.findViewById<View>(R.id.btnHand).performClick()
        idle()
        assertEquals("Left", text(a, R.id.btnHand))
        assertEquals("Left hand not found", chipStatus(a, R.id.chipHand))
    }

    /** Without camera, glove and calibration, Start take refuses and says why; nothing starts. */
    @Test
    fun startRefusesWhenNothingIsReady() {
        val a = launch()
        val start = a.findViewById<View>(R.id.btnStart)
        assertTrue(start.isEnabled)
        start.performClick()
        idle()
        assertEquals("Camera / MediaPipe not ready yet.", text(a, R.id.info))
        assertEquals("", text(a, R.id.bigText))            // no countdown
        assertTrue(start.isEnabled)
        assertTrue(visible(a, R.id.btnStart))
        assertFalse(visible(a, R.id.reviewRow))
        assertEquals("not done, press Calibrate", chipStatus(a, R.id.chipCal))

        // Calibrate without a glove says so and does not start
        a.findViewById<View>(R.id.btnCal).performClick()
        idle()
        assertEquals("Glove not connected.", text(a, R.id.info))
        assertFalse(visible(a, R.id.stageNote))
        assertTrue(start.isEnabled)
    }

    @Test
    fun detailsCardToggles() {
        val a = launch()
        assertFalse(visible(a, R.id.detailsText))          // closed at start
        assertEquals("Show details", text(a, R.id.btnDetails))

        a.findViewById<View>(R.id.btnDetails).performClick()
        idle()
        assertTrue(visible(a, R.id.detailsText))
        assertEquals("Hide details", text(a, R.id.btnDetails))
        val details = text(a, R.id.detailsText)
        for (label in listOf("CAMERA", "HAND", "GLOVE", "FLEXCAL", "IMU", "SYNC", "SPEED", "LINK", "RTT")) {
            assertTrue("$label missing in:\n$details", details.lines().any { it.startsWith(label) })
        }
        assertTrue(details, details.contains("0.0 fps  0x0"))
        assertTrue(details, details.contains("NOT DONE: press Calibrate"))
        shot(a, "rec_details_open")

        a.findViewById<View>(R.id.btnDetails).performClick()
        idle()
        assertFalse(visible(a, R.id.detailsText))
        assertEquals("Show details", text(a, R.id.btnDetails))

        // not remembered: a new screen starts closed
        a.findViewById<View>(R.id.btnDetails).performClick()
        val b = launch()
        assertFalse(visible(b, R.id.detailsText))
    }

    @Test
    fun backIsRefusedDuringACalibration() {
        val a = launch()
        a.testBeginCalibration()
        a.findViewById<View>(R.id.appBack).performClick()
        assertFalse(a.isFinishing)
        assertEquals("Finish the current take / calibration first.", text(a, R.id.info))
        a.onBackPressedDispatcher.onBackPressed()          // the system back as well
        assertFalse(a.isFinishing)
        assertFalse(a.findViewById<View>(R.id.btnStart).isEnabled)

        // there is no glove here, so the routine stops by itself at its next step and says why
        idle()
        assertTrue(text(a, R.id.info), text(a, R.id.info).startsWith("Glove calibration FAILED: The glove disconnected"))
        assertFalse(visible(a, R.id.stageNote))
        assertTrue(a.findViewById<View>(R.id.btnStart).isEnabled)
        assertEquals("not done, press Calibrate", chipStatus(a, R.id.chipCal))
        assertFalse(AppSession.flexCalValid(AppSession.glove(a)))

        a.findViewById<View>(R.id.appBack).performClick()  // now back works
        assertTrue(a.isFinishing)
    }

    @Test
    fun backLeavesWhenNothingRuns() {
        val a = launch()
        a.onBackPressedDispatcher.onBackPressed()
        assertTrue(a.isFinishing)
    }

    /** Normal phone: the picture and the main button are on the first screen, without scrolling. */
    @Test
    fun pictureAndMainButtonAreVisibleOnANormalPhone() {
        val a = launch()
        val scroll = a.findViewById<ScrollView>(R.id.root)
        val density = a.resources.displayMetrics.density
        val stage = a.findViewById<View>(R.id.stage)
        val start = a.findViewById<View>(R.id.btnStart)
        assertEquals(0, scroll.scrollY)
        assertTrue("picture only ${stage.height / density} dp tall", stage.height >= 200 * density)
        val loc = IntArray(2)
        start.getLocationInWindow(loc)
        assertTrue("main button below the fold", loc[1] + start.height <= scroll.height)
        assertTrue(start.height >= 48 * density)
        // the six chips share two rows of three
        assertEquals(a.findViewById<View>(R.id.chipCamera).top, a.findViewById<View>(R.id.chipSpeed).top)
        assertEquals(a.findViewById<View>(R.id.chipGlove).top, a.findViewById<View>(R.id.chipSync).top)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-night-420dpi")
    fun darkMode() {
        val a = launch()
        assertEquals("no permission", chipStatus(a, R.id.chipCamera))
        shot(a, "rec_dark")
    }

    /** Short phone: the picture and the main button are still on the first screen; the rest scrolls. */
    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
    fun smallPhone() {
        val a = launch()
        val scroll = a.findViewById<ScrollView>(R.id.root)
        val content = a.findViewById<View>(R.id.recContent)
        val density = a.resources.displayMetrics.density
        val stage = a.findViewById<View>(R.id.stage)
        val start = a.findViewById<View>(R.id.btnStart)
        assertTrue("picture only ${stage.height / density} dp tall", stage.height >= 200 * density)
        val loc = IntArray(2)
        start.getLocationInWindow(loc)
        assertTrue("main button below the fold", loc[1] + start.height <= scroll.height)
        shot(a, "rec_small")

        // everything else is reachable by scrolling
        assertTrue("nothing to scroll", content.height > scroll.height - scroll.paddingTop - scroll.paddingBottom)
        scroll.scrollTo(0, content.height)
        idle(50)
        val details = a.findViewById<View>(R.id.btnDetails)
        details.getLocationInWindow(loc)
        assertTrue("Details not reachable by scrolling", loc[1] + details.height <= scroll.height)
        shot(a, "rec_small_scrolled")
    }
}

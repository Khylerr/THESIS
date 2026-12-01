package com.aisla.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import com.aisla.core.FlexCalibration
import com.aisla.core.FlexCalibrator
import com.aisla.core.GloveFlags
import com.aisla.core.GloveSample
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.time.Duration

/**
 * The Sensor check screen on the JVM (Robolectric, real layout + real drawing): no phone, camera
 * or glove needed. A fake SensorCheckSource plays the glove (50 Hz samples made from the
 * Robolectric clock) and the camera numbers. Writes sc_*.png of every state to the screens.dir
 * folder so the layout can be looked at.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class SensorCheckScreenTest {

    /** A glove that streams at 50 Hz and a camera that sees the hand, unless a test changes it. */
    private class FakeSource : SensorCheckSource {
        var isConnected = true
        var btAllowed = true
        var camAllowed = true
        var state = "scanning"
        var connId = 0
        var calStatus = ""
        var status = "MPU:OK"
        var mpuOk = true
        var imuMoving = false
        val flexBase = doubleArrayOf(100.0, 120.0, 140.0, 160.0, 180.0)
        val flexSwing = DoubleArray(5) { 300.0 }     // 0.0 = that finger's sensor does not move
        var cameraStats = ScCameraStats(30.0, 12.0, 90, 1.0)
        val commands = ArrayList<String>()

        override fun nowSec(): Double = SystemClock.elapsedRealtimeNanos() / 1e9
        override val bluetoothAllowed: Boolean get() = btAllowed
        override val connected: Boolean get() = isConnected
        override val gloveState: String get() = state
        override val connectionId: Int get() = connId
        override val calibrationStatus: String get() = calStatus
        override val lastStatus: String get() = status
        override val packets: Long get() = if (isConnected) 5000L else 0L
        override val dropped: Long get() = 0L
        override val bad: Long get() = 0L
        override fun rateHz(): Double = if (isConnected) 50.0 else 0.0

        private fun sample(k: Long): GloveSample {
            val t = k / 50.0
            val v = DoubleArray(11)
            for (i in 0 until 5) v[i] = flexBase[i] + flexSwing[i] * Math.sin(2 * Math.PI * 1.0 * t + i * 1.3)
            if (mpuOk) {
                val rest = doubleArrayOf(0.10, -0.20, 9.81, 0.002, -0.001, 0.003)
                for (a in 0 until 6) {
                    val swing = if (!imuMoving) 0.0 else if (a < 3) 6.0 else 2.0
                    v[5 + a] = rest[a] + swing * Math.sin(2 * Math.PI * 0.8 * t + a * 2.1)
                }
            }
            val flags = (if (mpuOk) GloveFlags.MPU_OK else 0) or GloveFlags.CALIBRATED
            return GloveSample(t, v, t, (k and 0xFFFF).toInt(), flags)
        }

        override fun latest(): GloveSample? = if (isConnected) sample(Math.floor(nowSec() * 50).toLong()) else null

        override fun recent(spanSec: Double): List<GloveSample> {
            if (!isConnected) return emptyList()
            val now = nowSec()
            val k0 = Math.ceil((now - spanSec) * 50).toLong()
            val k1 = Math.floor(now * 50).toLong()
            return (k0..k1).map { sample(it) }
        }

        override fun sendCommand(cmd: String): Boolean {
            commands += cmd
            return isConnected
        }

        override fun measureRttMs(): Double? = 40.0
        override val cameraAllowed: Boolean get() = camAllowed
        override fun camera(): ScCameraStats = cameraStats
    }

    private val outDir = File(System.getProperty("screens.dir") ?: "build/inference_screens").apply { mkdirs() }

    @Before
    fun clearSession() {
        AppSession.flexCal = null
    }

    @After
    fun clearSessionAfter() {
        AppSession.flexCal = null
    }

    private fun idle(ms: Long = 350) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun controller(): ActivityController<SensorCheckActivity> {
        val c = Robolectric.buildActivity(SensorCheckActivity::class.java).setup()
        idle()
        return c
    }

    private fun launch(fake: FakeSource? = null): SensorCheckActivity {
        val a = controller().get()
        if (fake != null) {
            a.testSource = fake
            idle()
        }
        return a
    }

    private fun text(a: SensorCheckActivity, id: Int) = a.findViewById<TextView>(id).text.toString()
    private fun visible(a: SensorCheckActivity, id: Int) = a.findViewById<View>(id).visibility == View.VISIBLE
    private fun inRow(a: SensorCheckActivity, rowId: Int, id: Int): View = a.findViewById<View>(rowId).findViewById(id)
    private fun rowText(a: SensorCheckActivity, rowId: Int, id: Int) = (inRow(a, rowId, id) as TextView).text.toString()
    private fun status(a: SensorCheckActivity, rowId: Int) = rowText(a, rowId, R.id.scStatus)

    private val fingerIds = listOf(R.id.scF1, R.id.scF2, R.id.scF3, R.id.scF4, R.id.scF5)
    private val allRowIds = listOf(R.id.scRowLink) + fingerIds + listOf(R.id.scRowAcc, R.id.scRowGyro, R.id.scRowCamera, R.id.scRowHand)

    private fun shot(a: SensorCheckActivity, name: String) {
        val v = a.window.decorView
        assertTrue("screen not laid out", v.width > 0 && v.height > 0)
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Lets a running test finish; the fake hand "moves" only in the two movement steps. */
    private fun runTests(a: SensorCheckActivity, fake: FakeSource) {
        var n = 0
        while (a.runner.running && n++ < 600) {
            val kind = a.runner.current?.kind
            fake.imuMoving = kind == SensorCheckRunner.Kind.ACC_MOVE || kind == SensorCheckRunner.Kind.GYRO_MOVE
            idle(100)
        }
        assertFalse("the test never finished", a.runner.running)
        idle(150)
    }

    private fun testEverything(a: SensorCheckActivity, fake: FakeSource) {
        a.findViewById<View>(R.id.scBtnAll).performClick()
        assertTrue(a.runner.running)
        runTests(a, fake)
    }

    /** Lets a running calibration finish; the fake fingers go from `open` to `fist` in the fist step. */
    private fun runCalibration(a: SensorCheckActivity, fake: FakeSource, fingers: List<Int>, open: Double, fist: Double) {
        var n = 0
        while (a.calibrator != null && n++ < 300) {
            val bent = a.calibrator?.phase == FlexCalibrator.Phase.FIST
            for (i in fingers) fake.flexBase[i] = (if (bent) fist else open) + i
            idle(100)
        }
        assertNull("the calibration never finished", a.calibrator)
        idle(150)
    }

    // ------------------------------------------------------------------ states
    @Test
    fun startsWithNothingTested() {
        val a = launch()                            // no permission, no glove, no camera
        assertEquals("Sensor check", text(a, R.id.appTitle))
        assertEquals("Nothing tested yet", text(a, R.id.scSummary))
        assertEquals("Test everything", text(a, R.id.scBtnAll))
        assertFalse(visible(a, R.id.scBanner))
        assertEquals("No permission", status(a, R.id.scRowLink))
        assertEquals("Allow Bluetooth", rowText(a, R.id.scRowLink, R.id.scAction))
        assertEquals(View.VISIBLE, inRow(a, R.id.scRowLink, R.id.scAction).visibility)
        assertEquals("No permission", status(a, R.id.scRowCamera))
        assertEquals("Allow camera", rowText(a, R.id.scRowCamera, R.id.scAction))
        for ((i, id) in fingerIds.withIndex()) {
            assertEquals("Not tested", status(a, id))
            assertTrue(rowText(a, id, R.id.scTitle), rowText(a, id, R.id.scTitle).startsWith("F${i + 1}"))
            assertFalse("F${i + 1} Calibrate must wait for a whole-glove calibration", inRow(a, id, R.id.scCalibrate).isEnabled)
            assertEquals(View.VISIBLE, inRow(a, id, R.id.scNote).visibility)
            assertEquals("Calibrate the whole glove first", rowText(a, id, R.id.scNote))
        }
        assertEquals(listOf("pinky", "ring", "index", "middle", "thumb"), SensorCheckRunner.FINGER_NAMES)
        assertTrue(text(a, R.id.scMapping), text(a, R.id.scMapping).contains("F1 pinky, F2 ring, F3 index, F4 middle, F5 thumb"))
        assertEquals("Not tested", status(a, R.id.scRowAcc))
        assertEquals("Not tested", status(a, R.id.scRowGyro))
        assertEquals("Not tested", status(a, R.id.scRowHand))
        assertTrue(text(a, R.id.scCalStatus), text(a, R.id.scCalStatus).contains("not done"))
        shot(a, "sc_01_initial_no_permission")
    }

    @Test
    fun healthyGloveGivesEverythingOk() {
        val fake = FakeSource()
        val a = launch(fake)
        assertEquals("Nothing tested yet", text(a, R.id.scSummary))   // live rows alone are not "tested"
        assertEquals("Working", status(a, R.id.scRowLink))
        assertEquals(View.GONE, inRow(a, R.id.scRowLink, R.id.scAction).visibility)
        shot(a, "sc_02_connected_before_test")

        a.findViewById<View>(R.id.scBtnAll).performClick()
        idle(1000)
        assertTrue(a.runner.running)
        assertEquals("Cancel", text(a, R.id.scBtnAll))
        assertTrue(visible(a, R.id.scBanner))
        assertTrue(text(a, R.id.scBannerText), text(a, R.id.scBannerText).contains("PINKY finger (F1)"))
        assertTrue(text(a, R.id.scBannerCaption), text(a, R.id.scBannerCaption).contains("bar is the one that moves"))
        shot(a, "sc_03_test_everything_running")
        idle(3000)
        assertTrue(text(a, R.id.scBannerText), text(a, R.id.scBannerText).contains("RING finger (F2)"))
        runTests(a, fake)

        for (id in allRowIds) assertEquals("row ${a.resources.getResourceEntryName(id)}", "Working", status(a, id))
        assertEquals("Everything OK", text(a, R.id.scSummary))
        assertEquals("Test everything", text(a, R.id.scBtnAll))
        assertFalse(visible(a, R.id.scBanner))
        assertFalse(visible(a, R.id.scWiring))
        assertFalse(visible(a, R.id.scMpuMissing))
        assertTrue(rowText(a, R.id.scF1, R.id.scNumbers), rowText(a, R.id.scF1, R.id.scNumbers).contains("range"))
        shot(a, "sc_04_everything_ok")
        val scroll = a.findViewById<ScrollView>(R.id.scScroll)
        scroll.scrollTo(0, a.findViewById<View>(R.id.scContent).height)
        idle(50)
        shot(a, "sc_04_everything_ok_scrolled")
    }

    @Test
    fun flatFingerIsNamedAndTheShareTextHasEveryRow() {
        val fake = FakeSource()
        fake.flexSwing[2] = 0.0                     // F3 does not move
        val a = launch(fake)
        testEverything(a, fake)

        assertEquals("Not moving", status(a, R.id.scF3))
        for (id in fingerIds - R.id.scF3) assertEquals("Working", status(a, id))
        assertEquals("F3 not moving · everything else OK", text(a, R.id.scSummary))
        assertTrue(rowText(a, R.id.scF3, R.id.scDetail), rowText(a, R.id.scF3, R.id.scDetail).contains("F3"))
        shot(a, "sc_05_f3_not_moving")

        val share = a.shareText()
        for (part in listOf(
            "AISL-A sensor check", "Phone: ${Build.MANUFACTURER} ${Build.MODEL}", "Glove: connected, 50 Hz",
            "Summary: F3 not moving · everything else OK",
            "[OK] Glove link: Working.", "[OK] F1 (pinky): Working.", "[OK] F2 (ring): Working.",
            "[BAD] F3 (index): Not moving.", "[OK] F4 (middle): Working.", "[OK] F5 (thumb): Working.",
            "[OK] Accelerometer: Working.", "[OK] Gyroscope: Working.", "[OK] Camera: Working.", "[OK] Hand tracking: Working.",
        )) assertTrue("share text misses \"$part\":\n$share", share.contains(part))
        assertTrue(share, Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}""").containsMatchIn(share))

        a.findViewById<View>(R.id.scBtnShare).performClick()
        val chooser = shadowOf(a).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertTrue(send.getStringExtra(Intent.EXTRA_TEXT)!!.contains("[BAD] F3 (index): Not moving."))
    }

    @Test
    fun missingMpuIsShownProminently() {
        val fake = FakeSource()
        fake.mpuOk = false
        fake.status = "MPU:MISSING (sending zeros for accel/gyro)"
        val a = launch(fake)
        assertTrue("the banner must show before any test", visible(a, R.id.scMpuMissing))
        assertTrue(text(a, R.id.scMpuMissing), text(a, R.id.scMpuMissing).startsWith("MPU missing"))

        inRow(a, R.id.scRowAcc, R.id.scAction).performClick()
        idle(500)
        assertEquals("Hold the hand still", text(a, R.id.scBannerText))
        idle(3000)
        assertEquals("Tilt the hand in every direction", text(a, R.id.scBannerText))
        runTests(a, fake)
        assertEquals("MPU missing", status(a, R.id.scRowAcc))
        assertEquals("accelerometer MPU missing", text(a, R.id.scSummary))

        inRow(a, R.id.scRowGyro, R.id.scAction).performClick()
        idle(3500)
        assertEquals("Rotate the wrist back and forth", text(a, R.id.scBannerText))
        runTests(a, fake)
        assertEquals("MPU missing", status(a, R.id.scRowGyro))
        assertEquals("accelerometer MPU missing · gyroscope MPU missing", text(a, R.id.scSummary))
        assertTrue(visible(a, R.id.scMpuMissing))
        a.findViewById<ScrollView>(R.id.scScroll).scrollTo(0, a.findViewById<View>(R.id.scMpuMissing).top)
        idle(50)
        shot(a, "sc_06_mpu_missing")
    }

    @Test
    fun disconnectedGloveGivesUnknownRowsWithTheReason() {
        val fake = FakeSource()
        fake.isConnected = false
        fake.state = "scanning: 'AISL_Glove' not found"
        val a = launch(fake)
        assertEquals("Not connected", status(a, R.id.scRowLink))
        assertTrue(rowText(a, R.id.scRowLink, R.id.scDetail), rowText(a, R.id.scRowLink, R.id.scDetail).contains("not found"))

        testEverything(a, fake)                     // only the hand tracking step takes time
        for (id in fingerIds + listOf(R.id.scRowAcc, R.id.scRowGyro)) {
            assertEquals("Not tested", status(a, id))
            assertTrue(rowText(a, id, R.id.scDetail), rowText(a, id, R.id.scDetail).contains("The glove is not connected"))
        }
        assertEquals("Working", status(a, R.id.scRowCamera))
        assertEquals("Working", status(a, R.id.scRowHand))
        val summary = text(a, R.id.scSummary)
        assertTrue(summary, summary.startsWith("glove link not connected"))
        assertTrue(summary, summary.contains("F1 not tested") && summary.contains("gyroscope not tested"))
        assertTrue(summary, summary.endsWith("everything else OK"))
        assertFalse(visible(a, R.id.scBanner))
        shot(a, "sc_07_glove_not_connected")

        // one finger on its own: answered at once, nothing keeps waiting
        inRow(a, R.id.scF4, R.id.scAction).performClick()
        idle(200)
        assertFalse(a.runner.running)
        assertEquals("Not tested", status(a, R.id.scF4))

        // the whole-glove calibration says why it cannot start
        a.findViewById<View>(R.id.scBtnCalAll).performClick()
        idle(200)
        assertNull(a.calibrator)
        assertTrue(fake.commands.isEmpty())
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).contains("not sending data"))
    }

    @Test
    fun gloveDroppingMidTestStopsThatTestAndKeepsEarlierResults() {
        val fake = FakeSource()
        val a = launch(fake)
        inRow(a, R.id.scF1, R.id.scAction).performClick()
        runTests(a, fake)
        assertEquals("Working", status(a, R.id.scF1))

        inRow(a, R.id.scF2, R.id.scAction).performClick()
        idle(1000)
        assertTrue(a.runner.running)
        fake.isConnected = false
        idle(300)
        assertFalse(a.runner.running)
        assertEquals("Stopped", status(a, R.id.scF2))
        assertTrue(rowText(a, R.id.scF2, R.id.scDetail), rowText(a, R.id.scF2, R.id.scDetail).contains("disconnected"))
        assertEquals("Working", status(a, R.id.scF1))                 // kept
        assertTrue(visible(a, R.id.scMessage))
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).contains("disconnected"))
        assertFalse(visible(a, R.id.scBanner))
        assertEquals("Test everything", text(a, R.id.scBtnAll))
        shot(a, "sc_08_glove_dropped_mid_test")
    }

    @Test
    fun testEverythingCanBeCancelled() {
        val fake = FakeSource()
        val a = launch(fake)
        a.findViewById<View>(R.id.scBtnAll).performClick()
        idle(4500)                                  // link done, F1 done, F2 running
        assertTrue(a.runner.running)
        assertEquals("Cancel", text(a, R.id.scBtnAll))
        assertFalse("row buttons are off while a test runs", inRow(a, R.id.scF5, R.id.scAction).isEnabled)

        a.findViewById<View>(R.id.scBtnAll).performClick()
        idle(200)
        assertFalse(a.runner.running)
        assertEquals("Test everything", text(a, R.id.scBtnAll))
        assertFalse(visible(a, R.id.scBanner))
        assertEquals("Working", status(a, R.id.scF1))                 // finished before the cancel: kept
        assertEquals("Not tested", status(a, R.id.scF2))
        assertEquals("Everything OK", text(a, R.id.scSummary))        // link + F1
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).contains("cancelled"))
        assertTrue(inRow(a, R.id.scF5, R.id.scAction).isEnabled)

        // the Cancel in the banner does the same
        inRow(a, R.id.scRowHand, R.id.scAction).performClick()
        idle(500)
        assertTrue(a.runner.running)
        a.findViewById<View>(R.id.scBannerCancel).performClick()
        idle(200)
        assertFalse(a.runner.running)
        assertEquals("Not tested", status(a, R.id.scRowHand))
    }

    @Test
    fun leavingTheScreenCancelsARunningTest() {
        val fake = FakeSource()
        val c = controller()
        val a = c.get()
        a.testSource = fake
        idle()
        a.findViewById<View>(R.id.scBtnAll).performClick()
        idle(1000)
        assertTrue(a.runner.running)
        c.pause().stop()
        assertFalse(a.runner.running)
        assertNull(a.calibrator)
        c.restart().resume()
        idle()
        assertFalse(a.runner.running)
        assertEquals("Test everything", text(a, R.id.scBtnAll))
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).contains("screen was left"))
    }

    // ------------------------------------------------------------------ calibration
    @Test
    fun singleFingerCalibrationChangesOnlyThatFinger() {
        val fake = FakeSource()
        for (i in 0 until 5) fake.flexSwing[i] = 0.0
        val open = doubleArrayOf(10.0, 20.0, 30.0, 40.0, 50.0)
        val closed = doubleArrayOf(510.0, 520.0, 530.0, 540.0, 550.0)
        val before = AppSession.StoredCal(FlexCalibration(open.copyOf(), closed.copyOf()), "2026-12-01T10:00:00", fake.connId, fake.calStatus)
        AppSession.flexCal = before
        val a = launch(fake)
        val btn = inRow(a, R.id.scF3, R.id.scCalibrate)
        assertTrue(btn.isEnabled)
        assertEquals(View.GONE, inRow(a, R.id.scF3, R.id.scNote).visibility)

        btn.performClick()
        assertNotNull(a.calibrator)
        idle(500)
        assertTrue(visible(a, R.id.scBanner))
        assertTrue(text(a, R.id.scBannerText), text(a, R.id.scBannerText).contains("F3 STRAIGHT"))
        assertEquals("Cancel", text(a, R.id.scBtnAll))
        shot(a, "sc_09_single_finger_calibration")
        runCalibration(a, fake, listOf(2), open = 33.0, fist = 598.0)   // F3: 35 straight, 600 bent

        val after = AppSession.flexCal!!
        assertTrue(after !== before)
        assertEquals(35.0, after.cal.open[2], 1e-6)
        assertEquals(600.0, after.cal.closed[2], 1e-6)
        for (i in listOf(0, 1, 3, 4)) {
            assertEquals("open F${i + 1}", open[i], after.cal.open[i], 0.0)
            assertEquals("closed F${i + 1}", closed[i], after.cal.closed[i], 0.0)
        }
        assertEquals(before.connectionId, after.connectionId)
        assertEquals(before.gloveStatus, after.gloveStatus)
        assertTrue(fake.commands.isEmpty())                            // no CAL: the glove's zero is untouched
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).startsWith("F3 calibrated"))
        assertTrue(inRow(a, R.id.scF3, R.id.scCalibrate).isEnabled)    // still valid for this connection

        // a finger that does not change is rejected and nothing is stored
        inRow(a, R.id.scF1, R.id.scCalibrate).performClick()
        runCalibration(a, fake, emptyList(), 0.0, 0.0)
        assertTrue(AppSession.flexCal === after)
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).startsWith("Calibration stopped"))
    }

    @Test
    fun wholeGloveCalibrationIsStoredAndEndsWithTheConnection() {
        val fake = FakeSource()
        for (i in 0 until 5) fake.flexSwing[i] = 0.0
        val a = launch(fake)
        a.findViewById<View>(R.id.scBtnCalAll).performClick()
        assertEquals(listOf("CAL"), fake.commands)
        assertNotNull(a.calibrator)
        assertNull(a.calibrator!!.finger)
        runCalibration(a, fake, listOf(0, 1, 2, 3, 4), open = 10.0, fist = 600.0)

        val stored = AppSession.flexCal
        assertNotNull(stored)
        assertEquals(fake.connId, stored!!.connectionId)
        assertEquals(fake.calStatus, stored.gloveStatus)
        for (i in 0 until 5) {
            assertEquals(10.0 + i, stored.cal.open[i], 1e-6)
            assertEquals(600.0 + i, stored.cal.closed[i], 1e-6)
        }
        assertTrue(text(a, R.id.scCalStatus), text(a, R.id.scCalStatus).startsWith("Calibration: done"))
        assertEquals("Glove calibrated.", text(a, R.id.scMessage))
        for (id in fingerIds) {
            assertTrue(inRow(a, id, R.id.scCalibrate).isEnabled)
            assertEquals(View.GONE, inRow(a, id, R.id.scNote).visibility)
        }

        // the glove reconnects: the calibration no longer applies
        fake.connId = 1
        idle()
        assertTrue(text(a, R.id.scCalStatus), text(a, R.id.scCalStatus).startsWith("Calibration no longer valid"))
        for (id in fingerIds) {
            assertFalse(inRow(a, id, R.id.scCalibrate).isEnabled)
            assertEquals(View.VISIBLE, inRow(a, id, R.id.scNote).visibility)
        }
        shot(a, "sc_10_calibration_invalid_after_reconnect")
    }

    // ------------------------------------------------------------------ layout
    /** Nothing is cut off at the sides, every button is a 48 dp target, the last row can be scrolled to. */
    private fun assertFits(a: SensorCheckActivity) {
        val density = a.resources.displayMetrics.density
        val screenW = a.window.decorView.width
        val scroll = a.findViewById<ScrollView>(R.id.scScroll)
        val content = a.findViewById<View>(R.id.scContent)
        assertTrue("content wider than the screen", content.width <= scroll.width)
        val loc = IntArray(2)
        val buttons = ArrayList<View>()
        buttons += a.findViewById<View>(R.id.scBtnAll)
        buttons += a.findViewById<View>(R.id.scBtnShare)
        buttons += a.findViewById<View>(R.id.scBtnCalAll)
        for (id in allRowIds) buttons += inRow(a, id, R.id.scAction)
        for (id in fingerIds) buttons += inRow(a, id, R.id.scCalibrate)
        for (b in buttons.filter { it.visibility == View.VISIBLE }) {
            b.getLocationInWindow(loc)
            val name = (b as TextView).text
            assertTrue("\"$name\" is cut at the side", loc[0] >= 0 && loc[0] + b.width <= screenW)
            assertTrue("\"$name\" is only ${b.height / density} dp tall", b.height >= 48 * density - 1)
        }
        for (id in fingerIds) {
            assertTrue("finger name squeezed", inRow(a, id, R.id.scTitle).width >= 80 * density)
            assertTrue("bar squeezed", inRow(a, id, R.id.scBar).width >= 200 * density)
        }
        val stage = a.findViewById<View>(R.id.scStage)
        assertTrue("camera picture ${stage.height / density} dp", stage.height >= 150 * density)
        scroll.scrollTo(0, content.height)
        val hand = a.findViewById<View>(R.id.scRowHand)
        hand.getLocationInWindow(loc)
        val handBottom = loc[1] + hand.height
        scroll.getLocationInWindow(loc)
        assertTrue("the last row cannot be scrolled into view", handBottom <= loc[1] + scroll.height)
        scroll.scrollTo(0, 0)
    }

    @Test
    fun fitsANormalPhone() {
        val fake = FakeSource()
        val a = launch(fake)
        assertFits(a)
        inRow(a, R.id.scF2, R.id.scAction).performClick()   // with the instruction banner open
        idle(500)
        assertTrue(visible(a, R.id.scBanner))
        assertFits(a)
        shot(a, "sc_11_normal_phone_testing_f2")
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
    fun fitsASmallPhone() {
        val fake = FakeSource()
        val a = launch(fake)
        assertFits(a)
        shot(a, "sc_12_small_phone_top")
        testEverything(a, fake)
        assertEquals("Everything OK", text(a, R.id.scSummary))
        assertFits(a)
        val scroll = a.findViewById<ScrollView>(R.id.scScroll)
        scroll.scrollTo(0, a.findViewById<View>(R.id.scF1).top)
        idle(50)
        shot(a, "sc_12_small_phone_fingers")
        scroll.scrollTo(0, a.findViewById<View>(R.id.scContent).height)
        idle(50)
        shot(a, "sc_12_small_phone_bottom")

        // the banner takes room at the top, the rest still scrolls
        a.findViewById<View>(R.id.scBtnCalAll).performClick()
        idle(500)
        assertTrue(visible(a, R.id.scBanner))
        assertFits(a)
        shot(a, "sc_12_small_phone_calibrating")
    }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-night-420dpi")
    fun darkMode() {
        val fake = FakeSource()
        fake.flexSwing[2] = 0.0
        val a = launch(fake)
        shot(a, "sc_13_dark_before_test")
        testEverything(a, fake)
        assertEquals("F3 not moving · everything else OK", text(a, R.id.scSummary))
        shot(a, "sc_13_dark_f3_not_moving")
        val scroll = a.findViewById<ScrollView>(R.id.scScroll)
        scroll.scrollTo(0, a.findViewById<View>(R.id.scContent).height)
        idle(50)
        shot(a, "sc_13_dark_bottom")
    }
}

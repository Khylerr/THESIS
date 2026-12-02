package com.aisla.app

import android.app.Activity
import android.view.View
import android.widget.TextView
import com.aisla.core.FlexCalibration
import com.aisla.core.FlexCalibrator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What the screens share through AppSession (one glove link, one flex calibration): a calibration
 * made on the Sensor check screen is the one the Inference screen and the recorder see, and a
 * re-zero from the Sensor check takes it away from them.
 *
 * The real GloveBle has no glove here: connectionId 0, calibration "". The fake glove of the
 * Sensor check screen uses the same two values, so a calibration it stores is valid for the
 * real (absent) glove as far as AppSession.flexCalValid is concerned.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = UiTestKit.NORMAL)
class SharedStateTest {

    @Before
    fun clean() = UiTestKit.resetSession()

    @After
    fun cleanAfter() = UiTestKit.resetSession()

    private fun idle(ms: Long = 350) = UiTestKit.idle(ms)

    private fun <T : Activity> launch(c: Class<T>): T {
        val a = Robolectric.buildActivity(c).setup().get()
        idle()
        return a
    }

    private fun chip(a: Activity, id: Int) = a.findViewById<View>(id).findViewById<TextView>(R.id.chipStatus).text.toString()
    private fun text(a: Activity, id: Int) = a.findViewById<TextView>(id).text.toString()

    private fun sensorCheck(fake: FakeScSource): SensorCheckActivity {
        val a = launch(SensorCheckActivity::class.java)
        a.testSource = fake
        idle()
        return a
    }

    private fun flatFake() = FakeScSource().apply { for (i in 0 until 5) flexSwing[i] = 0.0 }

    private fun calibrateWholeGlove(a: SensorCheckActivity, fake: FakeScSource) {
        a.findViewById<View>(R.id.scBtnCalAll).performClick()
        var n = 0
        while (a.calibrator != null && n++ < 300) {
            val bent = a.calibrator?.phase == FlexCalibrator.Phase.FIST
            for (i in 0 until 5) fake.flexBase[i] = (if (bent) 600.0 else 10.0) + i
            idle(100)
        }
        assertNull("the calibration never finished", a.calibrator)
        idle(150)
    }

    private fun inference(modelId: String = "multimodal_fe_aug60_no_drop"): InferenceActivity {
        val a = launch(InferenceActivity::class.java)
        a.selectModel(a.models.first { it.id == modelId })
        idle()
        return a
    }

    // ------------------------------------------------------------------ AppSession itself
    @Test
    fun sessionStartsEmptyAndTheGloveIsOneObject() {
        assertNull(AppSession.flexCal)
        val home = launch(HomeActivity::class.java)
        val glove = AppSession.glove(home)
        assertFalse(AppSession.flexCalValid(glove))
        for (c in listOf(MainActivity::class.java, InferenceActivity::class.java, SensorCheckActivity::class.java, T5Activity::class.java)) {
            assertSame("${c.simpleName} got its own glove link", glove, AppSession.glove(launch(c)))
        }
        assertEquals(0, glove.connectionId)
        assertEquals("", glove.calibration)
        assertFalse(glove.connected)
    }

    @Test
    fun aCalibrationIsValidOnlyForItsConnectionAndItsZero() {
        val glove = AppSession.glove(launch(HomeActivity::class.java))
        val cal = FlexCalibration(DoubleArray(5) { 10.0 }, DoubleArray(5) { 500.0 })
        AppSession.flexCal = AppSession.StoredCal(cal, "t", glove.connectionId, glove.calibration)
        assertTrue(AppSession.flexCalValid(glove))
        AppSession.flexCal = AppSession.StoredCal(cal, "t", glove.connectionId + 1, glove.calibration)
        assertFalse("another connection", AppSession.flexCalValid(glove))
        AppSession.flexCal = AppSession.StoredCal(cal, "t", glove.connectionId, "CAL:DONE flex=1,2,3,4,5")
        assertFalse("another zero", AppSession.flexCalValid(glove))
        AppSession.flexCal = null
        assertFalse(AppSession.flexCalValid(glove))
    }

    // ------------------------------------------------------------------ Sensor check -> the other screens
    @Test
    fun calibrationFromSensorCheckIsSeenByInferenceRecorderAndHome() {
        val fake = flatFake()
        val sc = sensorCheck(fake)
        val rec = launch(MainActivity::class.java)
        val inf = inference()
        assertEquals("not done, press Calibrate", chip(rec, R.id.chipCal))
        assertEquals("tap to calibrate", chip(inf, R.id.chipCal))

        calibrateWholeGlove(sc, fake)
        val stored = AppSession.flexCal
        assertNotNull(stored)
        assertEquals("Glove calibrated.", text(sc, R.id.scMessage))
        idle(300)

        // the same object is what the other screens read
        assertTrue(AppSession.flexCalValid(AppSession.glove(sc)))
        assertEquals("done · tap to redo", chip(inf, R.id.chipCal))
        assertEquals("done", chip(rec, R.id.chipCal))
        // the recorder's Start no longer stops at the calibration (it stops earlier: no camera here)
        rec.findViewById<View>(R.id.btnStart).performClick()
        idle()
        assertFalse(text(rec, R.id.info), text(rec, R.id.info).startsWith("Calibrate the glove first"))
        rec.findViewById<View>(R.id.btnDetails).performClick()
        idle()
        val details = text(rec, R.id.detailsText)
        assertTrue(details, details.lines().any { it.startsWith("FLEXCAL") && it.contains("OK  fist-open 590 590 590 590 590") })
        UiTestKit.shot(rec, "ut_rec_calibrated_from_sensor_check")
        UiTestKit.shot(inf, "ut_inf_calibrated_from_sensor_check")

        // screens opened afterwards see it too
        assertEquals("done · tap to redo", chip(inference("unimodal_glove_fe_aug60"), R.id.chipCal))
        assertEquals("done", chip(launch(MainActivity::class.java), R.id.chipCal))
        // Home says "calibrated" only while the glove is connected
        val home = launch(HomeActivity::class.java)
        assertEquals("Switch the glove on and keep it near the phone",
            HomeActivity.strip(HomeActivity.GloveInfo(true, false, "scanning", 0.0, true)).calibration)
        home.testGlove = HomeActivity.GloveInfo(true, true, "connected", 50.0, AppSession.flexCalValid(AppSession.glove(home)))
        assertEquals("Calibrated for this session", text(home, R.id.homeGloveCal))
    }

    @Test
    fun reZeroFromSensorCheckTakesTheCalibrationAwayFromTheRecorderAndInference() {
        val fake = flatFake()
        AppSession.flexCal = AppSession.StoredCal(
            FlexCalibration(DoubleArray(5) { 10.0 }, DoubleArray(5) { 500.0 }), "2026-12-01T10:00:00", fake.connId, fake.calStatus)
        val rec = launch(MainActivity::class.java)
        val inf = inference()
        val sc = sensorCheck(fake)
        assertEquals("done", chip(rec, R.id.chipCal))
        assertEquals("done · tap to redo", chip(inf, R.id.chipCal))

        sc.findViewById<View>(R.id.scBtnCalAll).performClick()          // sends "CAL": the glove has a new zero
        assertEquals(listOf("CAL"), fake.commands)
        idle(300)
        assertNull(AppSession.flexCal)
        assertEquals("not done, press Calibrate", chip(rec, R.id.chipCal))
        assertEquals("tap to calibrate", chip(inf, R.id.chipCal))
        UiTestKit.shot(rec, "ut_rec_after_rezero_from_sensor_check")

        // cancelled: still nothing, on every screen
        sc.findViewById<View>(R.id.scBannerCancel).performClick()
        idle(300)
        assertNull(AppSession.flexCal)
        assertEquals("not done, press Calibrate", chip(rec, R.id.chipCal))
        assertEquals("tap to calibrate", chip(inf, R.id.chipCal))
    }

    /** A single finger redone on the Sensor check: the other screens keep "done" and read the new values. */
    @Test
    fun fingerCalibrationFromSensorCheckKeepsTheOthersCalibrated() {
        val fake = flatFake()
        val before = AppSession.StoredCal(
            FlexCalibration(DoubleArray(5) { 10.0 }, DoubleArray(5) { 500.0 }), "2026-12-01T10:00:00", fake.connId, fake.calStatus)
        AppSession.flexCal = before
        val rec = launch(MainActivity::class.java)
        val sc = sensorCheck(fake)
        sc.findViewById<View>(R.id.scF2).findViewById<View>(R.id.scCalibrate).performClick()
        idle(300)
        assertEquals("done", chip(rec, R.id.chipCal))                   // nothing was zeroed
        var n = 0
        while (sc.calibrator != null && n++ < 300) {
            fake.flexBase[1] = if (sc.calibrator?.phase == FlexCalibrator.Phase.FIST) 700.0 else 20.0
            idle(100)
        }
        idle(300)
        val after = AppSession.flexCal!!
        assertTrue(after !== before)
        assertEquals(700.0, after.cal.closed[1], 1e-6)
        assertEquals("done", chip(rec, R.id.chipCal))
        rec.findViewById<View>(R.id.btnDetails).performClick()
        idle()
        assertTrue(text(rec, R.id.detailsText), text(rec, R.id.detailsText).contains("OK  fist-open 490 680 490 490 490"))
    }

    /** A calibration of an earlier connection: every screen asks for a new one. */
    @Test
    fun calibrationOfAnEarlierConnectionIsRefusedEverywhere() {
        AppSession.flexCal = AppSession.StoredCal(
            FlexCalibration(DoubleArray(5) { 10.0 }, DoubleArray(5) { 500.0 }), "2026-12-01T10:00:00", 7, "")
        val rec = launch(MainActivity::class.java)
        val inf = inference()
        assertEquals("redo, glove reconnected", chip(rec, R.id.chipCal))
        assertEquals("tap to calibrate", chip(inf, R.id.chipCal))
        val fake = flatFake()                                           // connection 0
        val sc = sensorCheck(fake)
        assertTrue(text(sc, R.id.scCalStatus), text(sc, R.id.scCalStatus).startsWith("Calibration no longer valid"))
        assertFalse(sc.findViewById<View>(R.id.scF1).findViewById<View>(R.id.scCalibrate).isEnabled)
        assertTrue(sc.shareText(), sc.shareText().contains("calibration no longer valid"))
    }

    /**
     * AppSession.flexCalValid() does not look at `connected`: while the glove is away (same
     * connectionId until it reconnects) the recorder and the Inference screen keep saying
     * "Calibration: done", although the calibration will be refused the moment the glove is back.
     * Home is the only screen that says "Not calibrated yet" then. Stated here as it is today.
     */
    @Test
    fun calibrationChipSaysDoneWhileTheGloveIsDisconnected() {
        val home = launch(HomeActivity::class.java)
        val glove = AppSession.glove(home)
        assertFalse(glove.connected)
        AppSession.flexCal = AppSession.StoredCal(
            FlexCalibration(DoubleArray(5) { 10.0 }, DoubleArray(5) { 500.0 }), "2026-12-01T10:00:00", glove.connectionId, glove.calibration)
        assertEquals("done", chip(launch(MainActivity::class.java), R.id.chipCal))
        assertEquals("done · tap to redo", chip(inference(), R.id.chipCal))
        idle(600)
        assertEquals("Bluetooth permission needed", text(home, R.id.homeGloveStatus))
        home.testGlove = HomeActivity.GloveInfo(true, false, "scanning", 0.0, true)
        assertEquals("Switch the glove on and keep it near the phone", text(home, R.id.homeGloveCal))
    }
}

package com.aisla.app

import android.view.View
import android.widget.ProgressBar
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Sensor check screen beyond SensorCheckScreenTest: double starts, buttons pressed while a
 * test runs, Cancel in every step, the glove dropping at a step boundary, a reconnect during a
 * single-finger calibration, what an aborted whole-glove calibration leaves in AppSession, the
 * share text before any test, a single dead finger, the instruction banner, leaving and returning.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = UiTestKit.NORMAL)
class SensorCheckBehaviourTest {

    private val fingerIds = listOf(R.id.scF1, R.id.scF2, R.id.scF3, R.id.scF4, R.id.scF5)
    private val allRowIds = listOf(R.id.scRowLink) + fingerIds + listOf(R.id.scRowAcc, R.id.scRowGyro, R.id.scRowCamera, R.id.scRowHand)

    @Before
    fun clean() = UiTestKit.resetSession()

    @After
    fun cleanAfter() = UiTestKit.resetSession()

    private fun idle(ms: Long = 350) = UiTestKit.idle(ms)

    private fun controller(fake: FakeScSource?): ActivityController<SensorCheckActivity> {
        val c = Robolectric.buildActivity(SensorCheckActivity::class.java).setup()
        idle()
        if (fake != null) {
            c.get().testSource = fake
            idle()
        }
        return c
    }

    private fun launch(fake: FakeScSource? = null): SensorCheckActivity = controller(fake).get()

    private fun text(a: SensorCheckActivity, id: Int) = a.findViewById<TextView>(id).text.toString()
    private fun shown(a: SensorCheckActivity, id: Int) = a.findViewById<View>(id).isShown
    private fun inRow(a: SensorCheckActivity, rowId: Int, id: Int): View = a.findViewById<View>(rowId).findViewById(id)
    private fun rowText(a: SensorCheckActivity, rowId: Int, id: Int) = (inRow(a, rowId, id) as TextView).text.toString()
    private fun status(a: SensorCheckActivity, rowId: Int) = rowText(a, rowId, R.id.scStatus)

    private fun runTests(a: SensorCheckActivity, fake: FakeScSource) {
        var n = 0
        while (a.runner.running && n++ < 600) {
            val kind = a.runner.current?.kind
            fake.imuMoving = kind == SensorCheckRunner.Kind.ACC_MOVE || kind == SensorCheckRunner.Kind.GYRO_MOVE
            idle(100)
        }
        assertFalse("the test never finished", a.runner.running)
        idle(150)
    }

    /** Runs until the given step of "Test everything" is the current one. */
    private fun runUntilStep(a: SensorCheckActivity, fake: FakeScSource, kind: SensorCheckRunner.Kind, finger: Int = -1) {
        var n = 0
        while (a.runner.running && n++ < 600) {
            val cur = a.runner.current!!
            if (cur.kind == kind && cur.finger == finger) return
            fake.imuMoving = cur.kind == SensorCheckRunner.Kind.ACC_MOVE || cur.kind == SensorCheckRunner.Kind.GYRO_MOVE
            idle(100)
        }
        throw AssertionError("step $kind $finger never came")
    }

    private fun runCalibration(a: SensorCheckActivity, fake: FakeScSource, fingers: List<Int>, open: Double, fist: Double) {
        var n = 0
        while (a.calibrator != null && n++ < 300) {
            val bent = a.calibrator?.phase == FlexCalibrator.Phase.FIST
            for (i in fingers) fake.flexBase[i] = (if (bent) fist else open) + i
            idle(100)
        }
        assertNull("the calibration never finished", a.calibrator)
        idle(150)
    }

    private fun flatFake(): FakeScSource = FakeScSource().apply { for (i in 0 until 5) flexSwing[i] = 0.0 }

    private fun storedCal(fake: FakeScSource) = AppSession.StoredCal(
        FlexCalibration(doubleArrayOf(10.0, 20.0, 30.0, 40.0, 50.0), doubleArrayOf(510.0, 520.0, 530.0, 540.0, 550.0)),
        "2026-12-01T10:00:00", fake.connId, fake.calStatus,
    )

    // ------------------------------------------------------------------ starting twice / pressing other buttons
    @Test
    fun aSecondStartWhileTestEverythingRunsIsIgnored() {
        val fake = FakeScSource()
        val a = launch(fake)
        a.findViewById<View>(R.id.scBtnAll).performClick()
        idle(4500)                                           // link done, F1 done, F2 half-way
        val step = a.runner.current
        val number = a.runner.stepNumber
        val left = a.runner.secondsLeft()
        assertEquals(11, a.runner.stepCount)
        assertEquals(3, number)

        a.runner.start(SensorCheckRunner.allSteps(), all = true)    // what a second "start" would do
        a.runner.start(SensorCheckRunner.flexSteps(4))
        assertSame("the running step was replaced", step, a.runner.current)
        assertEquals(number, a.runner.stepNumber)
        assertEquals(11, a.runner.stepCount)
        assertEquals("the step's clock was restarted", left, a.runner.secondsLeft(), 1e-9)
        assertTrue(a.runner.runningAll)

        runTests(a, fake)
        for (id in allRowIds) assertEquals("Working", status(a, id))
        assertEquals("Everything OK", text(a, R.id.scSummary))
        assertEquals(10, a.runner.results.size)             // link, F1..F5, acc, gyro, camera, hand

        // a whole second run: same rows, nothing doubled, nothing left over
        a.findViewById<View>(R.id.scBtnAll).performClick()
        assertTrue(a.runner.running)
        assertEquals(11, a.runner.stepCount)
        runTests(a, fake)
        assertEquals(10, a.runner.results.size)
        assertEquals("Everything OK", text(a, R.id.scSummary))
        assertFalse(shown(a, R.id.scMessage))
    }

    /** The button is "Test everything" and then "Cancel": a double tap starts and at once cancels. */
    @Test
    fun aDoubleTapOnTestEverythingCancelsItCleanly() {
        val fake = FakeScSource()
        val a = launch(fake)
        val all = a.findViewById<View>(R.id.scBtnAll)
        all.performClick()
        all.performClick()
        idle(200)
        assertFalse(a.busy)
        assertEquals("Test everything", text(a, R.id.scBtnAll))
        assertFalse(shown(a, R.id.scBanner))
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).contains("cancelled"))
        for (id in fingerIds) assertEquals("Not tested", status(a, id))
        for (id in fingerIds) assertTrue(inRow(a, id, R.id.scAction).isEnabled)
    }

    @Test
    fun rowButtonsDoNothingWhileTestEverythingRuns() {
        val fake = FakeScSource()
        AppSession.flexCal = storedCal(fake)                // so the finger Calibrate buttons would be allowed
        val stored = AppSession.flexCal
        val a = launch(fake)
        a.findViewById<View>(R.id.scBtnAll).performClick()
        idle(4500)
        val step = a.runner.current
        val number = a.runner.stepNumber
        assertEquals(SensorCheckRunner.Kind.FLEX, step!!.kind)
        assertEquals(1, step.finger)

        // disabled for the eye ...
        for (id in fingerIds) {
            assertFalse(inRow(a, id, R.id.scAction).isEnabled)
            assertFalse(inRow(a, id, R.id.scCalibrate).isEnabled)
        }
        assertFalse(inRow(a, R.id.scRowAcc, R.id.scAction).isEnabled)
        assertFalse(inRow(a, R.id.scRowGyro, R.id.scAction).isEnabled)
        assertFalse(inRow(a, R.id.scRowHand, R.id.scAction).isEnabled)
        assertFalse(a.findViewById<View>(R.id.scBtnCalAll).isEnabled)
        // ... and a click that gets through anyway changes nothing
        inRow(a, R.id.scF5, R.id.scAction).performClick()
        inRow(a, R.id.scF1, R.id.scCalibrate).performClick()
        inRow(a, R.id.scRowAcc, R.id.scAction).performClick()
        inRow(a, R.id.scRowGyro, R.id.scAction).performClick()
        inRow(a, R.id.scRowHand, R.id.scAction).performClick()
        a.findViewById<View>(R.id.scBtnCalAll).performClick()
        idle(100)
        assertSame(step, a.runner.current)
        assertEquals(number, a.runner.stepNumber)
        assertEquals(11, a.runner.stepCount)
        assertNull("a calibration started during a test", a.calibrator)
        assertTrue("the glove was zeroed during a test: ${fake.commands}", fake.commands.isEmpty())
        assertSame(stored, AppSession.flexCal)
        assertTrue(text(a, R.id.scBannerText), text(a, R.id.scBannerText).contains("INDEX finger (F2)"))

        runTests(a, fake)
        assertEquals("Everything OK", text(a, R.id.scSummary))
    }

    @Test
    fun testButtonsDoNothingWhileACalibrationRuns() {
        val fake = flatFake()
        val a = launch(fake)
        a.findViewById<View>(R.id.scBtnCalAll).performClick()
        idle(300)
        val cal = a.calibrator
        assertNotNull(cal)
        inRow(a, R.id.scF2, R.id.scAction).performClick()
        inRow(a, R.id.scRowHand, R.id.scAction).performClick()
        a.findViewById<View>(R.id.scBtnCalAll).performClick()         // a second "CAL" would zero the glove again
        idle(100)
        assertFalse(a.runner.running)
        assertSame(cal, a.calibrator)
        assertEquals(listOf("CAL"), fake.commands)
    }

    // ------------------------------------------------------------------ Cancel in every step
    @Test
    fun cancelWorksInEveryTimedStepOfTestEverything() {
        val timed = listOf(
            Triple(SensorCheckRunner.Kind.FLEX, 0, 1), Triple(SensorCheckRunner.Kind.FLEX, 1, 2), Triple(SensorCheckRunner.Kind.FLEX, 2, 3),
            Triple(SensorCheckRunner.Kind.FLEX, 3, 4), Triple(SensorCheckRunner.Kind.FLEX, 4, 5),
            Triple(SensorCheckRunner.Kind.IMU_STILL, -1, 6), Triple(SensorCheckRunner.Kind.ACC_MOVE, -1, 6),
            Triple(SensorCheckRunner.Kind.GYRO_MOVE, -1, 7), Triple(SensorCheckRunner.Kind.HAND, -1, 9),
        )
        for ((i, t) in timed.withIndex()) {
            val (kind, finger, resultsBefore) = t
            val fake = FakeScSource()
            val a = launch(fake)
            a.findViewById<View>(R.id.scBtnAll).performClick()
            runUntilStep(a, fake, kind, finger)
            idle(700)                                       // in the middle of the step
            assertTrue("$kind $finger", a.runner.running)
            assertEquals("$kind $finger", "Cancel", text(a, R.id.scBtnAll))
            assertTrue(shown(a, R.id.scBanner))
            assertEquals("results before the cancel in $kind $finger", resultsBefore, a.runner.results.size)

            // the two Cancel buttons, in turn
            a.findViewById<View>(if (i % 2 == 0) R.id.scBannerCancel else R.id.scBtnAll).performClick()
            idle(200)
            assertFalse("$kind $finger still running", a.busy)
            assertNull(a.runner.current)
            assertEquals("Test everything", text(a, R.id.scBtnAll))
            assertFalse("banner left open after the cancel in $kind $finger", shown(a, R.id.scBanner))
            assertEquals("Test cancelled. Earlier results are kept.", text(a, R.id.scMessage))
            assertEquals("the cancelled step $kind $finger left a verdict", resultsBefore, a.runner.results.size)
            for (id in fingerIds) assertTrue(inRow(a, id, R.id.scAction).isEnabled)
            assertTrue(inRow(a, R.id.scRowAcc, R.id.scAction).isEnabled)
            assertTrue(inRow(a, R.id.scRowHand, R.id.scAction).isEnabled)
            assertTrue(a.findViewById<View>(R.id.scBtnCalAll).isEnabled)
            // a cancelled motion test leaves no half verdict
            if (kind == SensorCheckRunner.Kind.IMU_STILL || kind == SensorCheckRunner.Kind.ACC_MOVE) assertEquals("Not tested", status(a, R.id.scRowAcc))
            if (kind != SensorCheckRunner.Kind.HAND) assertEquals("Not tested", status(a, R.id.scRowHand))
            idle(5000)                                      // nothing goes on behind the scenes
            assertFalse(a.busy)
            assertEquals(resultsBefore, a.runner.results.size)
        }
    }

    @Test
    fun cancelWorksInEveryStepOfBothCalibrations() {
        // whole glove: zeroing, open hand, fist
        for (phase in listOf(FlexCalibrator.Phase.WAIT_ZERO, FlexCalibrator.Phase.OPEN, FlexCalibrator.Phase.FIST)) {
            UiTestKit.resetSession()
            val fake = flatFake()
            val a = launch(fake)
            a.findViewById<View>(R.id.scBtnCalAll).performClick()
            var n = 0
            while (a.calibrator?.phase != phase && n++ < 200) idle(100)
            assertEquals(phase, a.calibrator?.phase)
            assertTrue(shown(a, R.id.scBanner))
            assertEquals("Cancel", text(a, R.id.scBtnAll))
            assertEquals("Calibration: in progress", text(a, R.id.scCalStatus))
            a.findViewById<View>(R.id.scBannerCancel).performClick()
            idle(200)
            assertNull("$phase", a.calibrator)
            assertFalse(a.busy)
            assertFalse(shown(a, R.id.scBanner))
            assertEquals("Test everything", text(a, R.id.scBtnAll))
            assertNull(AppSession.flexCal)
            assertEquals("Calibration cancelled. The glove was zeroed again, so calibrate the whole glove before using it.", text(a, R.id.scMessage))
            assertEquals("Calibration: not done yet", text(a, R.id.scCalStatus))
            idle(8000)
            assertNull("a cancelled calibration was saved later", AppSession.flexCal)
            assertEquals(listOf("CAL"), fake.commands)
        }
        // one finger: straight, bent
        for (phase in listOf(FlexCalibrator.Phase.OPEN, FlexCalibrator.Phase.FIST)) {
            UiTestKit.resetSession()
            val fake = flatFake()
            val before = storedCal(fake)
            AppSession.flexCal = before
            val a = launch(fake)
            inRow(a, R.id.scF2, R.id.scCalibrate).performClick()
            var n = 0
            while (a.calibrator?.phase != phase && n++ < 200) idle(100)
            assertEquals(phase, a.calibrator?.phase)
            a.findViewById<View>(R.id.scBtnAll).performClick()        // it reads "Cancel" now
            idle(200)
            assertNull(a.calibrator)
            assertSame("cancelling a finger calibration changed the stored calibration", before, AppSession.flexCal)
            assertEquals("Calibration cancelled.", text(a, R.id.scMessage))
            assertTrue(text(a, R.id.scCalStatus), text(a, R.id.scCalStatus).startsWith("Calibration: done"))
            assertTrue(inRow(a, R.id.scF2, R.id.scCalibrate).isEnabled)
            idle(8000)
            assertSame(before, AppSession.flexCal)
            assertTrue(fake.commands.isEmpty())
        }
    }

    // ------------------------------------------------------------------ the glove drops at a step boundary
    /** The glove goes exactly when the 3 s of a finger are over: no verdict is made from the samples of a dead link. */
    @Test
    fun gloveDroppingInTheLastTickOfAStepGivesStoppedNotAVerdict() {
        val fake = FakeScSource()
        val a = launch(fake)
        inRow(a, R.id.scF1, R.id.scAction).performClick()
        idle(2900)
        assertTrue(a.runner.running)
        fake.isConnected = false
        idle(100)                                           // the tick in which the 3 s end
        idle(100)
        assertFalse(a.runner.running)
        assertEquals("Stopped", status(a, R.id.scF1))
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).contains("disconnected"))
    }

    /** The glove goes between F1 and F2 of "Test everything": F1 is kept, the glove rows say why, the camera rows still run. */
    @Test
    fun gloveDroppingBetweenTwoStepsKeepsTheFirstAndExplainsTheRest() {
        val fake = FakeScSource()
        val a = launch(fake)
        a.findViewById<View>(R.id.scBtnAll).performClick()
        runUntilStep(a, fake, SensorCheckRunner.Kind.FLEX, 1)      // F1 has just finished, F2 has just begun
        assertEquals("Working", status(a, R.id.scF1))
        fake.isConnected = false
        fake.state = "disconnected"
        runTests(a, fake)

        assertEquals("Working", status(a, R.id.scF1))
        assertEquals("Stopped", status(a, R.id.scF2))
        for (id in listOf(R.id.scF3, R.id.scF4, R.id.scF5, R.id.scRowAcc, R.id.scRowGyro)) {
            assertEquals("Not tested", status(a, id))
            assertTrue(rowText(a, id, R.id.scDetail), rowText(a, id, R.id.scDetail).contains("The glove is not connected"))
        }
        assertEquals("Working", status(a, R.id.scRowCamera))
        assertEquals("Working", status(a, R.id.scRowHand))
        assertEquals("Not connected", status(a, R.id.scRowLink))    // the link row is live
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).contains("disconnected"))
        val summary = text(a, R.id.scSummary)
        assertTrue(summary, summary.contains("F2 stopped") && summary.contains("F3 not tested"))
        assertFalse(summary, summary.contains("F1"))
        UiTestKit.shot(a, "ut_sc_glove_dropped_between_steps")
    }

    /**
     * The glove drops during "hold still": the movement step has no rest data to compare with, so
     * the sensor is not judged at all (never "Working" from half a test), and the user is told.
     */
    @Test
    fun gloveDroppingInHoldStillDoesNotGiveAFalseWorking() {
        val fake = FakeScSource()
        val a = launch(fake)
        inRow(a, R.id.scRowAcc, R.id.scAction).performClick()
        idle(1000)
        assertEquals("Hold the hand still", text(a, R.id.scBannerText))
        fake.isConnected = false
        idle(100)
        fake.isConnected = true                             // back at once, moving
        fake.imuMoving = true
        idle(5000)
        assertFalse(a.runner.running)
        assertEquals("Not tested", status(a, R.id.scRowAcc))
        assertTrue(rowText(a, R.id.scRowAcc, R.id.scDetail), rowText(a, R.id.scRowAcc, R.id.scDetail).contains("not connected"))
        assertNull(a.runner.acc)
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).contains("disconnected"))
        assertFalse(shown(a, R.id.scBanner))
    }

    // ------------------------------------------------------------------ calibration and the stored state
    @Test
    fun reconnectInTheMiddleOfAFingerCalibrationIsNotSaved() {
        val fake = flatFake()
        val before = storedCal(fake)
        AppSession.flexCal = before
        val a = launch(fake)
        inRow(a, R.id.scF3, R.id.scCalibrate).performClick()
        idle(1500)
        assertEquals(FlexCalibrator.Phase.OPEN, a.calibrator?.phase)
        fake.connId = 1                                     // dropped and came back between two ticks
        runCalibration(a, fake, listOf(2), open = 33.0, fist = 598.0)

        assertSame("a finger was saved into a calibration of another connection", before, AppSession.flexCal)
        assertEquals(30.0, before.cal.open[2], 0.0)
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).contains("F3 was not saved"))
        assertTrue(text(a, R.id.scCalStatus), text(a, R.id.scCalStatus).startsWith("Calibration no longer valid"))
        for (id in fingerIds) assertFalse(inRow(a, id, R.id.scCalibrate).isEnabled)
        UiTestKit.shot(a, "ut_sc_finger_calibration_not_saved_after_reconnect")
    }

    @Test
    fun gloveZeroedInTheMiddleOfAFingerCalibrationIsNotSaved() {
        val fake = flatFake()
        val before = storedCal(fake)
        AppSession.flexCal = before
        val a = launch(fake)
        inRow(a, R.id.scF1, R.id.scCalibrate).performClick()
        idle(4000)
        assertEquals(FlexCalibrator.Phase.FIST, a.calibrator?.phase)
        fake.calStatus = "CAL:DONE flex=1,2,3,4,5 acc=0,0,0 gyro=0,0,0 mpu=1"   // another screen sent "CAL"
        fake.status = fake.calStatus
        runCalibration(a, fake, listOf(0), open = 33.0, fist = 598.0)
        assertSame(before, AppSession.flexCal)
        // the routine itself notices the new zero and stops; either way nothing is saved and the user is told
        val msg = text(a, R.id.scMessage)
        assertTrue(msg, msg.contains("F1 was not saved") || (msg.startsWith("Calibration stopped") && msg.contains("zeroed")))
        assertFalse("double full stop in: $msg", msg.contains(".."))
        assertTrue(text(a, R.id.scCalStatus), text(a, R.id.scCalStatus).startsWith("Calibration no longer valid"))
    }

    /** Another screen stored a new calibration meanwhile: the finger result is not written over it. */
    @Test
    fun fingerCalibrationDoesNotOverwriteACalibrationMadeMeanwhile() {
        val fake = flatFake()
        AppSession.flexCal = storedCal(fake)
        val a = launch(fake)
        inRow(a, R.id.scF4, R.id.scCalibrate).performClick()
        idle(1000)
        val other = storedCal(fake)
        AppSession.flexCal = other
        runCalibration(a, fake, listOf(3), open = 33.0, fist = 598.0)
        assertSame(other, AppSession.flexCal)
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).contains("F4 was not saved"))
    }

    /**
     * Whole-glove calibration: the old calibration is dropped the moment "CAL" is sent (the glove
     * has a new zero). Whatever stops it afterwards, AppSession.flexCal stays null AND the user is
     * told that the glove was zeroed.
     */
    @Test
    fun abortedWholeGloveCalibrationLeavesNoCalibrationAndSaysSo() {
        // (1) cancelled
        var fake = flatFake()
        AppSession.flexCal = storedCal(fake)
        var a = launch(fake)
        assertTrue(text(a, R.id.scCalStatus), text(a, R.id.scCalStatus).startsWith("Calibration: done"))
        a.findViewById<View>(R.id.scBtnCalAll).performClick()
        assertNull("the old calibration must go when the glove is zeroed", AppSession.flexCal)
        idle(1500)
        a.findViewById<View>(R.id.scBannerCancel).performClick()
        idle(200)
        assertNull(AppSession.flexCal)
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).contains("The glove was zeroed again"))
        assertEquals("Calibration: not done yet", text(a, R.id.scCalStatus))
        for (id in fingerIds) {
            assertFalse(inRow(a, id, R.id.scCalibrate).isEnabled)
            assertTrue(inRow(a, id, R.id.scNote).isShown)
        }
        UiTestKit.shot(a, "ut_sc_whole_calibration_cancelled")

        // (2) the glove disconnects half-way
        UiTestKit.resetSession()
        fake = flatFake()
        AppSession.flexCal = storedCal(fake)
        a = launch(fake)
        a.findViewById<View>(R.id.scBtnCalAll).performClick()
        idle(3500)
        fake.isConnected = false
        idle(300)
        assertNull(a.calibrator)
        assertNull(AppSession.flexCal)
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).startsWith("Calibration stopped: The glove disconnected"))
        assertFalse("double full stop in: " + text(a, R.id.scMessage), text(a, R.id.scMessage).contains(".."))
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).contains("The glove was zeroed again"))

        // (3) the fist was not a fist: rejected
        UiTestKit.resetSession()
        fake = flatFake()
        AppSession.flexCal = storedCal(fake)
        a = launch(fake)
        a.findViewById<View>(R.id.scBtnCalAll).performClick()
        runCalibration(a, fake, emptyList(), 0.0, 0.0)
        assertNull(AppSession.flexCal)
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).startsWith("Calibration stopped"))
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).contains("The glove was zeroed again"))

        // (4) the screen is left half-way
        UiTestKit.resetSession()
        fake = flatFake()
        AppSession.flexCal = storedCal(fake)
        val c = controller(fake)
        a = c.get()
        a.findViewById<View>(R.id.scBtnCalAll).performClick()
        idle(1500)
        c.pause().stop()
        assertNull(a.calibrator)
        assertNull(AppSession.flexCal)
        c.restart().resume()
        idle()
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).contains("The glove was zeroed again"))
        assertFalse(shown(a, R.id.scBanner))
        assertEquals("Test everything", text(a, R.id.scBtnAll))
    }

    /** When "CAL" cannot be sent, the glove still has its old zero: the old calibration is kept. */
    @Test
    fun wholeGloveCalibrationThatCannotStartKeepsTheOldCalibration() {
        val fake = flatFake()
        val before = storedCal(fake)
        AppSession.flexCal = before
        val a = launch(fake)
        fake.sendOk = false
        a.findViewById<View>(R.id.scBtnCalAll).performClick()
        idle(200)
        assertNull(a.calibrator)
        assertSame(before, AppSession.flexCal)
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).contains("could not be sent"))

        fake.sendOk = true
        fake.btAllowed = false
        a.findViewById<View>(R.id.scBtnCalAll).performClick()
        idle(200)
        assertNull(a.calibrator)
        assertSame(before, AppSession.flexCal)
        assertTrue(text(a, R.id.scMessage), text(a, R.id.scMessage).startsWith("Allow Bluetooth first"))
        assertEquals(listOf("CAL"), fake.commands)         // only the one that failed
    }

    // ------------------------------------------------------------------ share
    @Test
    fun shareTextBeforeAnyTestSaysNothingWasTested() {
        val fake = FakeScSource()
        val a = launch(fake)
        val share = a.shareText()
        assertTrue(share, share.startsWith("AISL-A sensor check\n"))
        assertTrue(share, share.contains("Summary: Nothing tested yet"))
        assertTrue(share, share.contains("Glove: connected, 50 Hz"))
        assertTrue(share, share.contains("not calibrated"))
        assertTrue(share, share.contains("[OK] Glove link: Working."))           // the two live rows
        assertTrue(share, share.contains("[OK] Camera: Working."))
        val names = listOf("F1 (thumb)", "F2 (index)", "F3 (middle)", "F4 (ring)", "F5 (pinky)", "Accelerometer", "Gyroscope", "Hand tracking")
        for (n in names) assertTrue("no 'Not tested' line for $n in:\n$share", share.contains("[UNKNOWN] $n: Not tested."))
        assertFalse(share, share.contains("null"))
        assertFalse(share, share.contains("Flex wiring"))
        assertEquals("one line per row", 10, share.lines().count { it.startsWith("[") })

        // without any permission and without a glove it still reads well
        val b = launch()
        val bare = b.shareText()
        assertTrue(bare, bare.contains("Summary: Nothing tested yet"))
        assertTrue(bare, bare.contains("Glove: not connected ("))
        assertTrue(bare, bare.contains("[UNKNOWN] Glove link: No permission."))
        assertTrue(bare, bare.contains("[UNKNOWN] Camera: No permission."))
        assertFalse(bare, bare.contains("null"))
    }

    // ------------------------------------------------------------------ the right finger
    @Test
    fun onlyF4DeadIsBlamedOnF4() {
        val fake = FakeScSource()
        fake.flexSwing[3] = 0.0
        val a = launch(fake)
        a.findViewById<View>(R.id.scBtnAll).performClick()
        runTests(a, fake)

        assertEquals("Not moving", status(a, R.id.scF4))
        assertTrue(rowText(a, R.id.scF4, R.id.scTitle), rowText(a, R.id.scF4, R.id.scTitle).startsWith("F4 · ring"))
        assertTrue(rowText(a, R.id.scF4, R.id.scDetail), rowText(a, R.id.scF4, R.id.scDetail).contains("F4"))
        for (id in fingerIds - R.id.scF4) assertEquals("Working", status(a, id))
        assertEquals("F4 not moving · everything else OK", text(a, R.id.scSummary))
        assertEquals(SensorCheckRunnerKeys.bad(a), listOf("F4"))
        // the numbers under each bar are that finger's own
        assertTrue(rowText(a, R.id.scF4, R.id.scNumbers), rowText(a, R.id.scF4, R.id.scNumbers).contains("(range 0)"))
        for ((i, id) in fingerIds.withIndex()) {
            if (i == 3) continue
            val range = Regex("""range (\d+)""").find(rowText(a, id, R.id.scNumbers))!!.groupValues[1].toInt()
            assertTrue("F${i + 1} range $range", range in 500..601)
        }
        val share = a.shareText()
        assertTrue(share, share.contains("[BAD] F4 (ring): Not moving."))
        assertEquals(1, share.lines().count { it.startsWith("[BAD]") })
        assertFalse(shown(a, R.id.scWiring))
        val scroll = a.findViewById<android.widget.ScrollView>(R.id.scScroll)
        scroll.scrollTo(0, a.findViewById<View>(R.id.scF3).top)
        idle(50)
        UiTestKit.shot(a, "ut_sc_only_f4_dead")
    }

    /** Testing one finger gives a verdict to that finger only, also when another one is dead. */
    @Test
    fun aSingleFingerTestOnlyTouchesItsOwnRow() {
        val fake = FakeScSource()
        fake.flexSwing[3] = 0.0
        val a = launch(fake)
        inRow(a, R.id.scF5, R.id.scAction).performClick()
        idle(500)
        assertTrue(text(a, R.id.scBannerText), text(a, R.id.scBannerText).contains("PINKY finger (F5)"))
        runTests(a, fake)
        assertEquals(setOf("F5"), a.runner.results.keys)
        assertEquals("Working", status(a, R.id.scF5))
        assertEquals("Not tested", status(a, R.id.scF4))
        assertEquals("Everything OK", text(a, R.id.scSummary))

        inRow(a, R.id.scF4, R.id.scAction).performClick()
        runTests(a, fake)
        assertEquals(setOf("F5", "F4"), a.runner.results.keys)
        assertEquals("Not moving", status(a, R.id.scF4))
        assertEquals("Working", status(a, R.id.scF5))
    }

    // ------------------------------------------------------------------ the instruction banner
    @Test
    fun bannerNamesEachFingerAndCountsDown() {
        val fake = FakeScSource()
        val a = launch(fake)
        val names = listOf("THUMB (F1)", "INDEX finger (F2)", "MIDDLE finger (F3)", "RING finger (F4)", "PINKY finger (F5)")
        a.findViewById<View>(R.id.scBtnAll).performClick()
        for (i in 0 until 5) {
            runUntilStep(a, fake, SensorCheckRunner.Kind.FLEX, i)
            idle(100)
            val seen = ArrayList<Double>()
            val bars = ArrayList<Int>()
            while (a.runner.current?.kind == SensorCheckRunner.Kind.FLEX && a.runner.current?.finger == i) {
                assertTrue(shown(a, R.id.scBanner))
                assertEquals("Now bend and straighten your ${names[i]}", text(a, R.id.scBannerText))
                assertTrue(text(a, R.id.scBannerCaption), text(a, R.id.scBannerCaption).startsWith("Step ${i + 2} of 11 · "))
                seen += text(a, R.id.scBannerLeft).removeSuffix(" s").toDouble()
                bars += a.findViewById<ProgressBar>(R.id.scBannerProgress).progress
                idle(100)
            }
            assertTrue("F${i + 1} countdown starts at ${seen.first()}", seen.first() >= 2.8)
            assertEquals("F${i + 1} countdown $seen", seen.sortedDescending(), seen)
            // the step ends in the tick in which 0 is reached, so the last number drawn is one tick before 0
            assertTrue("F${i + 1} countdown ends at ${seen.last()}", seen.last() <= 0.1 + 1e-9)
            assertEquals("F${i + 1} progress $bars", bars.sorted(), bars)
            assertTrue("F${i + 1} progress ends at ${bars.last()}", bars.last() >= 950)
            assertEquals(1000, a.findViewById<ProgressBar>(R.id.scBannerProgress).max)
        }
        // the live min / max under the bar of the finger that is being tested
        runTests(a, fake)
        assertFalse(shown(a, R.id.scBanner))
        assertEquals(0.0, a.runner.secondsLeft(), 0.0)
    }

    @Test
    fun bannerOfASingleTestHasNoStepCounterAndClosesAtTheEnd() {
        val fake = FakeScSource()
        val a = launch(fake)
        inRow(a, R.id.scRowGyro, R.id.scAction).performClick()
        idle(200)
        assertEquals("Hold the hand still", text(a, R.id.scBannerText))
        assertFalse(text(a, R.id.scBannerCaption), text(a, R.id.scBannerCaption).contains("Step"))
        assertTrue(text(a, R.id.scBannerLeft), text(a, R.id.scBannerLeft) in setOf("2.8 s", "2.9 s"))
        idle(3000)
        assertEquals("Rotate the wrist back and forth", text(a, R.id.scBannerText))
        runTests(a, fake)
        assertFalse(shown(a, R.id.scBanner))
        assertEquals("Working", status(a, R.id.scRowGyro))
        assertEquals("Not tested", status(a, R.id.scRowAcc))
    }

    // ------------------------------------------------------------------ leaving and returning
    @Test
    fun leavingMidFingerCalibrationAndReturningShowsACleanScreen() {
        val fake = flatFake()
        val before = storedCal(fake)
        AppSession.flexCal = before
        val c = controller(fake)
        val a = c.get()
        inRow(a, R.id.scF2, R.id.scCalibrate).performClick()
        idle(1500)
        assertNotNull(a.calibrator)
        c.pause().stop()
        assertNull(a.calibrator)
        idle(10000)                                         // a long time away
        c.restart().resume()
        idle()
        assertFalse(a.busy)
        assertFalse(shown(a, R.id.scBanner))
        assertEquals("Test everything", text(a, R.id.scBtnAll))
        assertEquals("Calibration stopped because the screen was left.", text(a, R.id.scMessage))
        assertSame(before, AppSession.flexCal)
        assertTrue(text(a, R.id.scCalStatus), text(a, R.id.scCalStatus).startsWith("Calibration: done"))
        for (id in fingerIds) {
            assertTrue(inRow(a, id, R.id.scAction).isEnabled)
            assertTrue(inRow(a, id, R.id.scCalibrate).isEnabled)
        }
        // and the next test starts from a clean message
        inRow(a, R.id.scF1, R.id.scAction).performClick()
        idle(200)
        assertFalse(shown(a, R.id.scMessage))
        assertTrue(a.runner.running)
        UiTestKit.shot(a, "ut_sc_back_after_leaving_mid_calibration")
    }

    /** Closed with back in the middle of a test and opened again: a new screen, nothing carried over. */
    @Test
    fun closingMidTestAndOpeningAgainStartsClean() {
        val fake = FakeScSource()
        val c = controller(fake)
        c.get().findViewById<View>(R.id.scBtnAll).performClick()
        idle(4500)
        assertEquals(2, c.get().runner.results.size)
        c.get().findViewById<View>(R.id.appBack).performClick()
        assertTrue(c.get().isFinishing)
        c.pause().stop().destroy()
        idle()

        val b = launch(fake)
        assertFalse(b.busy)
        assertEquals("Nothing tested yet", text(b, R.id.scSummary))
        assertFalse(shown(b, R.id.scBanner))
        assertFalse(shown(b, R.id.scMessage))
        assertEquals("Test everything", text(b, R.id.scBtnAll))
        for (id in fingerIds) assertEquals("Not tested", status(b, id))
        assertTrue(b.runner.results.isEmpty())
    }
}

/** The row keys whose stored verdict is BAD. */
internal object SensorCheckRunnerKeys {
    fun bad(a: SensorCheckActivity): List<String> =
        a.runner.results.filter { it.value.level == com.aisla.core.SensorCheck.Level.BAD }.keys.toList()
}

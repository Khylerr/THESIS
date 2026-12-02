package com.aisla.app

import android.app.Activity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.aisla.core.SignDecision
import com.aisla.core.SignModel
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * DESIGN_SYSTEM.md "Rules for every screen", checked on all five screens in their main states,
 * in light mode, dark mode and on a 360 x 640 dp phone: touch targets >= 48 dp, no text cut,
 * images described, nothing cut at an edge, neighbours do not overlap, the page scrolls to its
 * end, text contrast >= 4.5:1 (3:1 for large text), and no white areas in dark mode.
 *
 * Every broken rule is listed in the failure message and in app/build/ut_reports/rules_*.txt;
 * every state is written to app/build/inference_screens/ut_<screen>_<state>_<config>.png.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class AppUiRulesTest(private val screen: String, private val config: String, private val qualifiers: String) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun data(): List<Array<String>> {
            val out = ArrayList<Array<String>>()
            for (s in listOf("home", "recorder", "inference", "sensorcheck", "t5")) {
                out += arrayOf(s, "light", UiTestKit.NORMAL)
                out += arrayOf(s, "night", UiTestKit.NIGHT)
                out += arrayOf(s, "small", UiTestKit.SMALL)
            }
            return out
        }

        /**
         * Rule breaks that are known, reported and left for the screen's owner, as
         * "RULE | screen/ | view" prefixes-in-order. Each has an @Ignore'd test in KnownDefectsTest
         * that fails until it is fixed. Keep this list short: anything not listed fails the build.
         */
        val KNOWN: List<Regex> = listOf(
            // KnownDefectsTest.inferenceModeSegmentItemsAreAtLeast48dpTall: 42 dp tall (App.Segment style)
            Regex("""^TOUCH<48dp \| inference/[^|]* \| infContent>mode(Live|Take|Compare) \| [0-9.]+ x 4[12]\.[0-9] dp"""),
        )
    }

    @Before
    fun clean() {
        RuntimeEnvironment.setQualifiers(qualifiers)
        UiTestKit.resetSession()
    }

    @After
    fun cleanAfter() = UiTestKit.resetSession()

    private val report = UiTestKit.Report()
    private var whiteWorst = 0.0
    private var whiteWhere = ""

    private fun look(a: Activity, state: String) {
        val bmp = UiTestKit.shot(a, "ut_${screen}_${state}_$config")
        UiTestKit.checkRules(a, "$screen/$state/$config", report)
        if (config == "night") {
            val stages = listOf(R.id.stage, R.id.scStage).mapNotNull { a.findViewById<View>(it) }
            val white = UiTestKit.pureWhiteFraction(a, bmp, stages)
            if (white > whiteWorst) {
                whiteWorst = white
                whiteWhere = state
            }
        }
    }

    private fun idle(ms: Long = 350) = UiTestKit.idle(ms)

    private fun <T : Activity> launch(c: Class<T>): T {
        val a = Robolectric.buildActivity(c).setup().get()
        idle()
        return a
    }

    @Test
    fun designRulesHold() {
        when (screen) {
            "home" -> home()
            "recorder" -> recorder()
            "inference" -> inference()
            "sensorcheck" -> sensorCheck()
            "t5" -> t5()
            else -> error(screen)
        }
        File(UiTestKit.reportDir, "rules_${screen}_$config.txt").writeText(
            "FAILS (${report.fails.size})\n" + report.fails.joinToString("\n") +
                "\n\nINFO (${report.info.size})\n" + report.info.joinToString("\n") +
                "\n\nwhite share in night mode: $whiteWorst ($whiteWhere)\n")
        val unexpected = report.fails.filter { f -> KNOWN.none { it.containsMatchIn(f) } }
        assertTrue("${unexpected.size} design-rule violations on $screen ($config):\n" + unexpected.joinToString("\n"), unexpected.isEmpty())
        // text and icons are never pure white in the dark palette (#F2F4F7); a white card would be > 2 %
        assertTrue("dark mode: ${whiteWorst * 100} % of the screen is pure white in state $whiteWhere", whiteWorst < 0.005)
    }

    // ------------------------------------------------------------------ the states of each screen
    private fun home() {
        val a = launch(HomeActivity::class.java)
        look(a, "no_permission")
        a.testGlove = HomeActivity.GloveInfo(true, true, "connected", 50.0, true)
        idle(50)
        look(a, "connected")
        a.testGlove = HomeActivity.GloveInfo(true, false, "waiting for Bluetooth", 0.0, false)
        idle(50)
        look(a, "bluetooth_off")
    }

    private fun recorder() {
        val a = launch(MainActivity::class.java)
        look(a, "initial")
        a.findViewById<View>(R.id.btnDetails).performClick()
        idle()
        look(a, "details_open")

        // a take is being reviewed: what showReview() writes for a take with three warnings
        val b = launch(MainActivity::class.java)
        b.findViewById<TextView>(R.id.info).text = "[3/45] thank-you  (rep 3/15)\n" +
            "118 frames, 29.5 fps, 97% detected\n" +
            "glove 50 Hz, 100% synced | vision 12 ms/frame\n" +
            "WARNING: hand detected in only 97% of frames\n" +
            "WARNING: 2 camera frames skipped\n" +
            "WARNING: glove gap of 0.12 s"
        b.findViewById<View>(R.id.btnStart).visibility = View.GONE
        b.findViewById<View>(R.id.reviewRow).visibility = View.VISIBLE
        b.findViewById<View>(R.id.btnKeep).isEnabled = true
        b.findViewById<View>(R.id.btnRedo).isEnabled = true
        b.findViewById<TextView>(R.id.bigText).text = "Review the take"
        UiTestKit.relayout(b)
        look(b, "review")

        // a bad take (the glove dropped out half-way): Quality.compute() gives five warnings
        val d = launch(MainActivity::class.java)
        d.findViewById<TextView>(R.id.info).text = listOf(
            "[3/45] thank-you  (rep 3/15)",
            "118 frames, 29.5 fps, 97% detected",
            "glove 21 Hz, 44% synced | vision 12 ms/frame",
            "WARNING: gap of 140 ms between frames",
            "WARNING: low glove rate (21 Hz)",
            "WARNING: only 44% of frames have glove data",
            "WARNING: glove silent for 2210 ms",
            "WARNING: 112 glove packets lost",
        ).joinToString("\n")
        d.findViewById<View>(R.id.btnStart).visibility = View.GONE
        d.findViewById<View>(R.id.reviewRow).visibility = View.VISIBLE
        UiTestKit.relayout(d)
        look(d, "review_five_warnings")

        // a calibration and a recording: the texts over the picture
        val c = launch(MainActivity::class.java)
        c.findViewById<TextView>(R.id.stageNote).apply {
            text = "Step 1 of 2: OPEN hand\nfingers straight, flat, still\nhold still: 2.9 s"
            visibility = View.VISIBLE
        }
        c.findViewById<TextView>(R.id.bigText).text = "REC 3.9 s\ngloved hand NOT tracked"
        c.findViewById<View>(R.id.btnStart).isEnabled = false
        UiTestKit.relayout(c)
        look(c, "calibrating_and_recording_texts")
    }

    private fun fakePred(m: SignModel, top: Int, conf: Double): SignModel.Prediction {
        val n = m.classes.size
        val probs = DoubleArray(n) { if (it == top) conf else (1 - conf) / (n - 1) }
        return SignModel.Prediction(DoubleArray(n) { Math.log(probs[it]) }, probs)
    }

    private fun inference() {
        val a = launch(InferenceActivity::class.java)
        fun pick(id: String) {
            a.selectModel(a.models.first { it.id == id })
            idle()
        }
        look(a, "initial_no_permission")

        pick("unimodal_glove_raw")
        a.setToolsOpen(true)
        idle()
        look(a, "old_glove_model_tools_open")
        a.setToolsOpen(false)

        a.testSensors = InferenceActivity.TestSensors(camRunning = true, handVisible = true, gloveLive = true, calValid = true)
        pick("multimodal_fe_aug60_moddrop")
        look(a, "ready")

        val m = a.models.first { it.id == "multimodal_fe_aug60_moddrop" }
        a.showOutcome(InferenceActivity.Outcome(
            SignDecision.Result(fakePred(m, 2, 0.93), SignDecision.Used.BOTH, 1.0, 1.0, 1, 1), 3.2, m,
            usedCam = true, usedGlove = true, fromTake = false))
        idle(50)
        look(a, "result_sure")
        a.showOutcome(InferenceActivity.Outcome(
            SignDecision.Result(fakePred(m, 1, 0.41), SignDecision.Used.GLOVE, 0.2, 1.0, 1, 1), 3.2, m,
            usedCam = true, usedGlove = true, fromTake = false))
        idle(50)
        look(a, "result_not_sure_camera_lost")

        a.findViewById<View>(R.id.modeTake).performClick()
        idle()
        look(a, "take_mode")

        a.testSensors = InferenceActivity.TestSensors(camRunning = true, handVisible = false, gloveLive = true, calValid = false)
        a.findViewById<View>(R.id.modeCompare).performClick()
        idle()
        look(a, "compare_not_calibrated")
        val ids = listOf("unimodal_vision_fe_aug60", "unimodal_glove_fe_aug60", "multimodal_fe_aug60_moddrop")
        val ms = ids.mapNotNull { id -> a.models.firstOrNull { it.id == id } }
        if (ms.size == 3) {
            val rows = listOf(
                InferenceActivity.CompareRow("Vision only", ms[0], SignDecision.Result(null, SignDecision.Used.NONE, 1.0, 1.0, 0, 3)),
                InferenceActivity.CompareRow("Glove only", ms[1], SignDecision.Result(fakePred(ms[1], 2, 0.9), SignDecision.Used.GLOVE, 1.0, 1.0, 3, 3)),
                InferenceActivity.CompareRow("Fused", ms[2], SignDecision.Result(fakePred(ms[2], 2, 0.8), SignDecision.Used.GLOVE, 1.0, 1.0, 3, 3)),
            )
            a.showOutcome(InferenceActivity.Outcome(rows[2].res, 9.0, ms[2], usedCam = true, usedGlove = true, fromTake = true,
                blockCam = true, compare = rows))
            idle(50)
            look(a, "compare_result")
        }
    }

    private fun sensorCheck() {
        val a = launch(SensorCheckActivity::class.java)
        look(a, "no_permission")

        val fake = FakeScSource()
        fake.flexSwing[2] = 0.0
        a.testSource = fake
        idle()
        look(a, "connected")

        a.findViewById<View>(R.id.scF2).findViewById<View>(R.id.scAction).performClick()
        idle(500)
        look(a, "testing_one_finger")
        a.findViewById<View>(R.id.scBannerCancel).performClick()
        idle(200)
        look(a, "cancelled_message")

        a.findViewById<View>(R.id.scBtnAll).performClick()
        var n = 0
        while (a.runner.running && n++ < 600) {
            val kind = a.runner.current?.kind
            fake.imuMoving = kind == SensorCheckRunner.Kind.ACC_MOVE || kind == SensorCheckRunner.Kind.GYRO_MOVE
            idle(100)
        }
        idle(150)
        look(a, "everything_tested_f3_flat")

        a.findViewById<View>(R.id.scBtnCalAll).performClick()
        idle(500)
        look(a, "calibrating_whole_glove")
        a.findViewById<View>(R.id.scBtnAll).performClick()   // Cancel
        idle(200)
        look(a, "calibration_cancelled")

        // a glove that is not there, with the motion sensor reported missing before that
        val b = launch(SensorCheckActivity::class.java)
        val off = FakeScSource()
        off.isConnected = false
        off.state = "scanning: 'AISL_Glove' not found"
        b.testSource = off
        idle()
        b.findViewById<View>(R.id.scBtnAll).performClick()
        n = 0
        while (b.runner.running && n++ < 600) idle(100)
        idle(150)
        look(b, "glove_not_connected_tested")

        val c = launch(SensorCheckActivity::class.java)
        val noMpu = FakeScSource()
        noMpu.mpuOk = false
        noMpu.status = "MPU:MISSING (sending zeros for accel/gyro)"
        c.testSource = noMpu
        idle()
        look(c, "mpu_missing")
    }

    private fun t5() {
        val a = launch(T5Activity::class.java)
        look(a, "initial")
        val pad = a.findViewById<View>(R.id.t5Words)
        for (w in listOf("TOMORROW", "ME", "GO", "SCHOOL", "HOSPITAL", "YESTERDAY", "FRIEND", "HELLO")) {
            pad.findViewWithTag<View>("word:$w")?.performClick()
            idle(50)
        }
        look(a, "long_gloss")
        val list = a.findViewById<LinearLayout>(R.id.t5Samples)
        (0 until list.childCount).map { list.getChildAt(it) }.filterIsInstance<LinearLayout>()[10].performClick()
        idle()
        look(a, "sample_tapped")
    }
}

package com.aisla.app

import android.Manifest
import android.app.Application
import android.graphics.Bitmap
import android.content.res.Configuration
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.aisla.core.FlexCalibrator
import com.aisla.core.SignDecision
import com.aisla.core.SignGloss
import com.aisla.core.SignModel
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
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration

/**
 * The Inference screen on the JVM (Robolectric, real layout + real drawing): no phone, camera or
 * glove needed. Checks that the screen opens, offers the nine models, turns the camera / glove
 * requirement off for the unimodal models, never blocks a robust model that has one working
 * input, and shows the Compare mode. Writes a PNG of every state to app/build/inference_screens/
 * so the layout can be looked at (2x_dark_* = the same states in dark mode).
 *
 * Design system (android/DESIGN_SYSTEM.md, 2026-12-01): the three status chips are included
 * layout/app_status_chip.xml (text() reads their status line), the block switches and the timing
 * log sit in the "Test tools" card opened from the top bar, the "based on" line is a banner whose
 * style is in resultBasis.tag ("none" / "neutral" / "warn" / "bad").
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class InferenceScreenTest {

    private val outDir = File(System.getProperty("screens.dir") ?: "build/inference_screens").apply { mkdirs() }
    private val goldenDir = File(System.getProperty("golden.dir") ?: "../../shared/golden")
    private val bt = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

    private fun grant(vararg permissions: String) {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(*permissions)
    }

    private fun idle(ms: Long = 350) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun launch(): InferenceActivity {
        val a = Robolectric.buildActivity(InferenceActivity::class.java).setup().get()
        idle()
        return a
    }

    /** The text of a TextView; for a status chip (chipCamera / chipGlove / chipCal) its status line. */
    private fun text(a: InferenceActivity, id: Int): String {
        val v = a.findViewById<View>(id)
        return ((v as? TextView) ?: v.findViewById<TextView>(R.id.chipStatus)).text.toString()
    }

    private fun visible(a: InferenceActivity, id: Int) = a.findViewById<View>(id).visibility == View.VISIBLE

    /** Really on screen: the view and everything above it is visible (e.g. the Test tools card is open). */
    private fun shown(a: InferenceActivity, id: Int) = a.findViewById<View>(id).isShown

    /** No line of this text ends in "…": the whole text is on screen. */
    private fun assertNotCut(tv: TextView, what: String) {
        val l = tv.layout
        assertTrue("$what is not laid out", l != null && tv.width > 0)
        for (i in 0 until l.lineCount) assertEquals("$what is cut: '${tv.text}'", 0, l.getEllipsisCount(i))
    }

    /** Title and status of the three chips are shown in full, the status on at most two lines. */
    private fun assertChipsNotCut(a: InferenceActivity, state: String) {
        for ((name, id) in listOf("camera" to R.id.chipCamera, "glove" to R.id.chipGlove, "calibration" to R.id.chipCal)) {
            val chip = a.findViewById<View>(id)
            val status = chip.findViewById<TextView>(R.id.chipStatus)
            assertNotCut(chip.findViewById(R.id.chipTitle), "$state: $name chip title")
            assertNotCut(status, "$state: $name chip status")
            assertTrue("$state: $name chip status '${status.text}' needs ${status.layout.lineCount} lines", status.layout.lineCount <= 2)
            assertTrue("$state: $name chip has no status", status.text.isNotEmpty())
        }
    }

    /** Every sensor state the tests of this class build, on the models that show different chips. */
    private fun assertChipsNeverCut(a: InferenceActivity) {
        val sensors = listOf(
            "nothing" to null,
            "camera, no hand" to InferenceActivity.TestSensors(camRunning = true, handVisible = false, gloveLive = false, calValid = false),
            "camera + hand" to InferenceActivity.TestSensors(camRunning = true, handVisible = true, gloveLive = false, calValid = false),
            "hand + glove, not calibrated" to InferenceActivity.TestSensors(camRunning = true, handVisible = true, gloveLive = true, calValid = false),
            "glove only, calibrated" to InferenceActivity.TestSensors(camRunning = false, handVisible = false, gloveLive = true, calValid = true),
            "everything" to InferenceActivity.TestSensors(camRunning = true, handVisible = true, gloveLive = true, calValid = true),
        )
        for (id in listOf("multimodal_fe_aug60_moddrop", "multimodal_fe_aug60_no_drop", "unimodal_vision_fe_aug60", "unimodal_glove_fe_aug60", "unimodal_glove_raw")) {
            for ((name, ts) in sensors) {
                a.testSensors = ts
                pick(a, id)
                assertChipsNotCut(a, "$id, $name")
            }
        }
        a.testSensors = null
        a.findViewById<View>(R.id.modeCompare).performClick()
        idle()
        assertChipsNotCut(a, "compare, nothing")
    }

    /** A text inside one of the three Compare rows (R.id.cmpVision / cmpGlove / cmpFused). */
    private fun rowText(a: InferenceActivity, rowId: Int, id: Int) =
        a.findViewById<View>(rowId).findViewById<TextView>(id).text.toString()

    private fun shot(a: InferenceActivity, name: String) {
        val v = a.window.decorView
        assertTrue("screen not laid out", v.width > 0 && v.height > 0)
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun pick(a: InferenceActivity, id: String) {
        a.selectModel(a.models.first { it.id == id })
        idle()
    }

    /** The golden 120 x 79 inputs of shared/golden/sign_model, by case name. */
    private fun goldenInputs(): Map<String, Array<DoubleArray>> {
        val buf = ByteBuffer.wrap(File(goldenDir, "sign_model/inputs.f32").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val cases = File(goldenDir, "sign_model/cases.txt").readLines().filter { it.isNotEmpty() }.map { it.substringAfter(' ') }
        return cases.associateWith { Array(120) { DoubleArray(79) { buf.float.toDouble() } } }
    }

    /** An answer "class [top] with probability conf" without running a model. */
    private fun fakePred(m: SignModel, top: Int, conf: Double): SignModel.Prediction {
        val n = m.classes.size
        val probs = DoubleArray(n) { if (it == top) conf else (1 - conf) / (n - 1) }
        return SignModel.Prediction(DoubleArray(n) { Math.log(probs[it]) }, probs)
    }

    private fun result(pred: SignModel.Prediction?, used: SignDecision.Used, hand: Double, glove: Double, answered: Int = 1, total: Int = 1) =
        SignDecision.Result(pred, used, hand, glove, answered, total)

    @Test
    fun offersTheNineModelsAndRemembersTheChoice() {
        val a = launch()
        assertEquals(
            listOf(
                "multimodal_fe_aug60_moddrop", "dualbranch_fe_aug60_moddrop", "multimodal_fe_aug60_no_drop", "unimodal_vision_fe_aug60", "unimodal_glove_fe_aug60",
                "multimodal_fe_raw_moddrop", "dualbranch_fe_raw_moddrop", "multimodal_fe_raw_no_drop", "unimodal_vision_fe_raw", "unimodal_glove_fe_raw",
                "multimodal_raw", "multimodal_augmented_60reps", "unimodal_vision_raw", "unimodal_glove_raw",
            ),
            a.models.map { it.id },
        )
        assertEquals("Fused (robust)", text(a, R.id.modelTitle))        // first in the list by default
        assertEquals("Camera + glove, keeps working with one · 9 signs", text(a, R.id.modelSubtitle))
        assertEquals(listOf(true, true, false, false, false).let { it + it } + List(4) { false }, a.models.map { it.robust })
        for (m in a.models.drop(10)) assertTrue(m.title, m.title.startsWith("Old "))
        for (m in a.models.take(10)) assertFalse(m.title, m.title.startsWith("Old "))
        for (m in a.models.drop(5).take(5)) assertTrue(m.title, m.title.endsWith("· no augmentation"))
        for (m in a.models.take(10)) assertEquals(m.id, listOf("B", "E", "F", "I", "J", "L", "R", "U", "i-love-you"), m.classes)

        // the picker lists all fourteen; choosing one switches the model
        a.findViewById<View>(R.id.modelCard).performClick()
        idle()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertEquals(14, dialog.listView.adapter.count)
        dialog.window!!.decorView.let { v ->
            val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            FileOutputStream(File(outDir, "00_model_picker.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val row = dialog.listView.adapter.getView(4, null, dialog.listView)
        assertEquals("Glove only", row.findViewById<TextView>(R.id.itemTitle).text.toString())
        assertEquals(View.GONE, row.findViewById<View>(R.id.itemTag).visibility)
        // the two robust models carry a "Robust" tag instead of the word in the title
        for (i in 0..1) {
            val robust = dialog.listView.adapter.getView(i, null, dialog.listView)
            assertEquals(View.VISIBLE, robust.findViewById<View>(R.id.itemTag).visibility)
            assertEquals("Robust", robust.findViewById<TextView>(R.id.itemTag).text.toString())
            assertFalse(robust.findViewById<TextView>(R.id.itemTitle).text.toString().contains("(robust)"))
        }
        assertEquals("Fused", dialog.listView.adapter.getView(0, null, dialog.listView).findViewById<TextView>(R.id.itemTitle).text.toString())
        assertEquals("Fused · no augmentation", dialog.listView.adapter.getView(5, null, dialog.listView).findViewById<TextView>(R.id.itemTitle).text.toString())
        dialog.listView.performItemClick(row, 4, 4L)
        idle()
        assertEquals("Glove only", text(a, R.id.modelTitle))

        // reopened: the last model is selected again
        val b = launch()
        assertEquals("Glove only", text(b, R.id.modelTitle))
    }

    @Test
    fun multimodalNeedsCameraGloveAndCalibration() {
        grant(*bt)   // camera permission left out: MediaPipe cannot load on the JVM anyway
        val a = launch()
        for (id in listOf("multimodal_fe_aug60_no_drop", "multimodal_raw")) {     // both inputs required
            pick(a, id)
            assertTrue(text(a, R.id.chipCamera), text(a, R.id.chipCamera).endsWith("no permission"))
            assertFalse(text(a, R.id.chipGlove).contains("not used"))
            assertTrue(text(a, R.id.chipCal), text(a, R.id.chipCal).contains("tap to calibrate"))
            assertTrue(a.findViewById<View>(R.id.chipCal).isClickable)
            assertTrue(visible(a, R.id.infOverlay))
            assertFalse(visible(a, R.id.gloveView))
            assertFalse(visible(a, R.id.switchCamera))
            assertTrue(text(a, R.id.banner), text(a, R.id.banner).startsWith("The camera permission"))
            assertEquals("Allow camera", text(a, R.id.btnAction))
        }
        shot(a, "01_multimodal_needs_camera_and_glove")
    }

    @Test
    fun visionModelDoesNotAskForTheGlove() {
        grant(Manifest.permission.CAMERA)          // no Bluetooth permission at all
        val a = launch()
        for ((id, title) in listOf("unimodal_vision_raw" to "Old vision only (Nov 16)", "unimodal_vision_fe_aug60" to "Vision only")) {
            pick(a, id)
            assertEquals(title, text(a, R.id.modelTitle))
            assertTrue(text(a, R.id.chipGlove), text(a, R.id.chipGlove).endsWith("not used"))
            assertTrue(text(a, R.id.chipCal), text(a, R.id.chipCal).endsWith("not needed"))
            assertFalse(a.findViewById<View>(R.id.chipCal).isClickable)
            assertFalse(text(a, R.id.chipCamera).contains("not used"))
            assertTrue(visible(a, R.id.infOverlay))
            assertTrue(visible(a, R.id.btnFlip))
            assertFalse(visible(a, R.id.gloveView))
            assertFalse(visible(a, R.id.switchCamera))
            val banner = text(a, R.id.banner)
            assertFalse(banner, banner.contains("glove", ignoreCase = true) || banner.contains("Bluetooth"))
            assertFalse(text(a, R.id.btnAction).contains("Bluetooth") || text(a, R.id.btnAction).contains("Calibrate"))
        }
        shot(a, "02_vision_only")
    }

    @Test
    fun gloveModelTurnsTheCameraOff() {
        grant(*bt)                                 // no camera permission at all
        val a = launch()
        pick(a, "unimodal_glove_raw")
        assertEquals("Old glove only (Nov 16)", text(a, R.id.modelTitle))
        assertTrue(text(a, R.id.chipCamera), text(a, R.id.chipCamera).endsWith("off · not used"))
        assertFalse(text(a, R.id.chipGlove).contains("not used"))
        assertFalse(visible(a, R.id.infOverlay))
        assertFalse(visible(a, R.id.btnFlip))
        assertTrue(visible(a, R.id.gloveView))
        assertTrue(visible(a, R.id.switchCamera))  // old glove model, camera optional: feed the camera as in training
        assertFalse(a.cameraRunning)
        val banner = text(a, R.id.banner)
        assertTrue(banner, banner.startsWith("Waiting for the glove"))
        assertFalse(text(a, R.id.btnAction).contains("camera", ignoreCase = true))
        shot(a, "03_glove_only_waiting_for_glove")

        // the new glove model has the camera OFF: no "Also use the camera" switch
        pick(a, "unimodal_glove_fe_aug60")
        assertEquals("Glove only", text(a, R.id.modelTitle))
        assertTrue(text(a, R.id.chipCamera), text(a, R.id.chipCamera).endsWith("off · not used"))
        assertFalse(visible(a, R.id.infOverlay))
        assertTrue(visible(a, R.id.gloveView))
        assertFalse(visible(a, R.id.switchCamera))
        assertFalse(a.cameraRunning)
        assertTrue(text(a, R.id.banner), text(a, R.id.banner).startsWith("Waiting for the glove"))
        shot(a, "03_glove_fe_no_camera_switch")

        // back to a camera model: the camera part is shown again
        pick(a, "multimodal_raw")
        assertTrue(visible(a, R.id.infOverlay))
        assertFalse(visible(a, R.id.gloveView))
        assertFalse(visible(a, R.id.switchCamera))

        // a robust model has the camera optional too, but it always wants it: no switch either
        pick(a, "multimodal_fe_aug60_moddrop")
        assertFalse(visible(a, R.id.switchCamera))
    }

    @Test
    fun withoutPermissionsTheButtonAsksOnlyForWhatTheModelUses() {
        val a = launch()
        pick(a, "unimodal_vision_raw")
        assertEquals("Allow camera", text(a, R.id.btnAction))
        pick(a, "unimodal_vision_fe_aug60")
        assertEquals("Allow camera", text(a, R.id.btnAction))
        pick(a, "unimodal_glove_raw")
        assertEquals("Allow Bluetooth", text(a, R.id.btnAction))
        pick(a, "unimodal_glove_fe_aug60")
        assertEquals("Allow Bluetooth", text(a, R.id.btnAction))
        pick(a, "multimodal_augmented_60reps")
        assertEquals("Allow camera", text(a, R.id.btnAction))
        assertTrue(a.findViewById<View>(R.id.btnAction).isEnabled)
        shot(a, "04_multimodal_no_permission")
    }

    @Test
    fun modeSwitchKeepsTheScreenConsistent() {
        val a = launch()
        a.findViewById<View>(R.id.modeTake).performClick()
        idle()
        assertTrue(a.findViewById<View>(R.id.modeTake).isSelected)
        assertFalse(a.findViewById<View>(R.id.modeLive).isSelected)
        assertFalse(a.findViewById<View>(R.id.modeCompare).isSelected)
        val b = launch()                           // mode is remembered
        assertTrue(b.findViewById<View>(R.id.modeTake).isSelected)
        b.findViewById<View>(R.id.modeLive).performClick()
        idle()
        assertTrue(b.findViewById<View>(R.id.modeLive).isSelected)
        assertFalse(b.findViewById<View>(R.id.modeTake).isSelected)
    }

    /**
     * The glove goes silent for about 0.7 s when it gets "CAL" (it is zeroing itself). That must
     * not stop the calibration; only a real loss of the glove may.
     */
    @Test
    fun calibrationSurvivesTheGlovesZeroingPause() {
        assertFalse(InferenceActivity.calibrationLost(connected = true, lastSampleAgeSec = 0.02))
        assertFalse(InferenceActivity.calibrationLost(connected = true, lastSampleAgeSec = 0.7))    // normal CAL pause
        assertFalse(InferenceActivity.calibrationLost(connected = true, lastSampleAgeSec = 1.8))    // CAL + IMU re-init
        assertTrue(InferenceActivity.calibrationLost(connected = true, lastSampleAgeSec = 3.0))     // really silent
        assertTrue(InferenceActivity.calibrationLost(connected = false, lastSampleAgeSec = 0.02))   // link dropped
        assertTrue(InferenceActivity.calibrationLost(connected = true, lastSampleAgeSec = null))    // never sent
        // the pause must fit inside the open-hand hold before its averaged last second starts
        assertTrue(InferenceActivity.CAL_STALL_SEC > InferenceActivity.GLOVE_FRESH_SEC)
        assertTrue(InferenceActivity.CAL_STALL_SEC < com.aisla.core.FlexCalibration.HOLD_SEC)
        // the shared routine that now runs the calibration on this screen uses the same limit
        assertEquals(FlexCalibrator.STALL_SEC, InferenceActivity.CAL_STALL_SEC, 0.0)
    }

    /** A prediction on the screen: uses a golden input, so the label must be PyTorch's answer. */
    @Test
    fun resultCardShowsThePrediction() {
        val a = launch()
        val xs = goldenInputs()

        fun show(modelId: String, case: String, hand: Double, glove: Double, name: String): String {
            pick(a, modelId)
            val m: SignModel = a.models.first { it.id == modelId }
            val x = xs.getValue(case)
            val usedCam = m.id != "unimodal_glove_raw"
            val usedGlove = m.id != "unimodal_vision_raw"
            val used = when {
                usedCam && usedGlove -> SignDecision.Used.BOTH
                usedCam -> SignDecision.Used.CAMERA
                else -> SignDecision.Used.GLOVE
            }
            // old (v3) model: the whole 120 x 79 matrix is its input
            a.showOutcome(InferenceActivity.Outcome(result(m.predict(x), used, hand, glove), 3.2, m,
                usedCam = usedCam, usedGlove = usedGlove, fromTake = false))
            idle(50)
            shot(a, name)
            val expected = File(goldenDir, "sign_model/${modelId}_expected.csv").readLines()
                .first { it.startsWith("$case,") }.substringAfterLast(',')
            assertEquals(expected, text(a, R.id.resultLabel))
            return text(a, R.id.resultHint)
        }

        // confident answer
        assertEquals("", show("multimodal_raw", "phone_take_home_glove_calibrated", 1.0, 1.0, "05_result_confident"))
        assertTrue(text(a, R.id.resultConf).endsWith("%"))
        assertEquals("Based on: camera + glove", text(a, R.id.resultBasis))
        // the detail line is two short captions, both shown in full
        assertEquals("Hand in 100% of the 4 s · glove in 100%", text(a, R.id.resultDetail))
        assertEquals("3 ms · live", text(a, R.id.resultTiming))
        assertNotCut(a.findViewById(R.id.resultDetail), "result detail")
        assertNotCut(a.findViewById(R.id.resultTiming), "result timing")
        assertNotCut(a.findViewById(R.id.resultBasis), "based-on banner")
        // below 60 %: flagged as not sure
        assertTrue(show("multimodal_raw", "training_like_means", 1.0, 1.0, "06_result_not_sure").startsWith("Not sure"))
        // little hand in the window: flagged as unreliable
        assertTrue(show("unimodal_vision_raw", "random_normal", 0.3, 0.0, "07_result_low_hand").startsWith("Hand tracked in only 30%"))
        assertEquals("Based on: camera", text(a, R.id.resultBasis))

        // no hand at all -> no answer
        pick(a, "unimodal_vision_raw")
        val m = a.models.first { it.id == "unimodal_vision_raw" }
        a.showOutcome(InferenceActivity.Outcome(result(null, SignDecision.Used.NONE, 0.0, 0.0, 0, 1), 1.0, m, true, false, true))
        assertEquals("–", text(a, R.id.resultLabel))
        assertTrue(text(a, R.id.resultHint).startsWith("No hand was tracked"))
        shot(a, "08_result_no_hand")

        // both required, the glove is missing -> the glove is named
        pick(a, "multimodal_fe_aug60_no_drop")
        val both = a.models.first { it.id == "multimodal_fe_aug60_no_drop" }
        a.showOutcome(InferenceActivity.Outcome(result(null, SignDecision.Used.NONE, 1.0, 0.0, 0, 3), 1.0, both, true, true, true))
        assertEquals("–", text(a, R.id.resultLabel))
        assertTrue(text(a, R.id.resultHint), text(a, R.id.resultHint).startsWith("No calibrated glove data"))
    }

    /** A robust model wants both inputs but runs with one: no blocking banner, the main button starts. */
    @Test
    fun robustModelRunsWithOneInput() {
        val a = launch()                           // no permission at all: nothing real is started
        pick(a, "multimodal_fe_aug60_moddrop")
        a.findViewById<View>(R.id.modeTake).performClick()
        idle()

        // camera delivers, no glove connected
        a.testSensors = InferenceActivity.TestSensors(camRunning = true, handVisible = false, gloveLive = false, calValid = false)
        idle()
        assertEquals("Start take", text(a, R.id.btnAction))
        assertTrue(a.findViewById<View>(R.id.btnAction).isEnabled)
        val banner = text(a, R.id.banner)
        assertTrue(banner, banner.startsWith("Press Start take"))
        assertFalse(banner, banner.contains("glove", ignoreCase = true) || banner.contains("Show your signing hand"))
        assertTrue(text(a, R.id.chipCamera), text(a, R.id.chipCamera).endsWith("no hand in view"))   // only a status
        assertFalse(text(a, R.id.chipGlove).contains("not used"))
        assertTrue(text(a, R.id.chipCal), text(a, R.id.chipCal).endsWith("not done"))
        assertTrue(a.findViewById<View>(R.id.chipCal).isClickable)                                  // calibration stays available
        shot(a, "11_robust_camera_only")

        // glove streaming but not calibrated: said in the chip, still not blocking
        a.testSensors = InferenceActivity.TestSensors(camRunning = true, handVisible = true, gloveLive = true, calValid = false)
        idle()
        assertEquals("Start take", text(a, R.id.btnAction))
        assertTrue(text(a, R.id.chipCal), text(a, R.id.chipCal).endsWith("not done · glove ignored"))
        assertTrue(text(a, R.id.banner), text(a, R.id.banner).startsWith("Press Start take"))

        // camera gone, glove streaming and calibrated: still runs
        a.testSensors = InferenceActivity.TestSensors(camRunning = false, handVisible = false, gloveLive = true, calValid = true)
        idle()
        assertEquals("Start take", text(a, R.id.btnAction))
        assertTrue(text(a, R.id.banner), text(a, R.id.banner).startsWith("Press Start take"))
        shot(a, "11_robust_glove_only")

        // live mode keeps running (the button pauses it) and shows no banner
        a.findViewById<View>(R.id.modeLive).performClick()
        idle()
        assertEquals("Pause", text(a, R.id.btnAction))
        assertEquals("", text(a, R.id.banner))

        // the same sensors do not unblock a model that requires both
        a.testSensors = InferenceActivity.TestSensors(camRunning = true, handVisible = true, gloveLive = false, calValid = false)
        pick(a, "multimodal_fe_aug60_no_drop")
        assertFalse(text(a, R.id.btnAction), text(a, R.id.btnAction) == "Start take")
        assertFalse(text(a, R.id.banner), text(a, R.id.banner).startsWith("Press Start take"))
    }

    /** Neither input can deliver: the robust model is blocked, and says what is missing. */
    @Test
    fun robustModelWithNothingIsBlockedWithAClearMessage() {
        val a = launch()                           // no permission, no camera, no glove
        pick(a, "multimodal_fe_aug60_moddrop")
        var banner = text(a, R.id.banner)
        assertTrue(banner, banner.startsWith("No camera and no glove data yet"))
        assertTrue(banner, banner.contains("camera: no permission") && banner.contains("glove: no permission"))
        assertEquals("Allow camera", text(a, R.id.btnAction))
        assertTrue(a.findViewById<View>(R.id.btnAction).isEnabled)
        assertTrue(text(a, R.id.chipCamera), text(a, R.id.chipCamera).endsWith("no permission · ignored"))
        shot(a, "12_robust_nothing_available")

        // the glove streams but is not calibrated and there is no camera: calibrating is the way out
        a.testSensors = InferenceActivity.TestSensors(camRunning = false, handVisible = false, gloveLive = true, calValid = false)
        idle()
        banner = text(a, R.id.banner)
        assertTrue(banner, banner.startsWith("No camera and no glove data yet") && banner.contains("glove: not calibrated"))
        assertEquals("Calibrate glove", text(a, R.id.btnAction))
    }

    /** The "based on" line of the result card follows SignDecision.Result.used. */
    @Test
    fun resultCardSaysWhatTheAnswerIsBasedOn() {
        val a = launch()
        pick(a, "multimodal_fe_aug60_moddrop")
        val m = a.models.first { it.id == "multimodal_fe_aug60_moddrop" }
        val f = m.classes.indexOf("F")

        fun show(res: SignDecision.Result, fromTake: Boolean = true, model: SignModel = m, usedGlove: Boolean = true) {
            a.showOutcome(InferenceActivity.Outcome(res, 2.0, model, usedCam = true, usedGlove = usedGlove, fromTake = fromTake))
            idle(50)
        }

        // nothing shown yet: the banner keeps its room but is not drawn
        assertEquals("none", a.findViewById<View>(R.id.resultBasis).tag)
        assertEquals(View.INVISIBLE, a.findViewById<View>(R.id.resultBasis).visibility)

        show(result(fakePred(m, f, 0.9), SignDecision.Used.BOTH, 1.0, 1.0, 3, 3))
        assertEquals("F", text(a, R.id.resultLabel))
        assertEquals("90%", text(a, R.id.resultConf))
        assertEquals("Based on: camera + glove", text(a, R.id.resultBasis))
        assertEquals("neutral", a.findViewById<View>(R.id.resultBasis).tag)      // both used: neutral banner
        assertTrue(visible(a, R.id.resultBasis))
        assertTrue(a.findViewById<View>(R.id.resultBasis).background != null)
        assertEquals("", text(a, R.id.resultHint))
        assertFalse(text(a, R.id.resultDetail), text(a, R.id.resultDetail).contains("windows"))
        shot(a, "13_based_on_both")

        // the glove was dropped: said, but not a "do not trust" warning
        show(result(fakePred(m, f, 0.9), SignDecision.Used.CAMERA, 1.0, 0.1, 3, 3))
        assertEquals("Glove lost · answered from the camera", text(a, R.id.resultBasis))
        assertEquals("warn", a.findViewById<View>(R.id.resultBasis).tag)         // a sensor was lost: warning banner
        assertEquals("", text(a, R.id.resultHint))
        assertTrue(text(a, R.id.resultDetail), text(a, R.id.resultDetail).contains("glove in 10%"))
        shot(a, "13_based_on_camera")

        show(result(fakePred(m, f, 0.9), SignDecision.Used.GLOVE, 0.0, 1.0, 2, 3))
        assertEquals("F", text(a, R.id.resultLabel))
        assertEquals("Camera lost · answered from the glove", text(a, R.id.resultBasis))
        assertEquals("warn", a.findViewById<View>(R.id.resultBasis).tag)
        assertNotCut(a.findViewById(R.id.resultBasis), "based-on banner")
        assertEquals("", text(a, R.id.resultHint))
        assertTrue(text(a, R.id.resultDetail), text(a, R.id.resultDetail).contains("2/3 windows"))
        assertNotCut(a.findViewById(R.id.resultDetail), "result detail")
        assertEquals("2 ms · take", text(a, R.id.resultTiming))
        shot(a, "13_based_on_glove")

        // still "not sure" below 60 %
        show(result(fakePred(m, f, 0.4), SignDecision.Used.BOTH, 1.0, 1.0, 3, 3))
        assertTrue(text(a, R.id.resultHint), text(a, R.id.resultHint).startsWith("Not sure"))

        // nothing usable
        show(result(null, SignDecision.Used.NONE, 0.0, 0.0, 0, 3))
        assertEquals("–", text(a, R.id.resultLabel))
        assertEquals("", text(a, R.id.resultConf))
        assertEquals("No answer", text(a, R.id.resultBasis))
        assertEquals("bad", a.findViewById<View>(R.id.resultBasis).tag)          // no answer: error banner
        assertTrue(visible(a, R.id.resultBasis))
        assertTrue(text(a, R.id.resultHint), text(a, R.id.resultHint).startsWith("No camera and no glove data"))
        shot(a, "13_based_on_none")

        // a model with one input: nothing was lost
        pick(a, "unimodal_vision_fe_aug60")
        val v = a.models.first { it.id == "unimodal_vision_fe_aug60" }
        assertEquals("none", a.findViewById<View>(R.id.resultBasis).tag)         // a new model clears the banner
        show(result(fakePred(v, f, 0.9), SignDecision.Used.CAMERA, 1.0, 0.0), fromTake = false, model = v, usedGlove = false)
        assertEquals("Based on: camera", text(a, R.id.resultBasis))
        assertEquals("neutral", a.findViewById<View>(R.id.resultBasis).tag)
    }

    /** No status chip cuts its text with "…" in any state these tests build (normal phone). */
    @Test
    fun chipStatusIsNeverCut() {
        val a = launch()
        assertChipsNeverCut(a)
        grant(Manifest.permission.CAMERA, *bt)     // with the permissions: "starting…", the glove's own state
        val b = launch()
        assertChipsNeverCut(b)
    }

    /** The same on the narrowest phone the app supports (360 dp): the status wraps, it is not cut. */
    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
    fun chipStatusIsNeverCutOnASmallPhone() {
        val a = launch()
        assertChipsNeverCut(a)
        grant(*bt)
        val b = launch()
        assertChipsNeverCut(b)
    }

    /**
     * The test controls (Block camera, Block glove, Timing log, and "Also use the camera" of the old
     * glove model) are in the "Test tools" card: closed at first, one tap on the top bar opens it,
     * and the switches act on the decision whether the card is open or closed.
     */
    @Test
    fun testToolsAreOneTapAwayAndStillBlockTheInputs() {
        val a = launch()
        val tools = a.findViewById<TextView>(R.id.btnTestTools)
        assertEquals("Test tools", tools.text.toString())
        assertTrue(tools.isShown)
        assertTrue("touch target", tools.height >= 48 * a.resources.displayMetrics.density)
        assertFalse(visible(a, R.id.testTools))
        for (id in listOf(R.id.switchBlockCamera, R.id.switchBlockGlove, R.id.switchTestLog)) assertFalse(shown(a, id))

        tools.performClick()                       // one tap
        idle(50)
        assertTrue(visible(a, R.id.testTools))
        for (id in listOf(R.id.switchBlockCamera, R.id.switchBlockGlove, R.id.switchTestLog)) {
            assertTrue(shown(a, id))
            val sw = a.findViewById<SwitchCompat>(id)
            assertTrue("switch touch height", sw.height >= 48 * a.resources.displayMetrics.density)
            assertTrue("switch has no room", sw.width > 0)
        }
        assertEquals("Timing log", a.findViewById<SwitchCompat>(R.id.switchTestLog).text.toString())
        assertFalse(shown(a, R.id.switchCamera))   // only for the old glove model
        shot(a, "16_test_tools_open")

        // a tap on the switch reaches SignDecision
        val x = goldenInputs().getValue("phone_take_home_glove_calibrated")
        val vision = a.models.first { it.id == "unimodal_vision_fe_aug60" }
        val gloveOnly = a.models.first { it.id == "unimodal_glove_fe_aug60" }
        val fused = a.models.first { it.id == "multimodal_fe_aug60_moddrop" }
        a.findViewById<View>(R.id.switchBlockCamera).performClick()
        idle(50)
        assertTrue(a.blockCameraOn)
        assertFalse(a.blockGloveOn)
        assertEquals(null, a.decide(vision, x, live = false).pred)
        val noCam = a.decide(fused, x, live = false).used
        assertTrue("$noCam", noCam == SignDecision.Used.GLOVE || noCam == SignDecision.Used.NONE)
        assertEquals("Test tools (1)", tools.text.toString())
        assertTrue(shown(a, R.id.resultBlock))
        shot(a, "16_test_tools_block_camera")

        // closed again: the switch stays on, and the top bar and the result card still say so
        tools.performClick()
        idle(50)
        assertFalse(visible(a, R.id.testTools))
        assertTrue(a.blockCameraOn)
        assertEquals(null, a.decide(vision, x, live = false).pred)
        assertEquals("Test tools (1)", tools.text.toString())
        assertTrue(text(a, R.id.resultBlock), text(a, R.id.resultBlock).contains("camera blocked"))

        tools.performClick()
        idle(50)
        a.findViewById<View>(R.id.switchBlockGlove).performClick()
        idle(50)
        assertTrue(a.blockCameraOn && a.blockGloveOn)
        assertEquals(null, a.decide(gloveOnly, x, live = false).pred)
        assertEquals("Test tools (2)", tools.text.toString())
        a.findViewById<View>(R.id.switchBlockCamera).performClick()
        a.findViewById<View>(R.id.switchBlockGlove).performClick()
        idle(50)
        assertFalse(a.blockCameraOn || a.blockGloveOn)
        assertEquals("Test tools", tools.text.toString())
        assertFalse(visible(a, R.id.resultBlock))

        // the old glove model: its "Also use the camera" switch is in the same card
        pick(a, "unimodal_glove_raw")
        assertTrue(shown(a, R.id.switchCamera))
        assertFalse(visible(a, R.id.infOverlay))
        a.findViewById<View>(R.id.switchCamera).performClick()
        idle()
        assertTrue(visible(a, R.id.infOverlay))    // the camera part is shown: the model is fed the camera too
        shot(a, "16_test_tools_old_glove_model")

        // a new screen starts with the card closed
        val b = launch()
        assertFalse(visible(b, R.id.testTools))
    }

    /** Dark mode: the main states draw with the night colours (PNGs 20_dark_*). */
    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-night-420dpi")
    fun darkModeScreens() {
        val a = launch()
        assertEquals(Configuration.UI_MODE_NIGHT_YES, a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
        assertEquals(0xFF0F1115.toInt(), ContextCompat.getColor(a, R.color.app_bg))
        val fused = a.models.first { it.id == "multimodal_fe_aug60_moddrop" }
        val f = fused.classes.indexOf("F")
        shot(a, "20_dark_blocked_no_permission")

        // ready for a take, camera only
        a.findViewById<View>(R.id.modeTake).performClick()
        a.testSensors = InferenceActivity.TestSensors(camRunning = true, handVisible = true, gloveLive = false, calValid = false)
        idle()
        assertEquals("Start take", text(a, R.id.btnAction))
        shot(a, "20_dark_ready")

        // results: both inputs, a lost sensor, not sure, no answer
        fun show(res: SignDecision.Result, name: String) {
            a.showOutcome(InferenceActivity.Outcome(res, 2.0, fused, usedCam = true, usedGlove = true, fromTake = true))
            idle(50)
            shot(a, name)
        }
        a.testSensors = InferenceActivity.TestSensors(camRunning = true, handVisible = true, gloveLive = true, calValid = true)
        idle()
        show(result(fakePred(fused, f, 0.9), SignDecision.Used.BOTH, 1.0, 1.0, 3, 3), "20_dark_result_both")
        assertEquals("neutral", a.findViewById<View>(R.id.resultBasis).tag)
        show(result(fakePred(fused, f, 0.9), SignDecision.Used.GLOVE, 0.0, 1.0, 2, 3), "20_dark_result_camera_lost")
        assertEquals("warn", a.findViewById<View>(R.id.resultBasis).tag)
        show(result(fakePred(fused, f, 0.4), SignDecision.Used.BOTH, 1.0, 1.0, 3, 3), "20_dark_result_not_sure")
        show(result(null, SignDecision.Used.NONE, 0.0, 0.0, 0, 3), "20_dark_result_no_answer")
        assertEquals("bad", a.findViewById<View>(R.id.resultBasis).tag)
        assertChipsNotCut(a, "dark, everything")

        // glove panel (camera lost) with the test tools open
        a.testSensors = InferenceActivity.TestSensors(camRunning = false, handVisible = false, gloveLive = true, calValid = true)
        a.findViewById<View>(R.id.btnTestTools).performClick()
        idle()
        assertTrue(visible(a, R.id.gloveView))
        shot(a, "20_dark_glove_panel_test_tools")
        a.findViewById<View>(R.id.btnTestTools).performClick()

        // Compare
        a.findViewById<View>(R.id.modeCompare).performClick()
        idle()
        val vision = a.models.first { it.id == InferenceActivity.CMP_VISION }
        val glove = a.models.first { it.id == InferenceActivity.CMP_GLOVE }
        val rows = listOf(
            InferenceActivity.CompareRow("Vision only", vision, result(null, SignDecision.Used.NONE, 1.0, 1.0, 0, 3)),
            InferenceActivity.CompareRow("Glove only", glove, result(fakePred(glove, f, 0.9), SignDecision.Used.GLOVE, 1.0, 1.0, 3, 3)),
            InferenceActivity.CompareRow("Fused", fused, result(fakePred(fused, f, 0.8), SignDecision.Used.GLOVE, 1.0, 1.0, 3, 3)),
        )
        a.showOutcome(InferenceActivity.Outcome(rows[2].res, 9.0, fused, usedCam = true, usedGlove = true, fromTake = true,
            blockCam = true, compare = rows))
        idle(50)
        shot(a, "20_dark_compare")

        // the model picker
        a.findViewById<View>(R.id.modelCard).performClick()
        idle()
        (ShadowDialog.getLatestDialog() as AlertDialog).window!!.decorView.let { v ->
            val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            FileOutputStream(File(outDir, "20_dark_model_picker.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** "Block camera" / "Block glove": on every model, off at start, passed to SignDecision, shown on the card. */
    @Test
    fun blockSwitchesReachTheDecision() {
        val a = launch()
        val cam = a.findViewById<SwitchCompat>(R.id.switchBlockCamera)
        val glv = a.findViewById<SwitchCompat>(R.id.switchBlockGlove)
        a.findViewById<View>(R.id.btnTestTools).performClick()     // open the Test tools card
        idle(50)
        for (id in listOf("multimodal_fe_aug60_moddrop", "unimodal_vision_fe_aug60", "unimodal_glove_fe_aug60", "unimodal_glove_raw")) {
            pick(a, id)
            assertTrue("$id: Block camera", shown(a, R.id.switchBlockCamera))
            assertTrue("$id: Block glove", shown(a, R.id.switchBlockGlove))
        }
        assertEquals("Block camera", cam.text.toString())
        assertEquals("Block glove", glv.text.toString())
        assertFalse(cam.isChecked || glv.isChecked)
        assertFalse(a.blockCameraOn || a.blockGloveOn)
        assertFalse(visible(a, R.id.resultBlock))

        val x = goldenInputs().getValue("phone_take_home_glove_calibrated")
        val fused = a.models.first { it.id == "multimodal_fe_aug60_moddrop" }
        val vision = a.models.first { it.id == "unimodal_vision_fe_aug60" }
        val gloveOnly = a.models.first { it.id == "unimodal_glove_fe_aug60" }

        cam.isChecked = true
        idle(50)
        assertTrue(a.blockCameraOn)
        assertFalse(a.blockGloveOn)
        assertTrue(visible(a, R.id.resultBlock))
        assertTrue(text(a, R.id.resultBlock), text(a, R.id.resultBlock).contains("camera blocked"))
        val noCam = a.decide(fused, x, live = false)
        assertTrue("${noCam.used}", noCam.used == SignDecision.Used.GLOVE || noCam.used == SignDecision.Used.NONE)
        val visionBlocked = a.decide(vision, x, live = false)
        assertEquals(null, visionBlocked.pred)
        pick(a, "unimodal_vision_fe_aug60")
        a.showOutcome(InferenceActivity.Outcome(visionBlocked, 1.0, vision, usedCam = true, usedGlove = false, fromTake = true,
            blockCam = true))
        assertTrue(text(a, R.id.resultHint), text(a, R.id.resultHint).startsWith("Block camera is on"))
        shot(a, "14_block_camera")

        glv.isChecked = true
        idle(50)
        assertTrue(a.blockCameraOn && a.blockGloveOn)
        assertTrue(text(a, R.id.resultBlock), text(a, R.id.resultBlock).contains("camera and glove blocked"))
        val nothing = a.decide(fused, x, live = false)
        assertEquals(null, nothing.pred)
        assertEquals(SignDecision.Used.NONE, nothing.used)
        assertEquals(null, a.decide(gloveOnly, x, live = true).pred)

        cam.isChecked = false
        idle(50)
        assertTrue(text(a, R.id.resultBlock), text(a, R.id.resultBlock).contains("glove blocked"))
        val noGlove = a.decide(fused, x, live = false)
        assertTrue("${noGlove.used}", noGlove.used == SignDecision.Used.CAMERA || noGlove.used == SignDecision.Used.NONE)
        glv.isChecked = false
        idle(50)
        assertFalse(visible(a, R.id.resultBlock))

        // not remembered: a new screen starts with both off
        cam.isChecked = true
        idle(50)
        val b = launch()
        assertFalse(b.findViewById<SwitchCompat>(R.id.switchBlockCamera).isChecked)
        assertFalse(b.blockCameraOn || b.blockGloveOn)
    }

    /** Compare: one take, three models (vision only, glove only, fused) in three rows. */
    @Test
    fun compareModeShowsThreeRows() {
        val a = launch()
        assertTrue(visible(a, R.id.modeCompare))
        pick(a, "unimodal_glove_raw")              // whatever model is chosen, Compare uses its own three
        a.findViewById<View>(R.id.modeCompare).performClick()
        idle()
        assertTrue(a.findViewById<View>(R.id.modeCompare).isSelected)
        assertFalse(a.findViewById<View>(R.id.modeLive).isSelected || a.findViewById<View>(R.id.modeTake).isSelected)
        assertTrue(visible(a, R.id.compareBox))
        assertFalse(visible(a, R.id.bars))
        assertFalse(visible(a, R.id.resultHeader))
        assertFalse(visible(a, R.id.switchCamera))
        assertTrue(text(a, R.id.modelTitle), text(a, R.id.modelTitle).startsWith("Compare"))
        assertEquals("Vision only", rowText(a, R.id.cmpVision, R.id.cmpName))
        assertEquals("Glove only", rowText(a, R.id.cmpGlove, R.id.cmpName))
        assertEquals("Fused", rowText(a, R.id.cmpFused, R.id.cmpName))

        // same permissive rules as a robust model: blocked with nothing, running with one input
        assertTrue(text(a, R.id.banner), text(a, R.id.banner).startsWith("No camera and no glove data yet"))
        a.testSensors = InferenceActivity.TestSensors(camRunning = true, handVisible = true, gloveLive = false, calValid = false)
        idle()
        assertEquals("Start take", text(a, R.id.btnAction))
        assertTrue(text(a, R.id.banner), text(a, R.id.banner).startsWith("Press Start take"))
        shot(a, "15_compare_ready")

        // a take with the camera blocked: vision has no answer, the glove and the fused model do
        val vision = a.models.first { it.id == InferenceActivity.CMP_VISION }
        val glove = a.models.first { it.id == InferenceActivity.CMP_GLOVE }
        val fused = a.models.first { it.id == InferenceActivity.CMP_FUSED }
        val f = fused.classes.indexOf("F")
        val rows = listOf(
            InferenceActivity.CompareRow("Vision only", vision, result(null, SignDecision.Used.NONE, 1.0, 1.0, 0, 3)),
            InferenceActivity.CompareRow("Glove only", glove, result(fakePred(glove, f, 0.9), SignDecision.Used.GLOVE, 1.0, 1.0, 3, 3)),
            InferenceActivity.CompareRow("Fused", fused, result(fakePred(fused, f, 0.8), SignDecision.Used.GLOVE, 1.0, 1.0, 3, 3)),
        )
        a.showOutcome(InferenceActivity.Outcome(rows[2].res, 9.0, fused, usedCam = true, usedGlove = true, fromTake = true,
            blockCam = true, compare = rows))
        idle(50)
        assertEquals("no answer", rowText(a, R.id.cmpVision, R.id.cmpSign))
        assertEquals("", rowText(a, R.id.cmpVision, R.id.cmpConf))
        assertEquals("camera blocked", rowText(a, R.id.cmpVision, R.id.cmpNote))
        assertEquals("F", rowText(a, R.id.cmpGlove, R.id.cmpSign))
        assertEquals("90%", rowText(a, R.id.cmpGlove, R.id.cmpConf))
        assertEquals("F", rowText(a, R.id.cmpFused, R.id.cmpSign))
        assertEquals("80%", rowText(a, R.id.cmpFused, R.id.cmpConf))
        assertEquals("Camera lost · answered from the glove", rowText(a, R.id.cmpFused, R.id.cmpNote))
        assertEquals(SignGloss.word("F"), a.sentence.gloss)          // the caption follows the fused model
        // a table: the three rows have the same columns, only the Fused row is tinted
        val cmp = listOf(R.id.cmpVision, R.id.cmpGlove, R.id.cmpFused).map { a.findViewById<View>(it) }
        for (id in listOf(R.id.cmpName, R.id.cmpSign, R.id.cmpConf)) {
            assertEquals(1, cmp.map { it.findViewById<View>(id).left }.toSet().size)
            assertEquals(1, cmp.map { it.findViewById<View>(id).right }.toSet().size)
        }
        assertTrue(cmp[2].background != null)
        assertTrue(cmp[0].background == null && cmp[1].background == null)
        for (row in cmp) {
            val note = row.findViewById<TextView>(R.id.cmpNote)
            assertNotCut(note, "compare note")
            assertEquals("the note is directly under its bar", row.findViewById<View>(R.id.cmpBar).bottom, note.top)
        }
        // no empty hint lines between the rows and the detail captions
        assertFalse(visible(a, R.id.resultHint))
        assertFalse(visible(a, R.id.resultBasis))
        assertEquals("Hand in 100% of the 4 s · glove in 100%", text(a, R.id.resultDetail))
        assertEquals("9 ms · compare", text(a, R.id.resultTiming))
        shot(a, "15_compare_camera_blocked")

        // everything works: the fused answer rests on both
        val all = listOf(
            InferenceActivity.CompareRow("Vision only", vision, result(fakePred(vision, f, 0.7), SignDecision.Used.CAMERA, 1.0, 1.0, 3, 3)),
            InferenceActivity.CompareRow("Glove only", glove, result(fakePred(glove, f, 0.5), SignDecision.Used.GLOVE, 1.0, 1.0, 3, 3)),
            InferenceActivity.CompareRow("Fused", fused, result(fakePred(fused, f, 0.95), SignDecision.Used.BOTH, 1.0, 1.0, 3, 3)),
        )
        a.showOutcome(InferenceActivity.Outcome(all[2].res, 9.0, fused, usedCam = true, usedGlove = true, fromTake = true, compare = all))
        idle(50)
        assertEquals("70%", rowText(a, R.id.cmpVision, R.id.cmpConf))
        assertEquals("not sure", rowText(a, R.id.cmpGlove, R.id.cmpNote))
        assertEquals("Based on: camera + glove", rowText(a, R.id.cmpFused, R.id.cmpNote))
        shot(a, "15_compare_all_three")

        // the mode is remembered; choosing a single model leaves it
        val b = launch()
        assertTrue(b.findViewById<View>(R.id.modeCompare).isSelected)
        assertTrue(visible(b, R.id.compareBox))
        pick(b, "multimodal_fe_aug60_moddrop")
        assertTrue(b.findViewById<View>(R.id.modeTake).isSelected)
        assertFalse(visible(b, R.id.compareBox))
        assertTrue(visible(b, R.id.bars))
        assertEquals("Fused (robust)", text(b, R.id.modelTitle))
    }

    /** Normal phone: everything is on one screen, no scrolling, and the picture area is large. */
    @Test
    fun fitsANormalPhoneWithoutScrolling() {
        grant(*bt)
        val a = launch()
        val scroll = a.findViewById<android.widget.ScrollView>(R.id.infRoot)
        val content = a.findViewById<View>(R.id.infContent)
        val density = a.resources.displayMetrics.density
        for (id in listOf("unimodal_glove_raw", "multimodal_raw", "unimodal_vision_raw", "multimodal_fe_aug60_moddrop", "unimodal_glove_fe_aug60")) {
            pick(a, id)
            assertEquals("$id scrolls", scroll.height - scroll.paddingTop - scroll.paddingBottom, content.height)
            assertTrue("$id picture area", a.findViewById<View>(R.id.stage).height >= 250 * density)
        }
        // the three mode buttons leave room for the main button's text
        assertTrue(a.findViewById<View>(R.id.btnAction).width >= 120 * density)
        assertTrue(a.findViewById<View>(R.id.btnAction).height >= 48 * density)
        a.findViewById<View>(R.id.modeCompare).performClick()
        idle()
        assertEquals("compare scrolls", scroll.height - scroll.paddingTop - scroll.paddingBottom, content.height)
        assertTrue("compare picture area", a.findViewById<View>(R.id.stage).height >= 250 * density)
    }

    /** Short phone: nothing is squeezed away; the page scrolls instead. */
    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
    fun fitsASmallPhone() {
        grant(*bt)
        val a = launch()
        val scroll = a.findViewById<android.widget.ScrollView>(R.id.infRoot)
        val content = a.findViewById<View>(R.id.infContent)
        for (id in listOf("unimodal_glove_raw", "multimodal_raw", "multimodal_fe_aug60_moddrop")) {
            pick(a, id)
            val stage = a.findViewById<View>(R.id.stage)
            val action = a.findViewById<View>(R.id.btnAction)
            val density = a.resources.displayMetrics.density
            assertTrue("$id: picture area only ${stage.height / density} dp tall", stage.height >= 170 * density)
            assertTrue(a.findViewById<View>(R.id.bars).height >= 7 * 20 * density)
            assertTrue("$id: main button is cut", action.height >= 48 * density)
            // the page is taller than this screen, so it must scroll down to the main button
            assertTrue("$id: nothing to scroll", content.height > scroll.height - scroll.paddingTop - scroll.paddingBottom)
            shot(a, "09_small_phone_${id}_top")
            scroll.scrollTo(0, content.height)
            idle(50)
            val loc = IntArray(2)
            action.getLocationInWindow(loc)
            assertTrue("$id: main button not reachable by scrolling", loc[1] + action.height <= scroll.height)
            shot(a, "09_small_phone_${id}_scrolled")
            scroll.scrollTo(0, 0)
        }
    }
}

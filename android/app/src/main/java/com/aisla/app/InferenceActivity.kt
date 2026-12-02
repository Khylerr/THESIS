package com.aisla.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.content.pm.PackageInfoCompat
import com.aisla.core.FlexCalibration
import com.aisla.core.FlexCalibrator
import com.aisla.core.HandPicker
import com.aisla.core.Normalizer
import com.aisla.core.Quality
import com.aisla.core.SensorCheck
import com.aisla.core.SignDecision
import com.aisla.core.SignModel
import com.aisla.core.SignWindow
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

/**
 * Inference screen: pick one of the trained sign models (assets/<id>.aislm) and test it.
 *
 * A model says in its file which inputs it uses. Only those are turned on and asked for:
 * a camera-only model never waits for the glove or its calibration, a glove-only model runs
 * with the camera and MediaPipe switched off.
 *
 * "Robust" models (SignModel.robust: trained with modality dropout, camera and glove both
 * optional) want both inputs but need neither: the screen never blocks them as long as ONE of the
 * two can deliver data (camera running, or glove streaming and calibrated).
 *
 * Every prediction is made from one 4 s window turned into the 120 x 79 features of a recorded,
 * normalized take (SignWindow = the recorder's own sync + Normalizer code). SignDecision turns
 * that matrix into the model's answer (feature engineering, windows, dropping a lost sensor).
 * Three ways to choose the window:
 *   Live      - the last 4 s, again every 0.3 s.
 *   4 s take  - countdown, then exactly 4 s, like recording a take.
 *   Compare   - one 4 s take, answered by three models at once (vision only, glove only, fused),
 *               both inputs wanted but neither required. The "Block camera" / "Block glove" test
 *               switches hide an input from the models without touching the hardware.
 */
class InferenceActivity : AppCompatActivity() {

    companion object {
        const val COUNTDOWN_SEC = 3.0
        const val TICK_MS = 100L
        const val LIVE_PERIOD_MS = 300L
        const val KEEP_FRAMES_SEC = 10.0      // countdown + take + margin
        const val CONFIDENT = 0.60            // below this the answer is shown as "not sure"
        const val MIN_VALID_FRAC = 0.50       // less tracked hand / glove data than this = warning
        const val GLOVE_FRESH_SEC = 0.5       // same rule as the recorder
        const val CAMERA_FRESH_SEC = 1.0
        const val HAND_FRESH_SEC = 0.5
        const val TAKE_WAIT_SEC = 0.8         // longest wait for the last frames/samples of a take
        const val HAND_MODE = "assume"        // same as the recorder
        private const val PREFS = "inference"

        // the three models of the Compare mode (ids in shared/models)
        const val CMP_VISION = "unimodal_vision_fe_aug60"
        const val CMP_GLOVE = "unimodal_glove_fe_aug60"
        const val CMP_FUSED = "multimodal_fe_aug60_moddrop"

        /**
         * On "CAL" the glove firmware stops streaming while it zeroes itself: 50 samples x 10 ms
         * = about 0.7 s, longer if it also re-initialises the IMU (hand_sign_glove_ble.ino,
         * calibrateSensors). That pause is normal, so during a calibration only a much longer
         * silence counts as "glove gone". (Bug until 2026-11-20: the 0.5 s GLOVE_FRESH_SEC rule
         * was used here and every calibration on this screen stopped at once.)
         */
        const val CAL_STALL_SEC = FlexCalibrator.STALL_SEC

        /**
         * During a calibration: is the glove really gone? lastSampleAgeSec = null: never sent anything.
         * The shared FlexCalibrator runs the calibration on this screen (since 2026-12-01) and
         * applies this rule itself; kept as the plain statement of it that InferenceScreenTest checks.
         */
        fun calibrationLost(connected: Boolean, lastSampleAgeSec: Double?): Boolean =
            !connected || lastSampleAgeSec == null || lastSampleAgeSec > CAL_STALL_SEC
    }

    private enum class Mode { LIVE, TAKE, COMPARE }
    private enum class Btn { NONE, ALLOW_CAMERA, ALLOW_BLUETOOTH, CALIBRATE, CANCEL_CAL, WAIT, START_TAKE, CANCEL_TAKE, PAUSE, RESUME }

    private class TakeState(val tRec0: Double, var submitted: Boolean = false)
    /** A running open hand / fist calibration: the shared routine + the glove STATUS text when it started. */
    private class CalState(val routine: FlexCalibrator, val status0: String)

    /** How the "based on" banner of the result card looks (resultBasis.tag = the name in lower case). */
    internal enum class BasisStyle { NONE, NEUTRAL, WARN, BAD }

    private class Inputs(
        val useCam: Boolean, val useGlove: Boolean,
        val camPermission: Boolean, val btPermission: Boolean,
        val camRunning: Boolean, val handVisible: Boolean, val fps: Double,
        val gloveLive: Boolean, val gloveHz: Double, val calValid: Boolean,
        val blocking: String?, val blockButton: Btn,
        val permissive: Boolean,   // robust model or Compare mode: one working input is enough
        val camError: String,
    )

    /** Tests only: what the camera and the glove are "doing", instead of the real hardware. */
    internal class TestSensors(val camRunning: Boolean, val handVisible: Boolean, val gloveLive: Boolean, val calValid: Boolean)

    /** One line of the Compare mode: what one model said about the shared 4 s take. */
    internal class CompareRow(val name: String, val model: SignModel, val res: SignDecision.Result)

    private class CompareSet(val vision: SignModel, val glove: SignModel, val fused: SignModel)

    /** A 4 s window as the models get it + the newest inputs in it (for the timing log). */
    private class Built(
        val win: SignWindow.Window, val newestFrame: TestLog.FrameTiming?,
        val gloveT: Double?, val gloveArrive: Double?,
    )

    /**
     * What a model said about one window (res.pred = null: no answer). usedCam / usedGlove = the
     * inputs the screen fed, blockCam / blockGlove = the test switches at that moment.
     * compare != null: a Compare take; res / model are then the fused model's.
     */
    internal class Outcome(
        val res: SignDecision.Result, val ms: Double,
        val model: SignModel, val usedCam: Boolean, val usedGlove: Boolean, val fromTake: Boolean,
        val blockCam: Boolean = false, val blockGlove: Boolean = false,
        val compare: List<CompareRow>? = null,
        val timing: TestLog.InferTiming? = null,   // timing points for the test log (PT-06)
    ) {
        val pred: SignModel.Prediction? get() = res.pred
    }

    /** A result already on screen whose first draw the timing log is waiting for (main thread). */
    private class PendingDraw(val log: TestLog, val n: Int, val out: Outcome, val shown: Boolean, val tUi: Double)

    // ---- views ----
    private lateinit var overlay: OverlayView
    private lateinit var gloveView: GloveView
    private lateinit var banner: TextView
    private lateinit var btnFlip: TextView
    private lateinit var progress: ProgressBar
    private lateinit var modelCard: View
    private lateinit var modelTitle: TextView
    private lateinit var modelSubtitle: TextView
    private lateinit var chipCamera: View             // included layout/app_status_chip.xml (Ui.bindChip)
    private lateinit var chipGlove: View
    private lateinit var chipCal: View
    private lateinit var toolsCard: View              // "Test tools": the block switches + timing log
    private lateinit var btnTools: TextView           // top bar button that opens / closes toolsCard
    private lateinit var switchCamera: SwitchCompat
    private lateinit var resultLabel: TextView
    private lateinit var resultConf: TextView
    private lateinit var resultHint: TextView
    private lateinit var resultDetail: TextView
    private lateinit var resultTiming: TextView
    private lateinit var resultHeader: View
    private lateinit var resultBasis: TextView
    private lateinit var resultBlock: TextView
    private lateinit var compareBox: View
    private lateinit var cmpRows: List<View>          // vision, glove, fused
    private lateinit var bars: ProbBarsView
    private lateinit var modeLive: TextView
    private lateinit var modeTake: TextView
    private lateinit var modeCompare: TextView
    private lateinit var switchBlockCamera: SwitchCompat
    private lateinit var switchBlockGlove: SwitchCompat
    private lateinit var btnAction: TextView
    internal lateinit var sentence: SentenceStrip     // signs -> gloss -> T5 sentence
    private lateinit var switchTestLog: SwitchCompat

    // ---- timing log for tests PT-06 / PT-07 (TestLog.kt) ----
    @Volatile private var testLog: TestLog? = null
    private var predN = 0                         // main thread
    private var pendingDraw: PendingDraw? = null  // main thread
    private var lastStatusT = 0.0                 // main thread
    private var drawListenerAdded = false         // main thread

    // ---- inputs ----
    private lateinit var glove: GloveBle
    private lateinit var camera: CameraPipeline
    private var cfg: SharedConfig? = null
    @Volatile private var tracker: HandTracker? = null
    private var trackerStarting = false                       // main thread
    private val picker = HandPicker(HAND_MODE, "Right")      // camera thread only
    @Volatile private var cameraError = ""

    private val lock = Any()
    private val frames = ArrayDeque<SignWindow.Frame>()       // guarded by lock
    private val timings = ArrayDeque<TestLog.FrameTiming>()   // guarded by lock, same frames as [frames]
    private var imageW = 0                                    // guarded by lock
    private var imageH = 0                                    // guarded by lock
    private var lastHandT = -1e9                              // guarded by lock

    // ---- state (main thread) ----
    private val ui = Handler(Looper.getMainLooper())
    private val inferExec = Executors.newSingleThreadExecutor()
    private val inferBusy = AtomicBoolean(false)
    internal var models: List<SignModel> = emptyList()
        private set
    private var loadErrors = ""
    private var compareSet: CompareSet? = null    // null: a Compare model is missing, the mode is hidden
    private var model: SignModel? = null
    @Volatile private var blockCam = false        // test switches: hide an input from the models
    @Volatile private var blockGlove = false

    @VisibleForTesting internal var testSensors: TestSensors? = null
    internal val blockCameraOn: Boolean get() = blockCam
    internal val blockGloveOn: Boolean get() = blockGlove
    private var optCamera = false                 // glove model: also feed the camera (as trained)
    private var mode = Mode.LIVE
    private var paused = false
    private var started = false
    private var destroyed = false
    private var epoch = 0                         // +1 whenever running windows become meaningless
    private var tValidFrom = Double.MAX_VALUE     // a live window may not start before this
    private var wasReady = false
    private var lastLiveMs = 0L
    private var take: TakeState? = null
    private var cal: CalState? = null
    private var button = Btn.NONE
    private var showingResult = false
    private val asked = HashSet<String>()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
            if (res.values.any { !it }) {
                Toast.makeText(this, "Not allowed. You can allow it in Android Settings > Apps > AISL-A > Permissions.",
                    Toast.LENGTH_LONG).show()
            }
            applyInputs()
        }

    // ------------------------------------------------------------------ setup
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_inference)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Ui.applySystemBarInsets(findViewById(R.id.infRoot))
        Ui.setUpTopBar(this, "Test a model")           // back = finish(), to the Home screen
        overlay = findViewById(R.id.infOverlay)
        gloveView = findViewById(R.id.gloveView)
        banner = findViewById(R.id.banner)
        btnFlip = findViewById(R.id.btnFlip)
        progress = findViewById(R.id.windowProgress)
        modelCard = findViewById(R.id.modelCard)
        modelTitle = findViewById(R.id.modelTitle)
        modelSubtitle = findViewById(R.id.modelSubtitle)
        chipCamera = findViewById(R.id.chipCamera)
        chipGlove = findViewById(R.id.chipGlove)
        chipCal = findViewById(R.id.chipCal)
        switchCamera = findViewById(R.id.switchCamera)
        resultLabel = findViewById(R.id.resultLabel)
        resultConf = findViewById(R.id.resultConf)
        resultHint = findViewById(R.id.resultHint)
        resultDetail = findViewById(R.id.resultDetail)
        resultTiming = findViewById(R.id.resultTiming)
        resultHeader = findViewById(R.id.resultHeader)
        resultBasis = findViewById(R.id.resultBasis)
        resultBlock = findViewById(R.id.resultBlock)
        compareBox = findViewById(R.id.compareBox)
        cmpRows = listOf(findViewById(R.id.cmpVision), findViewById(R.id.cmpGlove), findViewById(R.id.cmpFused))
        bars = findViewById(R.id.bars)
        modeLive = findViewById(R.id.modeLive)
        modeTake = findViewById(R.id.modeTake)
        modeCompare = findViewById(R.id.modeCompare)
        switchBlockCamera = findViewById(R.id.switchBlockCamera)
        switchBlockGlove = findViewById(R.id.switchBlockGlove)
        btnAction = findViewById(R.id.btnAction)
        switchTestLog = findViewById(R.id.switchTestLog)
        val sentenceCard = findViewById<View>(R.id.sentenceCard)
        sentence = SentenceStrip(this, sentenceCard)
        findViewById<View>(R.id.stage).clipToOutline = true
        // the glove panel draws below the sentence strip, which lies over the top of the stage
        sentenceCard.addOnLayoutChangeListener { _, _, _, _, bottom, _, _, _, _ -> gloveView.topInset = bottom }

        // "Test tools" button in the top bar's trailing slot: opens / closes the card with the switches
        toolsCard = findViewById(R.id.testTools)
        btnTools = TextView(this, null, 0, R.style.App_Button_Text).apply {
            id = R.id.btnTestTools
            maxLines = 1
            setOnClickListener { setToolsOpen(toolsCard.visibility != View.VISIBLE) }
        }
        findViewById<FrameLayout>(R.id.appTrailing).addView(btnTools, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
        showToolsButton()

        // status chips: the status line always keeps two lines, so the row does not change height
        for (c in listOf(chipCamera, chipGlove, chipCal)) c.findViewById<TextView>(R.id.chipStatus).minLines = 2
        // the Fused row is the one the Compare mode is about: tinted
        cmpRows[2].background = GradientDrawable().apply {
            setColor(ContextCompat.getColor(this@InferenceActivity, R.color.app_accent_container))
            cornerRadius = resources.getDimension(R.dimen.app_radius_s)
        }

        glove = AppSession.glove(this)
        camera = CameraPipeline(this, ::onFrame)
        cfg = try {
            SharedConfig.load(this)
        } catch (e: Exception) {
            cameraError = "Cannot read ${SharedConfig.ASSET}: ${e.message}"
            null
        }
        loadModels()

        modelCard.setOnClickListener { pickModel() }
        chipCal.setOnClickListener { if (model?.let { usesGlove(it) } == true) startCalibration() }
        // a robust model runs without a denied permission, so the main button never asks again: the chips do
        chipCamera.setOnClickListener {
            if (model?.let { usesCamera(it) } == true && !hasCameraPermission()) {
                permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
            }
        }
        chipGlove.setOnClickListener {
            if (model?.let { usesGlove(it) } == true && !hasBluetoothPermission()) {
                permissionLauncher.launch(bluetoothPermissions().toTypedArray())
            }
        }
        switchBlockCamera.setOnCheckedChangeListener { _, on ->
            blockCam = on
            testLog?.event("block_camera", if (on) "on" else "off")
            showBlockNote()
            showToolsButton()
        }
        switchBlockGlove.setOnCheckedChangeListener { _, on ->
            blockGlove = on
            testLog?.event("block_glove", if (on) "on" else "off")
            showBlockNote()
            showToolsButton()
        }
        switchCamera.setOnCheckedChangeListener { _, on ->
            if (on != optCamera) {
                optCamera = on
                applyInputs()
                restartWindow()
                clearResult()
            }
        }
        btnFlip.setOnClickListener {
            camera.switchLens()
            synchronized(lock) {
                frames.clear()
                timings.clear()
            }
            testLog?.event("camera_flip", if (camera.lensFacing == androidx.camera.core.CameraSelector.LENS_FACING_FRONT) "front" else "back")
            restartWindow()
            if (mode == Mode.LIVE) clearResult()
        }
        modeLive.setOnClickListener { setMode(Mode.LIVE) }
        modeTake.setOnClickListener { setMode(Mode.TAKE) }
        modeCompare.setOnClickListener { setMode(Mode.COMPARE) }
        btnAction.setOnClickListener { onAction() }
        switchTestLog.setOnCheckedChangeListener { _, on ->
            if (on) startTestLog() else stopTestLog()
            showToolsButton()
        }

        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        modeCompare.visibility = if (compareSet != null) View.VISIBLE else View.GONE
        mode = when (prefs.getString("mode", "")) {
            Mode.TAKE.name -> Mode.TAKE
            Mode.COMPARE.name -> if (compareSet != null) Mode.COMPARE else Mode.LIVE
            else -> Mode.LIVE
        }
        showBlockNote()
        val first = models.firstOrNull { it.id == prefs.getString("model", "") } ?: models.firstOrNull()
        if (first != null) {
            selectModel(first, keepMode = true)
        } else {
            showMode()
            modelTitle.text = "No model found"
            modelSubtitle.text = "Run models/export_models.py and rebuild"
            banner.text = "No usable model in this build.\n$loadErrors"
            setButton(Btn.NONE)
        }
    }

    /**
     * Every assets/<id>.aislm this app can feed: old "v3" models take the Normalizer's 120 x 79
     * matrix as it is, "v4_fe" models take the 102 engineered features SignDecision makes from it.
     */
    private fun loadModels() {
        val errors = StringBuilder()
        val found = ArrayList<SignModel>()
        for (name in (assets.list("") ?: emptyArray()).filter { it.endsWith(".aislm") }.sorted()) {
            try {
                val m = assets.open(name).use { SignModel.parse(it.readBytes()) }
                val steps = Math.rint(Normalizer.RESAMPLE_SEC * Normalizer.RESAMPLE_HZ).toInt()
                if (m.pipeline == "v4_fe") {
                    check(m.featureSpecVersion == 4 && m.inFeatures == 102 && m.takeLen == steps && m.hz == Normalizer.RESAMPLE_HZ) {
                        "v4_fe model with spec v${m.featureSpecVersion}, ${m.inFeatures} features, a ${m.takeLen} step take " +
                            "at ${m.hz} Hz; this app feeds spec v4, 102 features, $steps steps at ${Normalizer.RESAMPLE_HZ} Hz"
                    }
                } else {
                    check(m.featureSpecVersion == Normalizer.SPEC_VERSION) {
                        "made for feature spec v${m.featureSpecVersion}, this app writes v${Normalizer.SPEC_VERSION}"
                    }
                    check(m.inFeatures == Normalizer.FEATURE_COLUMNS.size && m.seqLen == steps && m.hz == Normalizer.RESAMPLE_HZ) {
                        "expects ${m.seqLen} x ${m.inFeatures} at ${m.hz} Hz, this app produces " +
                            "$steps x ${Normalizer.FEATURE_COLUMNS.size} at ${Normalizer.RESAMPLE_HZ} Hz"
                    }
                }
                found += m
            } catch (e: Throwable) {
                errors.append(name).append(": ").append(e.message).append('\n')
            }
        }
        models = found.sortedWith(compareBy({ it.order }, { it.id }))
        loadErrors = errors.toString().trim()
        val v = models.firstOrNull { it.id == CMP_VISION }
        val g = models.firstOrNull { it.id == CMP_GLOVE }
        val f = models.firstOrNull { it.id == CMP_FUSED }
        compareSet = if (v != null && g != null && f != null) CompareSet(v, g, f) else null
    }

    internal val cameraRunning: Boolean get() = camera.running

    /** Both inputs are wanted, neither is required: a robust model, or the Compare mode. */
    private fun permissive(m: SignModel) = mode == Mode.COMPARE || m.robust

    /** The "Also use the camera" switch is only for the old glove model (camera optional, not robust). */
    private fun usesCamera(m: SignModel) =
        mode == Mode.COMPARE || m.camera == SignModel.Need.REQUIRED ||
            (m.camera == SignModel.Need.OPTIONAL && (m.robust || optCamera))

    private fun usesGlove(m: SignModel) = mode == Mode.COMPARE || m.glove != SignModel.Need.OFF

    /** keepMode = false (the user picked a model): Compare always runs its own three models, so leave it. */
    internal fun selectModel(m: SignModel, keepMode: Boolean = false) {
        model = m
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString("model", m.id).apply()
        if (mode == Mode.COMPARE && !keepMode) {
            mode = Mode.TAKE
            prefs.edit().putString("mode", mode.name).apply()
            testLog?.event("mode", mode.name.lowercase())
        }
        optCamera = false
        switchCamera.isChecked = false
        paused = false
        showMode()
        testLog?.event("model", m.id)
        applyInputs()
        restartWindow()
        clearResult()
    }

    private fun pickModel() {
        if (models.isEmpty() || cal != null) return
        val adapter = object : ArrayAdapter<SignModel>(this, R.layout.item_model, models) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = convertView ?: layoutInflater.inflate(R.layout.item_model, parent, false)
                val m = models[position]
                v.findViewById<RadioButton>(R.id.itemRadio).isChecked = m === model
                // a robust model carries the "Robust" tag instead of the word in its title
                v.findViewById<TextView>(R.id.itemTitle).text = if (m.robust) m.title.replace(" (robust)", "") else m.title
                v.findViewById<View>(R.id.itemTag).visibility = if (m.robust) View.VISIBLE else View.GONE
                v.findViewById<TextView>(R.id.itemSubtitle).text =
                    if (m.note.isEmpty()) m.subtitle else "${m.subtitle}\n${m.note}"
                return v
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Choose a model")
            .setAdapter(adapter) { _, which -> if (models[which] !== model) selectModel(models[which]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun setMode(m: Mode) {
        if (m == mode || cal != null) return
        if (m == Mode.COMPARE && compareSet == null) return
        mode = m
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("mode", m.name).apply()
        testLog?.event("mode", m.name.lowercase())
        paused = false
        showMode()
        applyInputs()      // Compare wants both inputs whatever the chosen model uses
        restartWindow()
        clearResult()
    }

    /** The mode buttons, the model card and which result views the mode uses. */
    private fun showMode() {
        val modes = listOf(modeLive to (mode == Mode.LIVE), modeTake to (mode == Mode.TAKE), modeCompare to (mode == Mode.COMPARE))
        for ((v, on) in modes) v.isSelected = on      // App.Segment.Item: background + text colour follow
        val cmp = mode == Mode.COMPARE
        val single = if (cmp) View.GONE else View.VISIBLE
        resultHeader.visibility = single
        showBasisAndHint()
        bars.visibility = single
        compareBox.visibility = if (cmp) View.VISIBLE else View.GONE
        val m = model ?: return
        val c = compareSet
        if (cmp && c != null) {
            modelTitle.text = "Compare: vision · glove · fused"
            modelSubtitle.text = "One 4 s take, three models · ${c.fused.classes.size} signs"
            modelCard.contentDescription = "Compare mode: vision only, glove only and fused model on the same take. Tap to test one model."
        } else {
            modelTitle.text = m.title
            modelSubtitle.text = "${m.subtitle} · ${m.classes.size} signs"
            modelCard.contentDescription = "Model: ${m.title}, ${m.subtitle}. Tap to change."
        }
        bars.setClasses(m.classes)
    }

    // ------------------------------------------------------------------ permissions + inputs on/off
    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun bluetoothPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else listOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun hasBluetoothPermission() =
        bluetoothPermissions().all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

    /** Turns on exactly what the chosen model uses and turns the camera off when it does not. */
    private fun applyInputs() {
        val m = model ?: return
        val useCam = usesCamera(m)
        val useGlove = usesGlove(m)

        val missing = ArrayList<String>()
        if (useCam && !hasCameraPermission()) missing += Manifest.permission.CAMERA
        if (useGlove && !hasBluetoothPermission()) missing += bluetoothPermissions()
        if (started && missing.isNotEmpty() && !asked.containsAll(missing)) {   // ask once by itself
            asked += missing
            permissionLauncher.launch(missing.toTypedArray())
        }

        if (useCam && hasCameraPermission()) {
            if (started) startCamera()
        } else {
            camera.stop()
            synchronized(lock) {
                frames.clear()
                timings.clear()
                lastHandT = -1e9
            }
        }
        if (useGlove && hasBluetoothPermission()) glove.start()   // shared with the recorder; no-op if running

        // a robust model without the camera permission shows the glove panel instead of an empty picture
        val showCam = useCam && (hasCameraPermission() || !permissive(m))
        overlay.visibility = if (showCam) View.VISIBLE else View.GONE
        btnFlip.visibility = if (showCam) View.VISIBLE else View.GONE
        gloveView.visibility = if (showCam) View.GONE else View.VISIBLE
        gloveView.caption = if (useCam) "Camera not available · glove only" else "Camera is off for this model"
        switchCamera.visibility =
            if (mode != Mode.COMPARE && m.camera == SignModel.Need.OPTIONAL && !m.robust) View.VISIBLE else View.GONE
        showToolsButton()
    }

    // ------------------------------------------------------------------ test tools (presentation only)
    /** Opens / closes the "Test tools" card. The switches in it work the same open or closed. */
    internal fun setToolsOpen(open: Boolean) {
        toolsCard.visibility = if (open) View.VISIBLE else View.GONE
        showToolsButton()
    }

    /** The top bar button says how many test tools are on, so a closed card hides nothing. */
    private fun showToolsButton() {
        val on = listOf(blockCam, blockGlove, switchTestLog.isChecked).count { it }
        val open = toolsCard.visibility == View.VISIBLE
        val text = if (on == 0) "Test tools" else "Test tools ($on)"
        if (btnTools.text.toString() != text) btnTools.text = text
        btnTools.isSelected = open
        btnTools.contentDescription = listOf(
            "Test tools",
            if (on == 0) "all off" else "$on on",
            if (switchCamera.visibility == View.VISIBLE) "has the Also use the camera switch" else "",
            if (open) "tap to hide" else "tap to show",
        ).filter { it.isNotEmpty() }.joinToString(", ")
    }

    private fun startCamera() {
        val c = cfg ?: return
        if (tracker != null) {
            camera.start()
            return
        }
        if (trackerStarting) return
        trackerStarting = true
        try {
            camera.executor.execute {
                try {
                    tracker = HandTracker(applicationContext, c)
                    cameraError = ""
                } catch (e: Throwable) {
                    cameraError = "MediaPipe setup failed: ${e.message}"
                }
                ui.post {
                    trackerStarting = false
                    val m = model
                    if (started && tracker != null && m != null && usesCamera(m) && hasCameraPermission()) camera.start()
                }
            }
        } catch (e: RejectedExecutionException) {
            trackerStarting = false
        }
    }

    override fun onStart() {
        super.onStart()
        started = true
        wasReady = false
        testLog?.event("screen_visible")
        applyInputs()
        restartWindow()
        ui.removeCallbacks(ticker)
        ui.post(ticker)
    }

    override fun onStop() {
        super.onStop()
        started = false
        testLog?.event("screen_hidden", "app in background or screen off")
        ui.removeCallbacks(ticker)
        take = null
        cal = null
        epoch++
    }

    override fun onDestroy() {
        super.onDestroy()
        destroyed = true
        stopTestLog()
        sentence.close()
        ui.removeCallbacks(ticker)
        try {
            camera.executor.execute {
                tracker?.close()
                tracker = null
            }
        } catch (_: RejectedExecutionException) {
        }
        camera.shutdown()
        inferExec.shutdown()
        // the glove stays connected: it belongs to the whole app (AppSession)
    }

    // ------------------------------------------------------------------ camera thread
    private fun onFrame(frame: CameraPipeline.Frame) {
        val trk = tracker ?: return
        val tSec = frame.tFrameNs / 1e9
        val tMp0 = SystemClock.elapsedRealtimeNanos()
        val hands = try {
            trk.process(frame.bitmap, tSec)
        } catch (e: Exception) {
            cameraError = "MediaPipe: ${e.message}"
            return
        }
        val tDoneNs = SystemClock.elapsedRealtimeNanos()
        if (cameraError.isNotEmpty()) cameraError = ""   // a failed frame must not block for good
        val (g, _) = picker.pick(hands, tSec)
        val ft = TestLog.FrameTiming(tSec, frame.tArriveNs / 1e9, tDoneNs / 1e9, frame.convertMs,
            (tDoneNs - tMp0) / 1e6, g != null, frame.timestampFallback)
        synchronized(lock) {
            if (frames.isNotEmpty() && tSec <= frames.last().t) return   // keep time strictly increasing
            frames.addLast(SignWindow.Frame(tSec, g))
            timings.addLast(ft)
            while (frames.first().t < tSec - KEEP_FRAMES_SEC) frames.removeFirst()
            while (timings.first().t < tSec - KEEP_FRAMES_SEC) timings.removeFirst()
            imageW = frame.bitmap.width
            imageH = frame.bitmap.height
            if (g != null) lastHandT = tSec
        }
        testLog?.frame(ft)
        val drawn = hands.map { Pair(it, it === g) }
        ui.post { if (started) overlay.setFrame(frame.bitmap, drawn) }
    }

    // ------------------------------------------------------------------ the 100 ms tick (main thread)
    private val ticker = object : Runnable {
        override fun run() {
            if (!started) return
            try {
                tick()
            } finally {
                ui.postDelayed(this, TICK_MS)
            }
        }
    }

    private fun readInputs(m: SignModel, now: Double): Inputs {
        val useCam = usesCamera(m)
        val useGlove = usesGlove(m)
        val perm = permissive(m)
        val fake = testSensors
        val camPerm = hasCameraPermission() || fake?.camRunning == true
        val btPerm = hasBluetoothPermission() || fake?.gloveLive == true
        var newest = -1e9
        var hand = -1e9
        var n1s = 0
        synchronized(lock) {
            if (frames.isNotEmpty()) newest = frames.last().t
            hand = lastHandT
            for (f in frames) if (f.t >= now - 1.0) n1s++
        }
        val camRunning = useCam && (fake?.camRunning ?: (now - newest <= CAMERA_FRESH_SEC))
        val handVisible = camRunning && (fake?.handVisible ?: (now - hand <= HAND_FRESH_SEC))
        val last = glove.latest()
        val gloveLive = fake?.gloveLive ?: (glove.connected && last != null && now - last.t <= GLOVE_FRESH_SEC)
        val calValid = fake?.calValid ?: AppSession.flexCalValid(glove)
        val camError = when {
            !useCam || fake != null -> ""
            cameraError.isNotEmpty() -> cameraError
            camera.lastError.isNotEmpty() && !camRunning -> camera.lastError
            else -> ""
        }

        // the first thing that stops this model from running, and the button that fixes it
        val block: Pair<String, Btn>? = if (perm) {
            // one input that can deliver data is enough; a missing one is only shown in the chips
            val camOk = useCam && camPerm && camRunning
            val gloveOk = useGlove && btPerm && gloveLive && calValid
            if (camOk || gloveOk) {
                null
            } else {
                val camWhy = when {
                    !camPerm -> "no permission"
                    camError.isNotEmpty() -> camError
                    else -> "starting…"
                }
                val gloveWhy = when {
                    !btPerm -> "no permission"
                    gloveLive -> "not calibrated"
                    glove.connected -> "connected, no data yet"
                    glove.lastError.isNotEmpty() -> glove.lastError
                    else -> glove.state
                }
                val btn = when {
                    btPerm && gloveLive -> Btn.CALIBRATE      // the quickest way to a working input
                    !camPerm -> Btn.ALLOW_CAMERA
                    !btPerm -> Btn.ALLOW_BLUETOOTH
                    else -> Btn.WAIT
                }
                Pair("No camera and no glove data yet\ncamera: $camWhy\nglove: $gloveWhy", btn)
            }
        } else when {
            useCam && !camPerm -> Pair("The camera permission is needed", Btn.ALLOW_CAMERA)
            useGlove && !btPerm -> Pair("The Bluetooth permission is needed\nfor the glove", Btn.ALLOW_BLUETOOTH)
            useCam && cameraError.isNotEmpty() -> Pair(cameraError, Btn.WAIT)
            useCam && camera.lastError.isNotEmpty() && !camRunning -> Pair(camera.lastError, Btn.WAIT)
            useGlove && !gloveLive -> Pair(
                "Waiting for the glove\n" + when {
                    glove.connected -> "connected, no data yet"
                    glove.lastError.isNotEmpty() -> glove.lastError
                    else -> glove.state
                }, Btn.WAIT)
            useCam && !camRunning -> Pair("Starting the camera…", Btn.WAIT)
            useGlove && !calValid -> Pair("Calibrate the glove first\nopen hand, then a fist (6 s)", Btn.CALIBRATE)
            else -> null
        }
        return Inputs(useCam, useGlove, camPerm, btPerm, camRunning, handVisible, n1s.toDouble(),
            gloveLive, glove.rateHz(), calValid, block?.first, block?.second ?: Btn.NONE, perm, camError)
    }

    private fun tick() {
        val m = model ?: return
        val now = GloveBle.nowSec()
        val inp = readInputs(m, now)
        showChips(inp)
        if (gloveView.visibility == View.VISIBLE) showGlovePanel(inp)
        logStatus(m, now, inp)

        val ready = inp.blocking == null && cal == null
        if (ready && !wasReady) restartWindow()            // inputs just became usable: collect from now
        if (!ready && wasReady) {
            if (take != null) Toast.makeText(this, "Take cancelled", Toast.LENGTH_SHORT).show()
            take = null
            epoch++
            if (mode == Mode.LIVE) clearResult()
        }
        wasReady = ready

        when {
            cal != null -> stepCalibration(inp)
            inp.blocking != null -> {
                setBanner(inp.blocking)
                progress.visibility = View.INVISIBLE
                setButton(inp.blockButton)
            }
            mode == Mode.LIVE -> stepLive(m, inp)
            else -> stepTake(m, now, inp)      // a 4 s take, or the Compare take
        }
    }

    private fun restartWindow() {
        epoch++
        take = null
        tValidFrom = GloveBle.nowSec()
        lastLiveMs = 0L
        progress.visibility = View.INVISIBLE
    }

    // ------------------------------------------------------------------ live mode
    private fun stepLive(m: SignModel, inp: Inputs) {
        if (paused) {
            setBanner("")
            progress.visibility = View.INVISIBLE
            setButton(Btn.RESUME)
            return
        }
        setButton(Btn.PAUSE)
        if (!inp.permissive && inp.useCam && m.camera == SignModel.Need.REQUIRED && !inp.handVisible) {
            setBanner("Show your signing hand\nto the camera")
        } else {
            setBanner("")
        }
        val nowMs = SystemClock.uptimeMillis()
        if (nowMs - lastLiveMs < LIVE_PERIOD_MS || !inferBusy.compareAndSet(false, true)) return
        lastLiveMs = nowMs
        val ep = epoch
        val validFrom = tValidFrom
        val useCam = inp.useCam
        val useGlove = inp.useGlove
        val perm = inp.permissive
        // an uncalibrated glove (possible with a robust model) is fed as "no glove"
        val flexCal = if (useGlove && inp.calValid) AppSession.flexCal?.cal else null
        val bc = blockCam
        val bg = blockGlove
        submit {
            val tNewest = newestInputT(useCam, useGlove, perm)
            val tRec0 = tNewest?.let { SignWindow.liveStart(it) }
            if (tRec0 == null || tRec0 < validFrom) {
                val frac = if (tNewest == null) 0.0 else (tNewest - validFrom) / (SignWindow.DURATION_SEC - SignWindow.STEP_SEC)
                ui.post { if (ep == epoch && started) showCollecting(frac) }
            } else {
                val out = infer(m, tRec0, useCam, useGlove, flexCal, fromTake = false, blockCam = bc, blockGlove = bg)
                ui.post {
                    val shown = ep == epoch && started && !paused
                    if (shown) showOutcome(out)
                    logOutcome(out, shown)
                }
            }
        }
    }

    /** Time of the newest input. Robust / Compare: whichever of the two inputs is newer. */
    private fun newestInputT(useCam: Boolean, useGlove: Boolean, perm: Boolean): Double? {
        val tCam = if (useCam) synchronized(lock) { frames.lastOrNull()?.t } else null
        if (!perm) return if (useCam) tCam else glove.latest()?.t
        val tGlove = if (useGlove) glove.latest()?.t else null
        return if (tCam != null && tGlove != null) maxOf(tCam, tGlove) else tCam ?: tGlove
    }

    /** Have the last frames / glove samples of a take ending at tEnd arrived? */
    private fun takeComplete(inp: Inputs, tEnd: Double): Boolean {
        val tCam = if (inp.useCam) synchronized(lock) { frames.lastOrNull()?.t } else null
        val tGlove = glove.latest()?.t
        if (!inp.permissive) {
            val newest = if (inp.useCam) tCam else tGlove
            return newest != null && newest >= tEnd
        }
        // only the inputs that are delivering right now are waited for
        val camDone = !inp.camRunning || (tCam != null && tCam >= tEnd)
        val gloveDone = !(inp.useGlove && inp.gloveLive) || (tGlove != null && tGlove >= tEnd)
        return camDone && gloveDone
    }

    // ------------------------------------------------------------------ 4 s take mode (also the Compare take)
    private fun stepTake(m: SignModel, now: Double, inp: Inputs) {
        val tk = take
        if (tk == null) {
            setButton(Btn.START_TAKE)
            progress.visibility = View.INVISIBLE
            setBanner(when {
                !inp.permissive && m.camera == SignModel.Need.REQUIRED && !inp.handVisible -> "Show your signing hand\nto the camera"
                !showingResult && mode == Mode.COMPARE -> "Press Start take, then sign once\nfor all three models"
                !showingResult -> "Press Start take,\nthen sign after the countdown"
                else -> ""
            })
            return
        }
        setButton(Btn.CANCEL_TAKE)
        val tRec = now - tk.tRec0
        progress.visibility = View.VISIBLE
        when {
            tRec < 0 -> {
                setBanner("Get ready\n${Math.ceil(-tRec).toInt()}")
                progress.progress = 0
            }
            tRec < SignWindow.DURATION_SEC -> {
                setBanner("Sign now\n" + String.format(Locale.US, "%.1f s", SignWindow.DURATION_SEC - tRec))
                progress.progress = (tRec / SignWindow.DURATION_SEC * 1000).toInt()
            }
            else -> {
                setBanner("Reading the take…")
                progress.progress = 1000
                if (tk.submitted) return
                // wait until the last frames / glove samples of the window have arrived
                val complete = takeComplete(inp, tk.tRec0 + SignWindow.DURATION_SEC)
                if (!complete && tRec < SignWindow.DURATION_SEC + TAKE_WAIT_SEC) return
                if (!inferBusy.compareAndSet(false, true)) return
                tk.submitted = true
                val ep = epoch
                val useCam = inp.useCam
                val useGlove = inp.useGlove
                val flexCal = if (useGlove && inp.calValid) AppSession.flexCal?.cal else null
                val tRec0 = tk.tRec0
                val cmp = if (mode == Mode.COMPARE) compareSet else null
                val bc = blockCam
                val bg = blockGlove
                submit {
                    val out = if (cmp != null) {
                        inferCompare(cmp, tRec0, flexCal, bc, bg)
                    } else {
                        infer(m, tRec0, useCam, useGlove, flexCal, fromTake = true, blockCam = bc, blockGlove = bg)
                    }
                    ui.post {
                        val shown = ep == epoch && started
                        if (shown) {
                            take = null
                            progress.visibility = View.INVISIBLE
                            showOutcome(out)
                        }
                        logOutcome(out, shown)
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ inference (background thread)
    private fun submit(job: () -> Unit) {
        if (destroyed) {
            inferBusy.set(false)
            return
        }
        try {
            inferExec.execute {
                try {
                    job()
                } catch (e: Throwable) {
                    val msg = "Inference failed: ${e.message}"
                    ui.post { if (started) showError(msg) }
                } finally {
                    inferBusy.set(false)
                }
            }
        } catch (e: RejectedExecutionException) {
            inferBusy.set(false)
        }
    }

    /**
     * The window [tRec0, tRec0 + 4 s) as the 120 x 79 matrix. Inputs that are not used are left out.
     *
     * rescueGlove (v4 models that use the glove): the recorder's sync hangs every glove sample on
     * a camera frame, so a stalled or missing camera would blank the glove too. When that happened
     * (no frame in the window, or glove data on less than half of the steps) the glove columns are
     * taken from a second window built on the plain 30 Hz grid instead.
     */
    private fun buildWindow(
        tRec0: Double, useCam: Boolean, useGlove: Boolean, flexCal: FlexCalibration?, rescueGlove: Boolean,
    ): Built {
        var fr: List<SignWindow.Frame> = emptyList()
        var w = 1
        var h = 1
        var newestFrame: TestLog.FrameTiming? = null
        if (useCam) {
            synchronized(lock) {
                fr = frames.filter { it.t >= tRec0 - 0.1 && it.t <= tRec0 + SignWindow.DURATION_SEC + 0.1 }
                w = maxOf(imageW, 1)
                h = maxOf(imageH, 1)
                val tLast = fr.lastOrNull()?.t
                if (tLast != null) newestFrame = timings.lastOrNull { it.t == tLast }
            }
        }
        val gl = if (useGlove) glove.window(tRec0 - 0.1, tRec0 + SignWindow.DURATION_SEC + 0.1) else emptyList()
        val newestGlove = gl.maxByOrNull { it.t }
        val inWindow = fr.count { it.t - tRec0 >= 0 && it.t - tRec0 < SignWindow.DURATION_SEC }
        val win = when {
            // no camera (or not one frame of it): one hand-less step per grid point, as for a glove-only model
            !useCam || (rescueGlove && inWindow == 0) ->
                SignWindow.build(SignWindow.gridFrames(tRec0), gl, tRec0, w.toDouble(), h.toDouble(), flexCal)
            else -> {
                val frameWin = SignWindow.build(fr, gl, tRec0, w.toDouble(), h.toDouble(), flexCal)
                if (rescueGlove && flexCal != null && gl.isNotEmpty() && frameWin.gloveValidFrac < SignDecision.MIN_PRESENT_FRAC) {
                    val gridWin = SignWindow.build(SignWindow.gridFrames(tRec0), gl, tRec0, w.toDouble(), h.toDouble(), flexCal)
                    SignWindow.withGridGlove(frameWin, gridWin)
                } else {
                    frameWin
                }
            }
        }
        return Built(win, newestFrame, newestGlove?.t, newestGlove?.tArrival)
    }

    /** One window [tRec0, tRec0 + 4 s) -> features -> the model's answer (SignDecision). */
    private fun infer(
        m: SignModel, tRec0: Double, useCam: Boolean, useGlove: Boolean, flexCal: FlexCalibration?, fromTake: Boolean,
        blockCam: Boolean, blockGlove: Boolean,
    ): Outcome {
        val t0 = SystemClock.elapsedRealtimeNanos()
        val b = buildWindow(tRec0, useCam, useGlove, flexCal, rescueGlove = m.pipeline == "v4_fe" && useGlove)
        val tModel0 = SystemClock.elapsedRealtimeNanos()
        val res = decide(m, b.win.x, live = !fromTake, blockCam = blockCam, blockGlove = blockGlove)
        val t1 = SystemClock.elapsedRealtimeNanos()
        val timing = TestLog.InferTiming(t0 / 1e9, tModel0 / 1e9, t1 / 1e9, b.newestFrame, b.gloveT, b.gloveArrive)
        return Outcome(res, (t1 - t0) / 1e6, m, useCam, useGlove, fromTake, blockCam, blockGlove, null, timing)
    }

    /** The Compare take: one window with both inputs, answered by the three models. */
    private fun inferCompare(c: CompareSet, tRec0: Double, flexCal: FlexCalibration?, blockCam: Boolean, blockGlove: Boolean): Outcome {
        val t0 = SystemClock.elapsedRealtimeNanos()
        val b = buildWindow(tRec0, useCam = true, useGlove = true, flexCal = flexCal, rescueGlove = true)
        val tModel0 = SystemClock.elapsedRealtimeNanos()
        val rows = listOf("Vision only" to c.vision, "Glove only" to c.glove, "Fused" to c.fused).map { (name, m) ->
            CompareRow(name, m, decide(m, b.win.x, live = false, blockCam = blockCam, blockGlove = blockGlove))
        }
        val t1 = SystemClock.elapsedRealtimeNanos()
        val timing = TestLog.InferTiming(t0 / 1e9, tModel0 / 1e9, t1 / 1e9, b.newestFrame, b.gloveT, b.gloveArrive)
        return Outcome(rows.last().res, (t1 - t0) / 1e6, c.fused, true, true, true, blockCam, blockGlove, rows, timing)
    }

    /** The only place a model is run: SignDecision with the two test switches. */
    internal fun decide(
        m: SignModel, x: Array<DoubleArray>, live: Boolean,
        blockCam: Boolean = this.blockCam, blockGlove: Boolean = this.blockGlove,
    ): SignDecision.Result = SignDecision.decide(m, x, live, blockCamera = blockCam, blockGlove = blockGlove)

    // ------------------------------------------------------------------ timing log (tests PT-06 / PT-07)
    private fun startTestLog() {
        if (testLog != null) return
        val m = model
        val pkg = try {
            packageManager.getPackageInfo(packageName, 0)
        } catch (e: Exception) {
            null
        }
        val stored = AppSession.flexCal
        val meta = linkedMapOf<String, Any?>(
            "app_version_name" to pkg?.versionName,
            "app_version_code" to pkg?.let { PackageInfoCompat.getLongVersionCode(it) },
            "apk_installed_local" to pkg?.let {
                java.time.Instant.ofEpochMilli(it.lastUpdateTime).atZone(java.time.ZoneId.systemDefault())
                    .toLocalDateTime().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))
            },
            "device_manufacturer" to Build.MANUFACTURER,
            "device_model" to Build.MODEL,
            "android_release" to Build.VERSION.RELEASE,
            "android_sdk" to Build.VERSION.SDK_INT,
            "mediapipe_version" to BuildConfig.MEDIAPIPE_VERSION,
            "model_id" to m?.id,
            "model_title" to m?.title,
            "mode" to mode.name.lowercase(),
            "live_period_ms" to LIVE_PERIOD_MS,
            "camera_lens" to if (camera.lensFacing == androidx.camera.core.CameraSelector.LENS_FACING_FRONT) "front" else "back",
            "camera_fps_range" to camera.fpsRange?.toString(),
            "camera_timestamp_source" to camera.timestampSource,
            "glove_state" to glove.state,
            "glove_connected" to glove.connected,
            "glove_mtu" to glove.mtu,
            "glove_calibration" to glove.calibration,
            "flex_calibration_time" to stored?.time,
            "notes" to "render_ms ends at the first draw of the window after the result was set; the display " +
                "shows it about 1-2 screen refreshes later (not measured). glove_delay_above_min_ms is the glove " +
                "sample's delay above the smallest delay seen (clock mapping), not the absolute BLE latency: use " +
                "ble_rtt_* / 2 for that.",
        )
        val log = try {
            TestLog.start(this, meta)
        } catch (e: Exception) {
            Toast.makeText(this, "Cannot start the timing log: ${e.message}", Toast.LENGTH_LONG).show()
            switchTestLog.isChecked = false
            return
        }
        testLog = log
        predN = 0
        lastStatusT = 0.0
        if (glove.connected) log.putMetaLater("ble_rtt_start") { glove.measureRtt(30)?.let { JSONObject(it) } }
        if (!drawListenerAdded) {
            // the first draw after a result was put on screen = when it is rendered
            window.decorView.viewTreeObserver.addOnDrawListener {
                val p = pendingDraw ?: return@addOnDrawListener
                pendingDraw = null
                val tDrawn = GloveBle.nowSec()
                ui.post { writePrediction(p, tDrawn) }   // not inside the draw pass
            }
            drawListenerAdded = true
        }
        switchTestLog.text = "Log 0"
        Toast.makeText(this, "Timing log started: files/testlog/${log.dir.name}", Toast.LENGTH_SHORT).show()
    }

    private fun stopTestLog() {
        val log = testLog ?: return
        testLog = null
        pendingDraw?.let { writePrediction(it, null) }
        pendingDraw = null
        val end = if (glove.connected) mapOf<String, () -> Any?>("ble_rtt_end" to { glove.measureRtt(30)?.let { JSONObject(it) } })
        else emptyMap()
        log.close(end)
        if (!destroyed) {
            if (switchTestLog.isChecked) switchTestLog.isChecked = false
            switchTestLog.text = "Timing log"
            Toast.makeText(this, "Timing log saved ($predN results): Android/data/$packageName/files/testlog/${log.dir.name}",
                Toast.LENGTH_LONG).show()
        }
    }

    /** Main thread: a result was put on screen (shown) or dropped because the window was stale. */
    private fun logOutcome(o: Outcome, shown: Boolean) {
        val log = testLog ?: return
        if (o.timing == null) return
        pendingDraw?.let { writePrediction(it, null) }   // replaced before it was drawn
        pendingDraw = null
        val p = PendingDraw(log, ++predN, o, shown, GloveBle.nowSec())
        if (shown) pendingDraw = p else writePrediction(p, null)
    }

    private fun writePrediction(p: PendingDraw, tDrawn: Double?) {
        val o = p.out
        val ti = o.timing ?: return
        val pred = o.pred
        p.log.prediction(
            p.n, if (o.compare != null) "compare" else if (o.fromTake) "take" else "live",
            o.model.id, o.usedCam, o.usedGlove, p.shown,
            pred?.let { o.model.classes[it.top] } ?: "", pred?.let { it.probs[it.top] },
            o.res.handValidFrac, o.res.gloveValidFrac, ti, p.tUi, tDrawn,
        )
    }

    /** About once a second while the log runs: what the inputs are doing (PT-07). */
    private fun logStatus(m: SignModel, now: Double, inp: Inputs) {
        val log = testLog ?: return
        if (now - lastStatusT < 1.0) return
        lastStatusT = now
        log.status(listOf(
            m.id, mode.name.lowercase(), paused, inp.blocking == null && cal == null, inp.blocking ?: "",
            inp.fps, inp.handVisible, glove.connected, inp.gloveLive, inp.gloveHz,
            glove.nPackets, glove.nDropped, glove.nBad, glove.connectionId, inp.calValid,
        ))
        val label = "Log $predN"   // results logged so far
        if (switchTestLog.text.toString() != label) switchTestLog.text = label
    }

    // ------------------------------------------------------------------ glove calibration (main thread)
    private fun startCalibration() {
        if (cal != null || take != null) return
        val m = model ?: return
        if (!usesGlove(m)) return
        val last = glove.latest()
        if (!glove.connected || last == null || GloveBle.nowSec() - last.t > GLOVE_FRESH_SEC) {
            Toast.makeText(this, "The glove is not sending data yet", Toast.LENGTH_SHORT).show()
            return
        }
        epoch++
        clearResult()
        glove.sendCommand("CAL")   // open-hand pose = the glove's own zero, like the recorder's Cal
        // the shared routine (core FlexCalibrator): waits for the glove's zeroing pause, then
        // open hand (HOLD_SEC), then fist (HOLD_SEC)
        cal = CalState(FlexCalibrator(), glove.lastStatus)
    }

    private fun stepCalibration(inp: Inputs) {
        val c = cal ?: return
        setButton(Btn.CANCEL_CAL)
        val r = c.routine
        // a new STATUS since the CAL was sent (an old "CAL:DONE" must not end the wait early)
        val status = glove.lastStatus
        if (status != c.status0) r.onGloveStatus(status)
        when (r.tick(GloveBle.nowSec(), glove.connected, { glove.recent(it) }, glove.latest()?.t)) {
            FlexCalibrator.Phase.WAIT_ZERO -> {
                progress.visibility = View.VISIBLE
                progress.progress = 0
                setBanner(r.instruction)
            }
            FlexCalibrator.Phase.OPEN, FlexCalibrator.Phase.FIST -> {
                progress.visibility = View.VISIBLE
                progress.progress = (r.progress.coerceIn(0.0, 1.0) * 1000).toInt()
                // "Step 1 of 2: OPEN hand ..." / "Step 2 of 2: TIGHT FIST ...", then the time left
                setBanner(r.instruction + "\n" + String.format(Locale.US, "%.1f s", r.secondsLeft))
            }
            FlexCalibrator.Phase.DONE -> {
                cal = null
                progress.visibility = View.INVISIBLE
                val fc = r.result
                if (fc != null) {
                    AppSession.flexCal = AppSession.StoredCal(
                        fc, LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")),
                        glove.connectionId, glove.calibration,
                    )
                    Toast.makeText(this, "Glove calibrated", Toast.LENGTH_SHORT).show()
                    testLog?.event("calibration_done")
                }
                wasReady = false   // start a fresh window with the new calibration
            }
            FlexCalibrator.Phase.FAILED -> {
                cal = null
                progress.visibility = View.INVISIBLE
                if (r.aborted) {
                    // the glove disconnected or stopped sending: the old calibration is kept
                    AlertDialog.Builder(this).setTitle("Calibration stopped")
                        .setMessage(r.failureReason).setPositiveButton("OK", null).show()
                } else {
                    // the samples were not usable (FlexCalibration.fromSamples said why)
                    AppSession.flexCal = null
                    testLog?.event("calibration_failed", r.failureReason ?: "")
                    AlertDialog.Builder(this).setTitle("Calibration failed")
                        .setMessage(r.failureReason).setPositiveButton("OK", null).show()
                    wasReady = false
                }
            }
        }
    }

    // ------------------------------------------------------------------ main button
    private fun setButton(b: Btn) {
        if (b == button && btnAction.text.isNotEmpty()) return
        button = b
        btnAction.text = when (b) {
            Btn.NONE -> "No model"
            Btn.ALLOW_CAMERA -> "Allow camera"
            Btn.ALLOW_BLUETOOTH -> "Allow Bluetooth"
            Btn.CALIBRATE -> "Calibrate glove"
            Btn.CANCEL_CAL -> "Cancel calibration"
            Btn.WAIT -> "Waiting…"
            Btn.START_TAKE -> "Start take"
            Btn.CANCEL_TAKE -> "Cancel"
            Btn.PAUSE -> "Pause"
            Btn.RESUME -> "Resume"
        }
        btnAction.isEnabled = b != Btn.NONE && b != Btn.WAIT
    }

    private fun onAction() {
        when (button) {
            Btn.ALLOW_CAMERA -> permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
            Btn.ALLOW_BLUETOOTH -> permissionLauncher.launch(bluetoothPermissions().toTypedArray())
            Btn.CALIBRATE -> startCalibration()
            Btn.CANCEL_CAL -> {
                cal = null
                progress.visibility = View.INVISIBLE
            }
            Btn.START_TAKE -> {
                epoch++
                clearResult()
                take = TakeState(GloveBle.nowSec() + COUNTDOWN_SEC)
            }
            Btn.CANCEL_TAKE -> {
                take = null
                epoch++
                progress.visibility = View.INVISIBLE
            }
            Btn.PAUSE -> {
                paused = true
                testLog?.event("pause")
            }
            Btn.RESUME -> {
                paused = false
                lastLiveMs = 0L
                testLog?.event("resume")
            }
            Btn.NONE, Btn.WAIT -> Unit
        }
        if (started) tick()
    }

    // ------------------------------------------------------------------ what is shown
    private fun setBanner(text: String) {
        if (banner.text.toString() != text) banner.text = text
        gloveView.dimmed = text.isNotEmpty()   // keep the message readable over the bars
    }

    private fun clearResult() {
        showingResult = false
        resultLabel.text = "–"
        resultLabel.setTextColor(ContextCompat.getColor(this, R.color.app_text_secondary))
        resultConf.text = ""
        setHint("")
        resultDetail.text = ""
        resultTiming.text = ""
        setBasis("", BasisStyle.NONE)
        bars.setProbs(null)
        val names = listOf("Vision only", "Glove only", "Fused")
        for ((i, row) in cmpRows.withIndex()) setCompareRow(row, names[i], "–", "", 0.0, R.color.app_text_secondary, "")
    }

    /**
     * The "based on" banner under the sign: neutral when nothing was lost, the warning banner when
     * a sensor was lost, the error banner when there is no answer. resultBasis.tag = the style.
     */
    private fun setBasis(text: String, style: BasisStyle) {
        if (resultBasis.text.toString() != text) resultBasis.text = text
        val tag = style.name.lowercase(Locale.ROOT)
        if (resultBasis.tag != tag) {
            resultBasis.tag = tag
            when (style) {
                BasisStyle.WARN -> resultBasis.setBackgroundResource(R.drawable.app_banner_warn)
                BasisStyle.BAD -> resultBasis.setBackgroundResource(R.drawable.app_banner_bad)
                BasisStyle.NEUTRAL -> resultBasis.background = GradientDrawable().apply {
                    setColor(ContextCompat.getColor(this@InferenceActivity, R.color.app_track))
                    cornerRadius = resources.getDimension(R.dimen.app_radius_s)
                }
                BasisStyle.NONE -> resultBasis.background = null
            }
        }
        showBasisAndHint()
    }

    /** The line under the banner: a warning (warn colour), an error, or a plain explanation. */
    private fun setHint(text: String, colorRes: Int = R.color.app_text_secondary) {
        if (resultHint.text.toString() != text) resultHint.text = text
        resultHint.setTextColor(ContextCompat.getColor(this, colorRes))
        showBasisAndHint()
    }

    /**
     * One model: the banner and the hint keep their room even when empty, so the card (and the
     * picture above it) does not jump in Live mode. Compare: no banner (each row has its note),
     * and the hint only takes room when it says something.
     */
    private fun showBasisAndHint() {
        val cmp = mode == Mode.COMPARE
        resultBasis.visibility = when {
            cmp -> View.GONE
            resultBasis.text.isEmpty() -> View.INVISIBLE
            else -> View.VISIBLE
        }
        resultHint.visibility = if (cmp && resultHint.text.isEmpty()) View.GONE else View.VISIBLE
    }

    /** The result card says so whenever a test switch hides an input from the models. */
    private fun showBlockNote() {
        val text = when {
            blockCam && blockGlove -> "Test switches on: camera and glove blocked"
            blockCam -> "Test switch on: camera blocked"
            blockGlove -> "Test switch on: glove blocked"
            else -> ""
        }
        resultBlock.text = text
        resultBlock.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun showCollecting(frac: Double) {
        clearResult()
        val f = frac.coerceIn(0.0, 1.0)
        progress.visibility = View.VISIBLE
        progress.progress = (f * 1000).toInt()
        setHint(String.format(Locale.US, "Collecting the first 4 s… %.1f s", f * SignWindow.DURATION_SEC))
    }

    private fun showError(msg: String) {
        clearResult()
        showingResult = true
        setHint(msg, R.color.app_bad)
    }

    private fun pct(v: Double) = "${Math.round(v * 100)}%"

    /** "4 s" for a take, the model's own window for a live answer (2 s for the v4 models). */
    private fun spanText(m: SignModel, fromTake: Boolean): String =
        String.format(Locale.US, "%.0f s", (if (fromTake) m.takeLen else m.seqLen) / m.hz)

    /** Which inputs an answer rests on; usedCam / usedGlove = what the screen fed the model. */
    private fun basisText(used: SignDecision.Used, usedCam: Boolean, usedGlove: Boolean): String = when (used) {
        SignDecision.Used.BOTH -> "Based on: camera + glove"
        SignDecision.Used.CAMERA -> if (usedGlove) "Glove lost · answered from the camera" else "Based on: camera"
        SignDecision.Used.GLOVE -> if (usedCam) "Camera lost · answered from the glove" else "Based on: glove"
        SignDecision.Used.NONE -> "No answer"
    }

    private fun sensorLost(used: SignDecision.Used, usedCam: Boolean, usedGlove: Boolean): Boolean =
        (used == SignDecision.Used.CAMERA && usedGlove) || (used == SignDecision.Used.GLOVE && usedCam)

    /** Why a model gave no answer. */
    private fun noAnswerText(m: SignModel, r: SignDecision.Result, blockCam: Boolean, blockGlove: Boolean, span: String): String = when {
        blockCam && m.camera == SignModel.Need.REQUIRED -> "Block camera is on and this model needs the camera."
        blockGlove && m.glove == SignModel.Need.REQUIRED -> "Block glove is on and this model needs the glove."
        m.camera == SignModel.Need.REQUIRED && r.handValidFrac == 0.0 ->
            "No hand was tracked in these $span. Keep the signing hand inside the picture."
        m.glove == SignModel.Need.REQUIRED && r.gloveValidFrac == 0.0 -> "No calibrated glove data in these $span."
        m.camera == SignModel.Need.REQUIRED && r.handValidFrac < MIN_VALID_FRAC ->
            "Hand tracked in only ${pct(r.handValidFrac)} of the $span: no answer."
        m.glove == SignModel.Need.REQUIRED && r.gloveValidFrac < MIN_VALID_FRAC ->
            "Glove data in only ${pct(r.gloveValidFrac)} of the $span: no answer."
        m.robust -> "No camera and no glove data in these $span."
        else -> "No usable data in these $span."
    }

    /** "hand in 100% of the 4 s · glove in 100%" -> first letter in upper case. */
    private fun caption(parts: List<String>): String =
        parts.joinToString(" · ").replaceFirstChar { it.uppercase(Locale.ROOT) }

    internal fun showOutcome(o: Outcome) {
        if (!o.fromTake) progress.visibility = View.INVISIBLE
        val rows = o.compare
        if (rows != null) {
            showCompare(o, rows)
            return
        }
        val r = o.res
        val span = spanText(o.model, o.fromTake)
        // two short captions: how much data the window had | how long it took, live or take
        val detail = ArrayList<String>()
        if (o.usedCam) detail += "hand in ${pct(r.handValidFrac)} of the $span"
        if (o.usedGlove) detail += "glove in ${pct(r.gloveValidFrac)}"
        if (o.fromTake && r.windowsAnswered < r.windowsTotal) detail += "${r.windowsAnswered}/${r.windowsTotal} windows answered"
        val timing = String.format(Locale.US, "%.0f ms", o.ms) + " · " + (if (o.fromTake) "take" else "live")
        val p = r.pred
        if (p == null) {
            clearResult()
            showingResult = true
            setBasis("No answer", BasisStyle.BAD)
            setHint(noAnswerText(o.model, r, o.blockCam, o.blockGlove, span))
            resultDetail.text = caption(detail)
            resultTiming.text = timing
            return
        }
        showingResult = true
        val top = p.top
        val conf = p.probs[top]
        val sure = conf >= CONFIDENT
        // a robust model has no required input: one with little data was simply dropped (see "based on")
        val lowHand = o.model.camera == SignModel.Need.REQUIRED && r.handValidFrac < MIN_VALID_FRAC
        val lowGlove = o.model.glove == SignModel.Need.REQUIRED && r.gloveValidFrac < MIN_VALID_FRAC
        val trusted = sure && !lowHand && !lowGlove
        val headColor = ContextCompat.getColor(this, if (trusted) R.color.app_text else R.color.app_warn)
        resultLabel.text = o.model.classes[top]
        resultLabel.setTextColor(headColor)
        resultConf.text = pct(conf)
        resultConf.setTextColor(headColor)
        setBasis(basisText(r.used, o.usedCam, o.usedGlove),
            if (sensorLost(r.used, o.usedCam, o.usedGlove)) BasisStyle.WARN else BasisStyle.NEUTRAL)
        setHint(when {
            lowHand -> "Hand tracked in only ${pct(r.handValidFrac)} of the $span: do not trust this result."
            lowGlove -> "Glove data in only ${pct(r.gloveValidFrac)} of the $span: do not trust this result."
            !sure -> "Not sure (below ${pct(CONFIDENT)}). The model always answers one of its ${o.model.classes.size} signs."
            else -> ""
        }, R.color.app_warn)
        bars.setProbs(p.probs, top, trusted)
        resultDetail.text = caption(detail)
        resultTiming.text = timing
        if (o.fromTake) sentence.onSign(o.model.classes[top], trusted)
    }

    /** One row of the Compare table: model name, sign, percent, a thin confidence bar and a note under it. */
    private fun setCompareRow(
        row: View, name: String, sign: String, conf: String, bar: Double, colorRes: Int, note: String,
        noteColorRes: Int = R.color.app_text_secondary,
    ) {
        row.findViewById<TextView>(R.id.cmpName).text = name
        val s = row.findViewById<TextView>(R.id.cmpSign)
        s.text = sign
        s.setTextColor(ContextCompat.getColor(this, colorRes))
        row.findViewById<TextView>(R.id.cmpConf).text = conf
        row.findViewById<ProgressBar>(R.id.cmpBar).progress = (bar.coerceIn(0.0, 1.0) * 1000).toInt()
        val n = row.findViewById<TextView>(R.id.cmpNote)
        n.text = note
        n.setTextColor(ContextCompat.getColor(this, noteColorRes))
        row.contentDescription = listOf(name, sign, conf, note).filter { it.isNotEmpty() && it != "–" }.joinToString(", ")
    }

    /** The Compare take: the three models' answers about the same 4 s, the fused one last. */
    private fun showCompare(o: Outcome, rows: List<CompareRow>) {
        clearResult()
        showingResult = true
        for ((i, row) in rows.withIndex()) {
            if (i >= cmpRows.size) break
            val r = row.res
            val p = r.pred
            val fused = row.model.robust
            if (p == null) {
                val why = when {
                    o.blockCam && row.model.camera == SignModel.Need.REQUIRED -> "camera blocked"
                    o.blockGlove && row.model.glove == SignModel.Need.REQUIRED -> "glove blocked"
                    row.model.camera == SignModel.Need.REQUIRED -> "no hand tracked in the take"
                    row.model.glove == SignModel.Need.REQUIRED -> "no calibrated glove data in the take"
                    else -> "No camera and no glove data"
                }
                setCompareRow(cmpRows[i], row.name, "no answer", "", 0.0, R.color.app_text_secondary, why, R.color.app_bad)
                continue
            }
            val top = p.top
            val conf = p.probs[top]
            val sure = conf >= CONFIDENT
            val notes = ArrayList<String>()
            if (fused) notes += basisText(r.used, usedCam = true, usedGlove = true)
            if (!sure) notes += "not sure"
            if (r.windowsAnswered < r.windowsTotal) notes += "${r.windowsAnswered}/${r.windowsTotal} windows answered"
            val warn = !sure || (fused && sensorLost(r.used, usedCam = true, usedGlove = true))
            setCompareRow(cmpRows[i], row.name, row.model.classes[top], pct(conf), conf,
                if (sure) R.color.app_text else R.color.app_warn, notes.joinToString(" · "),
                if (warn) R.color.app_warn else R.color.app_text_secondary)
        }
        val r = o.res
        resultDetail.text = caption(listOf("hand in ${pct(r.handValidFrac)} of the 4 s", "glove in ${pct(r.gloveValidFrac)}"))
        resultTiming.text = String.format(Locale.US, "%.0f ms", o.ms) + " · compare"
        // the caption (signs -> sentence) follows the fused model
        val p = r.pred
        if (p != null) sentence.onSign(o.model.classes[p.top], p.probs[p.top] >= CONFIDENT)
    }

    /**
     * One status chip (layout/app_status_chip.xml): coloured dot + title, status below on up to
     * two lines. tappable: drawn as a button (ripple); what a tap does is set in onCreate.
     */
    private fun chip(v: View, level: SensorCheck.Level, title: String, status: String, tappable: Boolean = false) {
        val key = "$level|$title|$status|$tappable"
        if (v.tag == key) return
        v.tag = key
        Ui.bindChip(v, title, status, level)
        v.setBackgroundResource(if (tappable) R.drawable.app_card_click else R.drawable.app_card)
    }

    /** The glove's link state in a few words (the chip is narrow; the address is of no use there). */
    private fun gloveStateShort(): String {
        val st = glove.state
        return when {
            glove.connected -> "no data"
            st.startsWith("connecting") -> "connecting…"
            else -> st
        }
    }

    private fun showChips(inp: Inputs) {
        val ok = SensorCheck.Level.OK
        val warn = SensorCheck.Level.WARN
        val bad = SensorCheck.Level.BAD
        val idle = SensorCheck.Level.UNKNOWN
        // a chip without its permission is a button that asks for it (onCreate)
        val askCam = inp.useCam && !inp.camPermission
        val askBt = inp.useGlove && !inp.btPermission
        when {
            !inp.useCam -> chip(chipCamera, idle, "Camera", "off · not used")
            // robust model / Compare: a missing input does not stop anything, it is left out
            inp.permissive && !inp.camPermission -> chip(chipCamera, warn, "Camera", "no permission · ignored", askCam)
            inp.permissive && inp.camError.isNotEmpty() && !inp.camRunning -> chip(chipCamera, warn, "Camera", "error · ignored")
            !inp.camPermission -> chip(chipCamera, bad, "Camera", "no permission", askCam)
            !inp.camRunning -> chip(chipCamera, warn, "Camera", "starting…")
            inp.handVisible -> chip(chipCamera, ok, "Camera", String.format(Locale.US, "hand tracked · %.0f fps", inp.fps))
            else -> chip(chipCamera, warn, "Camera", "no hand in view")
        }
        when {
            // say when it is connected anyway, so "not used" is not read as "not connected"
            !inp.useGlove -> chip(chipGlove, idle, "Glove", if (inp.gloveLive) "connected · not used" else "not used")
            inp.permissive && !inp.btPermission -> chip(chipGlove, warn, "Glove", "no permission · ignored", askBt)
            !inp.btPermission -> chip(chipGlove, bad, "Glove", "no permission", askBt)
            inp.gloveLive -> chip(chipGlove, if (inp.gloveHz >= Quality.MIN_GLOVE_HZ) ok else warn,
                "Glove", String.format(Locale.US, "connected · %.0f Hz", inp.gloveHz))
            else -> chip(chipGlove, if (inp.permissive) warn else bad, "Glove", gloveStateShort())
        }
        when {
            !inp.useGlove -> chip(chipCal, idle, "Calibration", "not needed")
            cal != null -> chip(chipCal, warn, "Calibration", "in progress…", true)
            inp.calValid -> chip(chipCal, ok, "Calibration", "done · tap to redo", true)
            // not forced for a robust model / Compare: tap the chip to calibrate
            inp.permissive && inp.gloveLive -> chip(chipCal, warn, "Calibration", "not done · glove ignored", true)
            inp.permissive -> chip(chipCal, idle, "Calibration", "not done", true)
            else -> chip(chipCal, bad, "Calibration", "tap to calibrate", true)
        }
        chipCamera.isClickable = askCam
        chipGlove.isClickable = askBt
        chipCal.isClickable = inp.useGlove
    }

    private fun showGlovePanel(inp: Inputs) {
        val last = glove.latest()
        if (!inp.gloveLive || last == null) {
            gloveView.set(null, null)
            return
        }
        val v = last.values
        val fc = if (inp.calValid) AppSession.flexCal?.cal else null
        gloveView.set(fc?.normalize(v), DoubleArray(6) { v[5 + it] })
    }
}

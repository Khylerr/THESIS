package com.aisla.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.aisla.core.FlexCalibrator
import com.aisla.core.GloveFlags
import com.aisla.core.GloveSample
import com.aisla.core.HandPicker
import com.aisla.core.Quality
import com.aisla.core.SensorCheck
import com.aisla.core.Stats
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** What the camera and hand tracking are doing right now (numbers for SensorCheck.camera / handTracking). */
internal class ScCameraStats(
    val fps: Double,            // camera frames in the last second
    val visionMs: Double?,      // median hand tracking time per frame over the last second, null if no frame
    val frames: Int,            // frames in the last SensorCheckRunner.HAND_SEC seconds
    val handFrac: Double,       // share (0..1) of those frames with the gloved hand
    val error: String = "",     // camera / MediaPipe error text, "" if none
)

/**
 * Everything the Sensor check screen reads from the hardware: the clock, the glove link, the
 * glove samples and the camera numbers. The screen uses the real glove and camera; tests set
 * SensorCheckActivity.testSource to a fake one.
 */
internal interface SensorCheckSource {
    /** The clock the glove samples' `t` is on (GloveBle.nowSec()). */
    fun nowSec(): Double

    val bluetoothAllowed: Boolean
    val connected: Boolean

    /** A few words about the link when it is not connected ("scanning", "'AISL_Glove' not found ..."). */
    val gloveState: String

    /** GloveBle.connectionId: +1 on every (re)connect. */
    val connectionId: Int

    /** GloveBle.calibration: the glove's last "CAL:DONE ..." text. */
    val calibrationStatus: String

    /** GloveBle.lastStatus: the glove's last STATUS text of any kind. */
    val lastStatus: String
    val packets: Long
    val dropped: Long
    val bad: Long
    fun rateHz(): Double
    fun latest(): GloveSample?
    fun recent(spanSec: Double): List<GloveSample>
    fun sendCommand(cmd: String): Boolean

    /** Median PING -> PONG round trip in ms, null if it could not be measured. BLOCKS: never on the main thread. */
    fun measureRttMs(): Double?

    val cameraAllowed: Boolean
    fun camera(): ScCameraStats
}

/**
 * The order and timing of the sensor tests, without Android: a queue of timed steps. Call tick()
 * about every 100 ms. Each finished step puts a verdict into [results]; a step that cannot run
 * (glove not connected, no permission) or that loses the glove half-way gets an UNKNOWN verdict
 * with the reason and the queue goes on, so nothing is ever left waiting.
 *
 * source: the clock and the samples. linkVerdict / cameraVerdict: the live verdicts of the two
 * rows that need no user action (the screen owns them, because of the reply time and the
 * permissions).
 */
internal class SensorCheckRunner(
    private val source: () -> SensorCheckSource,
    private val linkVerdict: () -> SensorCheck.Verdict,
    private val cameraVerdict: () -> SensorCheck.Verdict,
) {
    enum class Kind(val durationSec: Double, val needsGlove: Boolean, val needsCamera: Boolean) {
        LINK(0.0, false, false),
        FLEX(FLEX_SEC, true, false),
        IMU_STILL(STILL_SEC, true, false),
        ACC_MOVE(MOVE_SEC, true, false),
        GYRO_MOVE(MOVE_SEC, true, false),
        CAMERA(0.0, false, true),
        HAND(HAND_SEC, false, true),
    }

    /** finger: 0..4 = F1..F5, only for Kind.FLEX. */
    class Step(val kind: Kind, val finger: Int = -1) {
        /** The row this step gives a verdict to; null for the shared "hold still" step. */
        val key: String?
            get() = when (kind) {
                Kind.LINK -> KEY_LINK
                Kind.FLEX -> fingerKey(finger)
                Kind.IMU_STILL -> null
                Kind.ACC_MOVE -> KEY_ACC
                Kind.GYRO_MOVE -> KEY_GYRO
                Kind.CAMERA -> KEY_CAMERA
                Kind.HAND -> KEY_HAND
            }
    }

    /** Verdicts of the tests done so far, by row key. */
    val results = LinkedHashMap<String, SensorCheck.Verdict>()

    /** The numbers of the last test of each finger (for the min / max markers); null = not tested. */
    val flex = arrayOfNulls<SensorCheck.FlexCheck>(5)
    private val wiring = arrayOfNulls<SensorCheck.Verdict>(5)
    var acc: SensorCheck.ImuCheck? = null
        private set
    var gyro: SensorCheck.ImuCheck? = null
        private set

    var current: Step? = null
        private set
    var runningAll = false
        private set
    var stepNumber = 0
        private set
    var stepCount = 0
        private set
    private var note = ""
    private val queue = ArrayDeque<Step>()
    private var begun = false
    private var tStart = 0.0
    private var still: List<GloveSample> = emptyList()

    val running: Boolean get() = current != null

    /** Starts the steps unless a test is running. all = the "Test everything" run. */
    fun start(steps: List<Step>, all: Boolean = false) {
        if (running || steps.isEmpty()) return
        queue.clear()
        queue.addAll(steps)
        runningAll = all
        note = ""
        still = emptyList()
        stepCount = steps.size
        stepNumber = 0
        next()
        tick()
    }

    /** Stops the running test. Verdicts of the steps that already finished are kept. */
    fun cancel() {
        if (!running) return
        queue.clear()
        current = null
        begun = false
        note = "Test cancelled. Earlier results are kept."
    }

    /** A sentence about why the last run stopped early ("" if it did not); cleared by this call. */
    fun takeNote(): String {
        val n = note
        note = ""
        return n
    }

    /** Progress of the current step, 0..1. */
    fun progress(): Double {
        val s = current ?: return 0.0
        if (!begun || s.kind.durationSec <= 0) return 0.0
        return ((source().nowSec() - tStart) / s.kind.durationSec).coerceIn(0.0, 1.0)
    }

    fun secondsLeft(): Double {
        val s = current ?: return 0.0
        if (!begun) return s.kind.durationSec
        return (s.kind.durationSec - (source().nowSec() - tStart)).coerceIn(0.0, s.kind.durationSec)
    }

    /** The verdict about two flex inputs sending the same signal, if any finger test found that. */
    fun wiringVerdict(): SensorCheck.Verdict? =
        wiring.firstOrNull { it != null && it.level == SensorCheck.Level.BAD }

    fun tick() {
        var guard = 0
        while (guard++ < 64) {
            val s = current ?: return
            val src = source()
            val now = src.nowSec()
            if (!begun) {
                val why = cannotRun(s, src)
                if (why != null) {
                    skip(s, notTested(why))
                    next()
                    continue
                }
                if (s.kind.durationSec <= 0) {
                    finish(s, src)
                    next()
                    continue
                }
                begun = true
                tStart = now
                return
            }
            if (s.kind.needsGlove && !src.connected) {
                val why = "The glove disconnected during this test. Reconnect it and test again."
                skip(s, SensorCheck.Verdict(SensorCheck.Level.UNKNOWN, "Stopped", why))
                note = "The glove disconnected during the test. Earlier results are kept."
                next()
                continue
            }
            if (now - tStart < s.kind.durationSec) return
            finish(s, src)
            next()
        }
    }

    private fun next() {
        current = queue.removeFirstOrNull()
        begun = false
        if (current != null) stepNumber++
    }

    private fun cannotRun(s: Step, src: SensorCheckSource): String? = when {
        (s.kind.needsGlove || s.kind == Kind.LINK) && !src.bluetoothAllowed -> "Bluetooth is not allowed for this app."
        s.kind.needsGlove && !src.connected -> "The glove is not connected (${src.gloveState})."
        s.kind.needsCamera && !src.cameraAllowed -> "The camera is not allowed for this app."
        else -> null
    }

    /** The step did not produce numbers: its row gets this verdict and loses its old numbers. */
    private fun skip(s: Step, v: SensorCheck.Verdict) {
        when (s.kind) {
            Kind.FLEX -> {
                flex[s.finger] = null
                wiring[s.finger] = null
            }
            Kind.IMU_STILL -> still = emptyList()
            Kind.ACC_MOVE -> acc = null
            Kind.GYRO_MOVE -> gyro = null
            else -> Unit
        }
        val key = s.key ?: return
        results[key] = v
    }

    private fun finish(s: Step, src: SensorCheckSource) {
        val span = s.kind.durationSec
        when (s.kind) {
            Kind.LINK -> results[KEY_LINK] = linkVerdict()
            Kind.FLEX -> {
                val all = SensorCheck.flexAll(src.recent(span))
                val check = all.fingers[s.finger]
                flex[s.finger] = check
                wiring[s.finger] = all.wiring
                results[fingerKey(s.finger)] = check.verdict
            }
            Kind.IMU_STILL -> still = src.recent(span)
            Kind.ACC_MOVE -> {
                val check = SensorCheck.accelerometer(still, src.recent(span), GloveFlags.parseMpuStatus(src.lastStatus))
                acc = check
                results[KEY_ACC] = check.verdict
            }
            Kind.GYRO_MOVE -> {
                val check = SensorCheck.gyroscope(still, src.recent(span), GloveFlags.parseMpuStatus(src.lastStatus))
                gyro = check
                results[KEY_GYRO] = check.verdict
            }
            Kind.CAMERA -> results[KEY_CAMERA] = cameraVerdict()
            Kind.HAND -> {
                val c = src.camera()
                results[KEY_HAND] = SensorCheck.handTracking(c.handFrac, c.frames)
            }
        }
    }

    companion object {
        const val FLEX_SEC = 3.0
        const val STILL_SEC = 3.0
        const val MOVE_SEC = 4.0
        const val HAND_SEC = 3.0

        const val KEY_LINK = "glove link"
        const val KEY_WIRING = "flex wiring"
        const val KEY_ACC = "accelerometer"
        const val KEY_GYRO = "gyroscope"
        const val KEY_CAMERA = "camera"
        const val KEY_HAND = "hand tracking"

        /** Which finger each flex channel is on, given by JP on 2026-12-01: F1 pinky, F2 ring, F3 index, F4 middle, F5 thumb. */
        val FINGER_NAMES = listOf("pinky", "ring", "index", "middle", "thumb")

        fun fingerKey(finger: Int): String = "F${finger + 1}"

        /** Every row, in the order of the screen, the summary and the shared text. */
        val KEYS: List<String> = listOf(KEY_LINK) + (0 until 5).map { fingerKey(it) } +
            listOf(KEY_WIRING, KEY_ACC, KEY_GYRO, KEY_CAMERA, KEY_HAND)

        fun notTested(why: String) = SensorCheck.Verdict(SensorCheck.Level.UNKNOWN, "Not tested", why)

        fun flexSteps(finger: Int): List<Step> = listOf(Step(Kind.FLEX, finger))
        fun accSteps(): List<Step> = listOf(Step(Kind.IMU_STILL), Step(Kind.ACC_MOVE))
        fun gyroSteps(): List<Step> = listOf(Step(Kind.IMU_STILL), Step(Kind.GYRO_MOVE))
        fun handSteps(): List<Step> = listOf(Step(Kind.HAND))

        /** "Test everything": the hand is held still once, for the accelerometer and the gyroscope. */
        fun allSteps(): List<Step> = listOf(Step(Kind.LINK)) + (0 until 5).map { Step(Kind.FLEX, it) } +
            listOf(Step(Kind.IMU_STILL), Step(Kind.ACC_MOVE), Step(Kind.GYRO_MOVE), Step(Kind.CAMERA), Step(Kind.HAND))

        /** The instruction of a step, one line. */
        fun prompt(s: Step): String = when (s.kind) {
            Kind.LINK -> "Checking the glove link"
            Kind.FLEX -> {
                val name = FINGER_NAMES[s.finger].uppercase(Locale.US)
                if (FINGER_NAMES[s.finger] == "thumb") "Now bend and straighten your $name (F${s.finger + 1})"
                else "Now bend and straighten your $name finger (F${s.finger + 1})"
            }
            Kind.IMU_STILL -> "Hold the hand still"
            Kind.ACC_MOVE -> "Tilt the hand in every direction"
            Kind.GYRO_MOVE -> "Rotate the wrist back and forth"
            Kind.CAMERA -> "Checking the camera"
            Kind.HAND -> "Show the gloved hand to the camera"
        }

        /** The small line under the instruction. */
        fun caption(s: Step): String {
            val sec = String.format(Locale.US, "%.0f s", s.kind.durationSec)
            return when (s.kind) {
                Kind.FLEX -> "Keep bending for $sec. Check that this finger's bar is the one that moves."
                Kind.IMU_STILL -> "Motion sensor, at rest · $sec"
                Kind.ACC_MOVE -> "Accelerometer · $sec"
                Kind.GYRO_MOVE -> "Gyroscope · $sec"
                Kind.HAND -> "Hand tracking · $sec"
                else -> ""
            }
        }
    }
}

/**
 * The live bar of one flex sensor: the raw value (ADC counts relative to the glove's zero) on a
 * track, with two markers at the lowest and highest value of the test. The scale only ever grows
 * (it covers everything seen so far, at least MIN_SPAN counts), so the bar does not jump around.
 */
class ScFlexBar @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.app_track) }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.app_bar) }
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.app_text) }
    private val radius = resources.getDimension(R.dimen.app_radius_xs)
    private val markWidth = 2 * resources.getDimension(R.dimen.app_stroke_width)
    private val rect = RectF()

    private var value: Double? = null
    private var lo: Double? = null
    private var hi: Double? = null
    private var seenMin = Double.NaN
    private var seenMax = Double.NaN

    /** value: the current reading (null = no data); lo / hi: the markers (null = no test yet). */
    fun set(value: Double?, lo: Double?, hi: Double?) {
        if (value == this.value && lo == this.lo && hi == this.hi) return
        this.value = value
        this.lo = lo
        this.hi = hi
        for (v in listOf(value, lo, hi)) {
            if (v == null || !v.isFinite()) continue
            if (seenMin.isNaN() || v < seenMin) seenMin = v
            if (seenMax.isNaN() || v > seenMax) seenMax = v
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= markWidth || h <= 0f) return
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, radius, radius, trackPaint)
        if (seenMin.isNaN() || seenMax.isNaN()) return
        val span0 = maxOf(seenMax - seenMin, MIN_SPAN)
        val mid = (seenMin + seenMax) / 2
        val span = span0 * 1.1                       // 5 % of room on both sides
        val left = mid - span / 2
        val v = value
        if (v != null && v.isFinite()) {
            rect.set(0f, 0f, maxOf(xOf(v, left, span, w), markWidth), h)
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
        }
        val a = lo
        val b = hi
        if (a != null && b != null && a.isFinite() && b.isFinite()) {
            for (m in doubleArrayOf(a, b)) {
                val x = xOf(m, left, span, w).coerceIn(markWidth / 2, w - markWidth / 2)
                canvas.drawRect(x - markWidth / 2, 0f, x + markWidth / 2, h, markPaint)
            }
        }
    }

    private fun xOf(v: Double, left: Double, span: Double, w: Float): Float =
        (((v - left) / span).coerceIn(0.0, 1.0) * w).toFloat()

    companion object {
        /** Smallest width of the scale, ADC counts: noise of a resting sensor must not fill the bar. */
        const val MIN_SPAN = 400.0
    }
}

/**
 * Sensor check screen: shows at a glance which sensor works and which does not (glove link,
 * flex F1..F5, accelerometer, gyroscope, camera, hand tracking) and calibrates the glove, as a
 * whole or one finger. The verdicts come from com.aisla.core.SensorCheck, the order and timing of
 * the tests from SensorCheckRunner, the calibration from FlexCalibrator.
 *
 * The glove part works without the camera and the camera part without the glove. The glove link
 * belongs to the whole app (AppSession): this screen starts it and never stops it.
 */
class SensorCheckActivity : AppCompatActivity() {

    companion object {
        const val TICK_MS = 100L
        const val FRESH_SEC = 0.5              // a glove sample older than this is not "now" (same rule as the recorder)
        const val KEEP_FRAMES_SEC = 5.0
        const val CAMERA_WARMUP_SEC = 3.0      // a slow first second is "starting", not "slow"
        const val RTT_PINGS = 20               // about 1.5 s, once per connection
        private const val HAND_MODE = "assume" // same as the recorder and the Inference screen
        private const val TIME_FORMAT = "yyyy-MM-dd'T'HH:mm:ss"
    }

    private open class Row(val root: View) {
        val dot: View = root.findViewById(R.id.scDot)
        val title: TextView = root.findViewById(R.id.scTitle)
        val status: TextView = root.findViewById(R.id.scStatus)
        val detail: TextView = root.findViewById(R.id.scDetail)
        val action: TextView = root.findViewById(R.id.scAction)
    }

    private class FingerRow(root: View) : Row(root) {
        val calibrate: TextView = root.findViewById(R.id.scCalibrate)
        val bar: ScFlexBar = root.findViewById(R.id.scBar)
        val numbers: TextView = root.findViewById(R.id.scNumbers)
        val note: TextView = root.findViewById(R.id.scNote)
    }

    private class ImuRow(root: View) : Row(root) {
        val axes: View = root.findViewById(R.id.scAxes)
        val axisDot: List<View> = listOf(R.id.scAxisDot0, R.id.scAxisDot1, R.id.scAxisDot2).map { root.findViewById<View>(it) }
        val axis: List<TextView> = listOf(R.id.scAxis0, R.id.scAxis1, R.id.scAxis2).map { root.findViewById<TextView>(it) }
    }

    private class FrameStat(val t: Double, val ms: Double, val hand: Boolean)

    // ---- views ----
    private lateinit var banner: View
    private lateinit var bannerText: TextView
    private lateinit var bannerCaption: TextView
    private lateinit var bannerProgress: ProgressBar
    private lateinit var bannerLeft: TextView
    private lateinit var summary: TextView
    private lateinit var messageView: TextView
    private lateinit var btnAll: TextView
    private lateinit var btnShare: TextView
    private lateinit var rowLink: Row
    private lateinit var fingerRows: List<FingerRow>
    private lateinit var wiringView: TextView
    private lateinit var mpuMissingView: TextView
    private lateinit var rowAcc: ImuRow
    private lateinit var rowGyro: ImuRow
    private lateinit var calStatus: TextView
    private lateinit var btnCalAll: TextView
    private lateinit var overlay: OverlayView
    private lateinit var stageText: TextView
    private lateinit var rowCamera: Row
    private lateinit var rowHand: Row

    // ---- hardware ----
    private lateinit var glove: GloveBle
    private lateinit var camera: CameraPipeline
    private var cfg: SharedConfig? = null
    @Volatile private var tracker: HandTracker? = null
    private var trackerStarting = false                      // main thread
    private val picker = HandPicker(HAND_MODE, "Right")      // camera thread only
    @Volatile private var cameraError = ""
    private val lock = Any()
    private val frameStats = ArrayDeque<FrameStat>()         // guarded by lock
    private var camStartT = 0.0                              // main thread

    /** The real glove and camera. */
    private val live = object : SensorCheckSource {
        override fun nowSec(): Double = GloveBle.nowSec()
        override val bluetoothAllowed: Boolean get() = hasBluetoothPermission()
        override val connected: Boolean get() = glove.connected
        override val gloveState: String
            get() = if (glove.lastError.isNotEmpty()) "${glove.state}: ${glove.lastError}" else glove.state
        override val connectionId: Int get() = glove.connectionId
        override val calibrationStatus: String get() = glove.calibration
        override val lastStatus: String get() = glove.lastStatus
        override val packets: Long get() = glove.nPackets
        override val dropped: Long get() = glove.nDropped.toLong()
        override val bad: Long get() = glove.nBad.toLong()
        override fun rateHz(): Double = glove.rateHz()
        override fun latest(): GloveSample? = glove.latest()
        override fun recent(spanSec: Double): List<GloveSample> = glove.recent(spanSec)
        override fun sendCommand(cmd: String): Boolean = glove.sendCommand(cmd)
        override fun measureRttMs(): Double? = (glove.measureRtt(RTT_PINGS)?.get("median_ms") as? Number)?.toDouble()
        override val cameraAllowed: Boolean get() = hasCameraPermission()

        override fun camera(): ScCameraStats {
            val now = GloveBle.nowSec()
            var n1 = 0
            var n3 = 0
            var hands = 0
            val ms = ArrayList<Double>()
            synchronized(lock) {
                for (f in frameStats) {
                    if (f.t >= now - SensorCheckRunner.HAND_SEC) {
                        n3++
                        if (f.hand) hands++
                    }
                    if (f.t >= now - 1.0) {
                        n1++
                        ms += f.ms
                    }
                }
            }
            val err = when {
                cameraError.isNotEmpty() -> cameraError
                n1 == 0 && this@SensorCheckActivity.camera.lastError.isNotEmpty() -> this@SensorCheckActivity.camera.lastError
                else -> ""
            }
            return ScCameraStats(
                n1.toDouble(), if (ms.isEmpty()) null else Stats.median(ms.toDoubleArray()),
                n3, if (n3 == 0) 0.0 else hands.toDouble() / n3, err,
            )
        }
    }

    /** Tests only: a fake glove and camera instead of the real hardware. */
    @VisibleForTesting internal var testSource: SensorCheckSource? = null
    private val src: SensorCheckSource get() = testSource ?: live

    // ---- state (main thread) ----
    private val ui = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor()     // the blocking reply-time measurement
    internal val runner = SensorCheckRunner({ src }, { linkVerdict() }, { cameraVerdict() })

    /** The running calibration (whole glove, or one finger), null if none. */
    internal var calibrator: FlexCalibrator? = null
        private set
    private var calBase: AppSession.StoredCal? = null        // single-finger mode: what it started from
    private var calStatusAtStart = ""
    private var started = false
    private var message = ""
    private var messageOk = false
    private var rttMs: Double? = null
    private var rttConn = -1                                 // connectionId the reply time belongs to
    private var rttBusy = false
    private var liveStep: SensorCheckRunner.Step? = null     // the flex step whose live min / max is tracked
    private var liveLo = Double.NaN
    private var liveHi = Double.NaN

    internal val busy: Boolean get() = runner.running || calibrator != null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
            if (res.values.any { !it }) {
                Toast.makeText(this, "Not allowed. You can allow it in Android Settings > Apps > AISL-A > Permissions.",
                    Toast.LENGTH_LONG).show()
            }
            if (started) {
                startInputs()
                tick()
            }
        }

    // ------------------------------------------------------------------ setup
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sensor_check)
        Ui.applySystemBarInsets(findViewById(R.id.scRoot))
        Ui.setUpTopBar(this, "Sensor check")

        banner = findViewById(R.id.scBanner)
        bannerText = findViewById(R.id.scBannerText)
        bannerCaption = findViewById(R.id.scBannerCaption)
        bannerProgress = findViewById(R.id.scBannerProgress)
        bannerLeft = findViewById(R.id.scBannerLeft)
        summary = findViewById(R.id.scSummary)
        messageView = findViewById(R.id.scMessage)
        btnAll = findViewById(R.id.scBtnAll)
        btnShare = findViewById(R.id.scBtnShare)
        rowLink = Row(findViewById(R.id.scRowLink))
        fingerRows = listOf(R.id.scF1, R.id.scF2, R.id.scF3, R.id.scF4, R.id.scF5).map { FingerRow(findViewById(it)) }
        wiringView = findViewById(R.id.scWiring)
        mpuMissingView = findViewById(R.id.scMpuMissing)
        rowAcc = ImuRow(findViewById(R.id.scRowAcc))
        rowGyro = ImuRow(findViewById(R.id.scRowGyro))
        calStatus = findViewById(R.id.scCalStatus)
        btnCalAll = findViewById(R.id.scBtnCalAll)
        overlay = findViewById(R.id.scOverlay)
        stageText = findViewById(R.id.scStageText)
        rowCamera = Row(findViewById(R.id.scRowCamera))
        rowHand = Row(findViewById(R.id.scRowHand))
        findViewById<View>(R.id.scStage).clipToOutline = true
        rowAcc.axes.visibility = View.VISIBLE
        rowGyro.axes.visibility = View.VISIBLE

        glove = AppSession.glove(this)
        camera = CameraPipeline(this, ::onFrame)
        cfg = try {
            SharedConfig.load(this)
        } catch (e: Exception) {
            cameraError = "Cannot read ${SharedConfig.ASSET}: ${e.message}"
            null
        }

        btnAll.setOnClickListener {
            if (busy) cancelAll() else startTest(SensorCheckRunner.allSteps(), all = true)
        }
        findViewById<View>(R.id.scBannerCancel).setOnClickListener { cancelAll() }
        btnShare.setOnClickListener { share() }
        rowLink.action.text = "Allow Bluetooth"
        rowLink.action.setOnClickListener { permissionLauncher.launch(bluetoothPermissions().toTypedArray()) }
        for ((i, row) in fingerRows.withIndex()) {
            row.action.setOnClickListener { startTest(SensorCheckRunner.flexSteps(i)) }
            row.calibrate.setOnClickListener { startFingerCalibration(i) }
            row.action.contentDescription = "Test F${i + 1}"
            row.calibrate.contentDescription = "Calibrate F${i + 1} alone"
        }
        rowAcc.action.setOnClickListener { startTest(SensorCheckRunner.accSteps()) }
        rowAcc.action.contentDescription = "Test the accelerometer"
        rowGyro.action.setOnClickListener { startTest(SensorCheckRunner.gyroSteps()) }
        rowGyro.action.contentDescription = "Test the gyroscope"
        btnCalAll.setOnClickListener { startGloveCalibration() }
        rowCamera.action.text = "Allow camera"
        rowCamera.action.setOnClickListener { permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA)) }
        rowHand.action.setOnClickListener { startTest(SensorCheckRunner.handSteps()) }
        rowHand.action.contentDescription = "Test hand tracking"
        render()
    }

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun bluetoothPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else listOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun hasBluetoothPermission() =
        bluetoothPermissions().all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

    /** Turns on what this screen is allowed to use. Each half works without the other. */
    private fun startInputs() {
        if (hasBluetoothPermission()) glove.start()   // shared with the other screens; no-op if running
        if (hasCameraPermission()) startCamera()
    }

    private fun startCamera() {
        val c = cfg ?: return
        if (tracker != null) {
            if (!camera.running) {
                camStartT = GloveBle.nowSec()
                camera.start()
            }
            return
        }
        if (trackerStarting) return
        trackerStarting = true
        camStartT = GloveBle.nowSec()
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
                    if (started && tracker != null && hasCameraPermission()) {
                        camStartT = GloveBle.nowSec()
                        camera.start()
                    }
                }
            }
        } catch (e: RejectedExecutionException) {
            trackerStarting = false
        }
    }

    override fun onStart() {
        super.onStart()
        started = true
        startInputs()
        ui.removeCallbacks(ticker)
        ui.post(ticker)
    }

    override fun onStop() {
        super.onStop()
        started = false
        ui.removeCallbacks(ticker)
        // leaving the screen in the middle of a test or a calibration: stop it cleanly, keep the results
        if (runner.running) {
            runner.cancel()
            runner.takeNote()
            say("The test was stopped because the screen was left. Earlier results are kept.", false)
        }
        if (calibrator != null) cancelCalibration("Calibration stopped because the screen was left.")
        camera.stop()
        synchronized(lock) { frameStats.clear() }
        // the glove stays connected: it belongs to the whole app (AppSession)
    }

    override fun onDestroy() {
        super.onDestroy()
        ui.removeCallbacks(ticker)
        try {
            camera.executor.execute {
                tracker?.close()
                tracker = null
            }
        } catch (_: RejectedExecutionException) {
        }
        camera.shutdown()
        bg.shutdown()
    }

    // ------------------------------------------------------------------ camera thread
    private fun onFrame(frame: CameraPipeline.Frame) {
        val trk = tracker ?: return
        val tSec = frame.tFrameNs / 1e9
        val t0 = SystemClock.elapsedRealtimeNanos()
        val hands = try {
            trk.process(frame.bitmap, tSec)
        } catch (e: Exception) {
            cameraError = "MediaPipe: ${e.message}"
            return
        }
        val ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6
        if (cameraError.isNotEmpty()) cameraError = ""   // a failed frame must not block for good
        val (g, _) = picker.pick(hands, tSec)
        synchronized(lock) {
            frameStats.addLast(FrameStat(tSec, ms, g != null))
            while (frameStats.first().t < tSec - KEEP_FRAMES_SEC) frameStats.removeFirst()
        }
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

    private fun tick() {
        runner.tick()
        val note = runner.takeNote()
        if (note.isNotEmpty()) say(note, false)
        stepCalibration()
        measureRttOnce()
        render()
    }

    /** The reply time of the link: measured once per connection, off the main thread. */
    private fun measureRttOnce() {
        val s = src
        if (!s.connected || rttBusy || rttConn == s.connectionId || calibrator != null) return
        rttBusy = true
        val id = s.connectionId
        try {
            bg.execute {
                val v = try {
                    s.measureRttMs()
                } catch (e: Exception) {
                    null
                }
                ui.post {
                    rttBusy = false
                    rttConn = id
                    rttMs = v
                }
            }
        } catch (e: RejectedExecutionException) {
            rttBusy = false
        }
    }

    // ------------------------------------------------------------------ verdicts of the live rows
    private fun linkVerdict(): SensorCheck.Verdict {
        val s = src
        if (!s.bluetoothAllowed) {
            return SensorCheck.Verdict(SensorCheck.Level.UNKNOWN, "No permission",
                "Bluetooth is not allowed for this app, so the glove cannot be reached.")
        }
        val rtt = if (rttConn == s.connectionId) rttMs else null
        val v = SensorCheck.link(s.connected, s.rateHz(), s.packets, s.dropped, s.bad, rtt)
        if (!s.connected) {
            return SensorCheck.Verdict(v.level, v.title,
                "The glove is not connected (${s.gloveState}). Switch it on and keep it near the phone.")
        }
        return v
    }

    private fun cameraVerdict(): SensorCheck.Verdict {
        val s = src
        if (!s.cameraAllowed) {
            return SensorCheck.Verdict(SensorCheck.Level.UNKNOWN, "No permission", "The camera is not allowed for this app.")
        }
        val c = s.camera()
        if (c.error.isNotEmpty() && !(c.fps > 0)) return SensorCheck.Verdict(SensorCheck.Level.BAD, "Camera error", c.error)
        if (testSource == null && c.fps < Quality.MIN_FPS && s.nowSec() - camStartT < CAMERA_WARMUP_SEC) {
            return SensorCheck.Verdict(SensorCheck.Level.UNKNOWN, "Starting", "The camera is starting.")
        }
        return SensorCheck.camera(c.fps, c.visionMs)
    }

    private fun fingerName(i: Int) = "F${i + 1} · ${SensorCheckRunner.FINGER_NAMES[i]}"

    /** What a row shows: the live verdict (link, camera), the last test's verdict, or "Not tested". */
    private fun rowVerdict(key: String): SensorCheck.Verdict = when (key) {
        SensorCheckRunner.KEY_LINK -> linkVerdict()
        SensorCheckRunner.KEY_CAMERA -> cameraVerdict()
        SensorCheckRunner.KEY_ACC -> runner.results[key] ?: SensorCheckRunner.notTested(
            "Press Test: hold the hand still (3 s), then tilt the hand in every direction (4 s).")
        SensorCheckRunner.KEY_GYRO -> runner.results[key] ?: SensorCheckRunner.notTested(
            "Press Test: hold the hand still (3 s), then rotate the wrist back and forth (4 s).")
        SensorCheckRunner.KEY_HAND -> runner.results[key] ?: SensorCheckRunner.notTested(
            "Press Test, then show the gloved hand to the camera (3 s).")
        else -> runner.results[key] ?: SensorCheckRunner.notTested("Press Test, then bend and straighten this finger for 3 s.")
    }

    /** The verdicts the summary line is made from: only what has been tested, in screen order. */
    private fun testedVerdicts(): LinkedHashMap<String, SensorCheck.Verdict> {
        val out = LinkedHashMap<String, SensorCheck.Verdict>()
        for (key in SensorCheckRunner.KEYS) {
            if (key == SensorCheckRunner.KEY_WIRING) {
                runner.wiringVerdict()?.let { out[key] = it }
            } else if (runner.results.containsKey(key)) {
                out[key] = rowVerdict(key)   // link and camera: as they are now
            }
        }
        return out
    }

    internal fun summaryText(): String = SensorCheck.summary(testedVerdicts())

    private fun calValid(): Boolean {
        val c = AppSession.flexCal ?: return false
        val s = src
        return c.connectionId == s.connectionId && c.gloveStatus == s.calibrationStatus   // = AppSession.flexCalValid(glove)
    }

    // ------------------------------------------------------------------ actions
    private fun say(text: String, ok: Boolean) {
        message = text
        messageOk = ok
    }

    private fun startTest(steps: List<SensorCheckRunner.Step>, all: Boolean = false) {
        if (busy) return
        message = ""
        runner.start(steps, all)
        if (started) tick() else render()
    }

    private fun cancelAll() {
        if (calibrator != null) cancelCalibration("Calibration cancelled.")
        if (runner.running) {
            runner.cancel()
            say(runner.takeNote(), false)
        }
        render()
    }

    private fun cancelCalibration(why: String) {
        val c = calibrator ?: return
        calibrator = null
        calBase = null
        say(if (c.finger == null) "$why The glove was zeroed again, so calibrate the whole glove before using it." else why, false)
    }

    /** Whole glove: "CAL" (the glove zeroes all five fingers and the motion sensor), then open hand and fist. */
    private fun startGloveCalibration() {
        if (busy) return
        val s = src
        if (!s.bluetoothAllowed) {
            say("Allow Bluetooth first: the glove cannot be reached without it.", false)
            render()
            return
        }
        val last = s.latest()
        if (!s.connected || last == null || s.nowSec() - last.t > FRESH_SEC) {
            say("The glove is not sending data yet (${s.gloveState}).", false)
            render()
            return
        }
        if (!s.sendCommand("CAL")) {
            say("The zero command could not be sent to the glove. Try again.", false)
            render()
            return
        }
        AppSession.flexCal = null        // the glove has a new zero: the old open / fist values no longer fit
        message = ""
        calBase = null
        calStatusAtStart = s.lastStatus
        calibrator = FlexCalibrator()
        if (started) tick() else render()
    }

    /** One finger: no zeroing, only this finger's straight / bent values are replaced. finger: 0..4. */
    private fun startFingerCalibration(finger: Int) {
        if (busy) return
        val stored = AppSession.flexCal
        if (stored == null || !calValid()) {
            say("Calibrate the whole glove first.", false)
            render()
            return
        }
        message = ""
        calBase = stored
        calStatusAtStart = src.lastStatus
        calibrator = FlexCalibrator(finger = finger, base = stored.cal)
        if (started) tick() else render()
    }

    private fun stepCalibration() {
        val c = calibrator ?: return
        val s = src
        // only a status that arrived after the start can be this calibration's "CAL:DONE"
        if (s.lastStatus != calStatusAtStart) c.onGloveStatus(s.lastStatus)
        c.tick(s.nowSec(), s.connected, { span -> s.recent(span) }, s.latest()?.t)
        if (!c.finished) return
        calibrator = null
        val base = calBase
        calBase = null
        val result = c.result
        val finger = c.finger
        if (c.phase != FlexCalibrator.Phase.DONE || result == null) {
            val zeroed = if (finger == null) " The glove was zeroed again, so calibrate the whole glove before using it." else ""
            say("Calibration stopped: ${(c.failureReason ?: "unknown reason").trimEnd('.')}.$zeroed", false)
            return
        }
        val time = LocalDateTime.now().format(DateTimeFormatter.ofPattern(TIME_FORMAT))
        if (finger == null) {
            // as InferenceActivity stores it: tied to this connection and to the glove's own zero
            AppSession.flexCal = AppSession.StoredCal(result, time, s.connectionId, s.calibrationStatus)
            say("Glove calibrated.", true)
        } else if (base != null && AppSession.flexCal === base && calValid()) {
            // same connection and same zero as the calibration it was built on
            AppSession.flexCal = AppSession.StoredCal(result, time, base.connectionId, base.gloveStatus)
            say("F${finger + 1} calibrated. The other fingers were not changed.", true)
        } else {
            say("The glove reconnected or was zeroed during the calibration, so F${finger + 1} was not saved. " +
                "Calibrate the whole glove again.", false)
        }
    }

    // ------------------------------------------------------------------ share
    /** Plain text of the whole screen: date, phone, glove, summary, one line per sensor. */
    internal fun shareText(): String {
        val s = src
        val sb = StringBuilder()
        sb.append("AISL-A sensor check\n")
        sb.append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))).append('\n')
        sb.append("Phone: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})\n")
        val stored = AppSession.flexCal
        val calText = when {
            stored == null -> "not calibrated"
            calValid() -> "calibrated at ${stored.time}"
            else -> "calibration no longer valid"
        }
        sb.append("Glove: ")
        sb.append(if (s.connected) String.format(Locale.US, "connected, %.0f Hz", s.rateHz()) else "not connected (${s.gloveState})")
        if (s.lastStatus.isNotEmpty()) sb.append(", last status \"${s.lastStatus}\"")
        sb.append(", ").append(calText).append('\n')
        sb.append("Summary: ").append(summaryText()).append('\n')
        sb.append("Fingers: F1 pinky, F2 ring, F3 index, F4 middle, F5 thumb\n\n")
        for (key in SensorCheckRunner.KEYS) {
            val v = if (key == SensorCheckRunner.KEY_WIRING) (runner.wiringVerdict() ?: continue) else rowVerdict(key)
            val i = (0 until 5).firstOrNull { SensorCheckRunner.fingerKey(it) == key }
            val name = if (i != null) "F${i + 1} (${SensorCheckRunner.FINGER_NAMES[i]})" else key.replaceFirstChar { it.uppercase(Locale.US) }
            sb.append("[${v.level}] $name: ${v.title}. ${v.detail}\n")
        }
        return sb.toString().trimEnd()
    }

    private fun share() {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "AISL-A sensor check")
            .putExtra(Intent.EXTRA_TEXT, shareText())
        try {
            startActivity(Intent.createChooser(send, "Share result"))
        } catch (e: ActivityNotFoundException) {
            say("No app on this phone can share text.", false)
            render()
        }
    }

    // ------------------------------------------------------------------ what is shown
    private fun TextView.put(t: CharSequence) {
        if (text.toString() != t.toString()) text = t
    }

    private fun View.show(on: Boolean) {
        val v = if (on) View.VISIBLE else View.GONE
        if (visibility != v) visibility = v
    }

    private fun View.enable(on: Boolean) {
        if (isEnabled != on) isEnabled = on
    }

    private fun tint(dot: View, level: SensorCheck.Level) {
        if (dot.tag == level) return
        dot.tag = level
        dot.backgroundTintList = ColorStateList.valueOf(Ui.levelColor(this, level))
    }

    /** Dot + words: the status is never shown by colour alone. */
    private fun bind(row: Row, name: String, v: SensorCheck.Verdict, detail: String = v.detail) {
        row.title.put(name)
        row.status.put(v.title)
        row.detail.put(detail)
        if (row.status.tag != v.level) {
            row.status.tag = v.level
            row.status.setTextColor(Ui.levelColor(this, v.level))
        }
        tint(row.dot, v.level)
    }

    private fun num(v: Double, decimals: Int = 0) = String.format(Locale.US, "%.${decimals}f", v)

    private fun render() {
        val s = src
        val now = s.nowSec()
        val isBusy = busy
        val latest = s.latest()?.takeIf { s.connected && now - it.t <= FRESH_SEC }
        val calOk = calValid()
        val cur = runner.current
        val cal = calibrator

        // ---- instruction banner
        when {
            cal != null -> {
                banner.show(true)
                bannerText.put(cal.instruction)
                bannerCaption.put(
                    if (cal.finger == null) "Zeroing resets all five fingers and the motion sensor together."
                    else "Only F${cal.finger!! + 1} changes. The other fingers keep their calibration.")
                val holding = cal.phase == FlexCalibrator.Phase.OPEN || cal.phase == FlexCalibrator.Phase.FIST
                bannerProgress.progress = ((if (holding) cal.overallProgress else cal.progress) * 1000).toInt()
                bannerLeft.put(if (holding) num(cal.secondsLeft, 1) + " s" else "")
            }
            cur != null -> {
                banner.show(true)
                bannerText.put(SensorCheckRunner.prompt(cur))
                val step = if (runner.runningAll) "Step ${runner.stepNumber} of ${runner.stepCount}" else ""
                bannerCaption.put(listOf(step, SensorCheckRunner.caption(cur)).filter { it.isNotEmpty() }.joinToString(" · "))
                bannerProgress.progress = (runner.progress() * 1000).toInt()
                bannerLeft.put(num(runner.secondsLeft(), 1) + " s")
            }
            else -> banner.show(false)
        }

        // ---- summary card
        summary.put(summaryText())
        btnAll.put(if (isBusy) "Cancel" else "Test everything")
        messageView.show(message.isNotEmpty())
        if (message.isNotEmpty()) {
            messageView.put(message)
            if (messageView.tag != messageOk) {
                messageView.tag = messageOk
                messageView.setBackgroundResource(if (messageOk) R.drawable.app_banner_ok else R.drawable.app_banner_warn)
                val p = resources.getDimensionPixelSize(R.dimen.app_space_m)
                messageView.setPadding(p, p, p, p)
            }
        }

        // ---- glove link
        bind(rowLink, "Glove link", rowVerdict(SensorCheckRunner.KEY_LINK))
        rowLink.action.show(!s.bluetoothAllowed)

        // ---- flex sensors
        if (cur !== liveStep) {
            liveStep = cur
            liveLo = Double.NaN
            liveHi = Double.NaN
        }
        if (cur != null && cur.kind == SensorCheckRunner.Kind.FLEX && latest != null) {
            val v = latest.values[cur.finger]
            if (v.isFinite()) {
                liveLo = if (liveLo.isNaN()) v else minOf(liveLo, v)
                liveHi = if (liveHi.isNaN()) v else maxOf(liveHi, v)
            }
        }
        for ((i, row) in fingerRows.withIndex()) {
            bind(row, fingerName(i), rowVerdict(SensorCheckRunner.fingerKey(i)))
            val value = latest?.values?.getOrNull(i)?.takeIf { it.isFinite() }
            val testing = cur != null && cur.kind == SensorCheckRunner.Kind.FLEX && cur.finger == i
            val st = runner.flex[i]?.stats?.takeIf { it.n > 0 }
            val lo = if (testing) liveLo.takeIf { !it.isNaN() } else st?.min
            val hi = if (testing) liveHi.takeIf { !it.isNaN() } else st?.max
            row.bar.set(value, lo, hi)
            val text = "now " + (value?.let { num(it) } ?: "–") +
                (if (lo != null && hi != null) "   test ${num(lo)} to ${num(hi)} (range ${num(hi - lo)})" else "   not tested")
            row.numbers.put(text)
            if (row.bar.contentDescription?.toString() != text) row.bar.contentDescription = text
            row.action.enable(!isBusy)
            row.calibrate.enable(!isBusy && calOk)
            row.note.show(!calOk)
        }
        val wiring = runner.wiringVerdict()
        wiringView.show(wiring != null)
        if (wiring != null) wiringView.put("${wiring.title}: ${wiring.detail}")

        // ---- motion sensor
        val mpuStatus = GloveFlags.parseMpuStatus(s.lastStatus)
        val missing = when {
            runner.acc?.mpuMissing == true -> runner.acc?.verdict?.detail
            runner.gyro?.mpuMissing == true -> runner.gyro?.verdict?.detail
            s.connected -> SensorCheck.mpuMissingReason(s.recent(1.0), mpuStatus)
            else -> null
        }
        mpuMissingView.show(missing != null)
        if (missing != null) {
            mpuMissingView.put("MPU missing\n$missing Check the motion sensor's wiring, then restart the glove.")
        }
        renderImu(rowAcc, "Accelerometer (m/s²)", SensorCheckRunner.KEY_ACC, runner.acc, 5, 2, latest, isBusy)
        renderImu(rowGyro, "Gyroscope (rad/s)", SensorCheckRunner.KEY_GYRO, runner.gyro, 8, 3, latest, isBusy)

        // ---- calibration
        val stored = AppSession.flexCal
        calStatus.put(when {
            cal != null -> "Calibration: in progress"
            stored == null -> "Calibration: not done yet"
            calOk -> "Calibration: done at ${stored.time.replace('T', ' ')}"
            else -> "Calibration no longer valid: the glove reconnected or was zeroed again. Calibrate the whole glove again."
        })
        btnCalAll.enable(!isBusy)

        // ---- camera
        val camAllowed = s.cameraAllowed
        val stats = if (camAllowed) s.camera() else null
        bind(rowCamera, "Camera", rowVerdict(SensorCheckRunner.KEY_CAMERA))
        rowCamera.action.show(!camAllowed)
        val handVerdict = rowVerdict(SensorCheckRunner.KEY_HAND)
        val nowLine = if (stats != null && stats.frames > 0) {
            "\nNow: hand in ${Math.round(stats.handFrac * 100)} % of the last ${stats.frames} frames."
        } else ""
        bind(rowHand, "Hand tracking", handVerdict, handVerdict.detail + nowLine)
        rowHand.action.enable(!isBusy)
        stageText.put(when {
            !camAllowed -> "The camera is not allowed"
            stats == null -> ""
            stats.error.isNotEmpty() && !(stats.fps > 0) -> stats.error
            stats.frames == 0 -> "Starting the camera…"
            else -> ""
        })
    }

    private fun renderImu(
        row: ImuRow, name: String, key: String, check: SensorCheck.ImuCheck?, col0: Int, decimals: Int,
        latest: GloveSample?, isBusy: Boolean,
    ) {
        bind(row, name, rowVerdict(key))
        for (a in 0 until 3) {
            val value = latest?.values?.getOrNull(col0 + a)?.takeIf { it.isFinite() }
            val text = SensorCheck.AXES[a] + " " + (value?.let { String.format(Locale.US, "%+.${decimals}f", it) } ?: "–")
            row.axis[a].put(text)
            val level = check?.axes?.getOrNull(a)?.verdict?.level ?: SensorCheck.Level.UNKNOWN
            tint(row.axisDot[a], level)
            val words = check?.axes?.getOrNull(a)?.verdict?.title ?: "not tested"
            val cd = "${SensorCheck.AXES[a]}: $words"
            if (row.axis[a].contentDescription?.toString() != cd) row.axis[a].contentDescription = cd
        }
        row.action.enable(!isBusy)
    }
}

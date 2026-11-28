package com.aisla.app

import android.content.Context
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Timing log for the adviser's tests PT-06 (end-to-end latency with breakdown) and PT-07
 * (5-minute continuous run, frame drops). Turned on with the "Timing log" switch on the
 * Inference screen. Analysed on the PC with tests/tools/app_timing_stats.py.
 *
 * Folder: Android/data/com.aisla.app/files/testlog/<yyyyMMdd_HHmmss>/
 *   frames.csv       one row per camera frame MediaPipe processed
 *   predictions.csv  one row per model result (live or 4 s take), with every timing point
 *   status.csv       one row about every second: inputs, glove counters, what blocks the screen
 *   events.csv       log start/stop, model/mode changes, pause, app to background, ...
 *   meta.json        phone, app version, model, camera, glove, BLE round trip at start/stop;
 *                    "closed": true only after a normal stop (missing = crash or kill)
 *
 * Every time is on SystemClock.elapsedRealtimeNanos in seconds, the clock the camera frames and
 * the mapped glove samples already use. Rows are written and flushed on one background thread,
 * so the camera / main threads never wait for the disk and a crash loses at most the queue.
 * Writes nothing that the recorder or the models use.
 */
class TestLog private constructor(val dir: File) {

    private val exec: ExecutorService = Executors.newSingleThreadExecutor()
    private val out = HashMap<String, BufferedWriter>()       // exec thread only
    private val meta = JSONObject()                            // exec thread only
    @Volatile var closed = false
        private set

    /** Newest camera frame used in a window: when it was exposed, reached the app, and MediaPipe finished. */
    class FrameTiming(
        val t: Double, val tArrive: Double, val tDone: Double,
        val convertMs: Double, val mediapipeMs: Double, val hand: Boolean, val fallback: Boolean,
    )

    /** Timing points of one inference, taken on the inference thread. */
    class InferTiming(
        val tStart: Double, val tModelStart: Double, val tEnd: Double,
        val frame: FrameTiming?,           // newest frame in the window (camera models)
        val gloveT: Double?,               // newest glove sample in the window, mapped device time
        val gloveArrive: Double?,          // ... and when the phone received it
    )

    private fun submit(job: () -> Unit) {
        try {
            exec.execute {
                try {
                    job()
                } catch (e: Exception) {
                    android.util.Log.w(TAG, "test log write failed", e)
                }
            }
        } catch (_: RejectedExecutionException) {
        }
    }

    private fun write(file: String, cells: List<Any?>) {
        if (closed) return
        val line = cells.joinToString(",") { cell(it) }
        submit {
            val w = out[file] ?: return@submit
            w.write(line)
            w.newLine()
            w.flush()
        }
    }

    fun event(name: String, detail: String = "") = write("events", listOf(GloveBle.nowSec(), name, detail))

    fun frame(f: FrameTiming) = write("frames", listOf(
        f.t, f.tArrive, f.tDone, f.convertMs, f.mediapipeMs,
        (f.tDone - f.tArrive) * 1000, (f.tDone - f.t) * 1000, if (f.hand) 1 else 0, if (f.fallback) 1 else 0,
    ))

    /**
     * One model result. tUi = after the result was put on screen (main thread); tDrawn = the
     * first draw of the window after that (null: not shown, or replaced before a draw).
     */
    fun prediction(
        n: Int, mode: String, modelId: String, usedCam: Boolean, usedGlove: Boolean, shown: Boolean,
        label: String, conf: Double?, handFrac: Double, gloveFrac: Double,
        ti: InferTiming, tUi: Double, tDrawn: Double?,
    ) {
        val f = ti.frame
        // the newest input the result depends on: the camera frame if the camera is used, else the glove sample
        val tCapture = if (usedCam) f?.t else ti.gloveT
        val tReady = if (usedCam) f?.tDone else ti.gloveArrive
        fun ms(a: Double?, b: Double?) = if (a == null || b == null) null else (b - a) * 1000
        write("predictions", listOf(
            n, mode, modelId, if (usedCam) 1 else 0, if (usedGlove) 1 else 0, if (shown) 1 else 0,
            label, conf, handFrac, gloveFrac,
            f?.t, f?.tArrive, f?.tDone, ti.gloveT, ti.gloveArrive,
            ti.tStart, ti.tModelStart, ti.tEnd, tUi, tDrawn,
            ms(f?.t, f?.tArrive),                 // capture_to_analyzer_ms
            ms(f?.tArrive, f?.tDone),             // vision_ms (convert + MediaPipe)
            ms(ti.gloveT, ti.gloveArrive),        // glove_delay_above_min_ms
            ms(tReady, ti.tStart),                // wait_ms (until the next live tick picks it up)
            ms(ti.tStart, ti.tModelStart),        // build_ms (sync + normalize the 4 s window)
            ms(ti.tModelStart, ti.tEnd),          // model_ms
            ms(ti.tStart, ti.tEnd),               // inference_ms (build + model)
            ms(ti.tEnd, tDrawn),                  // render_ms
            ms(tCapture, tDrawn),                 // total_ms
        ))
    }

    fun status(cells: List<Any?>) = write("status", listOf<Any?>(GloveBle.nowSec()) + cells)

    fun putMeta(key: String, value: Any?) = submit { meta.put(key, value ?: JSONObject.NULL); saveMeta() }

    /** Runs [job] on the log thread (e.g. a blocking BLE round-trip test) and stores its result. */
    fun putMetaLater(key: String, job: () -> Any?) = submit { meta.put(key, job() ?: JSONObject.NULL); saveMeta() }

    /** Write to a temp file, then rename: meta.json is never seen half-written (crash, or a reader). */
    private fun saveMeta() {
        val tmp = File(dir, "meta.json.tmp")
        tmp.writeText(meta.toString(2))
        if (!tmp.renameTo(File(dir, "meta.json"))) File(dir, "meta.json").writeText(meta.toString(2))
    }

    /** Stops the log; [finalMeta] runs on the log thread first (may block, e.g. RTT). */
    fun close(finalMeta: Map<String, () -> Any?> = emptyMap()) {
        if (closed) return
        event("log_stop")
        closed = true
        submit {
            for ((k, job) in finalMeta) meta.put(k, job() ?: JSONObject.NULL)
            meta.put("ended_local", nowLocal())
            meta.put("closed", true)
            saveMeta()
            for (w in out.values) w.close()
            out.clear()
        }
        exec.shutdown()
    }

    companion object {
        private const val TAG = "TestLog"
        const val VERSION = "testlog 1 (2026-11-28)"

        val COLUMNS = linkedMapOf(
            "frames" to listOf("t_frame_s", "t_arrive_s", "t_done_s", "convert_ms", "mediapipe_ms",
                "vision_ms", "capture_to_done_ms", "hand", "timestamp_fallback"),
            "predictions" to listOf("n", "mode", "model", "used_cam", "used_glove", "shown",
                "label", "conf", "hand_valid_frac", "glove_valid_frac",
                "t_frame_s", "t_frame_arrive_s", "t_frame_done_s", "t_glove_s", "t_glove_arrive_s",
                "t_infer_start_s", "t_model_start_s", "t_infer_end_s", "t_ui_s", "t_drawn_s",
                "capture_to_analyzer_ms", "vision_ms", "glove_delay_above_min_ms", "wait_ms",
                "build_ms", "model_ms", "inference_ms", "render_ms", "total_ms"),
            "status" to listOf("t_s", "model", "mode", "paused", "ready", "blocking",
                "cam_fps_1s", "hand_visible", "glove_connected", "glove_live", "glove_hz_1s",
                "glove_packets", "glove_dropped", "glove_bad", "glove_connection_id", "cal_valid"),
            "events" to listOf("t_s", "event", "detail"),
        )

        fun nowLocal(): String = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))

        /** CSV cell: doubles with 6 decimals (µs for times in s), empty for null/NaN, text quoted if needed. */
        fun cell(v: Any?): String = when (v) {
            null -> ""
            is Double -> if (v.isNaN()) "" else String.format(Locale.US, "%.6f", v)
            is Float -> cell(v.toDouble())
            is Boolean -> if (v) "1" else "0"
            else -> {
                val s = v.toString().replace("\n", " ")
                if (s.contains(',') || s.contains('"')) "\"" + s.replace("\"", "\"\"") + "\"" else s
            }
        }

        /** Creates the folder and the CSV headers, writes meta.json. Throws if storage is unusable. */
        fun start(context: Context, startMeta: Map<String, Any?>): TestLog {
            val root = context.getExternalFilesDir(null) ?: context.filesDir
            val name = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
            val dir = File(File(root, "testlog"), name)
            check(dir.mkdirs() || dir.isDirectory) { "cannot create $dir" }
            val log = TestLog(dir)
            for ((file, cols) in COLUMNS) {
                val w = File(dir, "$file.csv").bufferedWriter()
                w.write(cols.joinToString(","))
                w.newLine()
                w.flush()
                log.out[file] = w            // safe: exec has not started any job yet
            }
            log.meta.put("log_version", VERSION)
            log.meta.put("started_local", nowLocal())
            log.meta.put("started_clock_s", GloveBle.nowSec())
            log.meta.put("clock", "SystemClock.elapsedRealtimeNanos (seconds)")
            log.meta.put("closed", false)
            for ((k, v) in startMeta) log.meta.put(k, v ?: JSONObject.NULL)
            log.saveMeta()
            log.event("log_start", dir.name)
            return log
        }
    }
}

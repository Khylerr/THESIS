package com.aisla.app

import android.app.Application
import android.os.Looper
import androidx.appcompat.widget.SwitchCompat
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

/** The timing log for tests PT-06 / PT-07: file layout, derived times, start/stop from the screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TestLogTest {

    private fun waitClosed(dir: File) {
        val meta = File(dir, "meta.json")
        val end = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < end) {
            val ok = try {
                meta.exists() && JSONObject(meta.readText()).optBoolean("closed")
            } catch (e: org.json.JSONException) {
                false   // caught between two writes (Windows rename is not atomic over an open reader)
            }
            if (ok) return
            Thread.sleep(20)
        }
        throw AssertionError("log not closed: ${meta.readText()}")
    }

    /** CSV rows as maps (no quoted commas in these test rows). */
    private fun rows(f: File): List<Map<String, String>> {
        val lines = f.readLines()
        val head = lines[0].split(",")
        return lines.drop(1).map { line ->
            val cells = line.split(",")
            assertEquals("column count in ${f.name}: $line", head.size, cells.size)
            head.zip(cells).toMap()
        }
    }

    @Test
    fun writesEveryFileWithDerivedTimes() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val log = TestLog.start(ctx, mapOf("model_id" to "test"))
        val frame = TestLog.FrameTiming(100.0, 100.120, 100.160, 5.0, 35.0, hand = true, fallback = false)
        log.frame(frame)
        val ti = TestLog.InferTiming(100.300, 100.310, 100.330, frame, gloveT = 100.250, gloveArrive = 100.262)
        log.prediction(1, "live", "test", usedCam = true, usedGlove = true, shown = true, label = "B", conf = 0.9,
            handFrac = 1.0, gloveFrac = 1.0, ti = ti, tUi = 100.340, tDrawn = 100.350)
        log.prediction(2, "live", "test", usedCam = false, usedGlove = true, shown = false, label = "", conf = null,
            handFrac = 0.0, gloveFrac = 1.0, ti = TestLog.InferTiming(200.0, 200.01, 200.02, null, 199.98, 199.99),
            tUi = 200.03, tDrawn = null)
        log.status(listOf("test", "live", false, true, "", 30.0, true, true, true, 50.0, 1000L, 0, 0, 1, true))
        log.event("note", "a, b")
        log.close()
        waitClosed(log.dir)

        for ((name, cols) in TestLog.COLUMNS) {
            assertEquals(cols.joinToString(","), File(log.dir, "$name.csv").readLines()[0])
        }
        val f = rows(File(log.dir, "frames.csv")).single()
        assertEquals("40.000000", f["vision_ms"])
        assertEquals("160.000000", f["capture_to_done_ms"])

        val p = rows(File(log.dir, "predictions.csv"))
        assertEquals(2, p.size)
        val cam = p[0]
        assertEquals("120.000000", cam["capture_to_analyzer_ms"])
        assertEquals("40.000000", cam["vision_ms"])
        assertEquals("12.000000", cam["glove_delay_above_min_ms"])
        assertEquals("140.000000", cam["wait_ms"])          // frame done 100.160 -> inference start 100.300
        assertEquals("10.000000", cam["build_ms"])
        assertEquals("20.000000", cam["model_ms"])
        assertEquals("30.000000", cam["inference_ms"])
        assertEquals("20.000000", cam["render_ms"])
        assertEquals("350.000000", cam["total_ms"])         // frame exposure 100.000 -> drawn 100.350
        val gloveOnly = p[1]
        assertEquals("0", gloveOnly["shown"])
        assertEquals("", gloveOnly["total_ms"])             // never drawn
        assertEquals("10.000000", gloveOnly["wait_ms"])     // glove arrival 199.99 -> start 200.0

        assertEquals("1000", rows(File(log.dir, "status.csv")).single()["glove_packets"])
        val events = File(log.dir, "events.csv").readLines()
        assertTrue(events.any { it.endsWith(",note,\"a, b\"") })
        assertTrue(events.any { it.contains(",log_start,") } && events.any { it.contains(",log_stop,") })
        val meta = JSONObject(File(log.dir, "meta.json").readText())
        assertEquals("test", meta.getString("model_id"))
        assertEquals(TestLog.VERSION, meta.getString("log_version"))
    }

    @Test
    fun switchOnTheInferenceScreenStartsAndStopsALog() {
        val a = Robolectric.buildActivity(InferenceActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
        val root = File(a.getExternalFilesDir(null) ?: a.filesDir, "testlog")
        val before = root.listFiles()?.size ?: 0
        val sw = a.findViewById<SwitchCompat>(R.id.switchTestLog)
        sw.isChecked = true
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1500))
        val dirs = root.listFiles()!!.sortedBy { it.name }
        assertEquals(before + 1, dirs.size)
        sw.isChecked = false
        shadowOf(Looper.getMainLooper()).idle()
        waitClosed(dirs.last())
        val meta = JSONObject(File(dirs.last(), "meta.json").readText())
        assertTrue(meta.has("device_model") && meta.has("app_version_name") && meta.has("model_id"))
        assertTrue(File(dirs.last(), "status.csv").readLines().size >= 2)   // >= 1 status row after 1.5 s
    }
}

package com.aisla.core

import com.aisla.core.SensorCheck.Level
import com.aisla.core.SensorCheck.Verdict
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * GloveFlags, SensorCheck and FlexCalibrator on synthetic glove streams (50 Hz, like the
 * firmware). Nothing here was measured on the real glove: the tests pin the rules, not the
 * thresholds.
 */
class SensorCheckTest {
    private val ok = GloveFlags.MPU_OK or GloveFlags.CALIBRATED
    private val dt = 0.02

    /** sec seconds at 50 Hz; fill(i, t, values) sets the 11 values of sample i. */
    private fun stream(
        sec: Double, t0: Double = 100.0, flags: (Int) -> Int = { ok },
        fill: (i: Int, t: Double, v: DoubleArray) -> Unit,
    ): List<GloveSample> {
        val n = Math.round(sec / dt).toInt()
        return List(n) { i ->
            val t = t0 + i * dt
            val v = DoubleArray(11)
            fill(i, t, v)
            GloveSample(t, v, t + 0.01, i, flags(i))
        }
    }

    /** A hand at rest: small noise on every channel (flex +-3 counts, acc 0.03 m/s2, gyro 0.002 rad/s). */
    private fun rest(v: DoubleArray, r: Random) {
        for (k in 0 until 5) v[k] = Math.rint(r.nextGaussian() * 1.5)
        for (k in 5 until 8) v[k] = Math.rint(r.nextGaussian() * 3) / 100.0
        for (k in 8 until 11) v[k] = Math.rint(r.nextGaussian() * 2) / 1000.0
    }

    private fun wave(t: Double, amp: Double, hz: Double = 0.7, phase: Double = 0.0) = amp * Math.sin(2 * Math.PI * hz * t + phase)

    // ------------------------------------------------------------------ flags
    @Test
    fun flagsFollowTheFirmwareBitLayout() {
        // hand_sign_glove_ble.ino: flags = (mpuOK ? 0x01 : 0) | (isCalibrated ? 0x02 : 0); F(i) saturated: 1 << (2 + i)
        val none = GloveFlags(0)
        assertFalse(none.mpuOk)
        assertFalse(none.calibrated)
        assertArrayEquals(BooleanArray(5), none.saturated)

        assertTrue(GloveFlags(0x01).mpuOk)
        assertFalse(GloveFlags(0x01).calibrated)
        assertTrue(GloveFlags(0x02).calibrated)
        assertFalse(GloveFlags(0x02).mpuOk)
        for (i in 0 until 5) {
            val f = GloveFlags(1 shl (2 + i))
            assertEquals(1 shl (2 + i), GloveFlags.saturatedMask(i))
            assertArrayEquals(BooleanArray(5) { it == i }, f.saturated)
            assertTrue(f.isSaturated(i))
            assertFalse(f.mpuOk || f.calibrated)
        }
        val all = GloveFlags(0x7F)
        assertTrue(all.mpuOk && all.calibrated && all.saturated.all { it })
        assertFalse(GloveFlags(0x80).let { it.mpuOk || it.calibrated || it.saturated.any { s -> s } })
        // F1 and F4 saturated, MPU ok, not calibrated
        val mix = GloveFlags(0x01 or 0x04 or 0x20)
        assertArrayEquals(booleanArrayOf(true, false, false, true, false), mix.saturated)
    }

    @Test
    fun mpuStatusTexts() {
        assertEquals(true, GloveFlags.parseMpuStatus("MPU:OK"))
        assertEquals(false, GloveFlags.parseMpuStatus("MPU:MISSING (sending zeros for accel/gyro)"))
        assertEquals(true, GloveFlags.parseMpuStatus("CAL:DONE flex=1,2,3,4,5 acc=0.100,0.200,9.800 gyro=0.0010,0.0020,0.0030 mpu=1"))
        assertEquals(false, GloveFlags.parseMpuStatus("CAL:DONE flex=1,2,3,4,5 acc=0.000,0.000,0.000 gyro=0.0000,0.0000,0.0000 mpu=0"))
        assertNull(GloveFlags.parseMpuStatus("CAL:START keep glove still"))
        assertNull(GloveFlags.parseMpuStatus("PONG:12"))
        assertNull(GloveFlags.parseMpuStatus(""))
        assertNull(GloveFlags.parseMpuStatus(null))
    }

    // ------------------------------------------------------------------ flex
    @Test
    fun flexWorkingFinger() {
        val r = Random(1)
        val s = stream(4.0) { _, t, v -> rest(v, r); v[2] = Math.rint(400 + wave(t, 400.0)) }
        val c = SensorCheck.flex(2, s)
        assertEquals(Level.OK, c.verdict.level)
        assertEquals("Working", c.verdict.title)
        assertEquals("F3", c.label)
        assertEquals(200, c.stats.n)
        assertTrue(c.stats.range > 700 && c.stats.range <= 800)
        assertEquals(c.stats.max - c.stats.min, c.stats.range, 0.0)
        assertEquals(0.0, c.stats.saturatedFrac, 0.0)
        assertTrue(c.verdict.detail, c.verdict.detail.startsWith("F3 went from "))
    }

    @Test
    fun flexFlatFingerEvenWithOneSpike() {
        val r = Random(2)
        val s = stream(4.0) { i, _, v -> rest(v, r); if (i == 77) v[0] = 900.0 }
        val c = SensorCheck.flex(0, s)
        assertEquals(Level.BAD, c.verdict.level)
        assertEquals("Not moving", c.verdict.title)
        assertTrue(c.stats.range < 20)
        assertEquals(900.0, c.stats.rawMax, 0.0)   // the spike is still visible in the raw numbers
        // exactly at the limit counts as moving
        val edge = stream(4.0) { i, _, v -> v[0] = if (i % 2 == 0) 0.0 else FlexCalibration.MIN_FLEX_RANGE }
        assertEquals(Level.OK, SensorCheck.flex(0, edge).verdict.level)
    }

    @Test
    fun flexPinnedFinger() {
        val sat = GloveFlags.saturatedMask(4)
        val s = stream(3.0, flags = { ok or sat }) { _, _, v -> v[4] = 2215.0 }
        val c = SensorCheck.flex(4, s)
        assertEquals(Level.BAD, c.verdict.level)
        assertEquals("Pinned at the rail", c.verdict.title)
        assertEquals(1.0, c.stats.saturatedFrac, 0.0)
        // the other fingers do not inherit F5's flag
        assertEquals(0.0, SensorCheck.flex(3, s).stats.saturatedFrac, 0.0)
    }

    @Test
    fun flexPartlyClipped() {
        val sat = GloveFlags.saturatedMask(1)
        val raw = { t: Double -> 400 + wave(t, 600.0) }
        val s = stream(4.0, flags = { i -> if (raw(100.0 + i * dt) >= 800) ok or sat else ok }) { _, t, v ->
            v[1] = Math.rint(minOf(raw(t), 800.0))
        }
        val c = SensorCheck.flex(1, s)
        assertEquals(Level.WARN, c.verdict.level)
        assertEquals("Clipping", c.verdict.title)
        assertTrue(c.stats.saturatedFrac > SensorCheck.FLEX_CLIPPED_FRAC && c.stats.saturatedFrac < SensorCheck.FLEX_PINNED_FRAC)
        // a single saturated sample in 4 s is not "clipping"
        val one = stream(4.0, flags = { i -> if (i == 10) ok or sat else ok }) { _, t, v -> v[1] = Math.rint(wave(t, 300.0)) }
        assertEquals(Level.OK, SensorCheck.flex(1, one).verdict.level)
    }

    @Test
    fun flexTooFewSamples() {
        val few = stream(0.4) { _, t, v -> v[0] = wave(t, 400.0, hz = 2.0) }
        assertEquals(20, few.size)
        val c = SensorCheck.flex(0, few)
        assertEquals(Level.UNKNOWN, c.verdict.level)
        assertEquals("No data", c.verdict.title)
        val none = SensorCheck.flex(0, emptyList())
        assertEquals(Level.UNKNOWN, none.verdict.level)
        assertEquals(0, none.stats.n)
        assertTrue(none.stats.range.isNaN())
    }

    @Test
    fun flexAllFindsDuplicateChannels() {
        val r = Random(3)
        // F2 and F4 shorted: the same value in every sample; F5 flat
        val s = stream(4.0) { _, t, v ->
            rest(v, r)
            v[0] = Math.rint(300 + wave(t, 300.0))
            v[1] = Math.rint(350 + wave(t, 350.0, phase = 0.4))
            v[2] = Math.rint(320 + wave(t, 320.0, phase = 0.8))
            v[3] = v[1]
        }
        val all = SensorCheck.flexAll(s)
        assertEquals(5, all.fingers.size)
        assertEquals(listOf(1 to 3), all.duplicates)
        assertEquals(Level.BAD, all.wiring.level)
        assertEquals("Same signal", all.wiring.title)
        assertTrue(all.wiring.detail, all.wiring.detail.startsWith("F2 = F4"))
        assertEquals(listOf(Level.OK, Level.OK, Level.OK, Level.OK, Level.BAD), all.fingers.map { it.verdict.level })

        // five separate working fingers: no duplicates
        val fine = stream(4.0) { _, t, v -> for (k in 0 until 5) v[k] = Math.rint(300 + wave(t, 300.0, phase = 0.5 * k)) }
        val allFine = SensorCheck.flexAll(fine)
        assertTrue(allFine.duplicates.isEmpty())
        assertEquals(Level.OK, allFine.wiring.level)

        // two constant channels (both unplugged) are "not moving", not a short
        val dead = stream(4.0) { _, _, _ -> }
        val allDead = SensorCheck.flexAll(dead)
        assertTrue(allDead.duplicates.isEmpty())
        assertTrue(allDead.fingers.all { it.verdict.title == "Not moving" })

        assertEquals(Level.UNKNOWN, SensorCheck.flexAll(emptyList()).wiring.level)
    }

    // ------------------------------------------------------------------ IMU
    private fun still(seed: Long = 10) = Random(seed).let { r -> stream(3.0) { _, _, v -> rest(v, r) } }

    /** Tilting / rotating: every acc axis swings by ~12 m/s2 and every gyro axis by ~4 rad/s. */
    private fun moving(seed: Long = 11, deadAcc: Int? = null, deadGyro: Int? = null) = Random(seed).let { r ->
        stream(5.0, t0 = 200.0) { _, t, v ->
            rest(v, r)
            for (a in 0 until 3) {
                if (a != deadAcc) v[5 + a] += wave(t, 6.0, hz = 0.5, phase = a * 2.0)
                if (a != deadGyro) v[8 + a] += wave(t, 2.0, hz = 0.5, phase = a * 2.0)
            }
        }
    }

    @Test
    fun imuWorking() {
        val acc = SensorCheck.accelerometer(still(), moving(), true)
        val gyro = SensorCheck.gyroscope(still(), moving(), null)
        for (c in listOf(acc, gyro)) {
            assertEquals(c.verdict.toString(), Level.OK, c.verdict.level)
            assertEquals("Working", c.verdict.title)
            assertFalse(c.mpuMissing)
            assertEquals(listOf("X", "Y", "Z"), c.axes.map { it.axis })
            assertTrue(c.axes.all { it.verdict.level == Level.OK })
        }
        assertEquals("accelerometer", acc.sensor)
        assertEquals("gyroscope", gyro.sensor)
        assertTrue(acc.axes[0].stats.moveRange!! > 10)
        assertTrue(gyro.axes[0].stats.restStd!! < 0.01)
        assertEquals(150, gyro.axes[0].stats.restN)
        assertEquals(250, gyro.axes[0].stats.moveN)
    }

    @Test
    fun imuOnlyRestTestedSoFar() {
        val gyro = SensorCheck.gyroscope(still(), emptyList(), null)
        assertEquals(Level.OK, gyro.verdict.level)
        assertEquals("Quiet at rest", gyro.verdict.title)
        assertNull(gyro.axes[0].stats.moveRange)
        val nothing = SensorCheck.accelerometer(emptyList(), emptyList(), null)
        assertEquals(Level.UNKNOWN, nothing.verdict.level)
        assertEquals("No data", nothing.verdict.title)
    }

    @Test
    fun mpuMissingByFlag() {
        val noMpu = GloveFlags.CALIBRATED
        // values are not all zero here, so only the flag can say it
        val s = Random(4).let { r -> stream(3.0, flags = { noMpu }) { _, _, v -> rest(v, r) } }
        for (c in listOf(SensorCheck.accelerometer(s, emptyList(), null), SensorCheck.gyroscope(emptyList(), s, null))) {
            assertEquals(Level.BAD, c.verdict.level)
            assertEquals("MPU missing", c.verdict.title)
            assertTrue(c.mpuMissing)
            assertTrue(c.axes.all { it.verdict.title == "MPU missing" })
        }
        // a few samples without the flag are not "most"
        val mostly = Random(4).let { r -> stream(3.0, flags = { i -> if (i < 10) noMpu else ok }) { _, _, v -> rest(v, r) } }
        assertFalse(SensorCheck.gyroscope(mostly, emptyList(), null).mpuMissing)
    }

    @Test
    fun mpuMissingByStatus() {
        val c = SensorCheck.gyroscope(still(), moving(), GloveFlags.parseMpuStatus("MPU:MISSING (sending zeros for accel/gyro)"))
        assertEquals(Level.BAD, c.verdict.level)
        assertEquals("MPU missing", c.verdict.title)
        // also without any sample
        assertEquals("MPU missing", SensorCheck.accelerometer(emptyList(), emptyList(), false).verdict.title)
    }

    @Test
    fun mpuMissingByAllZeros() {
        // flags say "MPU ok" but accel and gyro are exactly 0 all the time (flex still moves)
        val s = stream(3.0) { _, t, v -> v[0] = Math.rint(wave(t, 300.0)) }
        val acc = SensorCheck.accelerometer(s, s, null)
        val gyro = SensorCheck.gyroscope(s, s, true)
        assertEquals("MPU missing", acc.verdict.title)
        assertEquals("MPU missing", gyro.verdict.title)
        assertEquals(Level.BAD, gyro.verdict.level)
        assertNotNull(SensorCheck.mpuMissingReason(s, null))
        assertNull(SensorCheck.mpuMissingReason(still(), null))
    }

    @Test
    fun gyroNoisyAtRest() {
        val r = Random(5)
        val noisy = stream(3.0) { _, _, v -> rest(v, r); v[9] = r.nextGaussian() * 0.2 }   // gyro Y: 0.2 rad/s rms
        val c = SensorCheck.gyroscope(noisy, moving(), true)
        assertEquals(Level.WARN, c.verdict.level)
        assertEquals("Y noisy at rest", c.verdict.title)
        assertEquals(listOf(Level.OK, Level.WARN, Level.OK), c.axes.map { it.verdict.level })
        assertEquals("Noisy at rest", c.axes[1].verdict.title)
        assertTrue(c.axes[1].stats.restStd!! > SensorCheck.GYRO_REST_STD_MAX)
        // the accelerometer of the same windows is fine
        assertEquals(Level.OK, SensorCheck.accelerometer(noisy, moving(), true).verdict.level)
    }

    @Test
    fun oneAxisDeadWhileMoving() {
        val gyro = SensorCheck.gyroscope(still(), moving(deadGyro = 2), true)
        assertEquals(Level.BAD, gyro.verdict.level)
        assertEquals("Z not changing", gyro.verdict.title)
        assertEquals(listOf(Level.OK, Level.OK, Level.BAD), gyro.axes.map { it.verdict.level })
        assertEquals("Not changing", gyro.axes[2].verdict.title)

        val acc = SensorCheck.accelerometer(still(), moving(deadAcc = 0), true)
        assertEquals(Level.BAD, acc.verdict.level)
        assertEquals("X not changing", acc.verdict.title)
        assertTrue(acc.verdict.detail, acc.verdict.detail.startsWith("accelerometer X:"))

        // moved, but too little: a warning, and the title names both axes
        val r = Random(6)
        val weak = stream(5.0) { _, t, v ->
            rest(v, r)
            v[8] += wave(t, 2.0); v[9] += wave(t, 0.15); v[10] += wave(t, 0.15)
        }
        val weakGyro = SensorCheck.gyroscope(still(), weak, true)
        assertEquals(Level.WARN, weakGyro.verdict.level)
        assertEquals("Y, Z barely changing", weakGyro.verdict.title)
    }

    // ------------------------------------------------------------------ link, camera
    @Test
    fun linkVerdicts() {
        val good = SensorCheck.link(true, 50.0, 3000, 2, 0, 38.0)
        assertEquals(Level.OK, good.level)
        assertEquals("Working", good.title)
        assertEquals("50 Hz, 2 of 3002 packets lost (0.1 %), 0 unreadable, reply in 38 ms.", good.detail)

        assertEquals("Not connected", SensorCheck.link(false, 50.0, 3000, 0, 0, null).title)
        assertEquals(Level.BAD, SensorCheck.link(false, 50.0, 3000, 0, 0, null).level)
        assertEquals("No data", SensorCheck.link(true, 0.0, 0, 0, 0, null).title)

        val slow = SensorCheck.link(true, Quality.MIN_GLOVE_HZ - 1, 3000, 0, 0, null)
        assertEquals(Level.WARN, slow.level)
        assertEquals("Slow", slow.title)
        assertEquals(Level.OK, SensorCheck.link(true, Quality.MIN_GLOVE_HZ, 3000, 0, 0, null).level)
        val verySlow = SensorCheck.link(true, 12.0, 3000, 0, 0, null)
        assertEquals(Level.BAD, verySlow.level)
        assertEquals("Very slow", verySlow.title)

        val dropping = SensorCheck.link(true, 49.0, 2900, 100, 0, null)
        assertEquals(Level.WARN, dropping.level)
        assertEquals("Dropping packets", dropping.title)
        val losing = SensorCheck.link(true, 45.0, 2000, 1000, 0, null)
        assertEquals(Level.BAD, losing.level)
        assertEquals("Dropping packets", losing.title)

        assertEquals("Unreadable packets", SensorCheck.link(true, 50.0, 1000, 0, 500, null).title)
        val lag = SensorCheck.link(true, 50.0, 3000, 0, 0, 400.0)
        assertEquals(Level.WARN, lag.level)
        assertEquals("Slow replies", lag.title)
    }

    @Test
    fun cameraAndHandTracking() {
        assertEquals(Level.OK, SensorCheck.camera(30.0, 12.0).level)
        assertEquals(Level.OK, SensorCheck.camera(Quality.MIN_FPS, null).level)
        val slow = SensorCheck.camera(Quality.MIN_FPS - 5, 12.0)
        assertEquals(Level.WARN, slow.level)
        assertEquals("Slow", slow.title)
        val heavy = SensorCheck.camera(30.0, Quality.MAX_VISION_MS + 15)
        assertEquals(Level.WARN, heavy.level)
        assertEquals("Slow hand tracking", heavy.title)
        assertEquals(Level.BAD, SensorCheck.camera(0.0, null).level)
        assertEquals("No frames", SensorCheck.camera(0.0, null).title)

        assertEquals(Level.OK, SensorCheck.handTracking(0.97, 150).level)
        assertEquals(Level.OK, SensorCheck.handTracking(Quality.MIN_DETECTED, 150).level)
        val rare = SensorCheck.handTracking(0.2, 150)
        assertEquals(Level.WARN, rare.level)
        assertEquals("Hand often lost", rare.title)
        assertEquals("Hand found in 20 % of 150 frames; recordings need at least 90 %.", rare.detail)
        assertEquals("Hand not seen", SensorCheck.handTracking(0.0, 150).title)
        assertEquals(Level.BAD, SensorCheck.handTracking(0.0, 150).level)
        assertEquals(Level.UNKNOWN, SensorCheck.handTracking(1.0, 3).level)
    }

    // ------------------------------------------------------------------ summary
    @Test
    fun summaryText() {
        val fine = Verdict(Level.OK, "Working", "")
        assertEquals("Everything OK", SensorCheck.summary(linkedMapOf("link" to fine, "F1" to fine)))
        assertEquals("Nothing tested yet", SensorCheck.summary(emptyMap()))

        val gyro = SensorCheck.gyroscope(still(), moving(deadGyro = 2), true)
        val flat = SensorCheck.flex(2, still()).verdict
        val v = linkedMapOf("link" to fine, "F3" to flat, "gyroscope" to gyro.verdict, "camera" to fine)
        assertEquals("F3 not moving · gyroscope Z not changing · everything else OK", SensorCheck.summary(v))

        val missing = Verdict(Level.BAD, "MPU missing", "")
        val noData = Verdict(Level.UNKNOWN, "No data", "")
        assertEquals("accelerometer MPU missing · camera no data",
            SensorCheck.summary(linkedMapOf("accelerometer" to missing, "camera" to noData)))
        assertEquals("camera no data · everything else OK",
            SensorCheck.summary(linkedMapOf("link" to fine, "camera" to noData)))
    }

    // ------------------------------------------------------------------ calibrator
    private val openPose = doubleArrayOf(3.0, -2.0, 5.0, 0.0, -4.0)
    private val fistPose = doubleArrayOf(820.0, 760.0, 905.0, 688.0, 540.0)

    /**
     * A fake glove + the UI ticker: a sample every 20 ms (unless `silent`), a tick every 100 ms.
     * The pose follows the calibrator's phase, like a user who obeys the screen.
     */
    private inner class Sim(
        val cal: FlexCalibrator,
        val t0: Double = 5000.0,
        val silent: (tRel: Double) -> Boolean = { false },
        val link: (tRel: Double) -> Boolean = { true },
        val fist: DoubleArray = fistPose,
    ) {
        val buf = ArrayList<GloveSample>()
        val captured = ArrayList<List<DoubleArray>>()   // what recent(AVG_SEC) returned, in order
        val phases = ArrayList<FlexCalibrator.Phase>()
        var tEnd = Double.NaN
        private val r = Random(42)

        fun run(maxSec: Double = 20.0): Sim {
            var k = 0
            while (k * dt <= maxSec && !cal.finished) {
                val rel = k * dt
                val t = t0 + rel
                if (!silent(rel)) {
                    val pose = if (cal.phase == FlexCalibrator.Phase.FIST) fist else openPose
                    val v = DoubleArray(11)
                    for (i in 0 until 5) v[i] = pose[i] + Math.rint(r.nextGaussian() * 2)
                    buf += GloveSample(t, v, t + 0.01, k, ok)
                }
                if (k % 5 == 0) {
                    val p = cal.tick(t, link(rel), { span ->
                        buf.filter { it.t >= t - span }.also { list -> captured += list.map { it.values } }
                    }, buf.lastOrNull()?.t)
                    if (phases.lastOrNull() != p) phases += p
                    assertTrue(cal.progress in 0.0..1.0)
                    assertTrue(cal.overallProgress in 0.0..1.0)
                    assertTrue(cal.instruction.isNotEmpty())
                    tEnd = rel
                }
                k++
            }
            return this
        }
    }

    @Test
    fun calibratorFullRunEqualsFromSamples() {
        // the glove pauses 0.1..0.9 s after the CAL command
        val sim = Sim(FlexCalibrator(), silent = { it > 0.1 && it < 0.9 }).run()
        val cal = sim.cal
        assertEquals(
            listOf(FlexCalibrator.Phase.WAIT_ZERO, FlexCalibrator.Phase.OPEN, FlexCalibrator.Phase.FIST, FlexCalibrator.Phase.DONE),
            sim.phases,
        )
        assertEquals(FlexCalibrator.Phase.DONE, cal.phase)
        assertNull(cal.failure)
        assertFalse(cal.aborted)
        assertEquals(2, sim.captured.size)
        val want = FlexCalibration.fromSamples(sim.captured[0], sim.captured[1])
        val got = cal.result!!
        assertArrayEquals(want.open, got.open, 0.0)
        assertArrayEquals(want.closed, got.closed, 0.0)
        for (i in 0 until 5) {
            assertEquals(openPose[i], got.open[i], 2.0)
            assertEquals(fistPose[i], got.closed[i], 2.0)
        }
        // each window is the last AVG_SEC of a hold: ~50 samples
        assertTrue(sim.captured.all { it.size in 49..52 })
        // pause (ends at 0.9 s) + two holds of HOLD_SEC
        assertEquals(0.9 + 2 * FlexCalibration.HOLD_SEC, sim.tEnd, 0.25)
        assertEquals(1.0, cal.overallProgress, 0.0)
        // ticking a finished calibrator changes nothing
        assertEquals(FlexCalibrator.Phase.DONE, cal.tick(9999.0, false, { emptyList() }, null))
        assertTrue(cal.result === got)
    }

    @Test
    fun calibratorSurvivesThePauseAndFailsOnAStall() {
        val paused = Sim(FlexCalibrator(), silent = { it > 0.1 && it < 1.6 }).run()   // 1.5 s without data
        assertEquals(FlexCalibrator.Phase.DONE, paused.cal.phase)
        assertEquals(1.6 + 2 * FlexCalibration.HOLD_SEC, paused.tEnd, 0.25)

        val stalled = Sim(FlexCalibrator(), silent = { it > 0.1 && it < 3.1 }).run()   // 3 s without data
        assertEquals(FlexCalibrator.Phase.FAILED, stalled.cal.phase)
        assertEquals(FlexCalibrator.Failure.STALLED, stalled.cal.failure)
        assertTrue(stalled.cal.aborted)
        assertNull(stalled.cal.result)
        assertTrue(stalled.cal.failureReason!!.startsWith("No data from the glove"))
        assertTrue(stalled.tEnd > FlexCalibrator.STALL_SEC && stalled.tEnd < 3.1)

        // a glove that never sent anything fails the same way
        val never = Sim(FlexCalibrator(), silent = { true }).run()
        assertEquals(FlexCalibrator.Failure.STALLED, never.cal.failure)

        // a stall in the middle of the fist hold too
        val late = Sim(FlexCalibrator(), silent = { it > 4.0 }).run()
        assertEquals(FlexCalibrator.Failure.STALLED, late.cal.failure)
        assertEquals(listOf(FlexCalibrator.Phase.WAIT_ZERO, FlexCalibrator.Phase.OPEN, FlexCalibrator.Phase.FIST, FlexCalibrator.Phase.FAILED), late.phases)
    }

    @Test
    fun calibratorGoesOnWithoutAPauseAndOnCalDone() {
        // no pause seen at all: OPEN starts after ZERO_WAIT_MAX_SEC
        val noPause = Sim(FlexCalibrator()).run()
        assertEquals(FlexCalibrator.Phase.DONE, noPause.cal.phase)
        assertEquals(FlexCalibrator.ZERO_WAIT_MAX_SEC + 2 * FlexCalibration.HOLD_SEC, noPause.tEnd, 0.25)

        // "CAL:DONE" status: OPEN starts at once
        val cal = FlexCalibrator()
        cal.onGloveStatus("CAL:START keep glove still")
        assertEquals(FlexCalibrator.Phase.WAIT_ZERO, cal.tick(10.0, true, { emptyList() }, 10.0))
        cal.onGloveStatus("CAL:DONE flex=1,2,3,4,5 acc=0.000,0.000,0.000 gyro=0.0000,0.0000,0.0000 mpu=1")
        assertEquals(FlexCalibrator.Phase.OPEN, cal.tick(10.1, true, { emptyList() }, 10.1))
        assertEquals(FlexCalibration.HOLD_SEC, cal.secondsLeft, 0.0)
    }

    @Test
    fun calibratorFailsWhenTheLinkDropsInOpen() {
        val sim = Sim(FlexCalibrator(), silent = { it > 0.1 && it < 0.9 }, link = { it < 2.0 }).run()
        assertEquals(listOf(FlexCalibrator.Phase.WAIT_ZERO, FlexCalibrator.Phase.OPEN, FlexCalibrator.Phase.FAILED), sim.phases)
        assertEquals(FlexCalibrator.Failure.LINK_LOST, sim.cal.failure)
        assertTrue(sim.cal.aborted)
        assertNull(sim.cal.result)
        assertEquals(2.0, sim.tEnd, 0.11)
        assertTrue(sim.cal.instruction.startsWith("Calibration stopped"))
    }

    @Test
    fun calibratorRejectsAFistThatBarelyMoved() {
        val weakFist = fistPose.copyOf().also { it[1] = openPose[1] + 40 }
        val sim = Sim(FlexCalibrator(), silent = { it > 0.1 && it < 0.9 }, fist = weakFist).run()
        assertEquals(FlexCalibrator.Phase.FAILED, sim.cal.phase)
        assertEquals(FlexCalibrator.Failure.REJECTED, sim.cal.failure)
        assertFalse(sim.cal.aborted)
        // the same text fromSamples throws
        val text = try {
            FlexCalibration.fromSamples(sim.captured[0], sim.captured[1]); null
        } catch (e: IllegalArgumentException) {
            e.message
        }
        assertEquals(text, sim.cal.failureReason)
        assertTrue(text!!.startsWith("F2 barely changed"))
    }

    @Test
    fun calibratorSingleFinger() {
        val base = FlexCalibration(doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0), doubleArrayOf(501.0, 502.0, 503.0, 504.0, 505.0))
        val sim = Sim(FlexCalibrator(finger = 2, base = base)).run()
        // no WAIT_ZERO in this mode
        assertEquals(listOf(FlexCalibrator.Phase.OPEN, FlexCalibrator.Phase.FIST, FlexCalibrator.Phase.DONE), sim.phases)
        assertEquals(2 * FlexCalibration.HOLD_SEC, sim.tEnd, 0.25)
        val got = sim.cal.result!!
        for (i in 0 until 5) {
            if (i == 2) continue
            assertEquals(base.open[i], got.open[i], 0.0)
            assertEquals(base.closed[i], got.closed[i], 0.0)
        }
        // finger 2 = what fromSamples computes for that column
        val want = FlexCalibration.fromSamples(sim.captured[0], sim.captured[1])
        assertEquals(want.open[2], got.open[2], 0.0)
        assertEquals(want.closed[2], got.closed[2], 0.0)
        assertEquals(openPose[2], got.open[2], 2.0)
        assertEquals(fistPose[2], got.closed[2], 2.0)
        // base itself is untouched
        assertEquals(3.0, base.open[2], 0.0)
        assertEquals(503.0, base.closed[2], 0.0)
        assertTrue(sim.cal.instruction.startsWith("F3"))
    }

    @Test
    fun calibratorSingleFingerChecksOnlyThatFinger() {
        val base = FlexCalibration(DoubleArray(5), DoubleArray(5) { 500.0 })
        // only F3 bends: fine for finger 2, although the other four did not move
        val onlyF3 = openPose.copyOf().also { it[2] = fistPose[2] }
        val good = Sim(FlexCalibrator(finger = 2, base = base), fist = onlyF3).run()
        assertEquals(FlexCalibrator.Phase.DONE, good.cal.phase)

        // every finger bends except F3: rejected for finger 2
        val notF3 = fistPose.copyOf().also { it[2] = openPose[2] + 30 }
        val bad = Sim(FlexCalibrator(finger = 2, base = base), fist = notF3).run()
        assertEquals(FlexCalibrator.Phase.FAILED, bad.cal.phase)
        assertEquals(FlexCalibrator.Failure.REJECTED, bad.cal.failure)
        assertTrue(bad.cal.failureReason!!, bad.cal.failureReason!!.startsWith("F3 barely changed"))
        assertNull(bad.cal.result)

        // too few samples in the windows
        val cal = FlexCalibrator(finger = 0, base = base)
        cal.tick(0.0, true, { emptyList() }, 0.0)
        cal.tick(3.0, true, { emptyList() }, 3.0)
        cal.tick(6.0, true, { emptyList() }, 6.0)
        assertEquals(FlexCalibrator.Failure.REJECTED, cal.failure)
        assertTrue(cal.failureReason!!.startsWith("too few glove samples (0 open, 0 fist; need 25)"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun calibratorSingleFingerNeedsABase() {
        FlexCalibrator(finger = 2)
    }

    @Test
    fun calibratorOddClocksDoNotCrash() {
        val open = List(50) { GloveSample(0.0, openPose.copyOf(11), 0.0, it, ok) }
        val fist = List(50) { GloveSample(0.0, fistPose.copyOf(11), 0.0, it, ok) }

        // time jumps back by 100 s in the middle of OPEN: the hold goes on where it was
        val cal = FlexCalibrator(waitZero = false)
        val pose = { _: Double -> if (cal.phase == FlexCalibrator.Phase.FIST) fist else open }
        assertEquals(FlexCalibrator.Phase.OPEN, cal.tick(1000.0, true, pose, 1000.0))
        cal.tick(1002.0, true, pose, 1002.0)
        assertEquals(2.0 / 3.0, cal.progress, 1e-9)
        assertEquals(FlexCalibrator.Phase.OPEN, cal.tick(902.0, true, pose, 902.0))
        assertEquals(2.0 / 3.0, cal.progress, 1e-9)
        assertEquals(FlexCalibrator.Phase.FIST, cal.tick(903.1, true, pose, 903.1))
        assertEquals(FlexCalibrator.Phase.FIST, cal.tick(904.0, true, pose, 904.0))
        assertEquals(FlexCalibrator.Phase.DONE, cal.tick(906.2, true, pose, 906.2))
        assertArrayEquals(openPose, cal.result!!.open, 0.0)
        assertArrayEquals(fistPose, cal.result!!.closed, 0.0)

        // NaN / infinite time is ignored
        val nan = FlexCalibrator()
        assertEquals(FlexCalibrator.Phase.WAIT_ZERO, nan.tick(Double.NaN, true, { open }, null))
        assertEquals(FlexCalibrator.Phase.WAIT_ZERO, nan.tick(Double.POSITIVE_INFINITY, true, { open }, 1.0))
        assertEquals(FlexCalibrator.Phase.WAIT_ZERO, nan.tick(50.0, true, { open }, Double.NaN))

        // a huge gap between ticks while samples kept coming: the phase just ends (one per tick)
        val gap = FlexCalibrator(waitZero = false)
        val gapPose = { _: Double -> if (gap.phase == FlexCalibrator.Phase.FIST) fist else open }
        gap.tick(10.0, true, gapPose, 10.0)
        assertEquals(FlexCalibrator.Phase.FIST, gap.tick(1.0e7, true, gapPose, 1.0e7))
        assertEquals(0.0, gap.progress, 0.0)
        assertEquals(FlexCalibrator.Phase.DONE, gap.tick(2.0e7, true, gapPose, 2.0e7))

        // a huge gap with no fresh sample: a stall
        val dead = FlexCalibrator(waitZero = false)
        dead.tick(10.0, true, { open }, 10.0)
        assertEquals(FlexCalibrator.Phase.FAILED, dead.tick(1.0e7, true, { open }, 10.0))
        assertEquals(FlexCalibrator.Failure.STALLED, dead.failure)

        // samples "from the future" (their clock ran ahead) and negative time do not crash either
        val odd = FlexCalibrator()
        odd.tick(-5.0, true, { open }, 1.0e9)
        odd.tick(-4.0, true, { open }, -1.0e9)
        assertFalse(odd.finished)
    }
}

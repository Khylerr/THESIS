package com.aisla.core

import com.aisla.core.SensorCheck.Level
import com.aisla.core.SensorCheck.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Ignore
import org.junit.Test
import java.util.Random

/**
 * Adversarial tests of SensorCheck, GloveFlags and FlexCalibrator: each one states what a careful
 * engineer would expect from the glove as hand_sign_glove_ble.ino really behaves (flex = 12-bit
 * ADC minus the zero taken at CAL, IMU zeroed at CAL, zeros when an MPU read fails, 50 Hz).
 *
 * An @Ignore'd test is a behaviour that is questionable today and needs a human decision (or
 * data from the real glove); its text says what the code does now. Nothing here was measured on
 * the real glove.
 */
class SensorCheckChallengeTest {
    private val ok = GloveFlags.MPU_OK or GloveFlags.CALIBRATED
    private val dt = 0.02

    private fun stream(
        n: Int, t0: Double = 100.0, flags: (Int) -> Int = { ok },
        fill: (i: Int, t: Double, v: DoubleArray) -> Unit,
    ): List<GloveSample> = List(n) { i ->
        val t = t0 + i * dt
        val v = DoubleArray(11)
        fill(i, t, v)
        GloveSample(t, v, t + 0.01, i, flags(i))
    }

    private fun sine(t: Double, amp: Double, hz: Double = 0.7, phase: Double = 0.0) = amp * Math.sin(2 * Math.PI * hz * t + phase)

    /** One flex channel from a list of values (the other channels 0). */
    private fun flexOf(values: List<Double>, finger: Int = 1, flags: (Int) -> Int = { ok }) =
        stream(values.size, flags = flags) { i, _, v -> v[finger] = values[i] }

    private fun restImu(v: DoubleArray, r: Random) {
        for (k in 5 until 8) v[k] = Math.rint(r.nextGaussian() * 3) / 100.0
        for (k in 8 until 11) v[k] = Math.rint(r.nextGaussian() * 2) / 1000.0
    }

    private fun still(seed: Long = 1) = Random(seed).let { r -> stream(150) { _, _, v -> restImu(v, r) } }

    private fun moving(seed: Long = 2) = Random(seed).let { r ->
        stream(200, t0 = 200.0) { _, t, v ->
            restImu(v, r)
            for (a in 0 until 3) {
                v[5 + a] += sine(t, 6.0, 0.5, a * 2.0)
                v[8 + a] += sine(t, 2.0, 0.5, a * 2.0)
            }
        }
    }

    // ================================================================== GloveFlags
    @Test
    fun flagsAllByteValuesSignedOrUnsigned() {
        for (b in 0..255) {
            val unsigned = GloveFlags(b)
            val signed = GloveFlags(b.toByte().toInt())       // what `byte.toInt()` gives for 0x80..0xFF
            assertEquals("mpu $b", b and 1 != 0, unsigned.mpuOk)
            assertEquals("cal $b", b and 2 != 0, unsigned.calibrated)
            for (f in 0 until 5) {
                assertEquals("sat $b F${f + 1}", (b shr (2 + f)) and 1 != 0, unsigned.isSaturated(f))
                assertEquals(unsigned.isSaturated(f), signed.isSaturated(f))
            }
            assertEquals(unsigned.mpuOk, signed.mpuOk)
            assertEquals(unsigned.calibrated, signed.calibrated)
            assertEquals(5, unsigned.saturated.size)
        }
    }

    @Test
    fun flagsFingerOutOfRangeIsRefused() {
        for (bad in listOf(-1, 5, 6, 31, 32, Int.MIN_VALUE, Int.MAX_VALUE)) {
            try {
                GloveFlags(0xFF).isSaturated(bad)
                fail("finger $bad accepted")
            } catch (e: IllegalArgumentException) {
                // expected
            }
            try {
                SensorCheck.flex(bad, emptyList())
                fail("flex finger $bad accepted")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun signExtendedFlagsCountLikeTheByte() {
        // flags = -1 (0xFF read as a signed byte): every finger saturated, MPU ok
        val s = flexOf(List(150) { 0.0 }, flags = { -1 })
        val c = SensorCheck.flex(1, s)
        assertEquals("Pinned at the rail", c.verdict.title)
        assertEquals(1.0, c.stats.saturatedFrac, 0.0)
        // flags = -128 (0x80): nothing set -> MPU not ok in every sample
        val t = stream(150, flags = { -128 }) { _, _, _ -> }
        assertNotNull(SensorCheck.mpuMissingReason(t, null))
    }

    @Test
    fun mpuStatusOddTexts() {
        assertNull(GloveFlags.parseMpuStatus(""))
        assertNull(GloveFlags.parseMpuStatus("   "))
        assertNull(GloveFlags.parseMpuStatus("PONG:12"))
        assertNull(GloveFlags.parseMpuStatus("CAL:DONE"))
        assertNull(GloveFlags.parseMpuStatus("CAL:DONE flex=1,2,3,4,5 mpu=10"))     // not "mpu=1"
        assertNull(GloveFlags.parseMpuStatus("CAL:DONE xmpu=1"))
        assertEquals(true, GloveFlags.parseMpuStatus("  MPU:OK\r\n"))
        assertEquals(false, GloveFlags.parseMpuStatus("CAL:DONE flex=-12,0,3,4,5 acc=0.000,0.000,0.000 gyro=0.0000,0.0000,0.0000 mpu=0\n"))
    }

    // ================================================================== flex: dead sensors
    /** A dead channel: ADC noise, a slow drift and a few single-sample spikes. */
    private fun deadFlex(seed: Long, noise: Double, drift: Double, spikes: Int, spike: Double, n: Int = 150): List<Double> {
        val r = Random(seed)
        val at = HashSet<Int>()
        while (at.size < spikes) at += r.nextInt(n)
        return List(n) { i ->
            Math.rint(-7.0 + drift * i / (n - 1) + (r.nextDouble() * 2 - 1) * noise + (if (i in at) spike else 0.0))
        }
    }

    @Test
    fun deadFlexWithNoiseDriftAndSpikesIsNotWorking() {
        for (seed in 0L until 40) {
            // +-5 counts of noise, 40 counts of thermal drift, three 50-count spikes in 3 s
            val c = SensorCheck.flex(1, flexOf(deadFlex(seed, 5.0, 40.0, 3, 50.0)))
            assertEquals("seed $seed ${c.verdict}", Level.BAD, c.verdict.level)
            assertEquals("Not moving", c.verdict.title)
            // +-2 counts, no drift, in every window length the runner could get
            for (n in listOf(25, 26, 50, 51, 150, 151, 500)) {
                val d = SensorCheck.flex(1, flexOf(deadFlex(seed, 2.0, 0.0, 1, 50.0, n)))
                assertEquals("seed $seed n $n ${d.verdict}", "Not moving", d.verdict.title)
            }
        }
    }

    @Test
    fun deadFlexAtTheWorstNoiseStillUnderTheThreshold() {
        // the worst case of the brief: +-10 counts of noise AND 80 counts of drift, spikes of 50.
        // 2nd..98th percentile of that is ~98 counts: 2 counts under MIN_FLEX_RANGE, no margin.
        var worst = 0.0
        for (seed in 0L until 200) {
            val c = SensorCheck.flex(1, flexOf(deadFlex(seed, 10.0, 80.0, 3, 50.0)))
            worst = maxOf(worst, c.stats.range)
            assertNotEquals("seed $seed ${c.verdict}", "Working", c.verdict.title)
        }
        assertTrue("worst range $worst", worst < FlexCalibration.MIN_FLEX_RANGE)
    }

    @Ignore("needs a decision: a dead channel whose noise + drift reaches 100 counts (e.g. +-10 noise and 85 counts of drift) " +
        "is called Working today. The 100-count limit is FlexCalibration.MIN_FLEX_RANGE (shared with Python); should the " +
        "sensor check ask for more (e.g. 150), or subtract the channel's own at-rest noise first? Needs the real glove's noise.")
    @Test
    fun deadFlexWithSlightlyMoreDriftIsNotWorking() {
        for (seed in 0L until 50) {
            val c = SensorCheck.flex(1, flexOf(deadFlex(seed, 10.0, 90.0, 3, 50.0)))
            assertNotEquals("seed $seed ${c.verdict}", Level.OK, c.verdict.level)
        }
    }

    @Ignore("needs a decision: 4 glitch samples (2.7 % of a 3 s window) on a dead channel are called Working today, because " +
        "the 2nd..98th percentile only drops 3 samples per side at n = 150. A loose wire glitches more often than that. " +
        "Proposal: also require the 10th..90th percentile range to reach half of MIN_FLEX_RANGE (a real bend spends time " +
        "at both ends); cost: one quick flick of the finger (< 0.3 s bent) would then read Not moving.")
    @Test
    fun deadFlexWithFourGlitchesIsNotWorking() {
        val c = SensorCheck.flex(1, flexOf(deadFlex(3, 3.0, 0.0, 4, 300.0)))
        assertNotEquals(c.verdict.toString(), Level.OK, c.verdict.level)
    }

    /** median |x[i+1] - x[i]| / (98th - 2nd percentile): small for a bend, large for random wander. */
    private fun roughness(x: List<Double>): Double {
        val d = (1 until x.size).map { Math.abs(x[it] - x[it - 1]) }.sorted()
        val s = x.sorted()
        return d[d.size / 2] / (s[(s.size * 0.98).toInt().coerceAtMost(s.size - 1)] - s[(s.size * 0.02).toInt()])
    }

    @Test
    fun floatingInputLooksLikeABendToTheRangeRule_knownLimit() {
        // An unplugged ADC input wandering by several hundred counts. The range rule CANNOT tell it
        // from a real bend: this pins that limit so nobody reads "Working" as "plugged in".
        val r = Random(9)
        val floating = List(150) { Math.rint((r.nextDouble() * 2 - 1) * 300) }
        val bend = List(150) { Math.rint(sine(it * dt, 300.0) + r.nextGaussian() * 3) }
        assertEquals("Working", SensorCheck.flex(1, flexOf(floating)).verdict.title)   // wrong, and unavoidable with range alone
        assertEquals("Working", SensorCheck.flex(1, flexOf(bend)).verdict.title)
        // What would separate these two (proposal, thresholds need the real glove): sample-to-sample
        // roughness. A finger cannot move far in 20 ms; white wander does.
        assertTrue("bend ${roughness(bend)}", roughness(bend) < 0.06)
        assertTrue("floating ${roughness(floating)}", roughness(floating) > 0.2)
        // ... but a slowly wandering floating input (random walk) is as smooth as a bend: no rule on
        // one channel alone can catch that one.
        var x = 0.0
        val walk = List(150) { x += r.nextGaussian() * 25; Math.rint(x) }
        assertTrue("walk ${roughness(walk)}", roughness(walk) < 0.2)
    }

    @Ignore("needs a decision: an unplugged (floating) flex input that wanders by several hundred counts is called Working. " +
        "Range alone cannot fix it. Options: (a) a roughness rule (median sample-to-sample step / range > ~0.15 -> WARN " +
        "'Erratic'), which catches fast wander and mains hum but not slow drift, and could false-warn on a gentle bend with " +
        "a noisy ADC; (b) a two-part test per finger: 'hold straight' (must be quiet) then 'bend' (must move), like the IMU; " +
        "(c) a pull-down resistor on each flex input so an unplugged sensor reads the rail and the firmware's saturation flag fires.")
    @Test
    fun floatingInputIsNotWorking() {
        val r = Random(9)
        val floating = List(150) { Math.rint((r.nextDouble() * 2 - 1) * 300) }
        assertNotEquals(Level.OK, SensorCheck.flex(1, flexOf(floating)).verdict.level)
    }

    // ================================================================== flex: good sensors
    @Test
    fun gentleBendJustOverTheThresholdIsWorking() {
        val r = Random(4)
        // range 120 counts (amplitude 60) with +-2 counts of noise
        val c = SensorCheck.flex(3, flexOf(List(150) { Math.rint(sine(it * dt, 60.0) + (r.nextDouble() * 4 - 2)) }, finger = 3))
        assertEquals(c.verdict.toString(), Level.OK, c.verdict.level)
        assertEquals("F4", c.label)
        assertTrue(c.stats.range >= 100 && c.stats.range <= 125)
        // and bending the other way (values go down) is just as good
        val down = SensorCheck.flex(0, flexOf(List(150) { Math.rint(-200 + sine(it * dt, 200.0)) }, finger = 0))
        assertEquals(Level.OK, down.verdict.level)
        assertTrue(down.stats.min < down.stats.max)
    }

    @Test
    fun oneSlowBendAfterReadingTheInstructionIsWorking() {
        // the user reads for 2 s (finger still), then bends once and holds: 1 s of 3 s is bent
        val c = SensorCheck.flex(1, flexOf(List(150) { if (it < 100) 2.0 else minOf(400.0, (it - 100) * 20.0) }))
        assertEquals(c.verdict.toString(), Level.OK, c.verdict.level)
    }

    @Test
    fun exactlyAtTheThreshold() {
        // range exactly MIN_FLEX_RANGE passes (the calibration uses >= too), one count less does not
        fun square(hi: Double) = flexOf(List(150) { if (it % 50 < 25) 0.0 else hi })
        assertEquals("Working", SensorCheck.flex(1, square(100.0)).verdict.title)
        assertEquals("Not moving", SensorCheck.flex(1, square(99.0)).verdict.title)
    }

    @Test
    fun movingButSaturatedHalfTheTimeIsNeverWorking() {
        // bends properly but sits on the ADC rail whenever it is bent (50 % of the samples flagged)
        val mask = GloveFlags.saturatedMask(1)
        val vals = List(150) { if (it % 50 < 25) 0.0 else 2000.0 }
        val c = SensorCheck.flex(1, flexOf(vals, flags = { if (it % 50 < 25) ok else ok or mask }))
        assertNotEquals(Level.OK, c.verdict.level)
        assertEquals(0.5, c.stats.saturatedFrac, 1e-9)
        // just under half: still not OK (clipping)
        val d = SensorCheck.flex(1, flexOf(vals, flags = { if (it % 50 < 26) ok else ok or mask }))
        assertEquals(Level.WARN, d.verdict.level)
        assertEquals("Clipping", d.verdict.title)
        // another finger's saturation flag does not count for this one
        val e = SensorCheck.flex(1, flexOf(vals, flags = { ok or GloveFlags.saturatedMask(2) or GloveFlags.saturatedMask(0) }))
        assertEquals(Level.OK, e.verdict.level)
    }

    @Ignore("needs a decision: a sensor that moves by 2000 counts but is on the rail in exactly half of the samples is called " +
        "'Pinned at the rail ... unplugged, broken or shorted' (BAD). That is the picture of a bend that clips (wrong series " +
        "resistor) as much as of a loose wire. Should 'Pinned' also require a small range, and this case read 'Clipping'?")
    @Test
    fun movingButSaturatedHalfTheTimeIsClippingNotUnplugged() {
        val mask = GloveFlags.saturatedMask(1)
        val c = SensorCheck.flex(1, flexOf(List(150) { if (it % 50 < 25) 0.0 else 2000.0 }, flags = { if (it % 50 < 25) ok else ok or mask }))
        assertEquals("Clipping", c.verdict.title)
    }

    @Test
    fun singleSaturatedGlitchDoesNotSpoilAWorkingFinger() {
        val mask = GloveFlags.saturatedMask(1)
        val vals = List(150) { Math.rint(sine(it * dt, 300.0)) }
        // 3 of 150 = 2.0 %: not "more than 2 %"
        assertEquals("Working", SensorCheck.flex(1, flexOf(vals, flags = { if (it < 3) ok or mask else ok })).verdict.title)
        assertEquals("Clipping", SensorCheck.flex(1, flexOf(vals, flags = { if (it < 4) ok or mask else ok })).verdict.title)
    }

    // ================================================================== flex: odd input
    @Test
    fun flexOddInputsNeverCrashAndNeverSayWorkingWithoutData() {
        // empty, one sample, 24 samples
        assertEquals(Level.UNKNOWN, SensorCheck.flex(0, emptyList()).verdict.level)
        assertEquals(0, SensorCheck.flex(0, emptyList()).stats.n)
        assertTrue(SensorCheck.flex(0, emptyList()).stats.range.isNaN())
        assertEquals(Level.UNKNOWN, SensorCheck.flex(1, flexOf(listOf(500.0))).verdict.level)
        val bend24 = List(24) { if (it % 2 == 0) 0.0 else 500.0 }
        assertEquals(Level.UNKNOWN, SensorCheck.flex(1, flexOf(bend24)).verdict.level)
        // exactly MIN_SAMPLES is judged
        assertEquals(25, SensorCheck.MIN_SAMPLES)
        assertEquals(Level.OK, SensorCheck.flex(1, flexOf(bend24 + 0.0)).verdict.level)
        assertEquals(Level.BAD, SensorCheck.flex(1, flexOf(List(25) { 7.0 })).verdict.level)

        // NaN and infinities are not samples: 24 finite ones among 200 are still "no data"
        val junk = List(200) { i -> if (i < 24) (if (i % 2 == 0) 0.0 else 500.0) else listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)[i % 3] }
        val j = SensorCheck.flex(1, flexOf(junk))
        assertEquals(Level.UNKNOWN, j.verdict.level)
        assertEquals(24, j.stats.n)
        // all NaN
        assertEquals(0, SensorCheck.flex(1, flexOf(List(150) { Double.NaN })).stats.n)
        // NaN mixed into a dead channel must not turn into a range
        val deadNan = SensorCheck.flex(1, flexOf(List(150) { if (it % 3 == 0) Double.NaN else 4.0 }))
        assertEquals("Not moving", deadNan.verdict.title)
        assertEquals(100, deadNan.stats.n)
        assertEquals(0.0, deadNan.stats.range, 0.0)

        // wrong-length value arrays: too short for this finger = no sample; longer is fine
        val shortArr = List(150) { GloveSample(it * dt, DoubleArray(2) { 300.0 * (it % 2) }, it * dt, it, ok) }
        assertEquals(Level.UNKNOWN, SensorCheck.flex(4, shortArr).verdict.level)
        assertEquals(Level.UNKNOWN, SensorCheck.flex(2, shortArr).verdict.level)
        assertEquals(150, SensorCheck.flex(1, shortArr).stats.n)
        val empties = List(150) { GloveSample(it * dt, DoubleArray(0), it * dt, it, ok) }
        for (f in 0 until 5) assertEquals(Level.UNKNOWN, SensorCheck.flex(f, empties).verdict.level)
        val all = SensorCheck.flexAll(shortArr + empties)
        assertEquals(Level.UNKNOWN, all.wiring.level)
        assertTrue(all.duplicates.isEmpty())
        assertEquals(Level.UNKNOWN, SensorCheck.flexAll(emptyList()).wiring.level)
        val longArr = List(150) { GloveSample(it * dt, DoubleArray(40) { k -> if (k == 1) 300.0 * (it % 2) else 0.0 }, it * dt, it, ok) }
        assertEquals(Level.OK, SensorCheck.flex(1, longArr).verdict.level)
    }

    @Test
    fun flexAtTheInt16LimitsAndNegativeRanges() {
        // the packet field is int16: the extremes must not overflow anything
        val c = SensorCheck.flex(1, flexOf(List(150) { if (it % 2 == 0) -32768.0 else 32767.0 }))
        assertEquals(Level.OK, c.verdict.level)
        assertEquals(65535.0, c.stats.range, 0.0)
        assertEquals(-32768.0, c.stats.rawMin, 0.0)
        assertEquals(32767.0, c.stats.rawMax, 0.0)
        // a dead channel far from zero (the glove was zeroed with the finger bent, then the sensor died)
        val far = SensorCheck.flex(1, flexOf(List(150) { -32768.0 + it % 3 }))
        assertEquals("Not moving", far.verdict.title)
        assertTrue(far.stats.range >= 0)
        // the detail never shows a negative range
        assertFalse(far.verdict.detail, far.verdict.detail.contains("range -"))
    }

    @Test
    fun flexIgnoresTimestampsAndIsFastOnBigWindows() {
        val r = Random(8)
        val vals = List(10_000) { Math.rint(sine(it * dt, 250.0) + r.nextGaussian() * 2) }
        val inOrder = List(vals.size) { GloveSample(it * dt, DoubleArray(11).also { v -> v[2] = vals[it] }, it * dt, it, ok) }
        val t0 = System.nanoTime()
        val a = SensorCheck.flex(2, inOrder)
        val all = SensorCheck.flexAll(inOrder)
        val ms = (System.nanoTime() - t0) / 1e6
        assertTrue("10 000 samples took $ms ms", ms < 2000)
        assertEquals(Level.OK, a.verdict.level)
        assertEquals(10_000, a.stats.n)
        assertEquals(Level.OK, all.wiring.level)

        // unsorted, duplicate and NaN timestamps: the verdict is about the values only
        val shuffled = inOrder.shuffled(Random(1))
        val sameT = inOrder.map { GloveSample(5.0, it.values, Double.NaN, 0, it.flags) }
        val nanT = inOrder.map { GloveSample(Double.NaN, it.values, Double.NaN, -1, it.flags) }
        for (other in listOf(shuffled, sameT, nanT)) {
            val b = SensorCheck.flex(2, other)
            assertEquals(a.verdict.title, b.verdict.title)
            assertEquals(a.stats.min, b.stats.min, 0.0)
            assertEquals(a.stats.max, b.stats.max, 0.0)
            assertEquals(a.stats.rawMin, b.stats.rawMin, 0.0)
            assertEquals(a.stats.rawMax, b.stats.rawMax, 0.0)
        }
    }

    @Test
    fun percentileEdgesAtSmallWindows() {
        // a flat channel with ONE spike up and ONE spike down must read as flat at every size
        for (n in listOf(25, 26, 50, 51, 100, 101, 150)) {
            val vals = MutableList(n) { 10.0 }
            vals[n / 2] = 900.0
            vals[n / 3] = -900.0
            val c = SensorCheck.flex(1, flexOf(vals))
            assertEquals("n $n", 10.0, c.stats.min, 0.0)
            assertEquals("n $n", 10.0, c.stats.max, 0.0)
            assertEquals("n $n", 0.0, c.stats.range, 0.0)
            assertEquals("n $n", -900.0, c.stats.rawMin, 0.0)
            assertEquals("n $n", 900.0, c.stats.rawMax, 0.0)
            assertEquals("n $n", "Not moving", c.verdict.title)
        }
        // how many spikes on one side a window tolerates: 1 up to n = 50 (2 %..4 % of the window), then 2 % rounded down
        fun tolerated(n: Int): Int {
            var k = 0
            while (true) {
                val vals = MutableList(n) { 10.0 }
                for (i in 0..k) vals[i] = 900.0          // k + 1 spikes
                if (SensorCheck.flex(1, flexOf(vals)).stats.range > 0) return k
                k++
            }
        }
        assertEquals(1, tolerated(25))
        assertEquals(1, tolerated(26))
        assertEquals(1, tolerated(50))
        assertEquals(1, tolerated(51))
        assertEquals(2, tolerated(101))
        assertEquals(3, tolerated(150))
        // a 0..n-1 ramp: the percentiles are monotonic in n and never leave the data
        for (n in 25..300) {
            val c = SensorCheck.flex(1, flexOf(List(n) { it.toDouble() }))
            assertTrue("n $n", c.stats.min >= 0 && c.stats.max <= n - 1 && c.stats.min < c.stats.max)
            assertTrue("n $n", c.stats.min <= Math.ceil(0.02 * n) && c.stats.max >= Math.floor(0.98 * (n - 1)) - 1)
        }
    }

    // ================================================================== flex: cross-talk and shorts
    @Test
    fun wrongFingerWiredTheNumbersShowIt() {
        // the user bends F2; F2's channel is dead and F3's channel moves instead (wires swapped)
        val r = Random(12)
        val s = stream(150) { i, t, v ->
            for (k in 0 until 5) v[k] = Math.rint(r.nextGaussian() * 2)
            v[2] += Math.rint(sine(t, 300.0))
        }
        val all = SensorCheck.flexAll(s)
        assertEquals("Not moving", all.fingers[1].verdict.title)
        // nothing in SensorCheck SAYS "F3 moved instead", but the numbers to say it are there:
        assertEquals(Level.OK, all.fingers[2].verdict.level)
        assertTrue(all.fingers[2].stats.range > 5 * all.fingers[1].stats.range)
    }

    @Ignore("needs a decision: flexAll() only reports two channels as shorted when they are EXACTLY equal in every sample. " +
        "On the real glove two shorted inputs are converted one after the other and each has its own zero, so they differ " +
        "by ADC noise plus a constant and are never exactly equal: the wiring check can not fire on real hardware, yet it " +
        "says 'No shorts' (OK). Proposal: call it a short when range(a - b) is within the noise (e.g. < 15 % of range(a)) " +
        "while a changes by >= MIN_FLEX_RANGE, during a ONE-finger test only (in a whole-hand fist all fingers legitimately " +
        "move together); the tolerance needs data from the real glove. Until then 'No shorts' should read 'not checked'.")
    @Test
    fun shortedChannelsWithAdcNoiseAreReported() {
        val r = Random(13)
        // testing F2; F3 is shorted to it: the same voltage, separate conversions (+-3 counts), zeros differ by 9
        val s = stream(150) { _, t, v ->
            val bend = sine(t, 300.0)
            v[0] = Math.rint(r.nextGaussian() * 2)
            v[1] = Math.rint(bend + r.nextGaussian() * 3)
            v[2] = Math.rint(bend + 9 + r.nextGaussian() * 3)
            v[3] = Math.rint(r.nextGaussian() * 2)
            v[4] = Math.rint(r.nextGaussian() * 2)
        }
        val all = SensorCheck.flexAll(s)
        assertEquals(listOf(1 to 2), all.duplicates)
        assertEquals(Level.BAD, all.wiring.level)
    }

    @Test
    fun exactDuplicatesAreStillFoundAndConstantPairsAreNot() {
        val s = stream(150) { _, t, v ->
            val bend = Math.rint(sine(t, 300.0))
            v[1] = bend; v[3] = bend
            v[0] = 5.0; v[4] = 5.0          // two dead channels with the same constant: not a "short"
            v[2] = Math.rint(sine(t, 300.0, phase = 1.0))
        }
        val all = SensorCheck.flexAll(s)
        assertEquals(listOf(1 to 3), all.duplicates)
        assertEquals(Level.BAD, all.wiring.level)
        assertTrue(all.wiring.detail, all.wiring.detail.contains("F2 = F4"))
        // one sample apart by one count is enough to clear it (this is why real hardware never triggers it)
        val t = s.mapIndexed { i, x -> if (i == 77) GloveSample(x.t, x.values.copyOf().also { it[3] += 1.0 }, x.tArrival, x.seq, x.flags) else x }
        assertTrue(SensorCheck.flexAll(t).duplicates.isEmpty())
    }

    // ================================================================== IMU
    @Test
    fun imuStuckBusIsBadOnceTheMovingTestRan() {
        // the MPU stopped updating: every sample repeats one non-zero reading (flags still say "MPU ok")
        val frozen = stream(200) { _, _, v ->
            v[5] = 0.31; v[6] = -9.74; v[7] = 0.52; v[8] = 0.012; v[9] = -0.004; v[10] = 0.007
        }
        for (c in listOf(SensorCheck.accelerometer(frozen, frozen, true), SensorCheck.gyroscope(frozen, frozen, null))) {
            assertEquals(c.verdict.toString(), Level.BAD, c.verdict.level)
            assertEquals("X, Y, Z not changing", c.verdict.title)
        }
        // a single stuck axis while the others move
        val oneStuck = moving().map { GloveSample(it.t, it.values.copyOf().also { v -> v[9] = 0.25 }, it.tArrival, it.seq, it.flags) }
        val g = SensorCheck.gyroscope(still(), oneStuck, true)
        assertEquals("Y not changing", g.verdict.title)
        assertEquals(listOf(Level.OK, Level.BAD, Level.OK), g.axes.map { it.verdict.level })
        // ... and it does not leak into the accelerometer verdict
        assertEquals(Level.OK, SensorCheck.accelerometer(still(), oneStuck, true).verdict.level)
    }

    @Ignore("needs a decision: an IMU that repeats exactly the same non-zero reading in every sample of the 'hold still' " +
        "window (standard deviation exactly 0: a stuck bus or an MPU that fell asleep, which reads raw 0 = minus the CAL " +
        "offsets) gets 'Quiet at rest' (OK). A live MPU6050 always shows a count or two of noise. Proposal: all three axes " +
        "exactly constant over >= MIN_SAMPLES -> BAD 'Frozen'. NOT fixed here because (1) the real sensor's noise against " +
        "the 0.01 m/s^2 / 0.001 rad/s packet resolution is not measured, and (2) the app's fake glove in " +
        "SensorCheckScreenTest sends a perfectly constant resting IMU and would turn BAD. Today the moving test catches it " +
        "('not changing'), and the runner always runs the moving test after the still one.")
    @Test
    fun imuFrozenAtRestIsNotOk() {
        val frozen = stream(150) { _, _, v ->
            v[5] = 0.31; v[6] = -9.74; v[7] = 0.52; v[8] = 0.012; v[9] = -0.004; v[10] = 0.007
        }
        assertNotEquals(Level.OK, SensorCheck.accelerometer(frozen, emptyList(), true).verdict.level)
        assertNotEquals(Level.OK, SensorCheck.gyroscope(frozen, emptyList(), true).verdict.level)
    }

    @Test
    fun imuVibratingTableIsNoisyNotBroken() {
        val r = Random(21)
        val shaky = stream(150) { _, _, v ->
            for (k in 5 until 8) v[k] = r.nextGaussian() * 0.8      // 0.8 m/s2 rms of vibration
            for (k in 8 until 11) v[k] = r.nextGaussian() * 0.09
        }
        val a = SensorCheck.accelerometer(shaky, moving(), true)
        val g = SensorCheck.gyroscope(shaky, moving(), true)
        assertEquals(Level.WARN, a.verdict.level)
        assertEquals("X, Y, Z noisy at rest", a.verdict.title)
        assertEquals(Level.WARN, g.verdict.level)
        // a hand held in the air with a slight tremor (0.15 m/s2, 0.02 rad/s rms) is fine
        val tremor = stream(150) { _, _, v ->
            for (k in 5 until 8) v[k] = r.nextGaussian() * 0.15
            for (k in 8 until 11) v[k] = r.nextGaussian() * 0.02
        }
        assertEquals(Level.OK, SensorCheck.accelerometer(tremor, moving(), true).verdict.level)
        assertEquals(Level.OK, SensorCheck.gyroscope(tremor, moving(), true).verdict.level)
    }

    @Test
    fun oneFailedMpuReadDoesNotChangeTheVerdict() {
        // the firmware sends 0 for all six values of a packet whose I2C read failed (flag bit0 stays set).
        // Hand resting 25 degrees away from the pose it was zeroed in: acc reads (4.1, 0, -0.9) instead of ~0.
        val r = Random(22)
        val rest = stream(150) { i, _, v ->
            restImu(v, r); v[5] += 4.1; v[7] -= 0.9
            if (i == 70) for (k in 5 until 11) v[k] = 0.0
        }
        val mov = moving().mapIndexed { i, s ->
            if (i == 90) GloveSample(s.t, s.values.copyOf().also { v -> for (k in 5 until 11) v[k] = 0.0 }, s.tArrival, s.seq, s.flags) else s
        }
        val a = SensorCheck.accelerometer(rest, mov, true)
        val g = SensorCheck.gyroscope(rest, mov, true)
        assertEquals(a.verdict.toString(), Level.OK, a.verdict.level)
        assertEquals(g.verdict.toString(), Level.OK, g.verdict.level)
        assertFalse(a.mpuMissing)
    }

    @Ignore("needs a decision: with the hand resting far from the pose it was zeroed in (acc Z reads -9 instead of 0), TWO " +
        "failed MPU reads in 3 s (zeros) lift the at-rest standard deviation over 0.5 m/s^2 and the accelerometer reads " +
        "'Noisy at rest'. Failed reads are worth reporting, but as 'N failed reads', not as noise. Proposal: count samples " +
        "whose six IMU values are all exactly 0 while the flag says MPU ok, report them, and leave them out of the statistics.")
    @Test
    fun twoFailedMpuReadsAreNotCalledNoise() {
        val r = Random(23)
        val rest = stream(150) { i, _, v ->
            restImu(v, r); v[7] -= 9.0
            if (i == 40 || i == 110) for (k in 5 until 11) v[k] = 0.0
        }
        val a = SensorCheck.accelerometer(rest, moving(), true)
        assertNotEquals("Z noisy at rest", a.verdict.title)
    }

    @Test
    fun mpuFlagShareBoundaries() {
        fun half(clear: Int, n: Int = 150) = Random(24).let { r ->
            stream(n, flags = { if (it < clear) GloveFlags.CALIBRATED else ok }) { i, _, v -> if (i >= clear) restImu(v, r) }
        }
        // exactly 50 % is not "most": the MPU came back at a CAL in the middle of the window (the only
        // way the firmware's flag changes) and works now
        assertNull(SensorCheck.mpuMissingReason(half(75), null))
        assertNotNull(SensorCheck.mpuMissingReason(half(76), null))
        assertNull(SensorCheck.mpuMissingReason(half(74), true))
        // flags beat a stale "MPU:OK" text
        val dead = half(150)
        val c = SensorCheck.gyroscope(dead, dead, true)
        assertTrue(c.mpuMissing)
        assertEquals(Level.BAD, c.verdict.level)
        assertTrue(c.axes.all { it.verdict.title == "MPU missing" })
        // all-zero needs MIN_SAMPLES: 24 zero samples say nothing yet
        val z24 = stream(24) { _, _, _ -> }
        assertNull(SensorCheck.mpuMissingReason(z24, null))
        assertEquals(Level.UNKNOWN, SensorCheck.accelerometer(z24, emptyList(), null).verdict.level)
        assertNotNull(SensorCheck.mpuMissingReason(stream(25) { _, _, _ -> }, null))
        // one non-zero value anywhere in the window = not "all zeros"
        assertNull(SensorCheck.mpuMissingReason(stream(150) { i, _, v -> if (i == 149) v[10] = 0.001 }, null))
        // short value arrays are skipped, not read out of bounds
        val short = List(150) { GloveSample(it * dt, DoubleArray(7), it * dt, it, 0) }
        assertNull(SensorCheck.mpuMissingReason(short, null))
        assertEquals(Level.UNKNOWN, SensorCheck.gyroscope(short, short, null).verdict.level)
    }

    @Ignore("needs a decision: when the last status text says MPU:MISSING but every sample of the window has the 'MPU ok' " +
        "flag and live, moving values, the verdict is still 'MPU missing' (the existing test mpuMissingByStatus pins it). " +
        "The flag is the same firmware variable, sent 50 times a second, so it is the fresher evidence. Should the flags " +
        "win when there are >= MIN_SAMPLES samples? (Low priority: the firmware re-sends MPU:OK / CAL:DONE mpu=1 whenever " +
        "the state changes, so the text is rarely stale.)")
    @Test
    fun freshFlagsBeatAStaleMissingText() {
        assertFalse(SensorCheck.gyroscope(still(), moving(), false).mpuMissing)
    }

    @Test
    fun imuNaNAndShortSamples() {
        val r = Random(25)
        val withNan = stream(200, t0 = 200.0) { i, t, v ->
            restImu(v, r)
            for (a in 0 until 3) { v[5 + a] += sine(t, 6.0, 0.5, a * 2.0); v[8 + a] += sine(t, 2.0, 0.5, a * 2.0) }
            if (i % 4 == 0) { v[6] = Double.NaN; v[9] = Double.POSITIVE_INFINITY }
        }
        val a = SensorCheck.accelerometer(still(), withNan, true)
        assertEquals(Level.OK, a.verdict.level)
        assertEquals(150, a.axes[1].stats.moveN)
        assertEquals(200, a.axes[0].stats.moveN)
        assertTrue(a.axes.all { it.stats.moveRange!!.isFinite() && it.stats.restStd!!.isFinite() })
        assertEquals(Level.OK, SensorCheck.gyroscope(still(), withNan, true).verdict.level)
        // an axis that is NaN in every sample: no data for it, and the sensor is not "Working"
        val yGone = moving().map { GloveSample(it.t, it.values.copyOf().also { v -> v[9] = Double.NaN }, it.tArrival, it.seq, it.flags) }
        val g = SensorCheck.gyroscope(yGone.take(150), yGone, true)
        assertEquals(Level.UNKNOWN, g.axes[1].verdict.level)
        assertNotEquals(Level.OK, g.verdict.level)
    }

    @Test
    fun gyroRotationAboutOneAxisOnlyIsAWarningThatSaysWhatToDo() {
        // "Rotate the wrist back and forth" taken literally: a forearm roll. X swings by 6 rad/s, the
        // other two axes only get the 10 % that leaks over from the sensor not sitting square.
        val r = Random(26)
        val roll = stream(200) { _, t, v ->
            restImu(v, r)
            v[8] += sine(t, 3.0, 1.0); v[9] += sine(t, 0.2, 1.0); v[10] += sine(t, 0.2, 1.0, 1.0)
        }
        val g = SensorCheck.gyroscope(still(), roll, true)
        assertEquals(Level.WARN, g.verdict.level)                  // not BAD: the axes are alive
        assertEquals("Y, Z barely changing", g.verdict.title)
        assertTrue(g.verdict.detail, g.verdict.detail.contains("every axis"))
        assertEquals(Level.OK, g.axes[0].verdict.level)
    }

    @Ignore("needs a decision: a healthy gyro whose user rotated about ONE axis cleanly (the other two axes show only their " +
        "live at-rest noise, range ~0.01 rad/s) gets BAD 'Y, Z not changing', the same words as a dead axis. The runner's " +
        "prompt is 'Rotate the wrist back and forth', which describes exactly a one-axis roll. Either the prompt must ask " +
        "for three movements (roll, wave up/down, wave left/right), or an axis that still shows live noise should be WARN " +
        "'not moved' and only an exactly constant axis BAD. Same for the accelerometer.")
    @Test
    fun gyroCleanOneAxisRotationIsNotCalledDead() {
        val r = Random(27)
        val roll = stream(200) { _, t, v -> restImu(v, r); v[8] += sine(t, 3.0, 1.0) }
        val g = SensorCheck.gyroscope(still(), roll, true)
        assertNotEquals(g.verdict.toString(), Level.BAD, g.verdict.level)
    }

    /** Gravity as the zeroed accelerometer sees it after tilting by (roll, pitch) from the zeroing pose (flat). */
    private fun tilt(v: DoubleArray, rollDeg: Double, pitchDeg: Double) {
        val a = Math.toRadians(rollDeg)
        val b = Math.toRadians(pitchDeg)
        v[5] += 9.81 * Math.sin(b)
        v[6] += -9.81 * Math.sin(a) * Math.cos(b)
        v[7] += 9.81 * Math.cos(a) * Math.cos(b) - 9.81
    }

    @Test
    fun accTiltGeometry() {
        val r = Random(28)
        // +-60 degrees of roll and of pitch, one after the other: every axis clears 3 m/s2
        val big = stream(200) { i, t, v -> restImu(v, r); if (i < 100) tilt(v, sine(t, 60.0, 1.0), 0.0) else tilt(v, 0.0, sine(t, 60.0, 1.0)) }
        val a = SensorCheck.accelerometer(still(), big, true)
        assertEquals(a.verdict.toString(), Level.OK, a.verdict.level)
        assertEquals("Working", a.verdict.title)
        // +-30 degrees both ways: X and Y are fine, Z (which only loses 1.3 m/s2) is a warning with the hint
        val mid = stream(200) { i, t, v -> restImu(v, r); if (i < 100) tilt(v, sine(t, 30.0, 1.0), 0.0) else tilt(v, 0.0, sine(t, 30.0, 1.0)) }
        val m = SensorCheck.accelerometer(still(), mid, true)
        assertEquals(Level.WARN, m.verdict.level)
        assertEquals("Z barely changing", m.verdict.title)
        assertTrue(m.verdict.detail.contains("tilt the hand further"))
    }

    @Ignore("needs a decision: a healthy accelerometer tilted gently (+-15 degrees to every side) gets BAD 'Z not changing': " +
        "the axis along gravity only changes by 9.81*(1-cos 15) = 0.33 m/s^2, under the 0.5 'dead' limit. Z needs a tilt of " +
        "more than 46 degrees to clear 3.0 and more than 18 degrees just to leave 'dead'. And a tilt about one axis only " +
        "leaves the axis it turns about unchanged -> BAD as well. Proposal: BAD only for an exactly constant axis, WARN " +
        "'barely changing' otherwise; and make the prompt explicit: 'turn the palm up, then point the fingers down'.")
    @Test
    fun accGentleTiltIsNotCalledDead() {
        val r = Random(29)
        val gentle = stream(200) { i, t, v -> restImu(v, r); if (i < 100) tilt(v, sine(t, 15.0, 1.0), 0.0) else tilt(v, 0.0, sine(t, 15.0, 1.0)) }
        val a = SensorCheck.accelerometer(still(), gentle, true)
        assertNotEquals(a.verdict.toString(), Level.BAD, a.verdict.level)
    }

    @Test
    fun imuWindowsOfDifferentSizes() {
        // only the moving window: judged, and the text says the rest was not tested
        val m = SensorCheck.accelerometer(emptyList(), moving(), null)
        assertEquals(Level.OK, m.verdict.level)
        assertTrue(m.verdict.detail.contains("rest not tested"))
        // a still window of 24 samples is "not tested", not "quiet"
        val s24 = SensorCheck.gyroscope(still().take(24), emptyList(), null)
        assertEquals(Level.UNKNOWN, s24.verdict.level)
        // 25 is judged
        assertEquals("Quiet at rest", SensorCheck.gyroscope(still().take(25), emptyList(), null).verdict.title)
        // the user was told to move but kept still: never OK
        val lazy = SensorCheck.accelerometer(still(1), still(5), true)
        assertEquals(Level.BAD, lazy.verdict.level)
    }

    // ================================================================== link
    @Test
    fun linkAtTheThresholds() {
        fun l(rate: Double, packets: Long = 9900, dropped: Long = 0, bad: Long = 0, rtt: Double? = null) =
            SensorCheck.link(true, rate, packets, dropped, bad, rtt)
        assertEquals(40.0, Quality.MIN_GLOVE_HZ, 0.0)
        assertEquals(Level.OK, l(40.0).level)                         // exactly MIN_GLOVE_HZ
        assertEquals("Slow", l(39.999).title)
        assertEquals("Slow", l(20.0).title)                           // exactly half: slow, not "very slow"
        assertEquals("Very slow", l(19.999).title)
        assertEquals(Level.BAD, l(0.0).level)
        assertEquals(Level.BAD, l(-3.0).level)
        assertEquals(Level.BAD, l(Double.NaN).level)
        assertNotEquals(Level.OK, l(Double.POSITIVE_INFINITY).level)  // a broken rate meter is not "Working"
        assertEquals(Level.BAD, l(Double.NEGATIVE_INFINITY).level)
        // loss: exactly 1 % passes, a little more warns; exactly 10 % is bad
        assertEquals(Level.OK, l(50.0, 9900, 100).level)
        assertEquals(Level.WARN, l(50.0, 9899, 101).level)
        assertEquals(Level.WARN, l(50.0, 9001, 999).level)
        assertEquals(Level.BAD, l(50.0, 9000, 1000).level)
        // rtt: exactly the limit passes
        assertEquals(Level.OK, l(50.0, rtt = 150.0).level)
        assertEquals("Slow replies", l(50.0, rtt = 150.01).title)
        assertEquals(Level.OK, l(50.0, rtt = 0.0).level)
    }

    @Test
    fun linkOddCounters() {
        // connected but nothing arrived
        val none = SensorCheck.link(true, 50.0, 0, 0, 0, 20.0)
        assertEquals(Level.BAD, none.level)
        assertEquals("No data", none.title)
        assertEquals("No data", SensorCheck.link(true, 50.0, -5, 0, 0, null).title)
        assertTrue(SensorCheck.link(true, 0.0, 0, 0, 7, null).detail.contains("7 packets could not be read"))
        // not connected wins over everything
        assertEquals("Not connected", SensorCheck.link(false, 50.0, 5000, 0, 0, 20.0).title)
        // more lost than received
        val worse = SensorCheck.link(true, 50.0, 10, 5000, 0, null)
        assertEquals(Level.BAD, worse.level)
        assertEquals("Dropping packets", worse.title)
        // counters that wrapped negative do not become a negative loss or a crash
        val wrapped = SensorCheck.link(true, 50.0, 5000, -40, -3, null)
        assertEquals(Level.OK, wrapped.level)
        assertFalse(wrapped.detail, wrapped.detail.contains("-"))
        // every packet unreadable-ish
        assertEquals(Level.WARN, SensorCheck.link(true, 50.0, 100, 0, 100000, null).level)
        // a negative or non-finite reply time was not measured: never shown, never "slow"
        for (rtt in listOf(-5.0, -0.001, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            val v = SensorCheck.link(true, 50.0, 5000, 0, 0, rtt)
            assertEquals("rtt $rtt", Level.OK, v.level)
            assertFalse("rtt $rtt: ${v.detail}", v.detail.contains("reply"))
        }
        // huge counters
        assertEquals(Level.OK, SensorCheck.link(true, 50.0, Long.MAX_VALUE / 4, 10, 10, 30.0).level)
    }

    @Test
    fun cameraAndHandOddNumbers() {
        assertEquals(Level.BAD, SensorCheck.camera(Double.NaN, null).level)
        assertEquals(Level.BAD, SensorCheck.camera(-1.0, 5.0).level)
        assertEquals(Level.OK, SensorCheck.camera(30.0, Double.NaN).level)
        assertEquals(Level.UNKNOWN, SensorCheck.handTracking(Double.NaN, 500).level)
        assertEquals(Level.UNKNOWN, SensorCheck.handTracking(1.0, 29).level)
        assertEquals(Level.UNKNOWN, SensorCheck.handTracking(1.0, -1).level)
        assertEquals(Level.BAD, SensorCheck.handTracking(-0.2, 90).level)
        assertEquals(Level.BAD, SensorCheck.handTracking(0.0, 30).level)
        assertEquals(Level.OK, SensorCheck.handTracking(Quality.MIN_DETECTED, 30).level)
    }

    // ================================================================== summary
    @Test
    fun summaryEdges() {
        val okV = Verdict(Level.OK, "Working", "d")
        val bad = Verdict(Level.BAD, "Not moving", "d")
        val warn = Verdict(Level.WARN, "Clipping", "d")
        val unk = Verdict(Level.UNKNOWN, "No data", "d")
        assertEquals("Nothing tested yet", SensorCheck.summary(emptyMap()))
        assertEquals("Nothing tested yet", SensorCheck.summary(LinkedHashMap()))
        // all unknown: nothing is "OK"
        val allUnknown = SensorCheck.summary(linkedMapOf("F1" to unk, "camera" to unk))
        assertEquals("F1 no data · camera no data", allUnknown)
        assertFalse(allUnknown.contains("OK"))
        // only problems: no "everything else OK"
        assertEquals("F1 not moving · F2 clipping", SensorCheck.summary(linkedMapOf("F1" to bad, "F2" to warn)))
        // 12 problems: all there, in the map's order, problems before unknowns
        val many = LinkedHashMap<String, Verdict>()
        for (i in 1..12) many["S$i"] = if (i % 3 == 0) unk else if (i % 2 == 0) warn else bad
        many["last"] = okV
        val text = SensorCheck.summary(many)
        val parts = text.split(" · ")
        assertEquals(13, parts.size)
        assertEquals("everything else OK", parts.last())
        assertEquals(listOf("S1", "S2", "S4", "S5", "S7", "S8", "S10", "S11", "S3", "S6", "S9", "S12"), parts.dropLast(1).map { it.substringBefore(' ') })
        assertEquals(text, SensorCheck.summary(many))                     // stable
        // keys are copied as they are; only the title's first letter is lowered, and not for abbreviations
        assertEquals("gYrOsCoPe Z not changing · GLOVE LINK very slow · MPU MPU missing · x OK-ish",
            SensorCheck.summary(linkedMapOf(
                "gYrOsCoPe" to Verdict(Level.BAD, "Z not changing", "d"),
                "GLOVE LINK" to Verdict(Level.BAD, "Very slow", "d"),
                "MPU" to Verdict(Level.BAD, "MPU missing", "d"),
                "x" to Verdict(Level.WARN, "OK-ish", "d"),
            )))
        // odd titles do not crash
        assertEquals("a  · b X · everything else OK", SensorCheck.summary(linkedMapOf(
            "a" to Verdict(Level.BAD, "", "d"), "b" to Verdict(Level.WARN, "X", "d"), "c" to okV)))
        // one OK only
        assertEquals("Everything OK", SensorCheck.summary(mapOf("F1" to okV)))
    }

    // ================================================================== FlexCalibrator
    private val openPose = doubleArrayOf(3.0, -2.0, 5.0, 0.0, -4.0)
    private val fistPose = doubleArrayOf(820.0, 760.0, 905.0, 688.0, 540.0)

    /**
     * A fake glove (a sample every 20 ms unless `silent`) and a UI ticker with its own schedule.
     * The user follows the screen `reaction` seconds late. zeroAt: glove re-zero times (rel s):
     * from then on the glove subtracts the pose it had at that moment, like the firmware's CAL.
     */
    private inner class Sim(
        val cal: FlexCalibrator,
        val tickGap: (n: Int, r: Random) -> Double = { _, _ -> 0.1 },
        val reaction: Double = 0.0,
        val silent: (rel: Double) -> Boolean = { false },
        val link: (rel: Double) -> Boolean = { true },
        val pose: ((shownFist: Boolean, rel: Double) -> DoubleArray)? = null,
        val status: (rel: Double) -> String? = { null },
        val zeroAt: List<Double> = emptyList(),
        val valuesSize: Int = 11,
        val t0: Double = 5000.0,
        seed: Long = 42,
    ) {
        val buf = ArrayList<GloveSample>()
        val captured = ArrayList<List<GloveSample>>()
        val phaseAt = ArrayList<Pair<Double, FlexCalibrator.Phase>>()      // (rel time of the tick, phase after it)
        var ticks = 0
        var tEnd = Double.NaN
        private val r = Random(seed)
        private val shown = ArrayList<Pair<Double, Boolean>>()             // (rel, the screen says FIST)
        private var offset = DoubleArray(5)
        private var zeroed = 0

        private fun shownFistAt(rel: Double): Boolean = shown.lastOrNull { it.first <= rel }?.second ?: false

        fun run(maxSec: Double = 30.0): Sim {
            var nextTick = 0.0
            var k = 0
            while (k * dt <= maxSec && !cal.finished) {
                val rel = k * dt
                val t = t0 + rel
                val p = pose?.invoke(shownFistAt(rel - reaction), rel) ?: if (shownFistAt(rel - reaction)) fistPose else openPose
                if (zeroed < zeroAt.size && rel >= zeroAt[zeroed]) {
                    offset = DoubleArray(5) { offset[it] + p[it] - offset[it] }
                    zeroed++
                }
                if (!silent(rel)) {
                    val v = DoubleArray(valuesSize)
                    for (i in 0 until minOf(5, valuesSize)) v[i] = p[i] - offset[i] + Math.rint(r.nextGaussian() * 2)
                    buf += GloveSample(t, v, t + 0.01, k, ok)
                }
                if (rel >= nextTick - 1e-9) {
                    status(rel)?.let { cal.onGloveStatus(it) }
                    val ph = cal.tick(t, link(rel), { span -> buf.filter { it.t >= t - span }.also { captured += it } }, buf.lastOrNull()?.t)
                    ticks++
                    phaseAt += rel to ph
                    shown += rel to (ph == FlexCalibrator.Phase.FIST)
                    assertTrue(cal.progress in 0.0..1.0)
                    assertTrue(cal.overallProgress in 0.0..1.0)
                    assertTrue(cal.secondsLeft in 0.0..FlexCalibration.HOLD_SEC)
                    tEnd = rel
                    nextTick = rel + tickGap(ticks, r)
                }
                k++
            }
            return this
        }

        fun firstTickIn(p: FlexCalibrator.Phase): Double = phaseAt.first { it.second == p }.first
    }

    private fun jitter(n: Int, r: Random): Double = 0.02 + r.nextDouble() * 0.88       // 20 ms .. 900 ms

    @Test
    fun calibratorJitteryTicksStillEqualFromSamplesAndNeverMixPoses() {
        for (seed in 0L until 30) {
            // the user needs 0.8 s to follow the screen; the glove pauses for its CAL at 0.1..1.3 s
            val sim = Sim(FlexCalibrator(), tickGap = ::jitter, reaction = 0.8, silent = { it > 0.1 && it < 1.3 }, seed = seed).run()
            val cal = sim.cal
            assertEquals("seed $seed: ${cal.failureReason}", FlexCalibrator.Phase.DONE, cal.phase)
            assertEquals(2, sim.captured.size)
            val (o, c) = sim.captured
            val expect = FlexCalibration.fromSamples(o.map { it.values }, c.map { it.values })
            for (i in 0 until 5) {
                assertEquals(expect.open[i], cal.result!!.open[i], 0.0)
                assertEquals(expect.closed[i], cal.result!!.closed[i], 0.0)
                assertEquals(openPose[i], cal.result!!.open[i], 2.0)
                assertEquals(fistPose[i], cal.result!!.closed[i], 2.0)
            }
            // every averaged sample is from the last second before its tick, inside its own phase,
            // and of the right pose (no open-hand sample in the fist average, whatever the tick did)
            val tOpen = sim.t0 + sim.firstTickIn(FlexCalibrator.Phase.OPEN)
            val tFist = sim.t0 + sim.firstTickIn(FlexCalibrator.Phase.FIST)
            assertTrue(o.all { it.t >= tOpen && it.t <= tFist && it.t >= tFist - FlexCalibration.AVG_SEC - 1e-9 })
            assertTrue(c.all { it.t >= tFist && it.t >= sim.t0 + sim.tEnd - FlexCalibration.AVG_SEC - 1e-9 })
            assertTrue(o.all { it.values[0] < 50 })
            assertTrue("seed $seed", c.all { it.values[0] > 700 })
            // each hold lasted at least HOLD_SEC, however late the ticks came
            assertTrue(tFist - tOpen >= FlexCalibration.HOLD_SEC - 1e-9)
            assertTrue(sim.t0 + sim.tEnd - tFist >= FlexCalibration.HOLD_SEC - 1e-9)
        }
    }

    @Test
    fun calibratorTenSecondTickGaps() {
        // the UI thread hangs for 10 s in each phase while the glove keeps streaming: late, but still right
        val gaps = mapOf(2 to 10.0, 6 to 10.0, 9 to 10.0)
        val sim = Sim(FlexCalibrator(), tickGap = { n, _ -> gaps[n] ?: 0.1 }, reaction = 0.5).run(60.0)
        assertEquals(sim.cal.failureReason, FlexCalibrator.Phase.DONE, sim.cal.phase)
        for (i in 0 until 5) {
            assertEquals(openPose[i], sim.cal.result!!.open[i], 2.0)
            assertEquals(fistPose[i], sim.cal.result!!.closed[i], 2.0)
        }
        // the fist hold starts when the screen first SHOWS the fist, so a late tick cannot shorten it
        val tFist = sim.firstTickIn(FlexCalibrator.Phase.FIST)
        assertTrue(sim.tEnd - tFist >= FlexCalibration.HOLD_SEC - 1e-9)
    }

    @Test
    fun calibratorTimeGoingBackwardsLosesNoHoldTime() {
        // the clock jumps back by 100 s in the middle of OPEN (samples keep the same clock)
        val cal = FlexCalibrator(waitZero = false)
        val buf = ArrayList<GloveSample>()
        var shift = 0.0
        var doneAt = Double.NaN
        var fistAt = Double.NaN
        var k = 0
        while (k * dt < 20 && !cal.finished) {
            val rel = k * dt
            if (rel >= 1.5) shift = -100.0
            val t = 5000.0 + rel + shift
            val p = if (cal.phase == FlexCalibrator.Phase.FIST) fistPose else openPose
            buf += GloveSample(t, DoubleArray(11).also { v -> for (i in 0 until 5) v[i] = p[i] }, t, k, ok)
            if (k % 5 == 0) {
                val before = cal.phase
                cal.tick(t, true, { span -> buf.filter { it.t >= t - span && it.t <= t } }, buf.last().t)
                if (before == FlexCalibrator.Phase.OPEN && cal.phase == FlexCalibrator.Phase.FIST) fistAt = rel
                if (cal.finished) doneAt = rel
            }
            k++
        }
        assertEquals(cal.failureReason, FlexCalibrator.Phase.DONE, cal.phase)
        assertEquals(3.0, fistAt, 0.11)
        assertEquals(6.0, doneAt, 0.21)
        assertEquals(fistPose[2], cal.result!!.closed[2], 1e-9)
    }

    @Test
    fun calibratorLinkFlapForOneTickStopsIt() {
        // a single tick without the link ends the routine: a reconnect means a new connection, and
        // the screens tie a calibration to its connection id
        for (flapAt in listOf(0.0, 1.0, 3.5, 5.0, 7.9)) {
            val sim = Sim(FlexCalibrator(), link = { !(it >= flapAt && it < flapAt + 0.1) }).run()
            assertEquals("flap at $flapAt", FlexCalibrator.Phase.FAILED, sim.cal.phase)
            assertEquals(FlexCalibrator.Failure.LINK_LOST, sim.cal.failure)
            assertTrue(sim.cal.aborted)
            assertNull(sim.cal.result)
            assertEquals(flapAt, sim.tEnd, 0.11)
        }
    }

    @Test
    fun calibratorNoSampleEverStallsAndNeverFinishes() {
        for (cal in listOf(FlexCalibrator(), FlexCalibrator(finger = 2, base = FlexCalibration(openPose, fistPose)))) {
            var t = 900.0
            var calls = 0
            while (t < 930.0 && !cal.finished) {
                cal.tick(t, true, { calls++; emptyList() }, null)
                t += 0.1
            }
            assertEquals(FlexCalibrator.Phase.FAILED, cal.phase)
            assertEquals(FlexCalibrator.Failure.STALLED, cal.failure)
            assertTrue("stalled after ${t - 900.0} s", t - 900.0 <= FlexCalibrator.STALL_SEC + 0.25)
            assertEquals(0, calls)
            assertNull(cal.result)
        }
        // a non-finite sample time counts as "no sample", not as "fresh"
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            val cal = FlexCalibrator()
            var t = 0.0
            while (t < 30.0 && !cal.finished) { cal.tick(t, true, { emptyList() }, bad); t += 0.1 }
            assertEquals("lastSampleT $bad", FlexCalibrator.Failure.STALLED, cal.failure)
        }
    }

    @Test
    fun calibratorGloveStopsMidHold() {
        // silent for 3 s in the middle of the fist: gone
        val gone = Sim(FlexCalibrator(waitZero = false), silent = { it > 3.2 && it < 6.5 }).run()
        assertEquals(FlexCalibrator.Failure.STALLED, gone.cal.failure)
        // silent for the last 2 s of the hold (under STALL_SEC): not "stalled", but refused for lack of samples
        val late = Sim(FlexCalibrator(waitZero = false), silent = { it > 4.0 && it < 7.0 }).run()
        assertEquals(FlexCalibrator.Failure.REJECTED, late.cal.failure)
        assertNull(late.cal.result)
        // silent for 1.5 s and back 1.2 s before the end of the fist hold: fine, a full last second is there
        val blip = Sim(FlexCalibrator(waitZero = false), silent = { it > 3.3 && it < 4.8 }).run()
        assertEquals(blip.cal.failureReason, FlexCalibrator.Phase.DONE, blip.cal.phase)
        // silent during most of the last second of the open hold: too few samples, said so
        val starved = Sim(FlexCalibrator(waitZero = false), silent = { it > 2.2 && it < 3.4 }).run()
        assertEquals(FlexCalibrator.Phase.FAILED, starved.cal.phase)
        assertEquals(FlexCalibrator.Failure.REJECTED, starved.cal.failure)
        assertTrue(starved.cal.failureReason, starved.cal.failureReason!!.contains("too few glove samples"))
        assertFalse(starved.cal.aborted)
    }

    @Test
    fun calibratorSecondZeroDuringAHoldIsRefused() {
        val done1 = "CAL:DONE flex=1800,1790,1810,1805,1795 acc=0.100,0.200,9.800 gyro=0.0010,0.0020,0.0030 mpu=1"
        val done2 = "CAL:DONE flex=2600,2550,2710,2490,2340 acc=0.100,0.200,9.800 gyro=0.0010,0.0020,0.0030 mpu=1"
        // Somebody presses BOOT 2.7 s into the fist hold: the glove re-zeroes on the fist. The last
        // second before the end of the hold still holds 30 fist samples on the OLD zero, so without
        // the status the result would look perfect while the glove's zero has moved by ~800 counts.
        fun own(rel: Double): String? = if (rel < 0.1) null else if (rel < 0.5) "CAL:START keep glove still" else done1
        val pause = { rel: Double -> rel > 0.1 && rel < 0.5 }
        val boot = Sim(FlexCalibrator(), silent = pause, status = ::own).run().firstTickIn(FlexCalibrator.Phase.FIST) + 2.7
        val silent = { rel: Double -> pause(rel) || (rel > boot && rel < boot + 1.2) }
        // the screen only ever shows the routine's own status: nothing can be noticed
        val unseen = Sim(FlexCalibrator(), silent = silent, zeroAt = listOf(boot), status = ::own).run()
        assertEquals(unseen.cal.failureReason, FlexCalibrator.Phase.DONE, unseen.cal.phase)
        assertTrue(unseen.cal.result!!.closed[0] > 700)                  // ... on a zero the glove no longer has

        fun status(rel: Double): String? = if (rel < boot) own(rel) else if (rel < boot + 0.2) "CAL:START keep glove still" else done2
        val sim = Sim(FlexCalibrator(), silent = silent, zeroAt = listOf(boot), status = ::status).run()
        assertEquals(FlexCalibrator.Phase.FAILED, sim.cal.phase)
        assertEquals(FlexCalibrator.Failure.REJECTED, sim.cal.failure)
        assertTrue(sim.cal.failureReason, sim.cal.failureReason!!.contains("zeroed again"))
        assertNull(sim.cal.result)

        // the routine's own CAL:START / CAL:DONE, repeated on every tick as the screens do, is fine
        val normal = Sim(FlexCalibrator(), silent = { it > 0.1 && it < 0.5 },
            status = { if (it < 0.1) null else if (it < 0.5) "CAL:START keep glove still" else done1 }).run()
        assertEquals(normal.cal.failureReason, FlexCalibrator.Phase.DONE, normal.cal.phase)
        // also when the CAL:DONE only shows up after WAIT_ZERO already ended on the pause
        val late = Sim(FlexCalibrator(), silent = { it > 0.1 && it < 0.9 }, status = { if (it < 2.0) null else done1 }).run()
        assertEquals(late.cal.failureReason, FlexCalibrator.Phase.DONE, late.cal.phase)
        // other texts never matter
        val chatter = Sim(FlexCalibrator(), status = { if (it < 3.0) "PONG:4" else "MPU:OK" }).run()
        assertEquals(FlexCalibrator.Phase.DONE, chatter.cal.phase)

        // single-finger mode never zeroes: any CAL text after the start means the base no longer fits
        val base = FlexCalibration(openPose, fistPose)
        for (text in listOf("CAL:START keep glove still", done2)) {
            val one = Sim(FlexCalibrator(finger = 1, base = base), status = { if (it > 2.0) text else null }).run()
            assertEquals(text, FlexCalibrator.Failure.REJECTED, one.cal.failure)
        }
        // after the end nothing changes any more
        normal.cal.onGloveStatus(done2)
        normal.cal.tick(1e6, false, { emptyList() }, null)
        assertEquals(FlexCalibrator.Phase.DONE, normal.cal.phase)
    }

    @Test
    fun calibratorTicksAfterTheEndChangeNothing() {
        val sim = Sim(FlexCalibrator()).run()
        val cal = sim.cal
        assertEquals(FlexCalibrator.Phase.DONE, cal.phase)
        val result = cal.result
        var calls = 0
        for (t in listOf(sim.t0 + 100, sim.t0 - 100, Double.NaN, Double.MAX_VALUE)) {
            assertEquals(FlexCalibrator.Phase.DONE, cal.tick(t, false, { calls++; emptyList() }, null))
        }
        assertEquals(0, calls)
        assertTrue(cal.result === result)
        assertNull(cal.failure)
        assertEquals(1.0, cal.overallProgress, 0.0)

        val failed = Sim(FlexCalibrator(), link = { it < 1.0 }).run().cal
        val why = failed.failureReason
        assertEquals(FlexCalibrator.Phase.FAILED, failed.tick(9e9, true, { calls++; buf() }, 9e9))
        assertEquals(0, calls)
        assertEquals(why, failed.failureReason)
        assertNull(failed.result)
    }

    private fun buf(): List<GloveSample> = stream(100) { _, _, v -> for (i in 0 until 5) v[i] = fistPose[i] }

    @Test
    fun calibratorSingleFingerEdges() {
        // a base whose other fingers are NaN (never calibrated): only the finger is filled in, nothing is invented
        val nanBase = FlexCalibration(DoubleArray(5) { Double.NaN }, DoubleArray(5) { Double.NaN })
        val sim = Sim(FlexCalibrator(finger = 3, base = nanBase)).run()
        assertEquals(sim.cal.failureReason, FlexCalibrator.Phase.DONE, sim.cal.phase)
        val res = sim.cal.result!!
        for (i in 0 until 5) {
            if (i == 3) {
                assertEquals(openPose[3], res.open[3], 2.0)
                assertEquals(fistPose[3], res.closed[3], 2.0)
            } else {
                assertTrue(res.open[i].isNaN() && res.closed[i].isNaN())
            }
        }
        assertTrue(nanBase.open.all { it.isNaN() })                 // the base itself is untouched
        // finger out of range
        for (bad in listOf(-1, 5, 99)) {
            try {
                FlexCalibrator(finger = bad, base = nanBase)
                fail("finger $bad accepted")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
        try {
            FlexCalibrator(base = nanBase)
            fail("base without finger accepted")
        } catch (e: IllegalArgumentException) {
            // expected
        }
        // NaN readings of that finger are refused, not stored
        val nanPose = Sim(FlexCalibrator(finger = 3, base = FlexCalibration(openPose, fistPose)),
            pose = { fist, _ -> if (fist) DoubleArray(5) { Double.NaN } else openPose }).run()
        assertEquals(FlexCalibrator.Failure.REJECTED, nanPose.cal.failure)
        val nanFull = Sim(FlexCalibrator(), pose = { fist, _ -> if (fist) fistPose.copyOf().also { it[2] = Double.NaN } else openPose }).run()
        assertEquals(FlexCalibrator.Failure.REJECTED, nanFull.cal.failure)
        assertTrue(nanFull.cal.failureReason, nanFull.cal.failureReason!!.startsWith("F3 barely changed"))
    }

    @Test
    fun calibratorIncompleteSamplesDoNotCrash() {
        // a sample with fewer than 5 values can not come from GlovePacket.decode, but a crash here
        // would take the whole screen down: it must end as a refusal
        for (cal in listOf(FlexCalibrator(waitZero = false), FlexCalibrator(finger = 4, base = FlexCalibration(openPose, fistPose)))) {
            val sim = Sim(cal, valuesSize = 3).run()
            assertEquals(FlexCalibrator.Phase.FAILED, sim.cal.phase)
            assertEquals(FlexCalibrator.Failure.REJECTED, sim.cal.failure)
            assertNull(sim.cal.result)
        }
    }

    @Test
    fun calibratorExactlyAtTheLimits() {
        // exactly MIN_FLEX_RANGE of change on the single finger is accepted, one count less is not
        fun one(change: Double): FlexCalibrator {
            val cal = FlexCalibrator(finger = 0, base = FlexCalibration(openPose, fistPose))
            var k = 0
            val buf = ArrayList<GloveSample>()
            while (!cal.finished && k < 2000) {
                val t = k * dt
                val x = if (cal.phase == FlexCalibrator.Phase.FIST) change else 0.0
                buf += GloveSample(t, DoubleArray(11).also { it[0] = x }, t, k, ok)
                if (k % 5 == 0) cal.tick(t, true, { span -> buf.filter { it.t >= t - span } }, t)
                k++
            }
            return cal
        }
        assertEquals(FlexCalibrator.Phase.DONE, one(100.0).phase)
        assertEquals(FlexCalibrator.Phase.DONE, one(-100.0).phase)
        assertEquals(FlexCalibrator.Failure.REJECTED, one(99.0).failure)
        assertEquals(FlexCalibrator.Failure.REJECTED, one(0.0).failure)
    }

    @Ignore("needs a decision: in FULL mode the glove has just zeroed itself with the hand open, so the open hold must read " +
        "about 0 on every finger. A user who makes the fist first and opens the hand second (or who had the hand closed " +
        "while the glove zeroed) is accepted today, with open/closed swapped: every normalised flex value then comes out " +
        "inverted (1 = open, 0 = fist) and the sign model sees garbage, silently. Proposal: in full mode refuse when " +
        "|mean open| > |closed - open| / 2 on any finger ('the hand was not open when the glove zeroed'). Not done here " +
        "because FlexCalibration.fromSamples is the golden-tested port of the Python rule and the same choice belongs there.")
    @Test
    fun calibratorFullModeFistFirstIsRefused() {
        // the user does the two steps the wrong way round
        val sim = Sim(FlexCalibrator(), silent = { it > 0.1 && it < 0.5 }, pose = { shownFist, _ -> if (shownFist) openPose else fistPose }).run()
        assertEquals(FlexCalibrator.Phase.FAILED, sim.cal.phase)
    }

    @Test
    fun calibratorInvertedOrderToday() {
        // what happens today with the two steps swapped: accepted, open > closed (pinned so a change is noticed)
        val sim = Sim(FlexCalibrator(), silent = { it > 0.1 && it < 0.5 }, pose = { shownFist, _ -> if (shownFist) openPose else fistPose }).run()
        assertEquals(FlexCalibrator.Phase.DONE, sim.cal.phase)
        val res = sim.cal.result!!
        assertTrue(res.open[0] > res.closed[0])
        // a real open hand now normalises to ~1 and a fist to ~0: inverted
        assertEquals(1.0, res.normalize(openPose)[0], 0.02)
        assertEquals(0.0, res.normalize(fistPose)[0], 0.02)
    }

    @Test
    fun calibratorSlowUserWhoIsStillClosingTheHandInTheLastSecond() {
        // the user only starts closing 2.5 s into the fist hold: the last second averages a moving hand.
        // It is accepted (range > 100) but the "closed" value is far from the real fist: known limit,
        // the calibrator does not check that the hand was still.
        val sim = Sim(FlexCalibrator(waitZero = false), reaction = 2.5).run()
        assertEquals(FlexCalibrator.Phase.DONE, sim.cal.phase)
        assertTrue(sim.cal.result!!.closed[0] < 0.6 * fistPose[0])
    }
}

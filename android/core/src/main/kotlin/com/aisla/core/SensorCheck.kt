package com.aisla.core

import java.util.Locale

/**
 * "Sensor check" screen logic: pure functions that turn a window of recent glove samples (or, for
 * the camera, plain numbers) into a verdict per sensor. No Android, no state.
 *
 * Fingers are 0-based everywhere in the API (0..4 = F1..F5 = GloveSample.values[0..4]); the texts
 * say "F1".."F5".
 *
 * EVERY threshold below that is not taken from Quality / FlexCalibration is a first guess from the
 * datasheet or from geometry and is NOT yet validated on the real glove.
 */
object SensorCheck {

    enum class Level { OK, WARN, BAD, UNKNOWN }

    /** title: a few words ("Working", "Not moving"); detail: one plain sentence with the numbers. */
    class Verdict(val level: Level, val title: String, val detail: String) {
        override fun toString(): String = "$level: $title ($detail)"
    }

    // ------------------------------------------------------------------ thresholds: link
    /** Under half of Quality.MIN_GLOVE_HZ the stream is useless, not just slow. NOT validated on the glove. */
    const val LINK_BAD_HZ = Quality.MIN_GLOVE_HZ / 2

    /**
     * Share of packets lost (BLE seq gaps) or malformed, counted since the connection started.
     * Quality warns about ANY lost packet inside one 4 s take; a counter that runs for minutes
     * needs a share instead: 1 % = one 20 ms sample every 2 s. Guess, NOT validated on the glove.
     */
    const val LINK_WARN_LOSS_FRAC = 0.01

    /** One packet in ten lost: gaps longer than Quality.MAX_GLOVE_GAP_SEC become routine. NOT validated. */
    const val LINK_BAD_LOSS_FRAC = 0.10

    /**
     * Median PING -> PONG round trip. A write plus a notification each wait for a BLE connection
     * event (7.5..50 ms interval on phones) and the firmware answers within one 20 ms loop, so a
     * healthy link stays well under 150 ms. Guess, NOT validated on the glove.
     */
    const val LINK_MAX_RTT_MS = 150.0

    // ------------------------------------------------------------------ thresholds: flex
    /** "Most samples": the firmware's saturation flag set in at least half of the window = pinned. NOT validated. */
    const val FLEX_PINNED_FRAC = 0.5

    /**
     * Saturation flag set in more than this share of the window = the range is clipped. 2 % lets
     * a single glitching sample pass in a 3 s window (150 samples). Guess, NOT validated on the glove.
     */
    const val FLEX_CLIPPED_FRAC = 0.02

    /**
     * The range is taken between these two percentiles (nearest sample, no interpolation), so one
     * or two spikes do not count as movement. Guess, NOT validated on the glove.
     */
    const val FLEX_LOW_PERCENTILE = 2.0
    const val FLEX_HIGH_PERCENTILE = 98.0

    // ------------------------------------------------------------------ thresholds: IMU
    /** Flag bit0 (MPU ok) clear in more than this share of the samples = MPU missing. */
    const val MPU_MISSING_FRAC = 0.5

    /**
     * Gyro noise at rest (standard deviation per axis, rad/s). MPU6050 datasheet: rate noise
     * 0.005 deg/s/sqrt(Hz); with the firmware's 44 Hz DLPF that is ~0.033 deg/s = 0.0006 rad/s rms,
     * and the packet resolution is 0.001 rad/s. 0.05 rad/s (2.9 deg/s) is ~80x that, to allow for
     * a hand that is held "still" but not on a table. Generous guess, NOT validated on the glove.
     */
    const val GYRO_REST_STD_MAX = 0.05

    /**
     * Accelerometer noise at rest (standard deviation per axis, m/s^2). MPU6050 datasheet: 400
     * ug/sqrt(Hz); with the 44 Hz DLPF ~2.7 mg = 0.026 m/s^2 rms, packet resolution 0.01 m/s^2.
     * 0.5 m/s^2 is ~20x that and equals gravity moving by a 3 degree wobble of the hand.
     * Generous guess, NOT validated on the glove.
     */
    const val ACC_REST_STD_MAX = 0.5

    /**
     * While the user tilts the hand, each accelerometer axis must change by more than this
     * (m/s^2, 2nd..98th percentile). Gravity is 9.81 m/s^2: an axis that starts horizontal gains
     * 9.81*sin(angle) (3.4 at 20 degrees), the axis that starts vertical loses 9.81*(1-cos(angle))
     * (4.9 at 60 degrees), so "tilt the hand well to every side" clears 3.0 on all three.
     * Guess, NOT validated on the glove.
     */
    const val ACC_MOVE_RANGE_MIN = 3.0

    /**
     * While the user rotates the wrist, each gyro axis must change by more than this (rad/s,
     * 2nd..98th percentile). 0.5 rad/s = 29 deg/s; an unhurried wrist turn is 100..300 deg/s, the
     * sensor range is +-500 deg/s (8.7 rad/s). Guess, NOT validated on the glove.
     */
    const val GYRO_MOVE_RANGE_MIN = 0.5

    /**
     * A "moving" range that is not even above the at-rest noise limit means the axis is dead
     * (BAD); between this and the *_MOVE_RANGE_MIN it only moved too little (WARN).
     */
    const val ACC_DEAD_RANGE = ACC_REST_STD_MAX
    const val GYRO_DEAD_RANGE = GYRO_REST_STD_MAX

    // ------------------------------------------------------------------ thresholds: camera
    /** Frames needed before the share of frames with a hand means anything (~1 s at 30 fps). NOT validated. */
    const val HAND_MIN_FRAMES = 30

    /** Fewest samples a window needs: the same 0.5 s at 50 Hz that the calibration asks for. */
    const val MIN_SAMPLES = FlexCalibration.MIN_SAMPLES

    val AXES = listOf("X", "Y", "Z")
    private const val ACC0 = 5    // index of acc_x in GloveSample.values
    private const val GYRO0 = 8   // index of gyro_x

    // ================================================================== link
    /**
     * The BLE link. packets = good DATA packets received, dropped = packets lost (seq gaps),
     * bad = packets that could not be decoded, all counted over the same period;
     * rttMedianMs = median PING -> PONG round trip, null if not measured.
     */
    fun link(
        connected: Boolean, rateHz: Double, packets: Long, dropped: Long, bad: Long, rttMedianMs: Double?,
    ): Verdict {
        if (!connected) return Verdict(Level.BAD, "Not connected", "The glove is not connected.")
        if (packets <= 0) {
            return Verdict(Level.BAD, "No data", "Connected, but no data packet has arrived from the glove" +
                (if (bad > 0) " ($bad packets could not be read)." else "."))
        }
        val lost = maxOf(dropped, 0L)
        val broken = maxOf(bad, 0L)
        val lossFrac = lost.toDouble() / (packets + lost)
        val badFrac = broken.toDouble() / (packets + broken)
        val rtt = rttMedianMs?.takeIf { it.isFinite() && it >= 0 }   // a negative time was not measured
        val numbers = "${f(rateHz, 0)} Hz, $lost of ${packets + lost} packets lost (${pct(lossFrac)}), $broken unreadable" +
            (if (rtt != null) ", reply in ${f(rtt, 0)} ms" else "")
        return when {
            rateHz == Double.POSITIVE_INFINITY ->
                Verdict(Level.UNKNOWN, "No data", "The packet rate could not be measured ($numbers).")
            !(rateHz >= LINK_BAD_HZ) ->
                Verdict(Level.BAD, "Very slow", "$numbers; the glove should send 50 Hz and needs at least ${f(Quality.MIN_GLOVE_HZ, 0)} Hz.")
            lossFrac >= LINK_BAD_LOSS_FRAC ->
                Verdict(Level.BAD, "Dropping packets", "$numbers; move the phone closer to the glove.")
            rateHz < Quality.MIN_GLOVE_HZ ->
                Verdict(Level.WARN, "Slow", "$numbers; needs at least ${f(Quality.MIN_GLOVE_HZ, 0)} Hz.")
            lossFrac > LINK_WARN_LOSS_FRAC ->
                Verdict(Level.WARN, "Dropping packets", "$numbers; more than ${pct(LINK_WARN_LOSS_FRAC)} is lost.")
            badFrac > LINK_WARN_LOSS_FRAC ->
                Verdict(Level.WARN, "Unreadable packets", "$numbers; some packets arrive with the wrong size.")
            rtt != null && rtt > LINK_MAX_RTT_MS ->
                Verdict(Level.WARN, "Slow replies", "$numbers; replies should take under ${f(LINK_MAX_RTT_MS, 0)} ms.")
            else -> Verdict(Level.OK, "Working", "$numbers.")
        }
    }

    // ================================================================== flex
    /**
     * Numbers of one flex channel over the window (ADC counts relative to the glove's zero).
     * min / max = 2nd / 98th percentile (what the verdict uses), range = max - min;
     * rawMin / rawMax = the true extremes; saturatedFrac = share of samples with the firmware's
     * saturation flag of this finger. With n == 0 the numbers are NaN.
     */
    class FlexStats(
        val n: Int, val min: Double, val max: Double, val range: Double,
        val saturatedFrac: Double, val rawMin: Double, val rawMax: Double,
    )

    /** finger: 0..4 = F1..F5; label = "F1".."F5". */
    class FlexCheck(val finger: Int, val label: String, val verdict: Verdict, val stats: FlexStats)

    /**
     * One finger, after the user bent and straightened it for a few seconds.
     * finger: 0..4 = F1..F5. Samples whose value is not finite are ignored.
     */
    fun flex(finger: Int, samples: List<GloveSample>): FlexCheck {
        require(finger in 0 until 5) { "finger must be 0..4, got $finger" }
        val label = "F${finger + 1}"
        val good = samples.filter { it.values.size > finger && it.values[finger].isFinite() }
        val n = good.size
        if (n == 0) {
            val st = FlexStats(0, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN)
            return FlexCheck(finger, label, Verdict(Level.UNKNOWN, "No data", "$label: no glove samples in this test."), st)
        }
        val v = DoubleArray(n) { good[it].values[finger] }.also { it.sort() }
        val mask = GloveFlags.saturatedMask(finger)
        val sat = good.count { it.flags and mask != 0 }.toDouble() / n
        val lo = v[rankLow(n)]
        val hi = v[rankHigh(n)]
        val st = FlexStats(n, lo, hi, hi - lo, sat, v.first(), v.last())
        val numbers = "from ${f(lo, 0)} to ${f(hi, 0)} (range ${f(hi - lo, 0)} counts)"
        val need = f(FlexCalibration.MIN_FLEX_RANGE, 0)
        val verdict = when {
            n < MIN_SAMPLES ->
                Verdict(Level.UNKNOWN, "No data", "$label: only $n glove samples, need $MIN_SAMPLES; is the glove streaming?")
            sat >= FLEX_PINNED_FRAC ->
                Verdict(Level.BAD, "Pinned at the rail", "$label sat at the end of the ADC range in ${pct(sat)} of the samples, " +
                    "$numbers: sensor unplugged, broken or shorted.")
            hi - lo < FlexCalibration.MIN_FLEX_RANGE ->
                Verdict(Level.BAD, "Not moving", "$label went $numbers while bending; a working sensor changes by at least $need counts.")
            sat > FLEX_CLIPPED_FRAC ->
                Verdict(Level.WARN, "Clipping", "$label went $numbers but hit the end of the ADC range in ${pct(sat)} of the samples, " +
                    "so part of the bend is cut off.")
            else -> Verdict(Level.OK, "Working", "$label went $numbers.")
        }
        return FlexCheck(finger, label, verdict, st)
    }

    /**
     * fingers: the five flex() results. duplicates: pairs of fingers (0-based, first < second)
     * whose values were exactly equal in every sample while the signal changed, which means the
     * two inputs are shorted together or read the same pin. wiring: the verdict about that.
     */
    class FlexAllCheck(val fingers: List<FlexCheck>, val duplicates: List<Pair<Int, Int>>, val wiring: Verdict)

    /**
     * All five fingers over one window (the user opened and closed the whole hand).
     * Two channels that are both constant (e.g. both unplugged) are NOT reported as duplicates:
     * flex() already calls them "Not moving" / "Pinned at the rail".
     */
    fun flexAll(samples: List<GloveSample>): FlexAllCheck {
        val fingers = (0 until 5).map { flex(it, samples) }
        val good = samples.filter { s -> s.values.size >= 5 && (0 until 5).all { s.values[it].isFinite() } }
        if (good.size < MIN_SAMPLES) {
            return FlexAllCheck(fingers, emptyList(), Verdict(Level.UNKNOWN, "No data",
                "Only ${good.size} glove samples, need $MIN_SAMPLES; is the glove streaming?"))
        }
        val dup = ArrayList<Pair<Int, Int>>()
        for (a in 0 until 5) for (b in a + 1 until 5) {
            val same = good.all { it.values[a] == it.values[b] }
            val changes = good.any { it.values[a] != good[0].values[a] }
            if (same && changes) dup += a to b
        }
        val wiring = if (dup.isEmpty()) {
            Verdict(Level.OK, "No shorts", "No two flex channels sent the same signal in ${good.size} samples.")
        } else {
            val names = dup.joinToString(", ") { "F${it.first + 1} = F${it.second + 1}" }
            Verdict(Level.BAD, "Same signal", "$names: exactly the same values in all ${good.size} samples; " +
                "the two inputs are probably shorted together.")
        }
        return FlexAllCheck(fingers, dup, wiring)
    }

    // ================================================================== IMU
    /**
     * Numbers of one IMU axis (acc: m/s^2, gyro: rad/s). rest* come from the `still` window,
     * move* from the `moving` window (moveMin / moveMax = 2nd / 98th percentile); a window with
     * fewer than MIN_SAMPLES samples was not judged and leaves its numbers null.
     */
    class AxisStats(
        val restN: Int, val restMean: Double?, val restStd: Double?,
        val moveN: Int, val moveMin: Double?, val moveMax: Double?, val moveRange: Double?,
    )

    /** axis: "X", "Y" or "Z". */
    class AxisCheck(val axis: String, val verdict: Verdict, val stats: AxisStats)

    /**
     * sensor: "accelerometer" or "gyroscope". verdict: the whole sensor (the worst axis; its title
     * names the axes, e.g. "Z not changing"). axes: X, Y, Z. mpuMissing: true when the verdict is
     * "MPU missing" (then every axis says so too).
     */
    class ImuCheck(val sensor: String, val verdict: Verdict, val axes: List<AxisCheck>, val mpuMissing: Boolean)

    /**
     * Accelerometer. still = the hand rested for a few seconds; moving = the user tilted the hand
     * well to every side. Either window may be empty (not done yet): then only the other one is
     * judged, and the detail says which part was not tested. mpuStatus = GloveFlags.parseMpuStatus
     * of the last MPU status text (null if unknown).
     */
    fun accelerometer(still: List<GloveSample>, moving: List<GloveSample>, mpuStatus: Boolean?): ImuCheck =
        imu("accelerometer", ACC0, "m/s²", 2, ACC_REST_STD_MAX, ACC_MOVE_RANGE_MIN, ACC_DEAD_RANGE,
            "tilt the hand further to every side", still, moving, mpuStatus)

    /** Gyroscope. Like accelerometer(); moving = the user rotated the wrist around every axis. */
    fun gyroscope(still: List<GloveSample>, moving: List<GloveSample>, mpuStatus: Boolean?): ImuCheck =
        imu("gyroscope", GYRO0, "rad/s", 3, GYRO_REST_STD_MAX, GYRO_MOVE_RANGE_MIN, GYRO_DEAD_RANGE,
            "rotate the wrist faster around every axis", still, moving, mpuStatus)

    /**
     * Why the IMU counts as missing, or null: the status text said so, the firmware's "MPU ok"
     * flag is clear in most samples, or all six IMU values are exactly 0.0 in every sample
     * (what the firmware sends without an MPU; real sensor noise never does that for 0.5 s).
     */
    fun mpuMissingReason(samples: List<GloveSample>, mpuStatus: Boolean?): String? {
        if (mpuStatus == false) return "The glove reported MPU:MISSING at start-up and sends zeros for the accelerometer and the gyroscope."
        val s = samples.filter { it.values.size >= GYRO0 + 3 }
        if (s.isEmpty()) return null
        val noFlag = s.count { it.flags and GloveFlags.MPU_OK == 0 }.toDouble() / s.size
        if (noFlag > MPU_MISSING_FRAC) return "The glove marks the MPU as not working in ${pct(noFlag)} of the samples."
        if (s.size >= MIN_SAMPLES && s.all { x -> (ACC0 until GYRO0 + 3).all { x.values[it] == 0.0 } }) {
            return "Accelerometer and gyroscope were exactly 0 in all ${s.size} samples."
        }
        return null
    }

    private fun imu(
        sensor: String, col0: Int, unit: String, decimals: Int,
        restStdMax: Double, moveMin: Double, deadRange: Double, moveHint: String,
        still: List<GloveSample>, moving: List<GloveSample>, mpuStatus: Boolean?,
    ): ImuCheck {
        fun column(samples: List<GloveSample>, axis: Int): DoubleArray =
            samples.filter { it.values.size > col0 + axis && it.values[col0 + axis].isFinite() }
                .map { it.values[col0 + axis] }.toDoubleArray()

        val stats = (0 until 3).map { a ->
            val r = column(still, a)
            val m = column(moving, a).also { it.sort() }
            val rOk = r.size >= MIN_SAMPLES
            val mOk = m.size >= MIN_SAMPLES
            val lo = if (mOk) m[rankLow(m.size)] else null
            val hi = if (mOk) m[rankHigh(m.size)] else null
            AxisStats(
                r.size, if (rOk) r.average() else null, if (rOk) std(r) else null,
                m.size, lo, hi, if (lo != null && hi != null) hi - lo else null,
            )
        }

        val missing = mpuMissingReason(still + moving, mpuStatus)
        if (missing != null) {
            val v = Verdict(Level.BAD, "MPU missing", missing)
            return ImuCheck(sensor, v, AXES.mapIndexed { a, name -> AxisCheck(name, v, stats[a]) }, true)
        }

        val axes = AXES.mapIndexed { a, name ->
            val st = stats[a]
            val std = st.restStd
            val range = st.moveRange
            val noisy = std != null && std > restStdMax
            val restText = if (std != null) "at rest it varies by ${f(std, decimals)} $unit" else "rest not tested"
            val moveText = if (range != null) "while moving it changed by ${f(range, decimals)} $unit" else "movement not tested"
            val text = "$sensor $name: $restText, $moveText"
            val verdict = when {
                std == null && range == null ->
                    Verdict(Level.UNKNOWN, "No data", "$sensor $name: too few glove samples (${st.restN} at rest, ${st.moveN} moving; need $MIN_SAMPLES).")
                range != null && range <= deadRange ->
                    Verdict(Level.BAD, "Not changing", "$text; a working axis changes by more than ${f(moveMin, 1)} $unit.")
                range != null && range <= moveMin ->
                    Verdict(Level.WARN, "Barely changing", "$text; needs more than ${f(moveMin, 1)} $unit: $moveHint.")
                noisy ->
                    Verdict(Level.WARN, "Noisy at rest", "$text; at rest it should stay under ${f(restStdMax, decimals)} $unit.")
                range == null -> Verdict(Level.OK, "Quiet at rest", "$text.")
                else -> Verdict(Level.OK, "Working", "$text.")
            }
            AxisCheck(name, verdict, st)
        }

        // the whole sensor: the worst axes, named in the title
        val worst = listOf(Level.BAD, Level.WARN, Level.UNKNOWN).firstOrNull { l -> axes.any { it.verdict.level == l } }
        val overall = if (worst == null) {
            val title = if (axes.all { it.verdict.title == "Working" }) "Working" else "Quiet at rest"
            Verdict(Level.OK, title, axes.joinToString(" ") { it.verdict.detail })
        } else if (worst == Level.UNKNOWN && axes.all { it.verdict.level == Level.UNKNOWN }) {
            Verdict(Level.UNKNOWN, "No data", "$sensor: too few glove samples (need $MIN_SAMPLES per test); is the glove streaming?")
        } else {
            val hit = axes.filter { it.verdict.level == worst }
            val titles = hit.groupBy { it.verdict.title }.map { (t, list) ->
                list.joinToString(", ") { it.axis } + " " + lowerFirst(t)
            }
            Verdict(worst, titles.joinToString(", "), hit.joinToString(" ") { it.verdict.detail })
        }
        return ImuCheck(sensor, overall, axes, false)
    }

    // ================================================================== camera
    /** fps = camera frames per second over the last second or so; visionMsMedian = hand tracking time per frame (null if unknown). */
    fun camera(fps: Double, visionMsMedian: Double?): Verdict {
        val ms = visionMsMedian?.takeIf { it.isFinite() }
        val numbers = "${f(fps, 1)} fps" + (if (ms != null) ", hand tracking ${f(ms, 0)} ms per frame" else "")
        return when {
            !(fps > 0) -> Verdict(Level.BAD, "No frames", "The camera is not delivering frames.")
            fps < Quality.MIN_FPS ->
                Verdict(Level.WARN, "Slow", "$numbers; recordings need at least ${f(Quality.MIN_FPS, 0)} fps.")
            ms != null && ms > Quality.MAX_VISION_MS ->
                Verdict(Level.WARN, "Slow hand tracking", "$numbers; it should take at most ${f(Quality.MAX_VISION_MS, 0)} ms.")
            else -> Verdict(Level.OK, "Working", "$numbers.")
        }
    }

    /** detectedFrac = share (0..1) of the last `frames` camera frames in which a hand was found. */
    fun handTracking(detectedFrac: Double, frames: Int): Verdict {
        if (frames < HAND_MIN_FRAMES || !detectedFrac.isFinite()) {
            return Verdict(Level.UNKNOWN, "No data", "Only $frames camera frames so far, need $HAND_MIN_FRAMES.")
        }
        val numbers = "Hand found in ${pct(detectedFrac)} of $frames frames"
        return when {
            detectedFrac <= 0.0 ->
                Verdict(Level.BAD, "Hand not seen", "$numbers; hold the hand in front of the camera.")
            detectedFrac < Quality.MIN_DETECTED ->
                Verdict(Level.WARN, "Hand often lost", "$numbers; recordings need at least ${pct(Quality.MIN_DETECTED)}.")
            else -> Verdict(Level.OK, "Working", "$numbers.")
        }
    }

    // ================================================================== summary
    /**
     * One plain line from named verdicts, in the map's order, e.g.
     * "F3 not moving · gyroscope Z not changing · everything else OK", or "Everything OK".
     * Each problem reads "<key> <title>" (title with its first letter lowered unless it starts
     * with an abbreviation such as "MPU" or an axis letter). UNKNOWN verdicts are listed after the
     * problems ("camera no data"); an empty map gives "Nothing tested yet".
     */
    fun summary(verdicts: Map<String, Verdict>): String {
        if (verdicts.isEmpty()) return "Nothing tested yet"
        fun part(e: Map.Entry<String, Verdict>) = "${e.key} ${lowerFirst(e.value.title)}"
        val problems = verdicts.entries.filter { it.value.level == Level.BAD || it.value.level == Level.WARN }.map(::part)
        val unknown = verdicts.entries.filter { it.value.level == Level.UNKNOWN }.map(::part)
        val anyOk = verdicts.values.any { it.level == Level.OK }
        if (problems.isEmpty() && unknown.isEmpty()) return "Everything OK"
        val parts = problems + unknown
        return (if (anyOk) parts + "everything else OK" else parts).joinToString(" · ")
    }

    // ------------------------------------------------------------------ helpers
    /** "Not moving" -> "not moving"; "MPU missing" and "Z not changing" stay as they are. */
    private fun lowerFirst(s: String): String =
        if (s.length >= 2 && s[0].isUpperCase() && s[1].isLowerCase()) s[0].lowercaseChar() + s.substring(1) else s

    /** Index of the low / high percentile in a sorted array of n values: nearest sample towards the middle. */
    private fun rankLow(n: Int): Int = Math.ceil((n - 1) * FLEX_LOW_PERCENTILE / 100.0).toInt().coerceIn(0, n - 1)
    private fun rankHigh(n: Int): Int = Math.floor((n - 1) * FLEX_HIGH_PERCENTILE / 100.0).toInt().coerceIn(0, n - 1)

    /** Population standard deviation. */
    private fun std(v: DoubleArray): Double {
        val mean = v.average()
        var s = 0.0
        for (x in v) s += (x - mean) * (x - mean)
        return Math.sqrt(s / v.size)
    }

    private fun f(v: Double, decimals: Int): String = String.format(Locale.US, "%.${decimals}f", v)
    private fun pct(frac: Double): String {
        val p = frac * 100
        return (if (p > 0 && p < 10 && p != Math.rint(p)) f(p, 1) else f(p, 0)) + " %"
    }
}

package com.aisla.core

/**
 * The open hand / fist routine behind FlexCalibration, as a state machine without Android, so
 * every screen runs the same one. Call tick() about every 100 ms from the UI thread.
 *
 * Full mode, `FlexCalibrator()`: the caller sends "CAL" to the glove, creates this object and
 * ticks it. WAIT_ZERO (the glove stops streaming for ~0.7..1.8 s while it zeroes itself) ->
 * OPEN (hold HOLD_SEC) -> FIST (hold HOLD_SEC) -> DONE or FAILED. The result is exactly
 * FlexCalibration.fromSamples(last AVG_SEC of the open hold, last AVG_SEC of the fist hold).
 *
 * Single-finger mode, `FlexCalibrator(finger = 2, base = existing)`: no CAL is sent and there is
 * no WAIT_ZERO; OPEN -> FIST, then the result is a copy of `base` with only that finger's open /
 * closed replaced, and only that finger's range is checked (>= MIN_FLEX_RANGE).
 * finger: 0..4 = F1..F5.
 *
 * Not thread-safe: use it from one thread.
 */
class FlexCalibrator(
    val finger: Int? = null,
    val base: FlexCalibration? = null,
    /** Start with WAIT_ZERO (the caller has just sent "CAL"). Default: yes in full mode, no in single-finger mode. */
    waitZero: Boolean = finger == null,
) {
    enum class Phase { WAIT_ZERO, OPEN, FIST, DONE, FAILED }

    /** Why it FAILED: the link dropped, the glove stopped sending, or the samples were not usable. */
    enum class Failure { LINK_LOST, STALLED, REJECTED }

    init {
        require((finger == null) == (base == null)) { "single-finger mode needs both finger and base" }
        require(finger == null || finger in 0 until 5) { "finger must be 0..4, got $finger" }
    }

    var phase: Phase = if (waitZero) Phase.WAIT_ZERO else Phase.OPEN
        private set

    /** The calibration, once phase == DONE. */
    var result: FlexCalibration? = null
        private set

    /** Once phase == FAILED: what kind of failure, and a sentence for the user. */
    var failure: Failure? = null
        private set
    var failureReason: String? = null
        private set

    /** True when the routine was cut short because the link dropped or the data stalled. */
    val aborted: Boolean get() = failure == Failure.LINK_LOST || failure == Failure.STALLED
    val finished: Boolean get() = phase == Phase.DONE || phase == Phase.FAILED

    /** Progress of the current phase, 0..1 (1 when finished). */
    var progress: Double = 0.0
        private set

    /** Seconds left in the current hold (OPEN / FIST); 0 in the other phases. */
    var secondsLeft: Double = 0.0
        private set

    /** Progress of the whole routine, 0..1. */
    val overallProgress: Double
        get() = when (phase) {
            Phase.WAIT_ZERO -> 0.0
            Phase.OPEN -> progress / 2
            Phase.FIST -> 0.5 + progress / 2
            Phase.DONE, Phase.FAILED -> 1.0
        }

    /** What to show the user now (up to three short lines, without the countdown). */
    val instruction: String
        get() {
            val f = finger?.let { "F${it + 1}" }
            return when (phase) {
                Phase.WAIT_ZERO -> "Keep the hand OPEN and still\nthe glove is zeroing itself"
                Phase.OPEN ->
                    if (f == null) "Step 1 of 2: OPEN hand\nfingers straight, flat, still"
                    else "Step 1 of 2: $f STRAIGHT\nhold it still"
                Phase.FIST ->
                    if (f == null) "Step 2 of 2: TIGHT FIST\nhold it"
                    else "Step 2 of 2: $f fully BENT\nhold it"
                Phase.DONE -> if (f == null) "Glove calibrated" else "$f calibrated"
                Phase.FAILED -> "Calibration stopped\n" + (failureReason ?: "")
            }
        }

    private var started = false
    private var tStart = 0.0          // first tick
    private var tPhase = 0.0          // start of the current phase
    private var lastNow = 0.0
    private var sawPause = false
    private var zeroDone = false
    private val expectZero = waitZero
    private var zeroStatus: String? = null
    private var rezeroed = false
    private var open: List<DoubleArray>? = null

    /**
     * Optional: pass every STATUS text of the glove (the same text may be passed again and again).
     * "CAL:DONE ..." ends WAIT_ZERO at the next tick without waiting for the streaming pause to
     * be seen. A zeroing that was not asked for by this routine (a "CAL:START" or a different
     * "CAL:DONE" after the routine's own one; in single-finger mode any of them) makes the next
     * tick FAIL with REJECTED: the samples before and after it are on different zeros.
     */
    fun onGloveStatus(status: String?) {
        val s = status?.trim() ?: return
        if (finished) return
        if (s.startsWith("CAL:DONE")) {
            if (expectZero && zeroStatus == null) {
                zeroStatus = s          // the zeroing this routine was started for
                zeroDone = true
            } else if (s != zeroStatus) {
                rezeroed = true         // a second, different zero (BOOT button, another CAL)
            }
        } else if (s.startsWith("CAL:START") && (!expectZero || zeroStatus != null)) {
            rezeroed = true
        }
    }

    /**
     * nowSec: the clock the glove samples' `t` is on (GloveBle.nowSec()). linkUp: BLE connected.
     * recent(spanSec): the glove samples of the last spanSec seconds (GloveBle.recent).
     * lastSampleT: `t` of the newest glove sample, null if there is none.
     * Returns the phase after this tick. Does nothing once finished.
     */
    fun tick(nowSec: Double, linkUp: Boolean, recent: (spanSec: Double) -> List<GloveSample>, lastSampleT: Double?): Phase {
        if (finished || !nowSec.isFinite()) return phase
        if (!started) {
            started = true
            tStart = nowSec
            tPhase = nowSec
            lastNow = nowSec
        }
        if (nowSec < lastNow) {
            // the clock went backwards: shift our own marks by the jump, so no time is lost or gained
            val jump = lastNow - nowSec
            tStart -= jump
            tPhase -= jump
        }
        lastNow = nowSec

        if (!linkUp) {
            return fail(Failure.LINK_LOST, "The glove disconnected. Reconnect it, then calibrate again.")
        }
        // silence since the newest sample, but never counted from before this routine started
        val last = lastSampleT?.takeIf { it.isFinite() }
        val silence = nowSec - maxOf(last ?: Double.NEGATIVE_INFINITY, tStart)
        if (silence > STALL_SEC) {
            return fail(Failure.STALLED, "No data from the glove for more than $STALL_SEC s. " +
                "Check that it is on and near the phone, then calibrate again.")
        }

        if (rezeroed) {
            return fail(Failure.REJECTED, "The glove was zeroed again during the calibration " +
                "(BOOT button or another CAL). Calibrate again and leave the glove's button alone.")
        }

        if (phase == Phase.WAIT_ZERO) {
            val waited = nowSec - tStart
            progress = (waited / ZERO_WAIT_MAX_SEC).coerceIn(0.0, 1.0)
            secondsLeft = 0.0
            if (silence > ZERO_PAUSE_SEC) sawPause = true
            val resumed = sawPause && silence <= ZERO_PAUSE_SEC
            if (zeroDone || resumed || waited >= ZERO_WAIT_MAX_SEC) enter(Phase.OPEN, nowSec)
            return phase
        }

        val held = nowSec - tPhase
        progress = (held / FlexCalibration.HOLD_SEC).coerceIn(0.0, 1.0)
        secondsLeft = (FlexCalibration.HOLD_SEC - held).coerceIn(0.0, FlexCalibration.HOLD_SEC)
        if (held < FlexCalibration.HOLD_SEC) return phase

        val samples = recent(FlexCalibration.AVG_SEC).map { it.values }
        if (phase == Phase.OPEN) {
            open = samples
            enter(Phase.FIST, nowSec)
            return phase
        }
        // FIST finished
        try {
            val o = open ?: emptyList()
            result = if (finger == null || base == null) FlexCalibration.fromSamples(o, samples) else singleFinger(finger, base, o, samples)
            phase = Phase.DONE
            progress = 1.0
            secondsLeft = 0.0
        } catch (e: IllegalArgumentException) {
            fail(Failure.REJECTED, e.message ?: "calibration failed")
        } catch (e: IndexOutOfBoundsException) {
            // a sample with fewer than 5 values: never from GlovePacket.decode, but do not crash the screen
            fail(Failure.REJECTED, "a glove sample was incomplete")
        }
        return phase
    }

    private fun enter(p: Phase, nowSec: Double) {
        phase = p
        tPhase = nowSec
        progress = 0.0
        secondsLeft = FlexCalibration.HOLD_SEC
    }

    private fun fail(kind: Failure, reason: String): Phase {
        phase = Phase.FAILED
        failure = kind
        failureReason = reason
        progress = 1.0
        secondsLeft = 0.0
        return phase
    }

    companion object {
        /**
         * Glove silent for longer than this = gone. Same value as InferenceActivity.CAL_STALL_SEC:
         * the firmware's CAL blocks its loop for 0.7..1.8 s, so the usual 0.5 s freshness rule
         * would abort every calibration.
         */
        const val STALL_SEC = 2.5

        /**
         * WAIT_ZERO: silence longer than this counts as "the glove has paused for its CAL" (15
         * samples at 50 Hz; ordinary BLE jitter stays under Quality.MAX_GLOVE_GAP_SEC = 0.1 s).
         * Guess, NOT validated on the real glove.
         */
        const val ZERO_PAUSE_SEC = 0.3

        /**
         * WAIT_ZERO: if no pause was seen for this long while data keeps arriving (the pause fell
         * between two ticks, or the CAL never reached the glove), go on to OPEN anyway, as the
         * screens did before this class existed. Guess, NOT validated on the real glove.
         */
        const val ZERO_WAIT_MAX_SEC = STALL_SEC

        /** Same checks and wording as FlexCalibration.fromSamples, for one finger only. */
        private fun singleFinger(
            finger: Int, base: FlexCalibration, openSamples: List<DoubleArray>, closedSamples: List<DoubleArray>,
        ): FlexCalibration {
            val min = FlexCalibration.MIN_SAMPLES
            require(openSamples.size >= min && closedSamples.size >= min) {
                "too few glove samples (${openSamples.size} open, ${closedSamples.size} fist; need $min): " +
                    "is the glove streaming?"
            }
            fun mean(samples: List<DoubleArray>): Double {
                var total = 0.0
                for (s in samples) total += s[finger]
                return total / samples.size
            }
            val o = mean(openSamples)
            val c = mean(closedSamples)
            require(Math.abs(c - o) >= FlexCalibration.MIN_FLEX_RANGE) {
                "F${finger + 1} barely changed between straight and bent " +
                    "(< ${PyFormat.pyFixed(FlexCalibration.MIN_FLEX_RANGE, 0)} counts): check the sensor, then redo with the finger fully bent"
            }
            val newOpen = base.open.copyOf().also { it[finger] = o }
            val newClosed = base.closed.copyOf().also { it[finger] = c }
            return FlexCalibration(newOpen, newClosed)
        }
    }
}

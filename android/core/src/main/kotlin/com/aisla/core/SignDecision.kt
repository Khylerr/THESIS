package com.aisla.core

/**
 * One SignWindow matrix (120 x 79, spec v3) -> the answer of a SignModel, or "no answer".
 * Decides per model which sensors the answer may be based on and feeds the model exactly what it
 * saw in training when a sensor is missing.
 *
 * v4_fe models: FeatureV4.engineer + scale over the whole 4 s first, then windows of seqLen steps
 * (take: every windowStride steps, probabilities averaged; live: only the newest window). In each
 * window a sensor the model uses is "present" when it is not blocked and has enough valid steps
 * (REQUIRED: any; OPTIONAL: at least MIN_PRESENT_FRAC). A used sensor that is not present gets
 * its whole column group (flag included) set to 0, which is how modality dropout removed it in
 * training. A window is answered only when every REQUIRED sensor and at least one sensor is present.
 *
 * v3 models (the old four): one window = the whole matrix, as before.
 */
object SignDecision {
    enum class Used { BOTH, CAMERA, GLOVE, NONE }

    const val MIN_PRESENT_FRAC = 0.5

    class Result(
        val pred: SignModel.Prediction?,   // null = no answer
        val used: Used,                    // which inputs the answer is based on (majority over the answered windows)
        val handValidFrac: Double, val gloveValidFrac: Double,   // share of valid steps in the part that was looked at
        val windowsAnswered: Int, val windowsTotal: Int,
    )

    private val V3 = Normalizer.FEATURE_COLUMNS
    private val V3_HAND_VALID = V3.indexOf("g_valid")
    private val V3_GLOVE_VALID = V3.indexOf("glove_valid")
    private val V3_HAND_COLS = V3.indices.filter { V3[it].startsWith("g_") }
    private val V3_GLOVE_COLS = V3.indices.filter {
        val n = V3[it]
        n == "glove_valid" || n.startsWith("flex") || n.startsWith("acc_") || n.startsWith("gyro_")
    }

    private fun used(cam: Boolean, glv: Boolean): Used = when {
        cam && glv -> Used.BOTH
        cam -> Used.CAMERA
        glv -> Used.GLOVE
        else -> Used.NONE
    }

    private fun frac(x: Array<DoubleArray>, from: Int, until: Int, col: Int): Double {
        if (until <= from) return 0.0
        var n = 0
        for (t in from until until) if (x[t][col] > 0.5) n++
        return n.toDouble() / (until - from)
    }

    /** x = [120][79] spec v3 window from SignWindow. live=true: only the newest seqLen steps; false: every window of the take (stride windowStride), probabilities averaged. */
    fun decide(model: SignModel, x: Array<DoubleArray>, live: Boolean, blockCamera: Boolean = false, blockGlove: Boolean = false): Result =
        if (model.pipeline == "v4_fe") decideV4(model, x, live, blockCamera, blockGlove) else decideV3(model, x, blockCamera, blockGlove)

    private fun decideV3(model: SignModel, x: Array<DoubleArray>, blockCamera: Boolean, blockGlove: Boolean): Result {
        val handFrac = frac(x, 0, x.size, V3_HAND_VALID)
        val gloveFrac = frac(x, 0, x.size, V3_GLOVE_VALID)
        val camUsed = model.camera != SignModel.Need.OFF
        val glvUsed = model.glove != SignModel.Need.OFF
        val camOn = camUsed && !blockCamera && handFrac > 0.0
        val glvOn = glvUsed && !blockGlove && gloveFrac > 0.0
        val missingRequired = (model.camera == SignModel.Need.REQUIRED && !camOn) || (model.glove == SignModel.Need.REQUIRED && !glvOn)
        if (x.isEmpty() || missingRequired || (!camOn && !glvOn)) return Result(null, Used.NONE, handFrac, gloveFrac, 0, 1)
        var input = x
        if ((blockCamera && camUsed) || (blockGlove && glvUsed)) {
            input = Array(x.size) { x[it].copyOf() }
            for (row in input) {
                if (blockCamera) for (c in V3_HAND_COLS) row[c] = 0.0
                if (blockGlove) for (c in V3_GLOVE_COLS) row[c] = 0.0
            }
        }
        return Result(model.predict(input), used(camOn, glvOn), handFrac, gloveFrac, 1, 1)
    }

    private fun decideV4(model: SignModel, x: Array<DoubleArray>, live: Boolean, blockCamera: Boolean, blockGlove: Boolean): Result {
        val len = model.seqLen
        val vis = model.visionCols!!
        val glv = model.gloveCols!!
        val starts: List<Int> = when {
            x.size < len -> emptyList()
            live -> listOf(x.size - len)
            else -> (0..x.size - len step model.windowStride).toList()
        }
        val from = if (live && x.size >= len) x.size - len else 0
        val handFrac = frac(x, from, x.size, V3_HAND_VALID)
        val gloveFrac = frac(x, from, x.size, V3_GLOVE_VALID)
        if (starts.isEmpty()) return Result(null, Used.NONE, handFrac, gloveFrac, 0, 0)

        val fe = FeatureV4.scale(FeatureV4.engineer(x), model.scalerMean!!, model.scalerStd!!)
        val nClasses = model.classes.size
        val sumLogits = DoubleArray(nClasses)
        val sumProbs = DoubleArray(nClasses)
        val votes = IntArray(Used.values().size)
        var answered = 0
        for (s in starts) {
            val camOn = present(model.camera, blockCamera, frac(fe, s, s + len, FeatureV4.G_VALID))
            val glvOn = present(model.glove, blockGlove, frac(fe, s, s + len, FeatureV4.GLOVE_VALID))
            if (model.camera == SignModel.Need.REQUIRED && !camOn) continue
            if (model.glove == SignModel.Need.REQUIRED && !glvOn) continue
            if (!camOn && !glvOn) continue
            val dropCam = model.camera != SignModel.Need.OFF && !camOn
            val dropGlv = model.glove != SignModel.Need.OFF && !glvOn
            val win = Array(len) { t ->
                val row = fe[s + t]
                if (!dropCam && !dropGlv) row else row.copyOf().also {
                    if (dropCam) for (c in vis) it[c] = 0.0
                    if (dropGlv) for (c in glv) it[c] = 0.0
                }
            }
            val p = model.predict(win)
            for (k in 0 until nClasses) {
                sumLogits[k] += p.logits[k]
                sumProbs[k] += p.probs[k]
            }
            votes[used(camOn, glvOn).ordinal]++
            answered++
        }
        if (answered == 0) return Result(null, Used.NONE, handFrac, gloveFrac, 0, starts.size)
        // majority; ties go to the earlier of BOTH, CAMERA, GLOVE
        var best = Used.BOTH
        for (u in listOf(Used.CAMERA, Used.GLOVE)) if (votes[u.ordinal] > votes[best.ordinal]) best = u
        val pred = SignModel.Prediction(
            DoubleArray(nClasses) { sumLogits[it] / answered },
            DoubleArray(nClasses) { sumProbs[it] / answered },
        )
        return Result(pred, best, handFrac, gloveFrac, answered, starts.size)
    }

    private fun present(need: SignModel.Need, blocked: Boolean, frac: Double): Boolean = when {
        blocked -> false
        need == SignModel.Need.OFF -> false
        need == SignModel.Need.REQUIRED -> frac > 0.0
        else -> frac >= MIN_PRESENT_FRAC
    }
}

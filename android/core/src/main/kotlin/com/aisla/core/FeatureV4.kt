package com.aisla.core

/**
 * Spec v4 "feature engineered" input of the v4_fe sign models: a spec v3 take (79 columns) ->
 * 102 columns = 63 vision (g_valid + 62 hand features, wrist g_x0/g_y0/g_z0 and t dropped) +
 * 39 glove (glove_valid + 11 raw + 27 engineered), then the training scaler.
 *
 * Reference: models/fe_v4.py (`engineer_glove_features`, `apply_valid_scaler`), which is the
 * training notebook's code. The trained weights expect exactly that maths, so this file follows
 * it line by line, in float32 like numpy (Kotlin Float = the same IEEE arithmetic, sums in the
 * same order). Checked against the Python output by SignModelV4Test (shared/golden/sign_model_v4).
 */
object FeatureV4 {
    private const val FPS = 30.0f
    private val RAW_FLEX = listOf("flex1", "flex2", "flex3", "flex4", "flex5")
    private val RAW_ACC = listOf("acc_x", "acc_y", "acc_z")
    private val RAW_GYRO = listOf("gyro_x", "gyro_y", "gyro_z")
    private val ENGINEERED = listOf(
        "flex_d21", "flex_d32", "flex_d43", "flex_d54", "flex_d13", "flex_d14", "flex_d15",
        "flex_mean", "flex_std", "flex_range",
        "dflex1", "dflex2", "dflex3", "dflex4", "dflex5",
        "acc_mag", "gyro_mag", "acc_sma", "gyro_sma",
        "acc_ux", "acc_uy", "acc_uz",
        "theta_x", "theta_y", "theta_z",
        "jerk_mag", "ang_acc_mag",
    )
    private val VISION_ACTIVE: List<String> = Normalizer.FEATURE_COLUMNS.filter {
        it.startsWith("g_") && it !in setOf("g_valid", "g_x0", "g_y0", "g_z0")
    }

    /** The 102 column names, equal to the `feature_cols` header of every v4_fe model. */
    val COLUMNS: List<String> = listOf("g_valid") + VISION_ACTIVE + listOf("glove_valid") + RAW_FLEX + RAW_ACC + RAW_GYRO + ENGINEERED

    const val G_VALID = 0
    const val GLOVE_VALID = 63

    private fun src(name: String): Int {
        val i = Normalizer.FEATURE_COLUMNS.indexOf(name)
        check(i >= 0) { "spec v3 has no column '$name'" }
        return i
    }

    private val SRC_G_VALID = src("g_valid")
    private val SRC_GLOVE_VALID = src("glove_valid")
    private val SRC_VISION = VISION_ACTIVE.map { src(it) }.toIntArray()
    private val SRC_FLEX = RAW_FLEX.map { src(it) }.toIntArray()
    private val SRC_ACC = RAW_ACC.map { src(it) }.toIntArray()
    private val SRC_GYRO = RAW_GYRO.map { src(it) }.toIntArray()

    init {
        check(COLUMNS.size == 102 && COLUMNS[G_VALID] == "g_valid" && COLUMNS[GLOVE_VALID] == "glove_valid")
    }

    private fun sqrtF(v: Float): Float = Math.sqrt(v.toDouble()).toFloat()

    /** [T][79] spec v3 rows (Normalizer.FEATURE_COLUMNS order) -> [T][102] unscaled, same maths as fe_v4.engineer_glove_features. */
    fun engineer(norm: Array<DoubleArray>): Array<DoubleArray> {
        val n = norm.size
        val nIn = Normalizer.FEATURE_COLUMNS.size
        for (r in norm) require(r.size == nIn) { "row has ${r.size} values, spec v3 needs $nIn" }
        // valid = value > 0.5 (NaN -> invalid); anything on an invalid step counts as 0
        val gOk = BooleanArray(n) { norm[it][SRC_G_VALID].toFloat() > 0.5f }
        val glOk = BooleanArray(n) { norm[it][SRC_GLOVE_VALID].toFloat() > 0.5f }
        fun pick(t: Int, idx: IntArray, ok: Boolean) = FloatArray(idx.size) {
            if (!ok) 0f else {
                val v = norm[t][idx[it]].toFloat()
                require(!v.isNaN() && !v.isInfinite()) { "step $t: NaN/inf in a valid row" }
                v
            }
        }
        val flex = Array(n) { pick(it, SRC_FLEX, glOk[it]) }
        val acc = Array(n) { pick(it, SRC_ACC, glOk[it]) }
        val gyro = Array(n) { pick(it, SRC_GYRO, glOk[it]) }

        val dt = (1.0 / FPS.toDouble()).toFloat()
        val eps = 1e-6f
        val cum = FloatArray(3)   // running gyro angle over the whole given sequence
        val out = Array(n) { DoubleArray(COLUMNS.size) }
        for (t in 0 until n) {
            val o = out[t]
            var p = 0
            o[p++] = if (gOk[t]) 1.0 else 0.0
            val vis = pick(t, SRC_VISION, gOk[t])
            for (v in vis) o[p++] = v.toDouble()
            o[p++] = if (glOk[t]) 1.0 else 0.0
            val f = flex[t]
            val a = acc[t]
            val g = gyro[t]
            for (v in f) o[p++] = v.toDouble()
            for (v in a) o[p++] = v.toDouble()
            for (v in g) o[p++] = v.toDouble()

            // theta accumulates on every step (invalid steps add 0), like np.cumsum
            for (k in 0 until 3) cum[k] = cum[k] + g[k] * dt
            if (!glOk[t]) continue   // every derived glove feature is 0 on an invalid step
            val pair = t > 0 && glOk[t - 1]

            // A. relational flex
            o[p++] = (f[1] - f[0]).toDouble()
            o[p++] = (f[2] - f[1]).toDouble()
            o[p++] = (f[3] - f[2]).toDouble()
            o[p++] = (f[4] - f[3]).toDouble()
            o[p++] = (f[0] - f[2]).toDouble()
            o[p++] = (f[0] - f[3]).toDouble()
            o[p++] = (f[0] - f[4]).toDouble()
            var sum = 0f
            for (v in f) sum += v
            val mean = sum / 5f
            var sq = 0f
            for (v in f) sq += (v - mean) * (v - mean)
            o[p++] = mean.toDouble()
            o[p++] = sqrtF(sq / 5f).toDouble()   // population std (numpy default)
            o[p++] = (f.max() - f.min()).toDouble()

            // B. gap-safe flex velocity
            for (k in 0 until 5) o[p++] = if (pair) ((f[k] - flex[t - 1][k]) * FPS).toDouble() else 0.0

            // C. IMU
            val accMag = sqrtF(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
            val gyroMag = sqrtF(g[0] * g[0] + g[1] * g[1] + g[2] * g[2])
            o[p++] = accMag.toDouble()
            o[p++] = gyroMag.toDouble()
            o[p++] = (Math.abs(a[0]) + Math.abs(a[1]) + Math.abs(a[2])).toDouble()
            o[p++] = (Math.abs(g[0]) + Math.abs(g[1]) + Math.abs(g[2])).toDouble()
            for (k in 0 until 3) o[p++] = (a[k] / (accMag + eps)).toDouble()
            for (k in 0 until 3) o[p++] = cum[k].toDouble()
            if (pair) {
                var j = 0f
                var w = 0f
                for (k in 0 until 3) {
                    val da = (a[k] - acc[t - 1][k]) * FPS
                    val dg = (g[k] - gyro[t - 1][k]) * FPS
                    j += da * da
                    w += dg * dg
                }
                o[p++] = sqrtF(j).toDouble()
                o[p++] = sqrtF(w).toDouble()
            } else {
                p += 2
            }
            check(p == COLUMNS.size)
        }
        return out
    }

    /** fe_v4.apply_valid_scaler: (x-mean)/std, flags stay 0/1, invalid steps' features back to 0. */
    fun scale(fe: Array<DoubleArray>, mean: FloatArray, std: FloatArray): Array<DoubleArray> {
        val n = COLUMNS.size
        require(mean.size == n && std.size == n) { "scaler needs $n values" }
        return Array(fe.size) { t ->
            val r = fe[t]
            require(r.size == n) { "row has ${r.size} values, spec v4 needs $n" }
            val gOk = r[G_VALID].toFloat() > 0.5f
            val glOk = r[GLOVE_VALID].toFloat() > 0.5f
            DoubleArray(n) { c ->
                val ok = if (c < GLOVE_VALID) gOk else glOk
                when {
                    c == G_VALID || c == GLOVE_VALID -> if (ok) 1.0 else 0.0
                    !ok -> 0.0
                    else -> ((r[c].toFloat() - mean[c]) / std[c]).toDouble()
                }
            }
        }
    }
}

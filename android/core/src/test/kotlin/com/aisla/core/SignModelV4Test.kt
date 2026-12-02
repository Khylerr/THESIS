package com.aisla.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The v4_fe sign models (feature engineering + scaler + 60-step windows, single and dual branch)
 * against Python/PyTorch: shared/golden/sign_model_v4/ holds spec v3 inputs, the fe_v4.py features
 * before/after the scaler, and eval-mode logits per case / condition / window
 * (condition 0 = as is, 1 = vision group zeroed, 2 = glove group zeroed; window w = rows 5w..5w+59).
 * Also SignDecision (which sensors an answer is based on) and SignWindow.withGridGlove.
 */
class SignModelV4Test {
    private val goldenDir = File(System.getProperty("golden.dir") ?: "../../shared/golden")
    private val modelDir = File(System.getProperty("models.dir") ?: "../../shared/models")
    /** The 12-sign set of 2026-12-02b: only "aug60" is exported (order 1-5); "raw" stays on disk. */
    private val ids = listOf("aug60").flatMap { t ->
        listOf("multimodal_fe_${t}_moddrop", "dualbranch_fe_${t}_moddrop", "multimodal_fe_${t}_no_drop", "unimodal_vision_fe_$t", "unimodal_glove_fe_$t")
    }
    private val oldIds = listOf("multimodal_raw", "multimodal_augmented_60reps", "unimodal_vision_raw", "unimodal_glove_raw")

    private fun model(id: String): SignModel {
        val f = File(modelDir, "$id.aislm")
        assertTrue("missing $f (run models/export_models.py)", f.isFile)
        return SignModel.parse(f.readBytes())
    }

    private fun golden(name: String): File {
        val f = File(goldenDir, "sign_model_v4/$name")
        assertTrue("missing $f (run models/make_model_golden.py)", f.isFile)
        return f
    }

    private class Shape(val cases: Int, val t: Int, val nIn: Int, val nFe: Int, val conditions: Int, val windows: Int, val classes: Int)

    private val shape: Shape by lazy {
        val v = golden("shape.txt").readText().trim().split(Regex("\\s+")).map { it.toInt() }
        assertEquals(7, v.size)
        Shape(v[0], v[1], v[2], v[3], v[4], v[5], v[6]).also {
            assertEquals(120, it.t)
            assertEquals(79, it.nIn)
            assertEquals(102, it.nFe)
            assertEquals(3, it.conditions)
            assertEquals(13, it.windows)
            assertTrue(it.cases >= 1)
        }
    }

    private fun buf(name: String, bytes: Int): ByteBuffer {
        val b = ByteBuffer.wrap(golden(name).readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(name, bytes, b.remaining())
        return b
    }

    private val inputs: List<Array<DoubleArray>> by lazy {
        val s = shape
        val b = buf("inputs_v3.f64", s.cases * s.t * s.nIn * 8)
        List(s.cases) { Array(s.t) { DoubleArray(s.nIn) { b.double } } }
    }

    private fun fe(name: String): List<Array<DoubleArray>> {
        val s = shape
        val b = buf(name, s.cases * s.t * s.nFe * 4)
        return List(s.cases) { Array(s.t) { DoubleArray(s.nFe) { b.float.toDouble() } } }
    }

    private val feScaled: List<Array<DoubleArray>> by lazy { fe("fe_scaled.f32") }

    /** [case][condition][window][class] */
    private fun refLogits(id: String): List<List<List<DoubleArray>>> {
        val s = shape
        val b = buf("${id}_logits.f32", s.cases * s.conditions * s.windows * s.classes * 4)
        return List(s.cases) { List(s.conditions) { List(s.windows) { DoubleArray(s.classes) { b.float.toDouble() } } } }
    }

    private fun caseNames(): List<String> = golden("cases.txt").readLines().filter { it.isNotBlank() }.map { it.substringAfter(' ') }

    private fun argmax(a: DoubleArray): Int = a.indices.maxByOrNull { a[it] }!!

    private fun softmax(z: DoubleArray): DoubleArray {
        val m = z.max()
        val e = DoubleArray(z.size) { Math.exp(z[it] - m) }
        val sum = e.sum()
        return DoubleArray(z.size) { e[it] / sum }
    }

    private fun mean(rows: List<DoubleArray>): DoubleArray = DoubleArray(rows[0].size) { k -> rows.sumOf { it[k] } / rows.size }

    /** Share of valid steps of the reference features in window w. */
    private fun winFrac(case: Int, w: Int, col: Int): Double = (0 until 60).count { feScaled[case][5 * w + it][col] > 0.5 } / 60.0

    private fun zeroed(x: Array<DoubleArray>, cols: IntRange): Array<DoubleArray> =
        Array(x.size) { t -> x[t].copyOf().also { r -> for (c in cols) r[c] = 0.0 } }

    // ------------------------------------------------------------------ (e) headers
    @Test
    fun headersDescribeTheFiveModels() {
        assertEquals(102, FeatureV4.COLUMNS.size)
        assertEquals(File(modelDir, "feature_columns_v4.txt").readLines().filter { it.isNotEmpty() }, FeatureV4.COLUMNS)
        assertEquals("g_valid", FeatureV4.COLUMNS[FeatureV4.G_VALID])
        assertEquals("glove_valid", FeatureV4.COLUMNS[FeatureV4.GLOVE_VALID])
        val all = ids.map { model(it) }
        for (m in all) {
            assertEquals(m.id, "v4_fe", m.pipeline)
            assertEquals(4, m.featureSpecVersion)
            assertEquals(102, m.inFeatures)
            assertEquals(60, m.seqLen)
            assertEquals(5, m.windowStride)
            assertEquals(120, m.takeLen)
            assertEquals(30.0, m.hz, 0.0)
            assertEquals(0..62, m.visionCols)
            assertEquals(63..101, m.gloveCols)
            assertEquals(102, m.scalerMean!!.size)
            assertEquals(102, m.scalerStd!!.size)
            assertEquals(FeatureV4.COLUMNS.joinToString("|"), m.header["feature_cols"])
            // I and J (JP 2026-12-02: I = his SO9, J = his SO8) are named so in the checkpoints already;
            // the 12-sign set (2026-12-02b) adds Sorry, Thank-you and the letter Ñ (enye)
            assertEquals(listOf("B", "E", "F", "I", "J", "L", "R", "Sorry", "Thank-you", "U", "i-love-you", "Ñ"), m.classes)
            assertEquals(m.id, if (m.id.startsWith("dualbranch_")) "dual_branch" else "cnn_bilstm", m.arch)
            assertEquals(m.id, m.id.endsWith("_moddrop"), m.robust)
            // the scaler is the same in all five
            assertArrayEquals(all[0].scalerMean, m.scalerMean, 0f)
            assertArrayEquals(all[0].scalerStd, m.scalerStd, 0f)
        }
        assertEquals((1..5).toList(), all.map { it.order })
        val o = SignModel.Need.OPTIONAL
        val r = SignModel.Need.REQUIRED
        val off = SignModel.Need.OFF
        assertEquals(listOf(o, o, r, r, off), all.map { it.camera })
        assertEquals(listOf(o, o, r, off, r), all.map { it.glove })
        fun zeroCols(m: SignModel) = m.zeroCols.indices.filter { m.zeroCols[it] }
        for (k in listOf(0)) {
            assertEquals(emptyList<Int>(), zeroCols(all[k]))
            assertEquals(emptyList<Int>(), zeroCols(all[k + 1]))
            assertEquals(emptyList<Int>(), zeroCols(all[k + 2]))
            assertEquals((63..101).toList(), zeroCols(all[k + 3]))
            assertEquals((0..62).toList(), zeroCols(all[k + 4]))
        }

        // the old models are v3 and say so
        for (id in oldIds) {
            val m = model(id)
            assertEquals("v3", m.pipeline)
            assertEquals("cnn_bilstm", m.arch)
            assertEquals(120, m.seqLen)
            assertEquals(m.seqLen, m.windowStride)
            assertEquals(m.seqLen, m.takeLen)
            assertNull(m.visionCols)
            assertNull(m.gloveCols)
            assertNull(m.scalerMean)
            assertNull(m.scalerStd)
            assertFalse(m.robust)
        }
    }

    @Test
    fun unknownPipelineArchAndColumnsAreRejected() {
        val bytes = File(modelDir, "dualbranch_fe_aug60_moddrop.aislm").readBytes()
        fun patched(from: String, to: String): ByteArray {
            assertEquals(from.length, to.length)   // the header length field stays right
            val s = String(bytes, Charsets.ISO_8859_1)
            val at = s.indexOf(from)
            assertTrue("header has no '$from'", at >= 0)
            return (s.substring(0, at) + to + s.substring(at + from.length)).toByteArray(Charsets.ISO_8859_1)
        }
        fun rejects(what: String, b: ByteArray) {
            try {
                SignModel.parse(b)
            } catch (e: IllegalArgumentException) {
                return
            }
            fail("accepted: $what")
        }
        SignModel.parse(patched("\nhz=30\n", "\nhz=30\n"))   // the patching itself is harmless
        rejects("unknown pipeline", patched("feature_pipeline=v4_fe", "feature_pipeline=v9_fe"))
        rejects("unknown arch", patched("arch=dual_branch", "arch=dual_brunch"))
        rejects("unknown pooling", patched("pooling=last_step", "pooling=mean_step"))
        rejects("renamed feature column", patched("|flex_std|", "|flex_sdt|"))
        rejects("other column groups", patched("vision_cols=0-62", "vision_cols=0-61"))
        val m = SignModel.parse(bytes)
        try {
            m.logits(Array(60) { DoubleArray(79) })
            fail("accepted 79-wide rows")
        } catch (e: IllegalArgumentException) {
        }
    }

    // ------------------------------------------------------------------ (a) features
    @Test
    fun featuresMatchPython() {
        val m = model(ids[0])
        val unscaled = fe("fe_unscaled.f32")
        val names = caseNames()
        assertEquals(shape.cases, names.size)
        var worstU = 0.0
        var worstS = 0.0
        var worstSOwn = 0.0
        for (i in 0 until shape.cases) {
            val e = FeatureV4.engineer(inputs[i])
            val s = FeatureV4.scale(e, m.scalerMean!!, m.scalerStd!!)
            val sOwn = FeatureV4.scale(unscaled[i], m.scalerMean!!, m.scalerStd!!)   // the scaler alone, on Python's features
            assertEquals(120, e.size)
            for (t in 0 until 120) for (c in 0 until 102) {
                val what = "case $i (${names[i]}) step $t ${FeatureV4.COLUMNS[c]}"
                assertFalse(what, e[t][c].isNaN() || s[t][c].isNaN())
                val du = Math.abs(unscaled[i][t][c] - e[t][c])
                val ds = Math.abs(feScaled[i][t][c] - s[t][c])
                worstU = maxOf(worstU, du)
                worstS = maxOf(worstS, ds)
                worstSOwn = maxOf(worstSOwn, Math.abs(feScaled[i][t][c] - sOwn[t][c]))
                if (du > 2e-4) fail("$what unscaled: Python ${unscaled[i][t][c]}, Kotlin ${e[t][c]}")
                if (ds > 2e-4) fail("$what scaled: Python ${feScaled[i][t][c]}, Kotlin ${s[t][c]}")
            }
        }
        assertTrue(worstSOwn <= 2e-4)
        println("FeatureV4: ${shape.cases} cases, largest |difference| vs fe_v4.py: unscaled $worstU, scaled $worstS, scaler alone $worstSOwn")
    }

    @Test
    fun invalidStepsAreZeroAndNeverNaN() {
        val nan = Double.NaN
        val x = Array(6) { t ->
            DoubleArray(79) { c -> if (c == 0) t / 30.0 else 0.25 + 0.01 * c + 0.1 * t }
        }
        val gv = Normalizer.FEATURE_COLUMNS.indexOf("g_valid")
        val glv = Normalizer.FEATURE_COLUMNS.indexOf("glove_valid")
        for (t in 0 until 6) {
            x[t][gv] = if (t == 2) 0.0 else 1.0
            x[t][glv] = if (t == 3) 0.0 else 1.0
        }
        for (c in 0 until 79) if (c != gv && c != glv) {
            if (Normalizer.FEATURE_COLUMNS[c].startsWith("g_")) x[2][c] = nan else if (c > glv) x[3][c] = nan
        }
        val e = FeatureV4.engineer(x)
        for (row in e) for (v in row) assertFalse(v.isNaN())
        for (c in 0..62) assertEquals(0.0, e[2][c], 0.0)
        for (c in 63..101) assertEquals(0.0, e[3][c], 0.0)
        // steps 3 (invalid) and 4 (no valid predecessor) have no velocity; step 5 does
        val dflex1 = FeatureV4.COLUMNS.indexOf("dflex1")
        val jerk = FeatureV4.COLUMNS.indexOf("jerk_mag")
        assertEquals(0.0, e[0][dflex1], 0.0)
        assertEquals(0.0, e[4][dflex1], 0.0)
        assertEquals(0.0, e[4][jerk], 0.0)
        assertEquals(3.0, e[5][dflex1], 1e-4)   // +0.1 per step * 30
        assertTrue(e[5][jerk] > 0.0)
        // theta = sum of gyro/30 over the valid steps so far (step 3 adds nothing)
        val gyroX = Normalizer.FEATURE_COLUMNS.indexOf("gyro_x")
        val thetaX = FeatureV4.COLUMNS.indexOf("theta_x")
        assertEquals(listOf(0, 1, 2, 4).sumOf { x[it][gyroX] } / 30.0, e[4][thetaX], 1e-5)
        val one = FloatArray(102) { 1f }
        val s = FeatureV4.scale(e, FloatArray(102) { 5f }, one)
        for (c in 0..62) assertEquals(0.0, s[2][c], 0.0)
        for (c in 63..101) assertEquals(0.0, s[3][c], 0.0)
        assertEquals(1.0, s[0][0], 0.0)
        assertEquals(1.0, s[0][63], 0.0)
        assertEquals(e[0][5].toFloat() - 5f, s[0][5].toFloat(), 0f)
    }

    // ------------------------------------------------------------------ (b) forward pass
    @Test
    fun forwardPassMatchesPyTorch() {
        assertEquals(12, shape.classes)   // B E F I J L R Sorry Thank-you U i-love-you Ñ (2026-12-02b)
        var worstAll = 0.0
        for (id in ids) {
            val m = model(id)
            val ref = refLogits(id)
            var worst = 0.0
            var n = 0
            for (i in 0 until shape.cases) {
                val base = FeatureV4.scale(FeatureV4.engineer(inputs[i]), m.scalerMean!!, m.scalerStd!!)
                val conds = listOf(base, zeroed(base, m.visionCols!!), zeroed(base, m.gloveCols!!))
                for ((c, x) in conds.withIndex()) for (w in 0 until shape.windows) {
                    val z = m.logits(x.copyOfRange(5 * w, 5 * w + 60))
                    val e = ref[i][c][w]
                    for (k in z.indices) {
                        val d = Math.abs(e[k] - z[k])
                        worst = maxOf(worst, d)
                        if (d > 2e-3) fail("$id case $i condition $c window $w ${m.classes[k]}: PyTorch ${e[k]}, Kotlin ${z[k]}")
                    }
                    assertEquals("$id case $i condition $c window $w top class", argmax(e), argmax(z))
                    n++
                }
            }
            worstAll = maxOf(worstAll, worst)
            println("$id: $n windows, largest |logit difference| vs PyTorch = $worst")
        }
        println("v4_fe models: largest |logit difference| vs PyTorch = $worstAll")
    }

    // ------------------------------------------------------------------ (c) SignDecision
    private fun assertLogits(what: String, expected: DoubleArray, actual: DoubleArray) {
        for (k in expected.indices) assertEquals("$what class $k", expected[k], actual[k], 2e-3)
        assertEquals("$what top", argmax(expected), argmax(actual))
    }

    /** A case whose every window has both sensors valid in at least half of its steps. */
    private fun bothPresentCase(): Int {
        val i = (0 until shape.cases).firstOrNull { c ->
            (0 until 13).all { w -> winFrac(c, w, FeatureV4.G_VALID) >= 0.5 && winFrac(c, w, FeatureV4.GLOVE_VALID) >= 0.5 }
        }
        assertNotNull("no golden case with both sensors present in every window", i)
        return i!!
    }

    @Test
    fun robustModelsAnswerFromOneSensor() {
        val i = bothPresentCase()
        println("SignDecision: case $i has both sensors in >= half of every window; case 0 window fractions: " +
            (0 until 13).joinToString(" ") { w -> "%.2f/%.2f".format(winFrac(0, w, FeatureV4.G_VALID), winFrac(0, w, FeatureV4.GLOVE_VALID)) })
        for (id in listOf("multimodal_fe_aug60_moddrop", "dualbranch_fe_aug60_moddrop")) {
            val m = model(id)
            assertTrue(m.robust)
            val ref = refLogits(id)[i]
            val x = inputs[i]

            val both = SignDecision.decide(m, x, live = false)
            assertEquals(SignDecision.Used.BOTH, both.used)
            assertEquals(13, both.windowsAnswered)
            assertEquals(13, both.windowsTotal)
            assertLogits("$id both", mean(ref[0]), both.pred!!.logits)
            val probs = mean(ref[0].map { softmax(it) })
            for (k in probs.indices) assertEquals(probs[k], both.pred!!.probs[k], 1e-3)
            assertEquals(1.0, both.pred!!.probs.sum(), 1e-9)
            assertEquals(x.count { it[1] > 0.5 } / 120.0, both.handValidFrac, 0.0)
            assertEquals(x.count { it[67] > 0.5 } / 120.0, both.gloveValidFrac, 0.0)

            val noCam = SignDecision.decide(m, x, live = false, blockCamera = true)
            assertEquals(SignDecision.Used.GLOVE, noCam.used)
            assertEquals(13, noCam.windowsAnswered)
            assertLogits("$id camera blocked", mean(ref[1]), noCam.pred!!.logits)

            val noGlove = SignDecision.decide(m, x, live = false, blockGlove = true)
            assertEquals(SignDecision.Used.CAMERA, noGlove.used)
            assertEquals(13, noGlove.windowsAnswered)
            assertLogits("$id glove blocked", mean(ref[2]), noGlove.pred!!.logits)

            val none = SignDecision.decide(m, x, live = false, blockCamera = true, blockGlove = true)
            assertNull(none.pred)
            assertEquals(SignDecision.Used.NONE, none.used)
            assertEquals(0, none.windowsAnswered)
            assertEquals(13, none.windowsTotal)

            // live: only the newest 60 steps = reference window 12
            val live = SignDecision.decide(m, x, live = true)
            assertEquals(SignDecision.Used.BOTH, live.used)
            assertEquals(1, live.windowsAnswered)
            assertEquals(1, live.windowsTotal)
            assertLogits("$id live", ref[0][12], live.pred!!.logits)
            assertEquals((60 until 120).count { x[it][1] > 0.5 } / 60.0, live.handValidFrac, 0.0)
            assertEquals((60 until 120).count { x[it][67] > 0.5 } / 60.0, live.gloveValidFrac, 0.0)
            assertLogits("$id live camera blocked", ref[1][12], SignDecision.decide(m, x, live = true, blockCamera = true).pred!!.logits)
            assertLogits("$id live glove blocked", ref[2][12], SignDecision.decide(m, x, live = true, blockGlove = true).pred!!.logits)
        }
    }

    /** Every golden case, every block combination: the per-window rule written out again here, on the reference numbers. */
    @Test
    fun everyCaseFollowsThePerWindowRule() {
        val o = SignModel.Need.OPTIONAL
        val off = SignModel.Need.OFF
        val req = SignModel.Need.REQUIRED
        var checked = 0
        var mixed = 0
        for (id in ids) {
            val m = model(id)
            val ref = refLogits(id)
            for (i in 0 until shape.cases) for (blockCam in listOf(false, true)) for (blockGlove in listOf(false, true)) {
                val per = ArrayList<Pair<SignDecision.Used, DoubleArray>>()
                for (w in 0 until 13) {
                    fun on(need: SignModel.Need, blocked: Boolean, f: Double) =
                        need != off && !blocked && (if (need == req) f > 0.0 else f >= 0.5)
                    val cam = on(m.camera, blockCam, winFrac(i, w, FeatureV4.G_VALID))
                    val glv = on(m.glove, blockGlove, winFrac(i, w, FeatureV4.GLOVE_VALID))
                    if ((m.camera == req && !cam) || (m.glove == req && !glv) || (!cam && !glv)) continue
                    // unimodal models: the other group is masked by the model itself (condition 0)
                    val dropCam = m.camera == o && !cam
                    val dropGlv = m.glove == o && !glv
                    val cond = if (dropCam) 1 else if (dropGlv) 2 else 0
                    val u = if (cam && glv) SignDecision.Used.BOTH else if (cam) SignDecision.Used.CAMERA else SignDecision.Used.GLOVE
                    per += Pair(u, ref[i][cond][w])
                }
                val what = "$id case $i blockCamera=$blockCam blockGlove=$blockGlove"
                val r = SignDecision.decide(m, inputs[i], live = false, blockCamera = blockCam, blockGlove = blockGlove)
                assertEquals(what, per.size, r.windowsAnswered)
                assertEquals(what, 13, r.windowsTotal)
                if (per.isEmpty()) {
                    assertNull(what, r.pred)
                    assertEquals(what, SignDecision.Used.NONE, r.used)
                } else {
                    assertLogits(what, mean(per.map { it.second }), r.pred!!.logits)
                    val order = listOf(SignDecision.Used.BOTH, SignDecision.Used.CAMERA, SignDecision.Used.GLOVE)
                    val counts = order.map { u -> per.count { it.first == u } }
                    assertEquals(what, order[counts.indexOf(counts.max())], r.used)
                    if (counts.count { it > 0 } > 1) mixed++
                }
                checked++
            }
        }
        assertEquals(ids.size * shape.cases * 4, checked)
        println("SignDecision: $checked model/case/block combinations checked window by window, $mixed with mixed sensor use")
    }

    /** The golden cases never lose a sensor in only some windows; this one does (no hand in steps 0-59). */
    @Test
    fun aSensorMissingInSomeWindowsIsDroppedOnlyThere() {
        val src = inputs[bothPresentCase()]
        val gloveOk = (0 until 13).all { w -> winFrac(bothPresentCase(), w, FeatureV4.GLOVE_VALID) >= 0.5 }
        assertTrue(gloveOk)
        fun handless(until: Int) = Array(120) { t -> src[t].copyOf().also { r -> if (t < until) for (c in 1 until 67) r[c] = 0.0 } }
        val m = model("multimodal_fe_aug60_moddrop")
        for ((until, expectUsed) in listOf(60 to null, 120 to SignDecision.Used.GLOVE)) {
            val x = handless(until)
            val fe = FeatureV4.scale(FeatureV4.engineer(x), m.scalerMean!!, m.scalerStd!!)
            val logits = ArrayList<DoubleArray>()
            var camWindows = 0
            for (w in 0 until 13) {
                val win = fe.copyOfRange(5 * w, 5 * w + 60)
                val cam = win.count { it[FeatureV4.G_VALID] > 0.5 } >= 30
                if (cam) camWindows++
                logits += m.logits(if (cam) win else zeroed(win, m.visionCols!!))
            }
            val r = SignDecision.decide(m, x, live = false)
            assertEquals(13, r.windowsAnswered)
            val e = mean(logits)
            for (k in e.indices) assertEquals(e[k], r.pred!!.logits[k], 1e-12)
            assertEquals(expectUsed ?: (if (camWindows >= 13 - camWindows) SignDecision.Used.BOTH else SignDecision.Used.GLOVE), r.used)
            if (until == 60) assertTrue("expected a mix, got $camWindows camera windows", camWindows in 1..12)
            // the model that needs the camera answers only where a hand was seen at all
            val strict = SignDecision.decide(model("multimodal_fe_aug60_no_drop"), x, live = false)
            assertEquals(if (until == 60) 12 else 0, strict.windowsAnswered)   // window 0 = steps 0-59 has no hand
            assertEquals(if (until == 60) SignDecision.Used.BOTH else SignDecision.Used.NONE, strict.used)
        }
    }

    @Test
    fun modelsThatNeedASensorDoNotAnswerWithoutIt() {
        val i = bothPresentCase()
        val x = inputs[i]
        val noDrop = model("multimodal_fe_aug60_no_drop")
        assertFalse(noDrop.robust)
        assertEquals(SignDecision.Used.BOTH, SignDecision.decide(noDrop, x, live = false).used)
        for ((bc, bg) in listOf(true to false, false to true, true to true)) {
            val r = SignDecision.decide(noDrop, x, live = false, blockCamera = bc, blockGlove = bg)
            assertNull(r.pred)
            assertEquals(SignDecision.Used.NONE, r.used)
            assertEquals(0, r.windowsAnswered)
            assertEquals(13, r.windowsTotal)
        }

        val vision = model("unimodal_vision_fe_aug60")
        val v = SignDecision.decide(vision, x, live = false)
        assertEquals(SignDecision.Used.CAMERA, v.used)
        assertLogits("vision", mean(refLogits("unimodal_vision_fe_aug60")[i][0]), v.pred!!.logits)
        // blocking the glove changes nothing for a camera-only model; blocking the camera silences it
        val vNoGlove = SignDecision.decide(vision, x, live = false, blockGlove = true)
        assertEquals(SignDecision.Used.CAMERA, vNoGlove.used)
        assertArrayEquals(v.pred!!.logits, vNoGlove.pred!!.logits, 0.0)
        assertNull(SignDecision.decide(vision, x, live = false, blockCamera = true).pred)

        val glove = model("unimodal_glove_fe_aug60")
        val g = SignDecision.decide(glove, x, live = true)
        assertEquals(SignDecision.Used.GLOVE, g.used)
        assertLogits("glove live", refLogits("unimodal_glove_fe_aug60")[i][0][12], g.pred!!.logits)
        assertEquals(SignDecision.Used.GLOVE, SignDecision.decide(glove, x, live = false, blockCamera = true).used)
        assertNull(SignDecision.decide(glove, x, live = false, blockGlove = true).pred)

        // nothing valid at all -> no answer from any model; too short -> no window
        val empty = Array(120) { t -> DoubleArray(79).also { it[0] = t / 30.0 } }
        for (id in ids) {
            val r = SignDecision.decide(model(id), empty, live = false)
            assertNull(id, r.pred)
            assertEquals(SignDecision.Used.NONE, r.used)
            assertEquals(0.0, r.handValidFrac, 0.0)
            val short = SignDecision.decide(model(id), x.copyOfRange(0, 59), live = true)
            assertNull(id, short.pred)
            assertEquals(0, short.windowsTotal)
        }
    }

    @Test
    fun oldModelsBehaveAsBeforeThroughDecide() {
        val meta = File(goldenDir, "sign_model/inputs_shape.txt").readText().trim().split(' ').map { it.toInt() }
        val b = ByteBuffer.wrap(File(goldenDir, "sign_model/inputs.f32").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val xs = List(meta[0]) { Array(meta[1]) { DoubleArray(meta[2]) { b.float.toDouble() } } }
        val hv = Normalizer.FEATURE_COLUMNS.indexOf("g_valid")
        val gv = Normalizer.FEATURE_COLUMNS.indexOf("glove_valid")
        var answered = 0
        for (x in xs + listOf(inputs[bothPresentCase()])) {
            val hand = x.count { it[hv] > 0.5 } / x.size.toDouble()
            val glove = x.count { it[gv] > 0.5 } / x.size.toDouble()
            for (id in oldIds) {
                val m = model(id)
                for (live in listOf(false, true)) {
                    val r = SignDecision.decide(m, x, live)
                    assertEquals(hand, r.handValidFrac, 0.0)
                    assertEquals(glove, r.gloveValidFrac, 0.0)
                    assertEquals(1, r.windowsTotal)
                    val needsMissing = (m.camera == SignModel.Need.REQUIRED && hand == 0.0) || (m.glove == SignModel.Need.REQUIRED && glove == 0.0)
                    if (needsMissing) {
                        assertNull(id, r.pred)
                        assertEquals(SignDecision.Used.NONE, r.used)
                        assertEquals(0, r.windowsAnswered)
                    } else {
                        // exactly the old call
                        assertArrayEquals(id, m.predict(x).logits, r.pred!!.logits, 0.0)
                        assertArrayEquals(id, m.predict(x).probs, r.pred!!.probs, 0.0)
                        assertEquals(1, r.windowsAnswered)
                        answered++
                    }
                }
            }
        }
        assertTrue(answered > 0)

        val x = inputs[bothPresentCase()]
        val multi = model("multimodal_raw")
        assertEquals(SignDecision.Used.BOTH, SignDecision.decide(multi, x, live = false).used)
        assertNull(SignDecision.decide(multi, x, live = false, blockCamera = true).pred)
        assertNull(SignDecision.decide(multi, x, live = false, blockGlove = true).pred)
        val vision = model("unimodal_vision_raw")
        assertEquals(SignDecision.Used.CAMERA, SignDecision.decide(vision, x, live = false).used)
        assertEquals(SignDecision.Used.CAMERA, SignDecision.decide(vision, x, live = false, blockGlove = true).used)
        assertNull(SignDecision.decide(vision, x, live = false, blockCamera = true).pred)
        // old glove model: camera optional. Blocked camera -> every hand column is zeroed. The model's
        // own mask is columns 0-62 only, so this also clears g_y20, g_z20, g_px, g_py (63-66).
        val glove = model("unimodal_glove_raw")
        val g = SignDecision.decide(glove, x, live = false, blockCamera = true)
        assertEquals(SignDecision.Used.GLOVE, g.used)
        val handless = Array(x.size) { t -> x[t].copyOf().also { r -> for (c in 1 until 67) r[c] = 0.0 } }
        assertArrayEquals(glove.predict(handless).logits, g.pred!!.logits, 0.0)
        assertEquals(SignDecision.Used.BOTH, SignDecision.decide(glove, x, live = false).used)
        assertNull(SignDecision.decide(glove, x, live = false, blockGlove = true).pred)
        // no hand in view: still answers, from the glove
        val noHand = Array(x.size) { t -> x[t].copyOf().also { r -> for (c in 1 until 67) r[c] = 0.0 } }
        assertEquals(SignDecision.Used.GLOVE, SignDecision.decide(glove, noHand, live = false).used)
    }

    // ------------------------------------------------------------------ (d) SignWindow.withGridGlove
    @Test
    fun withGridGloveTakesTheGloveColumnsFromTheGridWindow() {
        val cols = Normalizer.FEATURE_COLUMNS
        fun window(base: Double, handEvery: Int, gloveEvery: Int, nFrames: Int): SignWindow.Window {
            val x = Array(120) { t ->
                DoubleArray(79) { c -> base + t + c / 100.0 }.also {
                    it[cols.indexOf("g_valid")] = if (t % handEvery == 0) 1.0 else 0.0
                    it[cols.indexOf("glove_valid")] = if (t % gloveEvery == 0) 1.0 else 0.0
                }
            }
            return SignWindow.Window(x, nFrames, x.count { it[1] == 1.0 } / 120.0, x.count { it[67] == 1.0 } / 120.0)
        }
        val frame = window(1000.0, handEvery = 2, gloveEvery = 5, nFrames = 77)
        val grid = window(5000.0, handEvery = 120, gloveEvery = 3, nFrames = 120)
        val w = SignWindow.withGridGlove(frame, grid)
        assertEquals(120, w.x.size)
        assertEquals(77, w.nFrames)
        assertEquals(0.5, w.handValidFrac, 0.0)
        assertEquals(40 / 120.0, w.gloveValidFrac, 0.0)
        var fromGrid = 0
        for (t in 0 until 120) for (c in 0 until 79) {
            val n = cols[c]
            val glove = n == "glove_valid" || n.startsWith("flex") || n.startsWith("acc_") || n.startsWith("gyro_")
            assertEquals("step $t $n", (if (glove) grid else frame).x[t][c], w.x[t][c], 0.0)
            if (glove) fromGrid++
        }
        assertEquals(120 * 12, fromGrid)
        // the inputs are not modified
        assertEquals(1000.0 + 3 + 70 / 100.0, frame.x[3][70], 0.0)
    }
}

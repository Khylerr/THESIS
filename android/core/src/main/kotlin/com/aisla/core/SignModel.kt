package com.aisla.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One trained sign classifier (.aislm, written by models/export_models.py from a PyTorch
 * checkpoint) and its forward pass in plain Kotlin, eval mode:
 *
 *   x [T][in]  --zero the model's masked columns-->
 *   Conv1d(in -> C, kernel K, zero padding P) -> BatchNorm -> ReLU          (dropout = identity)
 *   -> bidirectional LSTM(C -> H) -> the output at the LAST time step [2H]  (pooling "last_step")
 *   -> BatchNorm -> Linear(2H -> classes) -> softmax
 *
 * arch "dual_branch" (v4_fe only) has two such Conv1d+BatchNorm+ReLU encoders, one over the
 * vision columns and one over the glove columns; their outputs are concatenated [vision, glove]
 * (2C) before the LSTM.
 *
 * Two input pipelines (header `feature_pipeline`, absent = "v3"):
 *   v3     x = spec v3 rows (79, Normalizer.FEATURE_COLUMNS), one window = the whole 4 s take.
 *   v4_fe  x = FeatureV4.engineer + FeatureV4.scale(scalerMean, scalerStd) rows (102), windows of
 *          seqLen steps every windowStride steps of a takeLen take. The caller (SignDecision)
 *          engineers, scales and cuts the windows; logits()/predict() take them ready-made.
 *
 * Checked against real PyTorch on the same inputs by SignModelTest / SignModelV4Test
 * (shared/golden/sign_model and sign_model_v4, made by models/make_model_golden.py). The input
 * layout, mask, padding and pooling are read from the file header, never assumed here: an
 * unknown value is an error, not a guess.
 */
class SignModel private constructor(val header: Map<String, String>, private val w: Map<String, FloatArray>) {

    enum class Need { REQUIRED, OPTIONAL, OFF }

    val id: String = text("id")
    val order: Int = int("order")
    val title: String = text("title")
    val subtitle: String = text("subtitle")
    val note: String = header["note"] ?: ""
    val modality: String = text("modality")
    val camera: Need = need("camera")
    val glove: Need = need("glove")
    val classes: List<String> = text("classes").split('|')
    val featureSpecVersion: Int = int("feature_spec_version")
    val inFeatures: Int = int("in_features")
    /** Steps in one model input window (v3: the whole take, 120; v4_fe: 60). */
    val seqLen: Int = int("seq_len")

    /** "v3" (spec v3 rows straight in) or "v4_fe" (FeatureV4 engineered + scaled rows). */
    val pipeline: String = header["feature_pipeline"] ?: "v3"
    private val v4: Boolean = pipeline == "v4_fe"

    /** "cnn_bilstm" or "dual_branch". */
    val arch: String = header["arch"] ?: "cnn_bilstm"

    /** Steps between two windows of a take, and the length of a take (v3: both = seqLen). */
    val windowStride: Int = if (v4) int("window_stride") else seqLen
    val takeLen: Int = if (v4) int("take_len") else seqLen

    /** The camera / glove column groups of a v4_fe row (flag column first); null for v3. */
    val visionCols: IntRange? = if (v4) parseRange("vision_cols", text("vision_cols"), inFeatures) else null
    val gloveCols: IntRange? = if (v4) parseRange("glove_cols", text("glove_cols"), inFeatures) else null

    /** Trained with modality dropout: gives an answer from the camera alone or the glove alone. */
    val robust: Boolean = v4 && camera == Need.OPTIONAL && glove == Need.OPTIONAL

    /** FeatureV4.scale arguments (v4_fe); null for v3. */
    val scalerMean: FloatArray? = if (v4) tensor("scaler_mean", inFeatures) else null
    val scalerStd: FloatArray? = if (v4) tensor("scaler_std", inFeatures) else null
    val hz: Double = text("hz").toDouble()
    val sourceFile: String = header["source_file"] ?: ""
    val sourceSha256: String = header["source_sha256"] ?: ""

    /** true = this input column is set to 0 before the network (as it was in training). */
    val zeroCols: BooleanArray = parseZeroCols(header["zero_cols"] ?: "", inFeatures)

    private val kernel = int("conv_kernel")
    private val padding = int("conv_padding")
    private val channels = int("conv_channels")
    private val hidden = int("lstm_hidden")
    private val bnEps = text("bn_eps").toDouble()

    /** One Conv1d + BatchNorm (+ ReLU) encoder over some input columns. */
    private class Branch(val cols: IntArray, val w: FloatArray, val b: FloatArray, val scale: DoubleArray, val shift: DoubleArray)

    private val branches: List<Branch>
    private val lstmIn: Int
    private val bn2Scale: DoubleArray
    private val bn2Shift: DoubleArray
    private val fcW = tensor("fc.weight", classes.size * 2 * hidden)
    private val fcB = tensor("fc.bias", classes.size)

    init {
        require(text("format") == "1") { "$id: unknown .aislm format ${header["format"]}" }
        require(text("pooling") == "last_step") { "$id: pooling '${header["pooling"]}' is not implemented" }
        require(kernel >= 1 && padding >= 0 && 2 * padding <= kernel - 1) { "$id: bad conv kernel/padding" }
        require(classes.size >= 2 && classes.all { it.isNotEmpty() }) { "$id: bad class list" }
        require(camera != Need.OFF || glove != Need.OFF) { "$id: model uses neither camera nor glove" }
        require(pipeline == "v3" || pipeline == "v4_fe") { "$id: feature pipeline '$pipeline' is not implemented" }
        require(seqLen >= 1 && windowStride >= 1 && takeLen >= seqLen) { "$id: bad seq_len/window_stride/take_len" }
        fun branch(conv: String, bn: String, cols: IntArray): Branch {
            val a = affine(bn, channels)
            return Branch(cols, tensor("$conv.weight", channels * cols.size * kernel), tensor("$conv.bias", channels), a.first, a.second)
        }
        if (v4) {
            require(header["feature_cols"] == FeatureV4.COLUMNS.joinToString("|")) { "$id: feature_cols differ from FeatureV4.COLUMNS" }
            val vis = visionCols!!
            val glv = gloveCols!!
            require(vis.first == FeatureV4.G_VALID && glv.first == FeatureV4.GLOVE_VALID && vis.last + 1 == glv.first && glv.last == inFeatures - 1) {
                "$id: vision_cols/glove_cols do not match FeatureV4"
            }
            require(scalerStd!!.all { it > 0f }) { "$id: scaler_std has a value <= 0" }
        } else {
            require(inFeatures == Normalizer.FEATURE_COLUMNS.size) { "$id: a v3 model needs ${Normalizer.FEATURE_COLUMNS.size} input columns" }
        }
        branches = when (arch) {
            "cnn_bilstm" -> listOf(branch("conv1d", "bn1", IntArray(inFeatures) { it }))
            "dual_branch" -> {
                require(v4) { "$id: arch dual_branch needs feature_pipeline v4_fe" }
                listOf(
                    branch("v_conv", "v_bn", visionCols!!.toList().toIntArray()),
                    branch("g_conv", "g_bn", gloveCols!!.toList().toIntArray()),
                )
            }
            else -> throw IllegalArgumentException("$id: arch '$arch' is not implemented")
        }
        lstmIn = channels * branches.size
        val b = affine("bn2", 2 * hidden)
        bn2Scale = b.first
        bn2Shift = b.second
        for (suffix in listOf("", "_reverse")) {
            tensor("bilstm.weight_ih_l0$suffix", 4 * hidden * lstmIn)
            tensor("bilstm.weight_hh_l0$suffix", 4 * hidden * hidden)
            tensor("bilstm.bias_ih_l0$suffix", 4 * hidden)
            tensor("bilstm.bias_hh_l0$suffix", 4 * hidden)
        }
    }

    class Prediction(val logits: DoubleArray, val probs: DoubleArray) {
        /** Class indices, most likely first. */
        val ranked: List<Int> = probs.indices.sortedByDescending { probs[it] }
        val top: Int get() = ranked[0]
    }

    /**
     * x = [T][inFeatures] rows, T >= 1. v3: normalized features (Normalizer.FEATURE_COLUMNS order).
     * v4_fe: rows that are ALREADY engineered and scaled (FeatureV4.COLUMNS order), normally seqLen of them.
     */
    fun predict(x: Array<DoubleArray>): Prediction {
        val z = logits(x)
        val m = z.max()
        val e = DoubleArray(z.size) { Math.exp(z[it] - m) }
        val s = e.sum()
        return Prediction(z, DoubleArray(z.size) { e[it] / s })
    }

    fun logits(x: Array<DoubleArray>): DoubleArray {
        require(x.isNotEmpty()) { "empty sequence" }
        for (row in x) {
            require(row.size == inFeatures) { "row has ${row.size} values, model $id needs $inFeatures" }
            for (v in row) require(!v.isNaN() && !v.isInfinite()) { "input has NaN/inf" }
        }
        val tOut = x.size + 2 * padding - (kernel - 1)
        require(tOut >= 1) { "sequence too short" }

        // Conv1d + BatchNorm + ReLU per branch -> seq[t][branch * channels + c]
        val seq = Array(tOut) { DoubleArray(lstmIn) }
        for ((bi, br) in branches.withIndex()) {
            val nCols = br.cols.size
            for (t in 0 until tOut) {
                val out = seq[t]
                for (o in 0 until channels) {
                    var acc = br.b[o].toDouble()
                    for (k in 0 until kernel) {
                        val src = t + k - padding
                        if (src < 0 || src >= x.size) continue   // zero padding
                        val row = x[src]
                        val base = (o * nCols) * kernel + k
                        for (c in 0 until nCols) {
                            val col = br.cols[c]
                            if (!zeroCols[col]) acc += br.w[base + c * kernel] * row[col]
                        }
                    }
                    val v = acc * br.scale[o] + br.shift[o]
                    out[bi * channels + o] = if (v > 0.0) v else 0.0
                }
            }
        }

        // Bidirectional LSTM; the classifier reads the output at the last time step:
        // forward direction after the whole sequence, backward direction after its first step.
        val fwd = lstm(seq, "", reverse = false)
        val bwd = lstm(seq, "_reverse", reverse = true)
        val feat = DoubleArray(2 * hidden)
        for (j in 0 until hidden) {
            feat[j] = fwd[tOut - 1][j]
            feat[hidden + j] = bwd[tOut - 1][j]
        }

        // BatchNorm + Linear
        val n = 2 * hidden
        for (j in 0 until n) feat[j] = feat[j] * bn2Scale[j] + bn2Shift[j]
        return DoubleArray(classes.size) { c ->
            var acc = fcB[c].toDouble()
            for (j in 0 until n) acc += fcW[c * n + j] * feat[j]
            acc
        }
    }

    /** PyTorch nn.LSTM, one direction: gates in the order i, f, g, o. Returns out[t][hidden] by time index. */
    private fun lstm(seq: Array<DoubleArray>, suffix: String, reverse: Boolean): Array<DoubleArray> {
        val wIh = w.getValue("bilstm.weight_ih_l0$suffix")
        val wHh = w.getValue("bilstm.weight_hh_l0$suffix")
        val bIh = w.getValue("bilstm.bias_ih_l0$suffix")
        val bHh = w.getValue("bilstm.bias_hh_l0$suffix")
        val hSize = hidden
        val out = Array(seq.size) { DoubleArray(hSize) }
        var h = DoubleArray(hSize)
        val c = DoubleArray(hSize)
        val gates = DoubleArray(4 * hSize)
        val order = if (reverse) seq.indices.reversed() else seq.indices
        for (t in order) {
            val xt = seq[t]
            for (g in 0 until 4 * hSize) {
                var acc = bIh[g].toDouble() + bHh[g].toDouble()
                val a = g * lstmIn
                for (k in 0 until lstmIn) acc += wIh[a + k] * xt[k]
                val b = g * hSize
                for (k in 0 until hSize) acc += wHh[b + k] * h[k]
                gates[g] = acc
            }
            val hNew = out[t]
            for (j in 0 until hSize) {
                val i = sigmoid(gates[j])
                val f = sigmoid(gates[hSize + j])
                val g = Math.tanh(gates[2 * hSize + j])
                val o = sigmoid(gates[3 * hSize + j])
                c[j] = f * c[j] + i * g
                hNew[j] = o * Math.tanh(c[j])
            }
            h = hNew
        }
        return out
    }

    private fun sigmoid(v: Double) = 1.0 / (1.0 + Math.exp(-v))

    /** BatchNorm in eval mode as y = x * scale + shift. */
    private fun affine(name: String, n: Int): Pair<DoubleArray, DoubleArray> {
        val gamma = tensor("$name.weight", n)
        val beta = tensor("$name.bias", n)
        val mean = tensor("$name.running_mean", n)
        val variance = tensor("$name.running_var", n)
        val scale = DoubleArray(n) { gamma[it] / Math.sqrt(variance[it] + bnEps) }
        val shift = DoubleArray(n) { beta[it] - mean[it] * scale[it] }
        return Pair(scale, shift)
    }

    private fun text(key: String): String = header[key] ?: throw IllegalArgumentException("model header has no '$key'")
    private fun int(key: String): Int = text(key).toInt()
    private fun need(key: String): Need = when (val v = text(key)) {
        "required" -> Need.REQUIRED
        "optional" -> Need.OPTIONAL
        "off" -> Need.OFF
        else -> throw IllegalArgumentException("model header: $key='$v' (required | optional | off)")
    }

    private fun tensor(name: String, size: Int): FloatArray {
        val t = w[name] ?: throw IllegalArgumentException("$id: tensor $name missing")
        require(t.size == size) { "$id: tensor $name has ${t.size} values, expected $size" }
        return t
    }

    companion object {
        private val MAGIC = "AISLM1\n".toByteArray(Charsets.US_ASCII)

        /** "63-78", "0-62,70-71" or "" -> flags per column. */
        fun parseZeroCols(spec: String, n: Int): BooleanArray {
            val out = BooleanArray(n)
            for (part in spec.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
                val ab = part.split('-')
                require(ab.size == 2) { "zero_cols: bad range '$part'" }
                val a = ab[0].toInt()
                val b = ab[1].toInt()
                require(a in 0..b && b < n) { "zero_cols: range '$part' outside 0..${n - 1}" }
                for (i in a..b) out[i] = true
            }
            return out
        }

        /** "0-62" -> 0..62 (one range inside 0 until n). */
        fun parseRange(key: String, spec: String, n: Int): IntRange {
            val ab = spec.trim().split('-')
            require(ab.size == 2) { "$key: bad range '$spec'" }
            val a = ab[0].toInt()
            val b = ab[1].toInt()
            require(a in 0..b && b < n) { "$key: range '$spec' outside 0..${n - 1}" }
            return a..b
        }

        fun parse(bytes: ByteArray): SignModel {
            require(bytes.size > MAGIC.size + 4 && bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
                "not an AISLM1 model file"
            }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            buf.position(MAGIC.size)
            val n = buf.int
            require(n > 0 && n <= buf.remaining()) { "model file: bad header length" }
            val headerBytes = ByteArray(n)
            buf.get(headerBytes)
            val header = LinkedHashMap<String, String>()
            for (line in String(headerBytes, Charsets.UTF_8).split('\n')) {
                if (line.isEmpty()) continue
                val eq = line.indexOf('=')
                require(eq > 0) { "model file: bad header line '$line'" }
                header[line.substring(0, eq)] = line.substring(eq + 1)
            }
            val tensors = LinkedHashMap<String, FloatArray>()
            val list = header["tensors"] ?: throw IllegalArgumentException("model file: no tensor list")
            for (item in list.split(',')) {
                val (name, dims) = item.split(':')
                val count = dims.split('x').fold(1) { acc, d -> acc * d.toInt() }
                require(count > 0 && buf.remaining() >= 4 * count) { "model file: tensor $name is cut off" }
                val a = FloatArray(count)
                for (i in 0 until count) {
                    val v = buf.float
                    require(!v.isNaN() && !v.isInfinite()) { "model file: tensor $name has NaN/inf" }
                    a[i] = v
                }
                tensors[name] = a
            }
            require(buf.remaining() == 0) { "model file: ${buf.remaining()} unexpected bytes at the end" }
            return SignModel(header, tensors)
        }
    }
}

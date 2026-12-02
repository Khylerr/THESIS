package com.aisla.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.LongBuffer

/**
 * FSL gloss -> English sentence with T5-small, int8 ONNX (models/t5_onnx/encoder_int8.onnx +
 * decoder_int8.onnx, made by models/export_t5_onnx.py). Since 2026-11-28 the model is "v2":
 * t5-small trained on models/t5_data (1,179 pairs over the notebook's 30 words; test 236/236).
 * The first model (the team notebook's best_model, 20 pairs) is in git history (commit 6d38aff8).
 *
 * The input is [PREFIX] + gloss, exactly like the training notebook (TestT5Small.ipynb):
 * the model was fine-tuned with that prefix and gets 4 of the 20 training glosses wrong
 * without it ("Father Father is going to work now.", THANK YOU loops).
 *
 * Greedy decoding, same loop as the Python check: encode once, then each step runs the whole
 * decoder on the tokens so far (the export has no KV cache) and takes the arg-max token, until
 * </s> or [maxNewTokens].
 *
 * [stopAtSentenceEnd]: safety net, default off. The model was trained on one sentence per gloss;
 * when true, generation also stops after the first token that ends in '.', '?' or '!'.
 * Off = exactly the Python output. (It was needed while the prefix was missing.)
 *
 * The notebook decodes with beam search (num_beams=4). Greedy gives the same sentence on all 20
 * training glosses and the 6 held-out glosses we checked (models/t5_onnx_check.txt), and is ~4x
 * cheaper, so the app uses greedy.
 *
 * Works with both onnxruntime artifacts (same API): `onnxruntime-android` in the app,
 * `onnxruntime` (desktop JVM) in the :core unit tests.
 */
class T5Translator(
    val tokenizer: T5Tokenizer,
    encoderModel: ByteArray,
    decoderModel: ByteArray,
    threads: Int = 2,
) : AutoCloseable {

    companion object {
        const val DECODER_START = 0       // config.json decoder_start_token_id (= <pad>)
        const val MAX_NEW_TOKENS = 32
        /** Training notebook, cell 2: `prefix = "translate gloss to English: "`. */
        const val PREFIX = "translate gloss to English: "
    }

    /** Number of input tokens the prefix takes (the gloss's own tokens come after them). */
    val prefixTokens: Int = tokenizer.encode(PREFIX).size - 1

    class Result(
        val text: String,
        val inputIds: IntArray,
        val outputIds: IntArray,
        val stoppedBy: String,            // "eos", "sentence end" or "max tokens"
        val encoderMs: Double,
        val decoderMs: Double,
    ) {
        val totalMs get() = encoderMs + decoderMs
    }

    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }
    private val encoder = env.createSession(encoderModel, opts)
    private val decoder = env.createSession(decoderModel, opts)

    fun translate(
        gloss: String,
        stopAtSentenceEnd: Boolean = false,
        maxNewTokens: Int = MAX_NEW_TOKENS,
    ): Result {
        val ids = tokenizer.encode(PREFIX + gloss)
        val shape = longArrayOf(1, ids.size.toLong())
        val t0 = System.nanoTime()
        OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(ids.size) { ids[it].toLong() }), shape).use { inIds ->
        OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(ids.size) { 1L }), shape).use { mask ->
            val encOut = encoder.run(mapOf("input_ids" to inIds, "attention_mask" to mask))
            encOut.use {
                val hidden = encOut[0] as OnnxTensor
                val t1 = System.nanoTime()
                val seq = arrayListOf(DECODER_START)
                var stopped = "max tokens"
                for (step in 0 until maxNewTokens) {
                    val next = OnnxTensor.createTensor(
                        env, LongBuffer.wrap(LongArray(seq.size) { seq[it].toLong() }),
                        longArrayOf(1, seq.size.toLong()),
                    ).use { dIds ->
                        decoder.run(mapOf(
                            "decoder_input_ids" to dIds,
                            "encoder_hidden_states" to hidden,
                            "attention_mask" to mask,
                        )).use { r -> argmaxLast(r[0] as OnnxTensor) }
                    }
                    if (next == T5Tokenizer.EOS) { stopped = "eos"; break }
                    seq.add(next)
                    if (stopAtSentenceEnd && endsSentence(tokenizer.piece(next))) { stopped = "sentence end"; break }
                }
                val t2 = System.nanoTime()
                val outIds = seq.drop(1).toIntArray()
                return Result(tokenizer.decode(outIds), ids, outIds, stopped, (t1 - t0) / 1e6, (t2 - t1) / 1e6)
            }
        } }
    }

    private fun endsSentence(piece: String): Boolean {
        val p = piece.trimEnd()
        return p.endsWith('.') || p.endsWith('?') || p.endsWith('!')
    }

    /** Arg-max over the vocab for the last decoder position of logits [1, t, V]. */
    private fun argmaxLast(logits: OnnxTensor): Int {
        val shape = logits.info.shape
        val t = shape[1].toInt()
        val v = shape[2].toInt()
        val buf = logits.floatBuffer
        val off = (t - 1) * v
        var best = 0
        var bestV = Float.NEGATIVE_INFINITY
        for (i in 0 until v) {
            val x = buf.get(off + i)
            if (x > bestV) { bestV = x; best = i }
        }
        return best
    }

    override fun close() {
        decoder.close()
        encoder.close()
        opts.close()
    }
}

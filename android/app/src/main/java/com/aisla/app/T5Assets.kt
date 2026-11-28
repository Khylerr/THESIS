package com.aisla.app

import android.content.Context
import com.aisla.core.T5Tokenizer
import com.aisla.core.T5Translator

/** Loads the bundled T5 (assets from models/t5_onnx) for the T5 screen and the sentence strip. */
object T5Assets {
    class Loaded(val translator: T5Translator, val modelBytes: Long)

    /** Slow (reads ~94 MB): call on a background thread. */
    fun load(ctx: Context): Loaded {
        val a = ctx.assets
        val tok = a.open("t5_vocab.txt").bufferedReader(Charsets.UTF_8).use { T5Tokenizer.load(it) }
        val enc = a.open("encoder_int8.onnx").use { it.readBytes() }
        val dec = a.open("decoder_int8.onnx").use { it.readBytes() }
        return Loaded(T5Translator(tok, enc, dec), enc.size.toLong() + dec.size)
    }
}

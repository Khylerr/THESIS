package com.aisla.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/**
 * Kotlin T5 tokenizer + int8 ONNX greedy decoding vs Python (models/make_t5_golden.py ->
 * shared/golden/t5_golden.tsv). Needs models/t5_onnx/ (skipped if those files are missing).
 */
class T5Test {

    companion object {
        private val t5Dir = File(System.getProperty("t5.dir") ?: "../../models/t5_onnx")
        private val goldenFile = File(System.getProperty("golden.dir") ?: "../../shared/golden", "t5_golden.tsv")

        class Case(val text: String, val inIds: IntArray, val outIds: IntArray, val out: String)

        private lateinit var cases: List<Case>
        private var tok: T5Tokenizer? = null
        private var tr: T5Translator? = null

        private fun ints(s: String) = if (s.isBlank()) IntArray(0) else s.trim().split(' ').map { it.toInt() }.toIntArray()

        @BeforeClass @JvmStatic
        fun load() {
            cases = if (goldenFile.isFile) goldenFile.readLines(Charsets.UTF_8).filter { it.isNotEmpty() }.map {
                val c = it.split('\t')
                Case(c[0], ints(c[1]), ints(c[2]), c.getOrElse(3) { "" })
            } else emptyList()
            val vocab = File(t5Dir, "t5_vocab.txt")
            if (vocab.isFile) tok = vocab.bufferedReader(Charsets.UTF_8).use { T5Tokenizer.load(it) }
            val enc = File(t5Dir, "encoder_int8.onnx")
            val dec = File(t5Dir, "decoder_int8.onnx")
            if (tok != null && enc.isFile && dec.isFile) tr = T5Translator(tok!!, enc.readBytes(), dec.readBytes())
        }
    }

    @Test fun tokenizerMatchesPython() {
        val t = tok; assumeTrue("models/t5_onnx/t5_vocab.txt missing", t != null && cases.isNotEmpty())
        assertEquals(32100, t!!.size)
        for (c in cases) assertArrayEquals("encode '${c.text}'", c.inIds, t.encode(c.text))
    }

    @Test fun decodeMatchesPython() {
        val t = tok; assumeTrue(t != null && cases.isNotEmpty())
        for (c in cases) assertEquals("decode for '${c.text}'", c.out, t!!.decode(c.outIds))
    }

    @Test fun greedyOnnxMatchesPython() {
        val m = tr; assumeTrue("models/t5_onnx/*.onnx missing", m != null && cases.isNotEmpty())
        for (c in cases) {
            val r = m!!.translate(c.text, stopAtSentenceEnd = false)
            assertArrayEquals("output ids for '${c.text}'", c.outIds, r.outputIds)
            assertEquals("text for '${c.text}'", c.out, r.text)
        }
    }

    @Test fun sentenceEndRuleStopsTheThankYouLoop() {
        val m = tr; assumeTrue(m != null)
        val r = m!!.translate("THANK YOU", stopAtSentenceEnd = true)
        assertEquals("Thank you.", r.text)
        assertEquals("sentence end", r.stoppedBy)
        // and it changes nothing for a gloss that already ends cleanly
        assertEquals("Hello, how are you?", m.translate("HELLO HOW YOU").text)
    }
}

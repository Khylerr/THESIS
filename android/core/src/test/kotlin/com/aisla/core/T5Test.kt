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
        for (c in cases) assertArrayEquals("encode '${c.text}'", c.inIds, t.encode(T5Translator.PREFIX + c.text))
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

    /** The 20 training pairs of TestT5Small.ipynb (cell 1): with the notebook's prefix all must be exact. */
    @Test fun allTwentyTrainingGlossesAreExact() {
        val m = tr; assumeTrue(m != null)
        val train = listOf(
            "HELLO" to "Hello.", "HELLO HOW YOU" to "Hello, how are you?", "GOOD MORNING" to "Good morning.",
            "THANK YOU" to "Thank you.", "SEE YOU TOMORROW" to "See you tomorrow.",
            "MOTHER HAPPY" to "Mother is happy.", "FATHER TIRED TODAY" to "Father is tired today.",
            "FRIEND SAD" to "My friend is sad.", "ME FEEL GOOD" to "I feel good.",
            "SISTER EXCITED NOW" to "My sister is excited right now.", "ME WANT GO HOME" to "I want to go home.",
            "FATHER GO WORK NOW" to "Father is going to work now.",
            "MOTHER STAY HOME TODAY" to "Mother is staying home today.",
            "FRIEND GO SCHOOL TOMORROW" to "My friend will go to school tomorrow.",
            "ME GO HOSPITAL YESTERDAY" to "I went to the hospital yesterday.",
            "HELLO FRIEND HOW YOU" to "Hello my friend, how are you?",
            "MOTHER TIRED GO HOME" to "Mother is tired and going home.",
            "TODAY ME HAPPY SEE YOU" to "Today I am happy to see you.",
            "FATHER GO STORE NOW" to "Father is going to the store now.",
            "TOMORROW ME GO SCHOOL" to "Tomorrow I will go to school.",
        )
        for ((g, ref) in train) {
            assertEquals(g, ref, m!!.translate(g).text)
            assertEquals(g, ref, m.translate(g, stopAtSentenceEnd = true).text)  // the safety net changes nothing
        }
        assertEquals(5, m!!.prefixTokens)
    }

    /** The sign -> word stand-in (SignGloss): each example gloss gives the sentence JP will demo. */
    @Test fun signGlossExamplesTranslate() {
        val m = tr; assumeTrue(m != null)
        val expected = mapOf(
            "HELLO" to "Hello.",
            "HELLO HOW YOU" to "Hello, how are you?",
            "ME HAPPY" to "I am happy.",
            "YOU HAPPY" to "You are happy.",
            "ME GO HOME" to "I am going home.",
            "ME HAPPY GO HOME" to "I am happy and going home.",
        )
        for ((signs, gloss) in SignGloss.EXAMPLES) {
            assertEquals(gloss, signs.joinToString(" ") { SignGloss.word(it)!! })
            assertEquals(gloss, expected[gloss], m!!.translate(gloss).text)
        }
    }

    /**
     * The notebook's held-out glosses (cell 8). The v2 model (trained on models/t5_data, where these
     * 5 are in the TEST file, never trained on) gets all of them; the notebook's model got 3/5.
     */
    @Test fun notebookHeldOutGlossesAreExact() {
        val m = tr; assumeTrue(m != null)
        val held = listOf(
            "HELLO MOTHER HOW YOU" to "Hello mother, how are you?",
            "FATHER HAPPY TODAY" to "Father is happy today.",
            "SISTER WANT GO HOME" to "My sister wants to go home.",
            "GOOD MORNING FRIEND" to "Good morning my friend.",
            "TOMORROW ME GO HOSPITAL" to "Tomorrow I will go to the hospital.",
        )
        for ((g, ref) in held) assertEquals(g, ref, m!!.translate(g).text)
    }
}

package com.aisla.core

import java.io.BufferedReader
import java.text.Normalizer as JNormalizer

/**
 * The T5 SentencePiece (Unigram) tokenizer, ported from the HuggingFace `tokenizer.json` of the
 * team's FSL gloss->text model so the phone tokenizes exactly like Python.
 *
 * Input pipeline (same order as tokenizer.json):
 *   1. normalizer "Precompiled" -> NFKC here (identical for the ASCII glosses; see note below)
 *   2. WhitespaceSplit, then Metaspace(prepend "always"): every word becomes "▁word"
 *   3. Unigram Viterbi: best-scoring split of each word into vocab pieces; a character no piece
 *      covers becomes <unk> (score = lowest vocab score - 10, consecutive unks fused), like HF
 *   4. append </s>
 * Decoding: drop special ids (<pad>, </s>, <unk>, <extra_id_*>), join pieces, "▁" -> " ",
 * remove the leading space, then HF's clean_up_tokenization_spaces (" ." -> "." etc.).
 *
 * Vocab file = models/t5_onnx/t5_vocab.txt, one line per id: "<piece>\t<score>"
 * (written by models/make_t5_golden.py). Checked against Python by T5Test (shared/golden/t5_golden.tsv).
 *
 * Note: SentencePiece's precompiled charsmap is NFKC plus a few extra rules (e.g. some
 * control/space characters). Glosses are plain upper-case ASCII, where both are the identity.
 */
class T5Tokenizer(private val pieces: List<String>, private val scores: FloatArray) {

    companion object {
        const val PAD = 0
        const val EOS = 1
        const val UNK = 2
        private const val SPACE = '▁'
        private const val UNK_PENALTY = 10f

        fun load(reader: BufferedReader): T5Tokenizer {
            val p = ArrayList<String>(32200)
            val s = ArrayList<Float>(32200)
            reader.forEachLine { line ->
                if (line.isEmpty()) return@forEachLine
                val tab = line.lastIndexOf('\t')
                require(tab > 0) { "bad vocab line ${p.size}: '$line'" }
                p.add(line.substring(0, tab))
                s.add(line.substring(tab + 1).toFloat())
            }
            return T5Tokenizer(p, s.toFloatArray())
        }
    }

    val size get() = pieces.size
    private val ids = HashMap<String, Int>(pieces.size * 2).also { m ->
        // Specials (<pad>, </s>, <unk>) and <extra_id_N> are never produced by the Unigram model.
        pieces.forEachIndexed { i, piece -> if (i > UNK && !isExtra(piece)) m.putIfAbsent(piece, i) }
    }
    private val maxPieceLen = ids.keys.maxOf { it.length }
    private val unkScore = scores.filterIndexed { i, _ -> i > UNK }.min() - UNK_PENALTY

    private fun isExtra(piece: String) = piece.startsWith("<extra_id_") && piece.endsWith(">")
    private fun isSpecial(id: Int) = id <= UNK || id >= pieces.size || isExtra(pieces[id])

    /** Token ids for one input, ending with </s> (like `tokenizer(text).input_ids` in Python). */
    fun encode(text: String): IntArray {
        val norm = JNormalizer.normalize(text, JNormalizer.Form.NFKC)
        val out = ArrayList<Int>()
        for (word in norm.split(Regex("\\s+"))) {
            if (word.isEmpty()) continue
            viterbi(SPACE + word, out)
        }
        out.add(EOS)
        return out.toIntArray()
    }

    /** Best split of one "▁word" (HF unigram lattice, max total score). Index = UTF-16 offset. */
    private fun viterbi(w: String, out: MutableList<Int>) {
        val n = w.length
        val best = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val from = IntArray(n + 1) { -1 }
        val tokId = IntArray(n + 1) { -1 }
        best[0] = 0f
        for (start in 0 until n) {
            if (best[start] == Float.NEGATIVE_INFINITY) continue
            // never split a surrogate pair
            if (start > 0 && Character.isLowSurrogate(w[start]) && Character.isHighSurrogate(w[start - 1])) continue
            val oneChar = Character.charCount(w.codePointAt(start))
            var coveredOneChar = false
            val maxEnd = minOf(n, start + maxPieceLen)
            for (end in start + 1..maxEnd) {
                val id = ids[w.substring(start, end)] ?: continue
                if (end - start == oneChar) coveredOneChar = true
                val sc = best[start] + scores[id]
                if (sc > best[end]) { best[end] = sc; from[end] = start; tokId[end] = id }
            }
            if (!coveredOneChar) {
                val end = start + oneChar
                val sc = best[start] + unkScore
                if (sc > best[end]) { best[end] = sc; from[end] = start; tokId[end] = UNK }
            }
        }
        val rev = ArrayList<Int>()
        var pos = n
        while (pos > 0) { rev.add(tokId[pos]); pos = from[pos] }
        var prevUnk = false
        for (id in rev.asReversed()) {
            if (id == UNK && prevUnk) continue      // fuse_unk
            out.add(id)
            prevUnk = id == UNK
        }
    }

    /** Text for generated ids (like `tokenizer.decode(ids, skip_special_tokens=True)`). */
    fun decode(ids: IntArray): String {
        val sb = StringBuilder()
        for (id in ids) if (!isSpecial(id)) sb.append(pieces[id])
        var s = sb.toString().replace(SPACE, ' ')
        if (s.startsWith(' ')) s = s.substring(1)
        return cleanUp(s)
    }

    /** HF `clean_up_tokenization` (tokenizer_config.json: clean_up_tokenization_spaces = true). */
    private fun cleanUp(s: String): String = s
        .replace(" .", ".").replace(" ?", "?").replace(" !", "!").replace(" ,", ",")
        .replace(" ' ", "'").replace(" n't", "n't").replace(" 'm", "'m")
        .replace(" 's", "'s").replace(" 've", "'ve").replace(" 're", "'re")

    fun piece(id: Int): String = pieces.getOrElse(id) { "?" }
}

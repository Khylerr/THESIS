package com.aisla.core

/**
 * Stand-in mapping from the sign models' classes to gloss words, so the whole chain
 * (sign -> gloss -> T5 sentence) can be shown before the sign models cover the real vocabulary.
 * Chosen by JP on 2026-11-28 so the 7 signs make real sentences, e.g.
 *   i-love-you, B, U  -> HELLO HOW YOU    -> "Hello, how are you?"
 *   E, R, F, L        -> ME HAPPY GO HOME -> "I am happy and going home."
 * Every word must be one the T5 knows (T5Activity.VOCAB, checked by SentenceStripTest).
 * When real sign models arrive, replace this table (or make a class's word its own label).
 */
object SignGloss {
    val MAP: Map<String, String> = linkedMapOf(
        "i-love-you" to "HELLO",
        "U" to "YOU",
        "E" to "ME",
        "B" to "HOW",
        "R" to "HAPPY",
        "F" to "GO",
        "L" to "HOME",
        // 2026-12-02b (12-sign set): a real sign whose words the T5 knows ("THANK YOU" -> "Thank you.")
        "Thank-you" to "THANK YOU",
    )

    /**
     * Classes that deliberately have NO gloss word (2026-12-02): the letters I and J were added
     * only to show that the IMU is needed (J = I's handshape plus a traced movement), they are not
     * vocabulary. The screen shows the letter itself and does not add it to the sentence.
     * The 12-sign set (2026-12-02b) adds the letter Ñ (enye), treated the same way.
     */
    val NO_WORD: Set<String> = setOf("I", "J", "Ñ")

    /**
     * Real signs whose word the T5 sentence model does not know (not in T5Activity.VOCAB, 2026-12-02b):
     * shown by name, not added to the sentence, until the T5 is retrained with the word.
     */
    val NOT_IN_T5: Set<String> = setOf("Sorry")

    /** Gloss word for a sign model class, or null if the class has no word. */
    fun word(signClass: String): String? = MAP[signClass]

    /** Example sentences to sign with this mapping (signs -> gloss), for the screen and the tests. */
    val EXAMPLES: List<Pair<List<String>, String>> = listOf(
        listOf("i-love-you") to "HELLO",
        listOf("i-love-you", "B", "U") to "HELLO HOW YOU",
        listOf("E", "R") to "ME HAPPY",
        listOf("U", "R") to "YOU HAPPY",
        listOf("E", "F", "L") to "ME GO HOME",
        listOf("E", "R", "F", "L") to "ME HAPPY GO HOME",
    )
}

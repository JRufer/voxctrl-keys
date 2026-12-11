package ai.voxctrl.keys.core

/**
 * The last checks on a transcript the phone's own model produced, ported
 * from the VoxCtrl desktop app so a model on the phone behaves as the same
 * model does on the desktop. A VoxCtrl server applies these itself, so they
 * run only on local transcripts.
 *
 * - [collapseRepetitionLoops]: `collapse_repetition_loops` in
 *   crates/voxctrl-text/src/lib.rs, with the same thresholds and tests.
 * - [isSilenceHallucination]: `is_silence_hallucination` in
 *   crates/voxctrl-inference/src/postprocess.rs.
 */
object TranscriptGuard {
    /** One word said this many times in a row is treated as a decoder loop. */
    const val LOOP_MIN_WORD_REPEATS = 5

    /** A phrase of two to [LOOP_MAX_PHRASE_WORDS] words said this many times in a row is a loop. */
    const val LOOP_MIN_PHRASE_REPEATS = 4

    /** The longest phrase looked for. */
    const val LOOP_MAX_PHRASE_WORDS = 6

    /** The transcript as it should be typed: loops collapsed, a silence hallucination dropped, trimmed. */
    fun clean(text: String): String {
        val collapsed = collapseRepetitionLoops(text.trim())
        return if (isSilenceHallucination(collapsed)) "" else collapsed
    }

    /** "Thank you." from a recording of silence: what speech models say when nobody spoke. */
    fun isSilenceHallucination(text: String): Boolean {
        val cleaned = text.trim().trimEnd { it.code < 128 && !it.isLetterOrDigit() && !it.isWhitespace() }
            .trim().lowercase()
        return cleaned == "thank you" || cleaned == "thanks for watching" || cleaned == "thank you for watching"
    }

    /** Case and the punctuation around a word are ignored; a token of only punctuation compares as itself. */
    private fun key(word: String): String {
        val core = word.trim { !it.isLetterOrDigit() }
        return if (core.isEmpty()) word else core.lowercase()
    }

    /** The shortest phrase starting at [at] that repeats often enough to be a loop: (length, repeats). */
    private fun loopAt(keys: List<String>, at: Int): Pair<Int, Int>? {
        for (len in 1..LOOP_MAX_PHRASE_WORDS) {
            if (at + len > keys.size) break
            val phrase = keys.subList(at, at + len)
            var repeats = 1
            while (at + (repeats + 1) * len <= keys.size &&
                keys.subList(at + repeats * len, at + (repeats + 1) * len) == phrase
            ) {
                repeats++
            }
            val needed = if (len == 1) LOOP_MIN_WORD_REPEATS else LOOP_MIN_PHRASE_REPEATS
            if (repeats >= needed) return len to repeats
        }
        return null
    }

    private fun words(text: String) = text.split(Regex("\\s+")).filter { it.isNotEmpty() }

    fun hasRepetitionLoop(text: String): Boolean {
        val keys = words(text).map(::key)
        return keys.indices.any { loopAt(keys, it) != null }
    }

    /**
     * Each run of one word five or more times, or of a phrase of up to six
     * words four or more times, becomes one copy of it: the last copy, which
     * carries the punctuation that ends the run. A transcript without a loop
     * is returned exactly as it was.
     */
    fun collapseRepetitionLoops(text: String): String {
        val words = words(text)
        val keys = words.map(::key)
        val kept = ArrayList<String>(words.size)
        var changed = false
        var at = 0
        while (at < words.size) {
            val loop = loopAt(keys, at)
            if (loop != null) {
                val (len, repeats) = loop
                val last = at + (repeats - 1) * len
                kept.addAll(words.subList(last, last + len))
                at += repeats * len
                changed = true
            } else {
                kept.add(words[at])
                at++
            }
        }
        return if (changed) kept.joinToString(" ") else text
    }
}

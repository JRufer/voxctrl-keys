package ai.voxctrl.keys.core

/**
 * Turns the answers to a dictation's live clips into the text shown while the
 * user is still speaking.
 *
 * Each clip is the whole recording so far, so each answer is a fresh guess at
 * everything said. Shown as they come, the words already on screen keep
 * changing, and one bad answer (a clip the server misheard, or a stock phrase
 * a model invents for silence) wipes out a good one. This keeps the words two
 * answers in a row agree on, in order from the start ("local agreement"), and
 * lets only the words after them change. The final transcript replaces all of
 * it when the user stops.
 *
 * One instance per dictation.
 */
class LiveTranscript {
    /** Words two answers in a row agreed on. They are not taken back. */
    private val settled = ArrayList<String>()

    /** The words of the last answer after [settled]. */
    private var pending: List<String> = emptyList()

    /** Answers in a row that could not be lined up with [settled]. */
    private var misses = 0

    /** What is on screen now. */
    val text: String get() = (settled + pending).joinToString(" ")

    /**
     * Takes the answer to a live clip and returns the text to show, or null
     * when the answer is not worth showing and the screen should stay as it is.
     */
    fun update(answer: String): String? {
        val words = clean(answer) ?: return null
        var tail = after(words)
        if (tail == null) {
            // An answer that shares nothing with the settled words is most
            // likely a misheard clip, so it is skipped. A second one in a row
            // means the settled words were the mistake: start again from it.
            if (++misses < 2) return null
            settled.clear()
            pending = emptyList()
            tail = words
        }
        misses = 0
        val agreed = commonPrefix(pending, tail)
        settled.addAll(tail.subList(0, agreed))
        pending = tail.subList(agreed, tail.size)
        return text
    }

    /**
     * The words of [words] that come after the settled ones, or null when the
     * answer cannot be lined up with them. Usually the answer starts with
     * them; when it differs early on (a word dropped, misheard or split), the
     * answer is followed from the last place it matches the last settled
     * words.
     */
    private fun after(words: List<String>): List<String>? {
        val n = settled.size
        if (n == 0) return words
        if (words.size >= n && (0 until n).all { key(words[it]) == key(settled[it]) }) {
            // The same words; take the newest spelling and punctuation, which
            // see more of the sentence.
            for (i in 0 until n) settled[i] = words[i]
            return words.subList(n, words.size)
        }
        for (size in minOf(2, n) downTo 1) {
            val anchor = settled.takeLast(size).map(::key)
            for (end in words.size downTo size) {
                val start = end - size
                if (anchor.indices.all { key(words[start + it]) == anchor[it] }) {
                    return words.subList(end, words.size)
                }
            }
        }
        return null
    }

    private fun commonPrefix(a: List<String>, b: List<String>): Int {
        var i = 0
        while (i < a.size && i < b.size && key(a[i]) == key(b[i])) i++
        return i
    }

    companion object {
        /** Sound tags some engines write for what is not speech: [BLANK_AUDIO], (music), *coughs*. */
        private val TAGS = Regex("""\[[^\]]*]|\([^)]*\)|\*[^*]*\*|♪+""")

        /**
         * Whole answers that models are known to give for silence, breathing
         * or noise. A live clip that comes back as exactly one of these is
         * ignored: if the user really said it, the final transcript has it.
         */
        private val STOCK = setOf(
            "you", "thank you", "thanks", "thank you so much", "thanks for watching",
            "thank you for watching", "thank you very much", "bye", "okay", "so",
            "subtitles by the amaraorg community",
        )

        /** A word as compared: lower case, letters and digits only. */
        fun key(word: String): String = word.lowercase().filter { it.isLetterOrDigit() }

        /** The words of [answer] with tags removed, or null when nothing worth showing is left. */
        fun clean(answer: String): List<String>? {
            val words = answer.replace(TAGS, " ").split(Regex("\\s+")).filter { key(it).isNotEmpty() }
            if (words.isEmpty()) return null
            if (words.joinToString(" ") { key(it) } in STOCK) return null
            return words
        }
    }
}

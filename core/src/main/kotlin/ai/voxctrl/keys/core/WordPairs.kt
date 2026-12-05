package ai.voxctrl.keys.core

import java.io.BufferedReader
import kotlin.math.pow

/**
 * Which words tend to follow which: the typing keyboard's sense of context.
 * Read once from the bundled list (`bigrams_en.txt`, one
 * `first<TAB>second<TAB>cost` per line, where cost is -10 × log10 of the
 * chance of the second word after the first; see scripts/build-bigrams.py).
 *
 * It lets a swipe that could be "food" or "good" come out as "good" after
 * "very" and as "food" after "fast", and it fills the suggestions strip with
 * likely next words. Like [WordList] it is read-only: nothing typed is added
 * to it or remembered.
 */
class WordPairs private constructor(
    private val words: WordList,
    /** Each word's index in [words], by its spelling in lower case. */
    private val index: Map<String, Int>,
    /**
     * Every pair as one number, sorted: the first word's index in [words]
     * (16 bits), the second's (16 bits) and the cost (8 bits).
     */
    private val pairs: LongArray,
) {
    /**
     * For each word, how much of a following word's general commonness is
     * left for words the list does not pair with it (Katz back-off): the
     * chance not taken by its listed pairs, over the commonness of the words
     * not listed. Small after "the", whose pairs cover most of what follows
     * it, so an unlisted word after "the" is unlikely; 1 for a word with no
     * pairs, which says nothing.
     */
    private val leftOver = FloatArray(words.size) { 1f }.also { left ->
        var i = 0
        while (i < pairs.size) {
            val first = first(pairs[i])
            var taken = 0.0
            var common = 0.0
            while (i < pairs.size && first(pairs[i]) == first) {
                taken += chanceOf(pairs[i])
                common += commonness(words.entries[second(pairs[i])])
                i++
            }
            left[first] = ((1 - taken) / (1 - common)).coerceIn(MIN_LEFT_OVER, 1.0).toFloat()
        }
    }

    val size get() = pairs.size

    /** The entry for [word] exactly as it is spelled (apostrophes count, case does not), or null. */
    fun entry(word: String): WordList.Entry? = index[word.lowercase()]?.let { words.entries[it] }

    /**
     * How likely [next] is to be the next word after [previous] (null at the
     * start of a sentence or when unknown), between 0 and 1: the pair's own
     * chance when the list has it, otherwise the word's general commonness,
     * scaled down by how much the listed pairs already account for.
     */
    fun chance(previous: WordList.Entry?, next: WordList.Entry): Double {
        val alone = commonness(next)
        if (previous == null) return alone
        val a = index[previous.word.lowercase()] ?: return alone
        val b = index[next.word.lowercase()] ?: return alone
        val at = lowerBound(pack(a, b, 0))
        if (at < pairs.size && pairs[at] ushr 8 == pack(a, b, 0) ushr 8) return chanceOf(pairs[at])
        return leftOver[a] * alone
    }

    /** Up to [limit] of the likeliest words after [previous], likeliest first. */
    fun following(previous: WordList.Entry, limit: Int): List<WordList.Entry> {
        val first = index[previous.word.lowercase()] ?: return emptyList()
        val from = lowerBound(pack(first, 0, 0))
        val to = lowerBound(pack(first + 1, 0, 0))
        // Cheapest first; among equals, the more common word (lower index) first.
        return (from until to)
            .sortedWith(compareBy<Int> { pairs[it] and 0xff }.thenBy { pairs[it] })
            .take(limit)
            .map { words.entries[second(pairs[it])] }
    }

    private fun lowerBound(value: Long): Int {
        var lo = 0
        var hi = pairs.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (pairs[mid] < value) lo = mid + 1 else hi = mid
        }
        return lo
    }

    companion object {
        /** However fully a word's pairs seem to cover what follows it, unlisted words keep this much of their chance. */
        const val MIN_LEFT_OVER = 0.05

        /** A word's chance of being any one word of running text, from its Zipf frequency (per billion words). */
        fun commonness(entry: WordList.Entry): Double = 10.0.pow(entry.zipf - 9.0)

        /** The last word of [before], the text ahead of the cursor, if it ends in one: the context for the next word. */
        fun previousWord(before: CharSequence?): String? {
            if (before.isNullOrEmpty()) return null
            var end = before.length
            while (end > 0 && before[end - 1] == ' ') end--
            var start = end
            while (start > 0 && (before[start - 1].isLetter() || before[start - 1] == '\'' || before[start - 1] == '’')) start--
            if (start == end) return null // ends in punctuation, a digit or a new line: a fresh start
            return before.substring(start, end).replace('’', '\'')
        }

        private fun pack(first: Int, second: Int, cost: Int): Long =
            (first.toLong() shl 24) or (second.toLong() shl 8) or cost.toLong()

        private fun first(packed: Long): Int = (packed ushr 24).toInt()

        private fun second(packed: Long): Int = ((packed ushr 8) and 0xffff).toInt()

        private fun chanceOf(packed: Long): Double = 10.0.pow(-(packed and 0xff).toDouble() / 10.0)

        fun read(reader: BufferedReader, words: WordList): WordPairs {
            require(words.size <= 0xffff) { "word indexes must fit in 16 bits" }
            val index = HashMap<String, Int>(words.size * 2)
            words.entries.forEachIndexed { i, entry -> index.putIfAbsent(entry.word.lowercase(), i) }
            var pairs = LongArray(160_000)
            var count = 0
            reader.forEachLine { line ->
                val parts = line.split('\t')
                if (parts.size != 3) return@forEachLine
                val a = index[parts[0].lowercase()] ?: return@forEachLine
                val b = index[parts[1].lowercase()] ?: return@forEachLine
                val cost = parts[2].trim().toIntOrNull()?.takeIf { it in 0..255 } ?: return@forEachLine
                if (count == pairs.size) pairs = pairs.copyOf(count * 2)
                pairs[count++] = pack(a, b, cost)
            }
            pairs = pairs.copyOf(count)
            pairs.sort()
            return WordPairs(words, index, pairs)
        }
    }
}

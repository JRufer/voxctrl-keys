package ai.voxctrl.keys.core

import java.io.BufferedReader

/**
 * Common misspellings and the words they are meant to be ("recieve" is
 * "receive"), so a swipe drawn through a misspelling's letters still types
 * the right word ([SwipeDecoder]). Read once from the bundled list
 * (`misspellings_en.txt`, one `misspelling<TAB>word` per line; see
 * scripts/build-misspellings.py). Nothing is ever added to it.
 */
class Misspellings(entries: List<Misspelling>) {
    data class Misspelling(
        /** The misspelling's letters, lower case: "recieve". */
        val letters: String,
        /** The word it is meant to be. */
        val entry: WordList.Entry,
    )

    private val byFirstAndLast: Map<Pair<Char, Char>, List<Misspelling>> =
        entries.filter { it.letters.isNotEmpty() }.groupBy { it.letters.first() to it.letters.last() }

    val size = entries.size

    /** Misspellings that start with [first] and end with [last]. */
    fun startingAndEnding(first: Char, last: Char): List<Misspelling> = byFirstAndLast[first to last].orEmpty()

    companion object {
        /** Reads the list; a line whose word is not in [words] is skipped. */
        fun read(reader: BufferedReader, words: WordList): Misspellings {
            val entries = ArrayList<Misspelling>(45_000)
            reader.forEachLine { line ->
                val tab = line.indexOf('\t')
                if (tab <= 0) return@forEachLine
                val letters = line.substring(0, tab).lowercase().filter { it in 'a'..'z' }
                val entry = words.find(line.substring(tab + 1).trim()) ?: return@forEachLine
                if (letters.isNotEmpty() && letters != entry.letters) entries += Misspelling(letters, entry)
            }
            return Misspellings(entries)
        }
    }
}

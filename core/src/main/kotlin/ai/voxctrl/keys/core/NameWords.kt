package ai.voxctrl.keys.core

import java.io.BufferedReader

/** The ordinary words [NameFixer] never takes for a misheard name, from the typing keyboard's list (`words_en.txt`). */
object NameWords {
    /** Zipf×10 as in the list: about the 20,000 most common words. */
    private const val LEAST = 31

    fun read(reader: BufferedReader): Set<String> = reader.useLines { lines ->
        lines.map { it.split('\t') }
            .filter { it.size == 2 && (it[1].trim().toIntOrNull() ?: 0) >= LEAST }
            .mapTo(HashSet()) { (word, _) -> word.lowercase().filter { it.isLetterOrDigit() } }
    }
}

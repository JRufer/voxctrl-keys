package ai.voxctrl.keys.core

/**
 * The likeliest ways to misspell a word by one slip, for [SwipeDecoder]:
 * two neighbouring letters the wrong way round ("thier"), one letter left
 * out ("probaly"), or one vowel written as another ("seperate"). The first
 * and last letters are never changed: they are where a swipe starts and
 * ends, the surest points of it, and people rarely get them wrong.
 */
object SpellingVariants {
    private const val VOWELS = "aeiou"

    /** The one-slip misspellings of [letters] (lower case a to z), without repeats and without [letters] itself. */
    fun of(letters: String): Set<String> {
        val n = letters.length
        val out = LinkedHashSet<String>()
        if (n < 3) return out
        val chars = letters.toCharArray()
        // Swapped: two neighbouring inner letters.
        for (i in 1 until n - 2) {
            if (chars[i] == chars[i + 1]) continue
            val swapped = chars.copyOf()
            swapped[i] = chars[i + 1]
            swapped[i + 1] = chars[i]
            out += String(swapped)
        }
        // Left out: one inner letter.
        for (i in 1 until n - 1) out += letters.removeRange(i, i + 1)
        // Wrong vowel: one inner vowel.
        for (i in 1 until n - 1) {
            if (chars[i] !in VOWELS) continue
            for (v in VOWELS) {
                if (v == chars[i]) continue
                val changed = chars.copyOf()
                changed[i] = v
                out += String(changed)
            }
        }
        out -= letters
        return out
    }
}

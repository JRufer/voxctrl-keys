package ai.voxctrl.keys.core

/**
 * Word error rate: how far a transcript is from what was actually said, as
 * the fewest word substitutions, deletions and insertions that turn one into
 * the other, over the number of words said. The standard measure for speech
 * recognition, and the one transcribe.cpp's catalog publishes.
 *
 * Both sides are normalised first, so punctuation, case and the model's
 * choice of "it's" over "it is" style quirks in spacing do not count as
 * errors: lower case, apostrophes kept inside words, every other character
 * that is not a letter or digit a space.
 */
data class WordErrorRate(
    val referenceWords: Int,
    val substitutions: Int,
    val deletions: Int,
    val insertions: Int,
    /** What went wrong, in order: "country→county", "-not" (missed), "+the" (added). */
    val mistakes: List<String>,
) {
    val errors: Int get() = substitutions + deletions + insertions

    /** In percent. Can pass 100 when the transcript adds many words. 0 for an empty reference with no words added. */
    val percent: Double
        get() = when {
            referenceWords > 0 -> errors * 100.0 / referenceWords
            errors == 0 -> 0.0
            else -> 100.0
        }

    companion object {
        fun normalise(text: String): List<String> {
            val out = StringBuilder(text.length)
            val lower = text.lowercase()
            for ((i, c) in lower.withIndex()) {
                val inWord = c == '\'' || c == '’'
                val keep = c.isLetterOrDigit() ||
                    (inWord && i > 0 && lower[i - 1].isLetterOrDigit() && i + 1 < lower.length && lower[i + 1].isLetterOrDigit())
                out.append(if (keep) (if (c == '’') '\'' else c) else ' ')
            }
            return out.split(' ').filter { it.isNotEmpty() }
        }

        fun of(reference: String, hypothesis: String): WordErrorRate {
            val ref = normalise(reference)
            val hyp = normalise(hypothesis)
            // Edit distance over words, keeping the table to walk back through it.
            val d = Array(ref.size + 1) { IntArray(hyp.size + 1) }
            for (i in 0..ref.size) d[i][0] = i
            for (j in 0..hyp.size) d[0][j] = j
            for (i in 1..ref.size) {
                for (j in 1..hyp.size) {
                    val same = if (ref[i - 1] == hyp[j - 1]) 0 else 1
                    d[i][j] = minOf(d[i - 1][j - 1] + same, d[i - 1][j] + 1, d[i][j - 1] + 1)
                }
            }
            var i = ref.size
            var j = hyp.size
            var sub = 0
            var del = 0
            var ins = 0
            val mistakes = ArrayList<String>()
            while (i > 0 || j > 0) {
                when {
                    i > 0 && j > 0 && d[i][j] == d[i - 1][j - 1] && ref[i - 1] == hyp[j - 1] -> {
                        i--; j--
                    }
                    i > 0 && j > 0 && d[i][j] == d[i - 1][j - 1] + 1 -> {
                        sub++; mistakes.add("${ref[i - 1]}→${hyp[j - 1]}"); i--; j--
                    }
                    i > 0 && d[i][j] == d[i - 1][j] + 1 -> {
                        del++; mistakes.add("-${ref[i - 1]}"); i--
                    }
                    else -> {
                        ins++; mistakes.add("+${hyp[j - 1]}"); j--
                    }
                }
            }
            return WordErrorRate(ref.size, sub, del, ins, mistakes.reversed())
        }
    }
}

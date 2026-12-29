package ai.voxctrl.keys.core

/**
 * Names and jargon on a transcript the phone's own model made: the models take
 * no hint of what to listen for, so words close to one of the user's are put
 * right afterwards, as the desktop app does (`correct_custom_vocabulary` in
 * crates/voxctrl-text). More careful than the desktop's: a word that is an
 * ordinary English word is never taken for a misheard name, so "reason" is
 * safe from "Jason". See docs/on-device.md.
 */
object NameFixer {
    private class Token(val range: IntRange, val key: String)

    private class Name(val written: String) {
        val keys = tokens(written).map { it.key }
        val joined = keys.joinToString("")
    }

    private val WORD = Regex("[\\p{L}\\p{N}]+(?:['’][\\p{L}\\p{N}]+)*")

    private fun tokens(text: String) =
        WORD.findAll(text).map { found -> Token(found.range, found.value.lowercase().filter { it.isLetterOrDigit() }) }.toList()

    /**
     * [text] with the [names] in it spelled as the user spells them.
     * [common] says whether a lower-case word, without apostrophes, is an ordinary one.
     */
    fun fix(text: String, names: List<String>, common: (String) -> Boolean): String {
        val wanted = names.map(::Name).filter { it.joined.isNotEmpty() }.sortedByDescending { it.joined.length }
        val words = tokens(text)
        if (wanted.isEmpty() || words.isEmpty()) return text
        // Mostly unknown words: another language, where "ordinary" can't be told. Only sure matches then.
        val ordinary = words.count { common(it.key) }
        val guess = words.size - ordinary <= ordinary + 1

        val out = StringBuilder()
        var copied = 0
        var at = 0
        while (at < words.size) {
            val match = wanted.firstNotNullOfOrNull { same(text, words, at, it, common) }
                ?: if (guess) closest(text, words, at, wanted, common) else null
            if (match == null) {
                at++
                continue
            }
            val (name, count, possessive) = match
            val last = words[at + count - 1].range.last
            out.append(text, copied, words[at].range.first).append(name.written)
            if (possessive) out.append(text, last - 1, last + 1)
            copied = last + 1
            // "Smith Co." written with the full stop that is already there.
            val ending = name.written.takeLastWhile { !it.isLetterOrDigit() }
            if (!possessive && ending.isNotEmpty() && text.startsWith(ending, copied)) copied += ending.length
            at += count
        }
        return if (copied == 0) text else out.append(text, copied, text.length).toString()
    }

    /** The name, how many words of the text it stands for, and whether the last of them ends in 's. */
    private data class Match(val name: Name, val count: Int, val possessive: Boolean)

    private fun possessive(text: String, token: Token): Boolean {
        val end = token.range.last
        return token.key.length > 1 && text[end].lowercaseChar() == 's' && text[end - 1] in "'’"
    }

    /** The key of [token], without its 's when [bare]. */
    private fun key(token: Token, bare: Boolean) = if (bare) token.key.dropLast(1) else token.key

    /** Only spaces or a hyphen, on one line, between the [count] words from [at]. */
    private fun together(text: String, words: List<Token>, at: Int, count: Int): Boolean =
        at + count <= words.size && (at until at + count - 1).all { i ->
            (words[i].range.last + 1 until words[i + 1].range.first).all { (text[it].isWhitespace() && text[it] !in "\r\n") || text[it] == '-' }
        }

    /** The same letters as [name], however they are split into words: "tail scale" is Tailscale. */
    private fun same(text: String, words: List<Token>, at: Int, name: Name, common: (String) -> Boolean): Match? {
        var joined = ""
        var count = 0
        while (at + count < words.size && joined.length < name.joined.length) {
            val token = words[at + count++]
            if (!together(text, words, at, count)) return null
            for (bare in if (possessive(text, token)) listOf(false, true) else listOf(false)) {
                if (joined + key(token, bare) != name.joined) continue
                // A name that is also a word ("Will"): the model's own capitals say which it was.
                // Nor is every "c" in the text "C++".
                if (count == 1 && (name.joined.length == 1 || common(name.joined))) return null
                return Match(name, count, bare)
            }
            joined += token.key
            if (!name.joined.startsWith(joined)) return null
        }
        return null
    }

    /** The name whose every word is within a slip or two of the words from [at]. */
    private fun closest(text: String, words: List<Token>, at: Int, names: List<Name>, common: (String) -> Boolean): Match? {
        var best: Match? = null
        var fewest = Int.MAX_VALUE
        for (name in names) {
            val count = name.keys.size
            if (!together(text, words, at, count)) continue
            val bare = possessive(text, words[at + count - 1])
            val said = List(count) { key(words[at + it], bare && it == count - 1) }
            // A rare word of the name heard right vouches for the others.
            val vouched = said.indices.any { said[it] == name.keys[it] && !common(said[it]) }
            var slips = 0
            val fits = said.indices.all { i ->
                val allowed = allowed(name.keys[i])
                val distance = if (said[i] == name.keys[i]) 0 else distance(said[i], name.keys[i], allowed)
                slips += distance
                distance == 0 || (distance <= allowed && (vouched || !common(said[i])))
            }
            // The first in the list wins a tie: names are longest first.
            if (fits && slips in 1 until fewest) {
                best = Match(name, count, bare)
                fewest = slips
            }
        }
        return best
    }

    /** The slips forgiven in a word of a name, the desktop's figures. */
    private fun allowed(word: String) = when (word.length) {
        in 0..3 -> 0
        4 -> 1
        else -> 2
    }

    /** Edit distance, or [max] + 1 once it is known to be more than [max]. */
    private fun distance(a: String, b: String, max: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > max) return max + 1
        var before = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val row = IntArray(b.length + 1)
            row[0] = i + 1
            for (j in b.indices) {
                row[j + 1] = minOf(before[j] + if (a[i] == b[j]) 0 else 1, before[j + 1] + 1, row[j] + 1)
            }
            if (row.min() > max) return max + 1
            before = row
        }
        return before[b.length]
    }
}

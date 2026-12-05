package ai.voxctrl.keys.core

/**
 * Turning an agent's reply into something worth saying aloud: markdown, code
 * and links are for the screen, and speech starts with the first whole
 * sentence instead of waiting for the last. The same rules as
 * `crates/voxctrl-agent/src/speech.rs` in the VoxCtrl repository.
 */
object Speakable {
    private const val FENCE = "```"
    private const val CODE_NOTE = "There is code on screen."

    /** [text] as it should be spoken. What is left out is still on screen. */
    fun of(text: String): String {
        val out = StringBuilder()
        var inCode = false
        for (raw in text.lines()) {
            val trimmed = raw.trim()
            if (trimmed.startsWith(FENCE) || trimmed.startsWith("~~~")) {
                if (!inCode) out.append(' ').append(CODE_NOTE).append(' ')
                inCode = !inCode
                continue
            }
            // A table's rows and rules read as noise.
            // A table row, or an agent's attachment line (`MEDIA:<path>`, such as Hermes's own speech).
            if (inCode || (trimmed.length > 1 && trimmed.startsWith("|") && trimmed.endsWith("|")) ||
                trimmed.startsWith("MEDIA:")
            ) {
                continue
            }
            var line = trimmed.trimStart('#', '>', ' ')
            for (marker in listOf("- ", "* ", "+ ")) {
                if (line.startsWith(marker)) {
                    line = line.substring(marker.length)
                    break
                }
            }
            out.append(inline(line)).append(' ')
        }
        return out.toString().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** One line without emphasis marks, `[words](link)` as its words, a bare link as "a link". */
    private fun inline(line: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < line.length) {
            val rest = line.substring(i)
            if (rest.startsWith("[")) {
                val close = rest.indexOf("](")
                val end = if (close > 0) rest.indexOf(')', close) else -1
                if (close > 0 && end > 0 && !rest.substring(1, close).contains('[')) {
                    out.append(rest, 1, close)
                    i += end + 1
                    continue
                }
            }
            if (rest.startsWith("http://") || rest.startsWith("https://")) {
                val stop = rest.indexOfFirst { it.isWhitespace() || it == ')' || it == '>' || it == '"' }
                val link = (if (stop < 0) rest else rest.substring(0, stop)).trimEnd('.', ',', ';', ':', '!', '?')
                out.append("a link")
                i += link.length
                continue
            }
            val c = line[i]
            // Underscores inside a word (file_name) stay; emphasis marks go.
            if (c != '*' && c != '`' && c != '~') out.append(c)
            i++
        }
        return out.toString().replace("__", "")
    }

    /**
     * Collects a reply as it streams and hands back each sentence once it is
     * whole, so speech can start before the reply has finished.
     */
    class Sentences {
        private val pending = StringBuilder()
        private var inCode = false

        /** Adds more of the reply; returns the sentences it completed, speakable. */
        fun push(delta: String): List<String> {
            pending.append(delta)
            val sentences = ArrayList<String>()
            fun say(text: String) {
                val spoken = of(text)
                if (spoken.isNotEmpty()) sentences.add(spoken)
            }
            while (true) {
                if (inCode) {
                    // Nothing inside a code block is spoken: drop up to its end.
                    val close = pending.indexOf(FENCE)
                    if (close >= 0) {
                        pending.delete(0, close + FENCE.length)
                        inCode = false
                        continue
                    }
                    // Keep a tail that may be the start of the closing fence.
                    pending.delete(0, maxOf(0, pending.length - (FENCE.length - 1)))
                    break
                }
                val fence = pending.indexOf(FENCE)
                val proseEnd = if (fence >= 0) fence else pending.length
                val end = sentenceEnd(pending.substring(0, proseEnd))
                if (end != null) {
                    say(pending.substring(0, end))
                    pending.delete(0, end)
                    continue
                }
                if (fence < 0) break
                // A code block starts here: say what led up to it, then skip it.
                say(pending.substring(0, fence))
                sentences.add(CODE_NOTE)
                pending.delete(0, fence + FENCE.length)
                inCode = true
            }
            return sentences
        }

        /** The reply is over: whatever is left, speakable, or null. */
        fun finish(): String? {
            inCode = false
            val spoken = of(pending.toString())
            pending.setLength(0)
            return spoken.ifEmpty { null }
        }
    }

    /**
     * The index just past the first complete sentence in [text], or null while
     * it may still be growing. Short fragments are held back, and "a.m." or
     * "e.g." end a sentence only when a new one visibly starts after them.
     */
    internal fun sentenceEnd(text: String): Int? {
        val minChars = 24
        for (n in text.indices) {
            val c = text[n]
            val next = text.getOrNull(n + 1)
            val ends = when {
                c == '\n' -> true
                (c == '!' || c == '?') -> next != null && next.isWhitespace()
                c == '.' && next != null && next.isWhitespace() -> {
                    val wordStart = text.substring(0, n).indexOfLast { it.isWhitespace() } + 1
                    val word = text.substring(wordStart, n)
                    if (word.contains('.') || word.length == 1) {
                        val after = text.substring(n + 1).firstOrNull { !it.isWhitespace() } ?: return null
                        after.isUpperCase()
                    } else {
                        true
                    }
                }
                else -> false
            }
            if (ends && n + 1 >= minChars) return n + 1
        }
        return null
    }
}

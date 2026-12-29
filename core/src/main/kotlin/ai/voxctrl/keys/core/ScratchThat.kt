package ai.voxctrl.keys.core

/**
 * "Scratch that", said on its own, takes the last dictation back out of the
 * field; said again, the one before it. What was typed is remembered in memory
 * only, for the field it went into, and is taken out only while it is still
 * exactly what stands before the cursor. See docs/voice-commands.md.
 */
class ScratchThat {
    /** [replaced]: the selected text it was put in place of, or empty. */
    data class Typed(val text: String, val replaced: String)

    private val typed = ArrayDeque<Typed>()

    /** [text] went in at the cursor, with the space put before it, in place of [replaced]. */
    fun typed(text: String, replaced: String = "") {
        if (text.isEmpty()) return
        typed.addLast(Typed(text, replaced))
        if (typed.size > KEPT) typed.removeFirst()
    }

    /** Another field, or the keyboard went away. */
    fun forget() = typed.clear()

    /**
     * What to delete before the cursor, and what to put back, or null when there is
     * nothing to take back: nothing dictated here, or the text or the cursor
     * has changed since. [before] reads that many characters before the cursor.
     */
    fun take(before: (Int) -> CharSequence?): Typed? {
        val last = typed.lastOrNull() ?: return null
        if (before(last.text.length)?.toString() != last.text) return null
        typed.removeLast()
        return last
    }

    companion object {
        private const val KEPT = 20
        private val SAID = Regex("\\W*scratch\\W+that\\W*", RegexOption.IGNORE_CASE)

        /** The whole of [transcript] is the command. In a longer sentence the words are just words. */
        fun said(transcript: String): Boolean = SAID.matches(transcript)

        /** The command and then [end], hands-free's "send", and nothing else. */
        fun saidThen(end: String, transcript: String): Boolean {
            val words = transcript.trim().trimEnd { !it.isLetterOrDigit() }
            val rest = words.dropLast(end.length)
            return end.isNotBlank() && words.endsWith(end, ignoreCase = true) && rest.lastOrNull()?.isLetterOrDigit() == false && said(rest)
        }
    }
}

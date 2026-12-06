package ai.voxctrl.keys.core

/**
 * The agent's own say on whether a reply is for the text field. A turn sent
 * with `field_access` (VoxCtrl 1.0.4) tells the agent this keyboard can type
 * and rewrite; it then starts a reply meant for the field with `[[type]]`, or
 * answers a request to change the field's text with `[[rewrite]]` (everything)
 * or `[[rewrite last]]` (what it typed last), and the keyboard acts on it.
 * The same rules as `marker_state` and `marked` in VoxCtrl's `voxctrl-agent`
 * crate, with the same test cases.
 */
object FieldMarker {
    const val TYPE = "[[type]]"
    const val REWRITE = "[[rewrite]]"
    const val REWRITE_LAST = "[[rewrite last]]"
    private val ALL = listOf(TYPE, REWRITE_LAST, REWRITE)

    enum class State {
        /** Too little has arrived to tell: hold the speech back. */
        UNDECIDED,
        PLAIN,
        MARKED,
    }

    /** What a whole reply asks of the field. */
    sealed class Marked {
        object Plain : Marked()

        /** Text to type at the cursor. */
        data class Type(val text: String) : Marked()

        /** Send the field's text and ask again; [last] is only what the agent typed last. */
        data class Rewrite(val last: Boolean) : Marked()
    }

    /** Whether a reply that has begun with [prefix] carries a marker. Only the very start counts. */
    fun state(prefix: String): State {
        val start = prefix.trimStart().lowercase()
        if (start.isEmpty()) return State.UNDECIDED
        if (ALL.any { start.startsWith(it) }) return State.MARKED
        if (ALL.any { it.startsWith(start) }) return State.UNDECIDED
        return State.PLAIN
    }

    fun marked(reply: String): Marked {
        val start = reply.trimStart()
        val lower = start.lowercase()
        return when {
            lower.startsWith(TYPE) -> Marked.Type(start.substring(TYPE.length).trim())
            lower.startsWith(REWRITE_LAST) -> Marked.Rewrite(last = true)
            lower.startsWith(REWRITE) -> Marked.Rewrite(last = false)
            else -> Marked.Plain
        }
    }
}

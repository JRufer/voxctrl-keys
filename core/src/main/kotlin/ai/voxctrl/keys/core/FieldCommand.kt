package ai.voxctrl.keys.core

/**
 * Requests to put the agent's words into the text field instead of speaking
 * them: "type that", "type a shorter version", "make it more formal".
 *
 * These are parsed only from what is already going to the agent (agent mode,
 * the reply window, or what follows "Hey Carl"), plus a few exact phrases
 * right after the wake phrase ("Hey Carl, type that"). The rules are VoxCtrl's
 * `voxctrl-commands` crate, reached through [VoxCommands].
 */
sealed class FieldCommand {
    /** Type the agent's last reply as it is. Nothing is sent to the agent. */
    object TypeLast : FieldCommand()

    /** Ask the agent for text to type ("type a shorter version"): [request] as said. */
    data class Type(val request: String) : FieldCommand()

    /**
     * Ask the agent to rewrite text already in the field. [whole] is the
     * entire field; otherwise just what the agent typed last. The rewrite is
     * spoken and only goes into the field after a yes.
     */
    data class Rewrite(val request: String, val whole: Boolean) : FieldCommand()

    /** "Write …": type [text] in the field exactly as it was said, like a dictation. Nothing is sent to the agent. */
    data class Write(val text: String) : FieldCommand()

    companion object {
        /**
         * What [text] asks of the text field, or null when it is an ordinary
         * message for the agent. [hasTyped] says the agent has typed into the
         * field in this conversation; [canRewrite] is false where the field
         * cannot be read, so no rewrite is recognised.
         */
        fun parse(text: String, agentName: String, hasTyped: Boolean, canRewrite: Boolean): FieldCommand? {
            val command = VoxCommands.fieldCommand(text, agentName, hasTyped, canRewrite) ?: return null
            val request = command["request"] as? String
            return when (command["type"]) {
                "type_last" -> TypeLast
                "type" -> request?.let { Type(it) }
                "rewrite" -> request?.let { Rewrite(it, whole = command["whole"] == true) }
                else -> of(command)
            }
        }

        /**
         * True when [text], with text selected in the field, plainly asks to
         * change that text ("make this shorter"). Anything less plain goes to
         * the agent, which is shown the selection and can ask to change it.
         */
        fun editsSelection(text: String, agentName: String): Boolean = VoxCommands.selectionEdit(text, agentName)

        /**
         * "Hey Carl, type that" and "Hey Carl, write …": only the exact
         * type-it-as-it-is phrases and exact dictation, right after the wake phrase.
         */
        fun parseAfterWakeWord(text: String, agentName: String, alsoHeard: List<String> = emptyList()): FieldCommand? =
            VoxCommands.fieldCommandAfterWakeWord(text, agentName, alsoHeard)?.let(::of)

        private fun of(command: Map<String, Any?>): FieldCommand? = when (command["type"]) {
            "type_last" -> TypeLast
            "write" -> (command["text"] as? String)?.let { Write(it) }
            else -> null
        }
    }
}

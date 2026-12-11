package ai.voxctrl.keys.core

/**
 * Voice commands for the AI agent. Said to it by name: "Hey Carl, what's on
 * my calendar?", "Hey Carl, new conversation, …", "Hey Carl, we're done",
 * "Hey Carl, stop". Or the long form, which works whatever the name: "Vox
 * Control, tell Carl …", "reply to Carl …", "done with Carl". An agent with
 * no name is Vox: "Hey Vox, …".
 *
 * The rules are VoxCtrl's `voxctrl-commands` crate, the code the desktop app
 * runs, reached through [VoxCommands]; this class only carries the result.
 * Nothing here matches without a wake phrase, so ordinary dictation that
 * happens to mention the agent is typed, not sent.
 */
sealed class AgentCommand {
    /** Send [text], continuing the conversation unless [newConversation]. */
    data class Send(val text: String, val newConversation: Boolean) : AgentCommand()

    /** Continue the last conversation, whenever it was. */
    data class Reply(val text: String) : AgentCommand()

    /** Close the reply window and end the conversation. */
    object End : AgentCommand()

    /** Stop the reply being spoken; a second one stops the agent's run. */
    object Stop : AgentCommand()

    companion object {
        /**
         * What follows the wake phrase in [text] ("Hey Carl" for an agent
         * called [agentName], "Vox Control", or "Hey Vox" for an agent with no
         * name); null when there is none and the text is ordinary dictation.
         */
        fun afterWakeWord(text: String, agentName: String = "", alsoHeard: List<String> = emptyList()): String? =
            VoxCommands.afterWakeWord(text, agentName, alsoHeard)?.get("rest") as? String

        /**
         * Parses [text] as a command for the agent called [agentName] (blank:
         * Vox), also heard as each of [alsoHeard]; null when it has no wake
         * phrase or is about something else, so it is typed as usual.
         */
        fun parse(text: String, agentName: String, alsoHeard: List<String> = emptyList()): AgentCommand? {
            val command = VoxCommands.agentCommand(text, agentName, alsoHeard) ?: return null
            val said = command["text"] as? String
            return when (command["type"]) {
                "send" -> said?.let { Send(it, newConversation = command["new_conversation"] == true) }
                "reply" -> said?.let { Reply(it) }
                "end" -> End
                "stop" -> Stop
                else -> null
            }
        }

        /** A yes or no to an approval; null when [text] is neither. */
        fun parseYesNo(text: String): Boolean? = VoxCommands.yesNo(text)
    }
}

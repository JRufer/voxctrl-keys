package ai.voxctrl.keys.core

/**
 * The recognition prompt sent with a dictation: words the server's speech
 * engine should expect, so it spells them the way the keyboard looks for them.
 *
 * Without an agent it is the user's "Names and jargon" and nothing else. With
 * one, it opens with the wake phrases and the agent's name, because a command
 * such as "Hey Vox, send this to Hermes" only works when those words come back
 * spelled that way. The opening sentence is the desktop app's own
 * (`BASE_PROMPT` in VoxCtrl's `voxctrl-inference/src/finalize.rs`).
 *
 * Only engines that take a prompt use it: whisper.cpp does, Parakeet and
 * Moonshine do not. For those, [AgentCommand.afterWakeWord] recognising the
 * usual mishearings is what makes a command work.
 */
object RecognitionPrompt {
    const val WAKE_PHRASES =
        "VoxCtrl is a voice control assistant application. VoxCtrl commands start with Vox Control or Hey Vox."

    /**
     * How much of the prompt the user's words may take, in characters.
     * whisper.cpp reads only the first few hundred tokens of a prompt, so an
     * unbounded list would push the wake phrases out. The desktop app's limit.
     */
    const val VOCABULARY_BUDGET = 600

    /**
     * The prompt for [vocabulary] (the setting as typed, comma separated).
     * [agentName] is the server's agent when the keyboard may send commands
     * to it, and null or blank otherwise. Null when there is nothing to send.
     */
    fun build(vocabulary: String, agentName: String?): String? {
        val agent = agentName?.trim().orEmpty()
        if (agent.isEmpty()) return vocabulary.trim().ifEmpty { null }

        val terms = ArrayList<String>()
        var budget = VOCABULARY_BUDGET
        for (raw in vocabulary.split(',', '\n')) {
            val term = raw.trim().trimEnd('.')
            if (term.isEmpty() || terms.any { it.equals(term, ignoreCase = true) }) continue
            // +2 for the ", " this term adds.
            if (term.length + 2 > budget) break
            budget -= term.length + 2
            terms.add(term)
        }
        val opening = "$WAKE_PHRASES Hey Vox, send this to $agent."
        return if (terms.isEmpty()) opening else "$opening Vocabulary: ${terms.joinToString(", ")}."
    }
}

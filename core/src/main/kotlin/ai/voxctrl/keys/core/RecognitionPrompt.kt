package ai.voxctrl.keys.core

/**
 * The recognition prompt sent with a dictation: words the server's speech
 * engine should expect, so it spells them the way the keyboard looks for them.
 *
 * Without an agent it is the user's "Names and jargon" and nothing else. With
 * one, it opens with the wake phrases ("Hey Carl" for an agent called Carl,
 * "Vox Control"), because a command only works when those words come back
 * spelled that way. The opening sentence is the desktop app's own: both come
 * from `recognition_opening` in VoxCtrl's `voxctrl-commands` ([VoxCommands]).
 *
 * Only engines that take a prompt use it: whisper.cpp does, Parakeet and
 * Moonshine do not. For those, recognising the usual mishearings and the
 * spellings in "Also heard as" is what makes a command work.
 */
object RecognitionPrompt {
    /** The opening with no agent name, as VoxCtrl has always sent it. */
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

        val terms = fitting(terms(vocabulary))
        val opening = VoxCommands.recognitionOpening(agent) ?: WAKE_PHRASES
        return if (terms.isEmpty()) opening else "$opening Vocabulary: ${terms.joinToString(", ")}."
    }

    /** How many of the words are sent with the wake phrases when not all of them fit; null when they do. */
    fun sentOf(vocabulary: String): Int? {
        val all = terms(vocabulary)
        return fitting(all).size.takeIf { it < all.size }
    }

    private fun terms(vocabulary: String): List<String> =
        vocabulary.split(',', '\n').map { it.trim().trimEnd('.') }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }

    private fun fitting(terms: List<String>): List<String> {
        var budget = VOCABULARY_BUDGET
        // +2 for the ", " each term adds.
        return terms.takeWhile { term ->
            budget -= term.length + 2
            budget >= 0
        }
    }
}

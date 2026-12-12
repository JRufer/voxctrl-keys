package ai.voxctrl.keys.core

/**
 * What a press of **Stop** (the panel's button, or the microphone while it
 * reads "Carl is replying") does to the agent's turn.
 *
 * The first press of a turn that is, or will be, read aloud only silences
 * it: what is being said stops, nothing more of the reply is spoken, and the
 * text keeps arriving on screen. A press on a turn already silenced, or on
 * one with nothing to hear, stops the agent's run.
 *
 * Before 0.21.1 the first press stopped the run whenever nothing happened to
 * be playing at that instant: before the first sentence was complete, or
 * between two sentences. The reply then stopped arriving too.
 */
object StopPress {
    enum class Stage {
        /** The message is on its way, or the agent is working on it. */
        WORKING,

        /** The reply is arriving, to be read aloud. */
        REPLYING,

        /** Text for the field is arriving: never read aloud. */
        WRITING,

        /** The agent waits for a yes or no. */
        APPROVAL,
    }

    /**
     * True when the press silences the turn and lets it run on; false when
     * it stops the run. [speaking]: a sentence is being made or played now.
     * [silenced]: an earlier press (or the panel's ×) already silenced this
     * turn. [speakReplies]: the user has replies read aloud at all.
     */
    fun silencesOnly(stage: Stage, speaking: Boolean, silenced: Boolean, speakReplies: Boolean): Boolean = when {
        silenced -> false
        speaking -> true
        // An approval's question has been read out: a press with nothing playing means stop.
        stage == Stage.APPROVAL || stage == Stage.WRITING -> false
        else -> speakReplies
    }
}

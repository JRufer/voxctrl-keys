package ai.voxctrl.keys.core

/**
 * When the assistant sheet stops listening without a tap.
 *
 * A recording the user started (opening the sheet, or tapping the
 * microphone) runs until the user taps the button again, or until the
 * recorder's five-minute limit. A pause, however long, does not end it:
 * before 0.27.2 a pause of 1.6 s after speech, or 7 s of saying nothing,
 * ended it, which cut people off while they thought.
 *
 * A recording the sheet started by itself (listening for the answer once a
 * reply has been read out, or for an approval's "yes" or "no") still stops
 * after [NOTHING_SAID_MS] if nothing at all is said, so the microphone is
 * not left open after a conversation ends. Once something has been said, it
 * too runs until the tap.
 */
object AssistantListening {
    /** Nothing said for this long in a recording the sheet started itself: stop listening. */
    const val NOTHING_SAID_MS = 7_000L

    /** True when the recording should be thrown away now: no speech in an automatic listen that has waited long enough. */
    fun givesUp(startedByUser: Boolean, heardSpeech: Boolean, listeningMs: Long): Boolean =
        !startedByUser && !heardSpeech && listeningMs >= NOTHING_SAID_MS
}

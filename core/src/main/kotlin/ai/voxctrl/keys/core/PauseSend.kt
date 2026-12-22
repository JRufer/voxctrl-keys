package ai.voxctrl.keys.core

/**
 * "Send after a pause" (Settings → Vox AI Agent → Conversation, off by
 * default): a recording for the agent ends by itself once the user has said
 * something and then been quiet for [pauseMs]. A hands-free recording times
 * the same pause itself (`HandsFree.setPauseEnd`). Used by the keyboard (a held pill, the reply
 * window, an approval) and the phone-assistant sheet.
 *
 * The recorder hands over its loudness about ten times a second
 * ([push]). Speech is a chunk at or above [SPEECH_LEVEL]; a pause only
 * counts once at least [MIN_SPEECH_MS] of speech has been heard, so a
 * click or a cough before the user starts does not send an empty question.
 * Background noise as loud as speech never makes a pause: the tap (or
 * lifting the finger) still ends the recording, as without this setting.
 */
class PauseSend(pauseMs: Int) {
    private val pauseSamples = samples(pauseMs.coerceIn(MIN_PAUSE_MS, MAX_PAUSE_MS))
    private var lastTotal = 0
    private var speechSamples = 0
    private var lastSpeechEnd = 0
    private var sent = false

    /**
     * The recording has [totalSamples] samples so far and its latest chunk
     * had loudness [level] (0 to 1, as `Recorder` reports it). True once,
     * when the pause has run long enough to send.
     */
    fun push(totalSamples: Int, level: Float): Boolean {
        val chunk = (totalSamples - lastTotal).coerceAtLeast(0)
        lastTotal = totalSamples
        if (sent) return false
        if (level >= SPEECH_LEVEL) {
            speechSamples += chunk
            lastSpeechEnd = totalSamples
            return false
        }
        if (speechSamples < samples(MIN_SPEECH_MS)) return false
        if (totalSamples - lastSpeechEnd < pauseSamples) return false
        sent = true
        return true
    }

    /** The setting: whether a pause sends, and how long it is. */
    data class Setting(val on: Boolean, val ms: Int)

    companion object {
        /**
         * One setting from the two there were before 0.45.0, [agent] ("Send
         * after a pause") and [handsFree] ("End my turn after a pause", for
         * hands-free conversations only). On if either was; the length is
         * that of the one that was on, or the longer of two, so nobody is
         * cut off sooner than before.
         */
        fun merge(agent: Setting, handsFree: Setting): Setting {
            val ms = when {
                agent.on && handsFree.on -> maxOf(agent.ms, handsFree.ms)
                handsFree.on -> handsFree.ms
                else -> agent.ms
            }
            return Setting(agent.on || handsFree.on, ms.coerceIn(MIN_PAUSE_MS, MAX_PAUSE_MS))
        }

        /** On the recorder's 0–1 loudness scale, what counts as someone speaking. */
        const val SPEECH_LEVEL = 0.25f

        /** Speech heard before a pause can send. */
        const val MIN_SPEECH_MS = 300

        const val DEFAULT_PAUSE_MS = 2_000
        const val MIN_PAUSE_MS = 500
        const val MAX_PAUSE_MS = 5_000

        private fun samples(ms: Int) = Wav.SAMPLE_RATE / 1000 * ms
    }
}

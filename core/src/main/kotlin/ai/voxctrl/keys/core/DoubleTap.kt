package ai.voxctrl.keys.core

/**
 * Tells a double tap from two single taps, by the time between them.
 *
 * The microphone pill acts on the first tap at once, so a single tap never
 * waits to find out whether a second is coming; the caller undoes that first
 * action when [tap] reports the second.
 */
class DoubleTap(private val windowMs: Long = WINDOW_MS) {
    private var last: Long? = null

    /**
     * Records a tap at [nowMs] (any steadily increasing clock). True when it
     * completes a double tap. A third quick tap starts over, so three taps
     * are one double tap and one single, never two doubles.
     */
    fun tap(nowMs: Long): Boolean {
        val previous = last
        if (previous != null && nowMs - previous in 0..windowMs) {
            last = null
            return true
        }
        last = nowMs
        return false
    }

    /** Forgets the last tap: what it did has been overtaken by something else. */
    fun reset() {
        last = null
    }

    companion object {
        /** Android's own double-tap timeout is 300 ms; a thumb on a keyboard gets a little more. */
        const val WINDOW_MS = 350L
    }
}

package ai.voxctrl.keys.core

/**
 * One press on the microphone pill: a tap dictates, a hold talks to the agent.
 *
 * A press becomes a hold once the finger has been down for [holdMs]. A press
 * that began while the pill could not act (it was finishing a recording, or
 * showing a short notice such as "Didn't catch that") is never a tap: it can
 * only become a hold, as soon as the pill is ready again. Without that rule a
 * finger that went down in the grey moment meaning to hold would type a
 * dictation the moment it lifted.
 */
class PillPress(private val holdMs: Long = HOLD_MS) {
    /** What a lifted finger means. */
    enum class Lift { NOTHING, TAP, RELEASE }

    private var downAt: Long? = null

    /** True when the pill could act as the finger went down: only then can the press be a tap. */
    private var tappable = false

    /** True once the press turned into a hold. */
    var holding = false
        private set

    /** The finger went down at [nowMs] (any steadily increasing clock); [ready]: the pill could act then. */
    fun down(nowMs: Long, ready: Boolean) {
        downAt = nowMs
        tappable = ready
        holding = false
    }

    /** True when the finger is still down and has been for long enough to be a hold. */
    fun holdDue(nowMs: Long): Boolean {
        val start = downAt ?: return false
        return !holding && nowMs - start >= holdMs
    }

    /** The hold began. */
    fun held() {
        holding = true
    }

    /**
     * The hold was due but refused. True when it is worth asking again shortly:
     * the press began while the pill could not act, so it waits for the pill
     * to be ready. A press that began on a ready pill stays a tap instead.
     */
    fun retryHold(): Boolean = downAt != null && !holding && !tappable

    /**
     * The hold was due but means nothing here (no agent is set up): the press
     * is dropped, so lifting does nothing, not even a tap.
     */
    fun ignore() = reset()

    /** The finger lifted. */
    fun up(): Lift {
        val lift = when {
            downAt == null -> Lift.NOTHING
            holding -> Lift.RELEASE
            tappable -> Lift.TAP
            else -> Lift.NOTHING
        }
        reset()
        return lift
    }

    /** The touch was taken away (the window changed, say): a hold ends, nothing is tapped. */
    fun cancel(): Lift {
        val lift = if (downAt != null && holding) Lift.RELEASE else Lift.NOTHING
        reset()
        return lift
    }

    private fun reset() {
        downAt = null
        tappable = false
        holding = false
    }

    companion object {
        /** Long enough that a slow tap is still a tap; the hold is confirmed with a haptic tick. */
        const val HOLD_MS = 400L
    }
}

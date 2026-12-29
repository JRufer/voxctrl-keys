package ai.voxctrl.keys

import android.animation.ObjectAnimator
import android.content.res.ColorStateList
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView

/**
 * Fills in `agent_panel.xml` from an [AgentUi]. The same panel sits above the
 * voice bar, in the floating bubble and in the assistant sheet.
 */
class AgentPanel(
    val root: View,
    /** The panel's button: "Stop" while the agent works or speaks, otherwise "Type normally" or "Close". */
    private val onStop: () -> Unit,
    /**
     * The panel's button when it does not stop, the × shown beside "Stop",
     * and a tap on the panel itself: puts the panel away and silences it.
     */
    private val onClose: () -> Unit,
    /** What the close button says when the reply window is open: the keyboard's is "Type normally". */
    private val closeLabel: Int = R.string.agent_type_normally,
) {
    private val context = root.context
    private val dot: ImageView = root.findViewById(R.id.agent_dot)
    private val title: TextView = root.findViewById(R.id.agent_title)
    private val action: TextView = root.findViewById(R.id.agent_action)
    private val close: View = root.findViewById(R.id.agent_dismiss)
    private val detail: TextView = root.findViewById(R.id.agent_detail)
    private val text: TextView = root.findViewById(R.id.agent_text)
    private val command: TextView = root.findViewById(R.id.agent_command)
    private val hint: TextView = root.findViewById(R.id.agent_hint)
    private val countdown: ProgressBar = root.findViewById(R.id.agent_countdown)
    private var draining: ObjectAnimator? = null
    private var shown: AgentUi = AgentUi.Hidden

    fun render(ui: AgentUi) {
        val wasWindow = shown is AgentUi.ReplyWindow || shown is AgentUi.Typed
        shown = ui
        if (ui is AgentUi.Hidden) {
            stopCountdown()
            root.visibility = View.GONE
            return
        }
        root.visibility = View.VISIBLE
        detail.visibility = View.GONE
        text.visibility = View.GONE
        command.visibility = View.GONE
        hint.visibility = View.GONE
        if (ui !is AgentUi.ReplyWindow && ui !is AgentUi.Typed) stopCountdown()
        var colour = R.color.agent
        var stops = false

        when (ui) {
            is AgentUi.Hidden -> Unit
            is AgentUi.Sent -> {
                title.text = context.getString(R.string.agent_sent_to, ui.agent)
                stops = true
            }
            is AgentUi.Working -> {
                title.text = context.getString(R.string.agent_is_working, ui.agent)
                showIfAny(detail, ui.detail)
                showIfAny(text, tail(ui.text))
                stops = true
            }
            is AgentUi.Replying -> {
                title.text = ui.agent
                showIfAny(text, tail(ui.text))
                showIfAny(detail, ui.speech)
                stops = true
            }
            is AgentUi.Approval -> {
                colour = R.color.warn
                title.text = context.getString(R.string.agent_asks_to_run, ui.agent)
                if (ui.description != ui.command) showIfAny(text, ui.description)
                showIfAny(command, ui.command)
                showIfAny(hint, context.getString(R.string.agent_yes_or_no))
                stops = true
            }
            is AgentUi.ReplyWindow -> {
                colour = R.color.good
                title.text = ui.agent
                showIfAny(text, tail(ui.text))
                showIfAny(detail, ui.speech)
                showIfAny(
                    hint,
                    context.getString(if (ui.holdToReply) R.string.agent_hold_to_reply else R.string.agent_reply_goes_to, ui.agent),
                )
                if (!wasWindow) startCountdown(ui.seconds)
            }
            is AgentUi.Problem -> {
                colour = R.color.warn
                title.text = context.getString(R.string.agent_problem, ui.agent)
                showIfAny(text, ui.message)
            }
            is AgentUi.Writing -> {
                title.text = context.getString(R.string.agent_is_writing, ui.agent)
                showIfAny(text, tail(ui.text))
                stops = true
            }
            is AgentUi.Typed -> {
                colour = R.color.good
                title.text = context.getString(R.string.agent_typed, ui.agent)
                showIfAny(text, tail(ui.text))
                showIfAny(hint, context.getString(if (ui.edited) R.string.agent_edited_hint else R.string.agent_typed_hint, ui.agent))
                if (!wasWindow) startCountdown(ui.seconds)
            }
            is AgentUi.ConfirmRewrite -> {
                colour = R.color.warn
                title.text = context.getString(R.string.agent_rewrite_from, ui.agent)
                showIfAny(text, tail(ui.text))
                showIfAny(hint, context.getString(R.string.agent_rewrite_yes_or_no))
            }
        }
        val tint = context.getColor(colour)
        title.setTextColor(tint)
        hint.setTextColor(tint)
        dot.imageTintList = ColorStateList.valueOf(tint)
        val window = ui is AgentUi.ReplyWindow && !ui.holdToReply
        action.setText(if (stops) R.string.agent_stop else if (window) closeLabel else R.string.agent_close)
        action.setOnClickListener { if (stops) onStop() else onClose() }
        // While the agent works or speaks, × silences it and puts the panel
        // away without stopping the turn. An approval waits for an answer instead.
        close.visibility = if (stops && ui !is AgentUi.Approval) View.VISIBLE else View.GONE
        close.setOnClickListener { onClose() }
        // A tap on the reply itself puts it away and silences it, like ×.
        // An approval or a rewrite waits for its yes or no instead.
        val waits = ui is AgentUi.Approval || ui is AgentUi.ConfirmRewrite
        root.setOnClickListener(if (waits) null else View.OnClickListener { onClose() })
        root.isClickable = !waits
        root.contentDescription = null
    }

    private fun showIfAny(view: TextView, value: String) {
        if (value.isBlank()) return
        view.text = value
        view.visibility = View.VISIBLE
    }

    /** The end of a long reply: the newest words are the ones being spoken. */
    private fun tail(reply: String): String {
        if (reply.length <= TAIL_CHARS) return reply
        val cut = reply.substring(reply.length - TAIL_CHARS)
        val space = cut.indexOfFirst { it.isWhitespace() }
        return "…" + if (space in 0 until cut.length - 1) cut.substring(space + 1) else cut
    }

    private fun startCountdown(seconds: Int) {
        stopCountdown()
        countdown.visibility = View.VISIBLE
        countdown.progress = countdown.max
        draining = ObjectAnimator.ofInt(countdown, "progress", countdown.max, 0).apply {
            duration = seconds * 1000L
            interpolator = LinearInterpolator()
            start()
        }
    }

    /** A dictation began inside the reply window: the line stops draining while it is taken. */
    fun holdCountdown() {
        draining?.pause()
    }

    private fun stopCountdown() {
        draining?.cancel()
        draining = null
        countdown.visibility = View.INVISIBLE
    }

    private companion object {
        /** About six lines on a phone; the panel's text view shows at most that many. */
        const val TAIL_CHARS = 260
    }
}

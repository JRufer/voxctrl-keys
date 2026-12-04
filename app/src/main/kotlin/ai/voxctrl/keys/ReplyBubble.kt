package ai.voxctrl.keys

import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager

/**
 * The agent's reply in a floating bubble over whatever app is open, for
 * people who choose it in the settings. It needs Android's "Display over
 * other apps" permission; without it [available] is false and the keyboard
 * shows the reply in its own panel instead.
 *
 * The bubble shows the reply and takes a tap on its one button. It never
 * takes the focus, so typing in the app underneath carries on.
 */
class ReplyBubble(private val context: Context, onStop: () -> Unit, onClose: () -> Unit) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private val view: View = LayoutInflater.from(context).inflate(R.layout.agent_bubble, null)
    private val panel = AgentPanel(view.findViewById(R.id.agent_panel), onStop, onClose, R.string.agent_close)
    private var attached = false

    init {
        panel.root.setBackgroundResource(R.drawable.bg_agent_bubble)
        panel.root.clipToOutline = true
    }

    fun render(ui: AgentUi) {
        if (ui is AgentUi.Hidden) {
            dismiss()
            return
        }
        panel.render(ui)
        if (!attached) attached = attach()
    }

    fun holdCountdown() = panel.holdCountdown()

    fun dismiss() {
        panel.render(AgentUi.Hidden)
        if (!attached) return
        attached = false
        try {
            windows?.removeView(view)
        } catch (_: Exception) {
            // Already gone with its window.
        }
    }

    private fun attach(): Boolean {
        val metrics = context.resources.displayMetrics
        val margin = (16 * metrics.density).toInt()
        val params = WindowManager.LayoutParams(
            minOf(metrics.widthPixels - 2 * margin, (420 * metrics.density).toInt()),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        )
        params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        params.y = (72 * metrics.density).toInt()
        return try {
            windows?.addView(view, params)
            windows != null
        } catch (_: Exception) {
            // The permission was taken away between the check and now.
            false
        }
    }

    companion object {
        /** True when the user chose the bubble and Android lets this app draw one. */
        fun available(context: Context, prefs: Prefs): Boolean = prefs.replyBubble && Settings.canDrawOverlays(context)
    }
}

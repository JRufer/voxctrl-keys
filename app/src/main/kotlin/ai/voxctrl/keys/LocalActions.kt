package ai.voxctrl.keys

import ai.voxctrl.keys.core.AgentEvent
import ai.voxctrl.keys.core.LocalTarget
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

/**
 * Runs a local action a hosted agent asked for, after the user said yes
 * (design doc Section 8.7). Only the targets in [LocalTarget.PHONE] exist; the
 * agent supplies text, never a command. Called on the main thread.
 */
object LocalActions {
    /** Whether it worked, and what to tell the agent (at most 4 KB, cut by the client). */
    fun run(context: Context, action: AgentEvent.LocalAction): Pair<Boolean, String> =
        when (action.target) {
            LocalTarget.CLIPBOARD -> try {
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.app_name), action.text))
                true to "copied to the clipboard"
            } catch (_: Exception) {
                false to "the clipboard could not be written"
            }
            else -> false to "this phone has no target called \"${action.target}\""
        }
}

package ai.voxctrl.keys

import ai.voxctrl.keys.core.ServerClient
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
import java.util.concurrent.ExecutorService

/**
 * Settings → AI agent: talking to the agent behind the VoxCtrl server
 * (Hermes) from the keyboard, how its replies are shown and spoken, and
 * whether this app is offered to Android as the phone's assistant.
 *
 * The agent's address and key are the server's; nothing about them is
 * entered or kept here. See docs/agent.md and docs/assistant.md.
 */
class AgentSection(
    private val activity: Activity,
    private val prefs: Prefs,
    private val network: ExecutorService,
) {
    private val status: TextView = activity.findViewById(R.id.agent_status)
    private val enabled: Switch = activity.findViewById(R.id.switch_agent)
    private val speak: Switch = activity.findViewById(R.id.switch_agent_speak)
    private val window: EditText = activity.findViewById(R.id.edit_reply_window)
    private val bubble: Switch = activity.findViewById(R.id.switch_agent_bubble)
    private val bubbleNote: TextView = activity.findViewById(R.id.agent_bubble_note)
    private val assistant: Switch = activity.findViewById(R.id.switch_assistant)
    private val assistantNote: TextView = activity.findViewById(R.id.assistant_note)
    private val assistantButton: Button = activity.findViewById(R.id.btn_assistant_settings)

    init {
        enabled.isChecked = prefs.agentEnabled
        enabled.setOnCheckedChangeListener { _, checked ->
            prefs.agentEnabled = checked
            render()
        }
        speak.isChecked = prefs.speakReplies
        speak.setOnCheckedChangeListener { _, checked -> prefs.speakReplies = checked }
        window.setText(prefs.replyWindowSecs.toString())
        window.setOnFocusChangeListener { _, focused -> if (!focused) saveWindow() }
        bubble.isChecked = prefs.replyBubble
        bubble.setOnCheckedChangeListener { _, checked ->
            prefs.replyBubble = checked
            if (checked && !Settings.canDrawOverlays(activity)) {
                // Android's own screen for "Display over other apps".
                open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}")))
            }
            render()
        }
        assistant.isChecked = prefs.assistantEnabled
        assistant.setOnCheckedChangeListener { _, checked ->
            prefs.assistantEnabled = checked
            setAssistantComponents(checked)
            // On: go and choose it. Off: go and choose another, if this one was chosen.
            if (checked || isChosenAssistant()) openAssistantSettings()
            render()
        }
        assistantButton.setOnClickListener { openAssistantSettings() }
        // Keep the manifest's switch in step with the setting (a reinstall resets components).
        setAssistantComponents(prefs.assistantEnabled)
        render()
    }

    /** Asks the server whether it has an agent. Called when the screen is shown and after the server changes. */
    fun refresh() {
        render()
        val config = prefs.agentConfig()
        if (!config.configured) return
        try {
            network.execute {
                val agent = try {
                    ServerClient(config, readTimeoutMs = 6_000).agentStatus()
                } catch (_: Exception) {
                    null
                }
                activity.runOnUiThread {
                    if (agent != null) prefs.agentName = if (agent.available) agent.name.ifBlank { "Hermes" } else ""
                    render(reached = agent != null)
                }
            }
        } catch (_: Exception) {
            // The screen is closing.
        }
    }

    fun pause() = saveWindow()

    private fun saveWindow() {
        prefs.replyWindowSecs = window.text.toString().trim().toIntOrNull() ?: prefs.replyWindowSecs
        window.setText(prefs.replyWindowSecs.toString())
    }

    private fun render(reached: Boolean = true) {
        val name = prefs.agentName
        status.text = when {
            !prefs.agentConfig().configured -> activity.getString(R.string.agent_needs_server)
            !reached -> activity.getString(R.string.agent_server_unreachable)
            name.isEmpty() -> activity.getString(R.string.agent_not_on_server)
            !prefs.agentEnabled -> activity.getString(R.string.agent_off, name)
            else -> activity.getString(R.string.agent_ready, name)
        }
        val wantsBubble = prefs.replyBubble
        bubbleNote.setText(
            when {
                wantsBubble && !Settings.canDrawOverlays(activity) -> R.string.agent_bubble_needs_permission
                wantsBubble -> R.string.agent_bubble_on
                else -> R.string.agent_bubble_off
            },
        )
        val chosen = isChosenAssistant()
        assistantNote.setText(
            when {
                !prefs.assistantEnabled -> R.string.assistant_off
                chosen -> R.string.assistant_chosen
                else -> R.string.assistant_not_chosen
            },
        )
        assistantButton.visibility = if (prefs.assistantEnabled || chosen) View.VISIBLE else View.GONE
    }

    /** True when Android's digital assistant is this app. */
    private fun isChosenAssistant(): Boolean {
        val current = Settings.Secure.getString(activity.contentResolver, "voice_interaction_service")
        return current?.startsWith("${activity.packageName}/") == true
    }

    /** The assistant services exist in the manifest but are off until the user asks for them. */
    private fun setAssistantComponents(on: Boolean) {
        val state = if (on) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        for (service in listOf(
            AssistantService::class.java,
            AssistantSessionService::class.java,
            AssistantRecognitionService::class.java,
        )) {
            try {
                activity.packageManager.setComponentEnabledSetting(
                    ComponentName(activity, service),
                    state,
                    PackageManager.DONT_KILL_APP,
                )
            } catch (_: Exception) {
                // Left as it was; the note below says what Android reports.
            }
        }
    }

    private fun openAssistantSettings() {
        if (!open(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))) {
            open(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        }
    }

    private fun open(intent: Intent): Boolean =
        try {
            activity.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
}

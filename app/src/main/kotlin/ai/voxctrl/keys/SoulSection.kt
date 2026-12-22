package ai.voxctrl.keys

import ai.voxctrl.keys.core.AgentBackend
import ai.voxctrl.keys.core.AgentSoul
import android.app.Activity
import android.content.Intent
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import java.text.NumberFormat
import java.util.concurrent.ExecutorService

/**
 * Settings → Vox AI Agent → What it knows about you → Personality (soul.md): the text that tells the agent how to sound.
 * The agent keeps it (one per account, shared with the VoxCtrl desktop app)
 * and reads it on every turn. The box is filled with the one in use; once it
 * is edited, Reload sends it, and the next question uses it. Nothing is kept
 * on the phone. See docs/agent.md.
 */
class SoulSection(
    private val activity: Activity,
    private val prefs: Prefs,
    private val network: ExecutorService,
) {
    private val card: View = activity.findViewById(R.id.soul_card)
    private val text: EditText = activity.findViewById(R.id.edit_agent_soul)
    private val count: TextView = activity.findViewById(R.id.agent_soul_count)
    private val openFile: Button = activity.findViewById(R.id.btn_soul_file)
    private val useDefault: Button = activity.findViewById(R.id.btn_soul_default)
    private val discard: Button = activity.findViewById(R.id.btn_soul_discard)
    private val reload: Button = activity.findViewById(R.id.btn_soul_reload)
    private val result: TextView = activity.findViewById(R.id.agent_soul_result)

    /** The soul.md the agent uses now, as last read or saved; null before it has answered. */
    private var current: AgentSoul? = null
    private var backend: AgentBackend? = null
    private var busy = false

    /** Set while the box is filled from code, so that is not taken for an edit. */
    private var filling = false

    init {
        text.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (!filling) result.visibility = View.GONE
                render()
            }
        })
        openFile.setOnClickListener { chooseFile() }
        useDefault.setOnClickListener { text.setText("") }
        discard.setOnClickListener { current?.let { fill(it.text) } }
        reload.setOnClickListener { save() }
        render()
    }

    private val changed: Boolean
        get() = current?.let { text.text.toString() != it.text } ?: false

    /**
     * Reads the soul.md from [agent], or hides the card when there is no
     * agent to ask. An edit not yet sent is kept.
     */
    fun load(agent: AgentBackend?) {
        backend = agent
        if (agent == null) {
            current = null
            card.visibility = View.GONE
            return
        }
        card.visibility = View.VISIBLE
        if (changed || busy) return
        busy = true
        render()
        run(agent, { it.soul() }) { soul, error ->
            if (soul != null) {
                current = soul
                fill(soul.text)
                // An earlier failure (say, before this phone had the data key) no longer applies.
                result.visibility = View.GONE
            } else if (current == null) {
                show(error, ok = false)
            }
        }
    }

    private fun save() {
        val agent = backend ?: return
        val soul = current ?: return
        val edited = text.text.toString()
        busy = true
        render()
        run(agent, { it.saveSoul(edited, soul.maxChars) }) { saved, error ->
            if (saved == null) {
                show(error, ok = false)
                return@run
            }
            current = saved
            fill(saved.text)
            val name = prefs.agentName.ifEmpty { Prefs.DEFAULT_AGENT_NAME }
            show(
                activity.getString(if (saved.isDefault) R.string.soul_reloaded_default else R.string.soul_reloaded, name),
                ok = true,
            )
        }
    }

    private fun run(agent: AgentBackend, call: (AgentBackend) -> AgentSoul, done: (AgentSoul?, String) -> Unit) {
        try {
            network.execute {
                val outcome = runCatching { call(agent) }
                activity.runOnUiThread {
                    if (activity.isDestroyed) return@runOnUiThread
                    busy = false
                    done(outcome.getOrNull(), outcome.exceptionOrNull()?.message ?: activity.getString(R.string.soul_failed))
                    render()
                }
            }
        } catch (_: Exception) {
            // The screen is closing.
        }
    }

    private fun fill(value: String) {
        filling = true
        text.setText(value)
        filling = false
        render()
    }

    private fun show(message: String, ok: Boolean) {
        result.text = message
        result.setTextColor(activity.getColor(if (ok) R.color.good_on_surface else R.color.bad_on_surface))
        result.visibility = View.VISIBLE
    }

    private fun render() {
        val soul = current
        val length = AgentSoul.length(text.text.toString())
        val max = soul?.maxChars ?: AgentSoul.DEFAULT_MAX_CHARS
        val numbers = NumberFormat.getIntegerInstance()
        count.text = when {
            soul == null && busy -> activity.getString(R.string.soul_loading)
            soul == null -> ""
            else -> activity.getString(
                if (soul.isDefault && !changed) R.string.soul_count_default else R.string.soul_count,
                numbers.format(length),
                numbers.format(max),
            )
        }
        count.setTextColor(activity.getColor(if (length > max) R.color.bad_on_surface else R.color.txt_2_on_surface))
        text.isEnabled = soul != null && !busy
        openFile.isEnabled = soul != null && !busy
        useDefault.visibility = if (soul != null && !soul.isDefault && text.text.isNotEmpty()) View.VISIBLE else View.GONE
        discard.visibility = if (changed) View.VISIBLE else View.GONE
        reload.visibility = if (changed) View.VISIBLE else View.GONE
        reload.isEnabled = !busy && length <= max
        if (changed && result.visibility != View.VISIBLE) {
            result.setText(R.string.soul_not_sent)
            result.setTextColor(activity.getColor(R.color.txt_2_on_surface))
            result.visibility = View.VISIBLE
        } else if (!changed && result.text.toString() == activity.getString(R.string.soul_not_sent)) {
            result.visibility = View.GONE
        }
    }

    private fun chooseFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/markdown", "text/x-markdown", "text/plain", "application/octet-stream"))
        try {
            activity.startActivityForResult(intent, REQUEST_FILE)
        } catch (_: Exception) {
            show(activity.getString(R.string.soul_no_picker), ok = false)
        }
    }

    /** The answer to [chooseFile], passed on by the activity. True when it was ours. */
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQUEST_FILE) return false
        val uri = data?.data
        if (resultCode != Activity.RESULT_OK || uri == null) return true
        val read = runCatching {
            activity.contentResolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (out.size() <= MAX_FILE_BYTES) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                }
                if (out.size() > MAX_FILE_BYTES) null else String(out.toByteArray(), Charsets.UTF_8)
            }
        }.getOrNull()
        if (read == null) {
            show(activity.getString(R.string.soul_file_unreadable), ok = false)
        } else {
            // Into the box only: Reload sends it.
            text.setText(read.replace("\r\n", "\n"))
        }
        return true
    }

    companion object {
        const val REQUEST_FILE = 9

        /** A soul.md is at most a few thousand characters; a larger file is not one. */
        private const val MAX_FILE_BYTES = 64 * 1024
    }
}

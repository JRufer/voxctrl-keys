package ai.voxctrl.keys

import ai.voxctrl.keys.core.AgentBackend
import ai.voxctrl.keys.core.AgentMemory
import android.app.Activity
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import java.text.NumberFormat
import java.util.concurrent.ExecutorService

/**
 * Settings → Vox AI Agent → What it knows about you → Memory: the facts the agent keeps about the user (its
 * memory file: "Home: Huntsville, Alabama", "Birthday: 3 May"). The agent
 * keeps it (one per account, shared with the VoxCtrl desktop app), adds to it
 * when told something worth keeping, and reads all of it on every turn. The
 * box is filled with the saved file; once it is edited, Save memory sends it,
 * and the next question uses it. Nothing is kept on the phone. See docs/agent.md.
 */
class MemorySection(
    private val activity: Activity,
    private val prefs: Prefs,
    private val network: ExecutorService,
) {
    private val card: View = activity.findViewById(R.id.memory_card)
    private val text: EditText = activity.findViewById(R.id.edit_agent_memory)
    private val count: TextView = activity.findViewById(R.id.agent_memory_count)
    private val discard: Button = activity.findViewById(R.id.btn_memory_discard)
    private val save: Button = activity.findViewById(R.id.btn_memory_save)
    private val refetch: Button = activity.findViewById(R.id.btn_memory_refetch)
    private val result: TextView = activity.findViewById(R.id.agent_memory_result)

    /** The memory file as last read or saved; null before the agent has answered. */
    private var current: AgentMemory? = null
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
        discard.setOnClickListener { current?.let { fill(it.text) } }
        save.setOnClickListener { save() }
        refetch.setOnClickListener { backend?.let { fetch(it) } }
        render()
    }

    private val changed: Boolean
        get() = current?.let { text.text.toString() != it.text } ?: false

    /**
     * Reads the memory file from [agent], or hides the card when there is no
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
        fetch(agent)
    }

    private fun fetch(agent: AgentBackend) {
        busy = true
        render()
        run(agent, { it.memory() }) { memory, error ->
            if (memory != null) {
                current = memory
                fill(memory.text)
                // An earlier failure (say, before this phone had the data key) no longer applies.
                result.visibility = View.GONE
            } else {
                show(error, ok = false)
            }
        }
    }

    private fun save() {
        val agent = backend ?: return
        val memory = current ?: return
        val edited = text.text.toString()
        busy = true
        render()
        run(agent, { it.saveMemory(edited, memory.maxChars) }) { saved, error ->
            if (saved == null) {
                show(error, ok = false)
                return@run
            }
            current = saved
            fill(saved.text)
            val name = prefs.agentName.ifEmpty { Prefs.DEFAULT_AGENT_NAME }
            show(activity.getString(R.string.memory_saved, name), ok = true)
        }
    }

    private fun run(agent: AgentBackend, call: (AgentBackend) -> AgentMemory, done: (AgentMemory?, String) -> Unit) {
        try {
            network.execute {
                val outcome = runCatching { call(agent) }
                activity.runOnUiThread {
                    if (activity.isDestroyed) return@runOnUiThread
                    busy = false
                    done(outcome.getOrNull(), outcome.exceptionOrNull()?.message ?: activity.getString(R.string.memory_failed))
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
        val memory = current
        val length = AgentMemory.length(text.text.toString())
        val max = memory?.maxChars ?: AgentMemory.DEFAULT_MAX_CHARS
        val numbers = NumberFormat.getIntegerInstance()
        count.text = when {
            memory == null && busy -> activity.getString(R.string.memory_loading)
            memory == null -> ""
            else -> activity.getString(R.string.memory_count, numbers.format(length), numbers.format(max))
        }
        count.setTextColor(activity.getColor(if (length > max) R.color.bad_on_surface else R.color.txt_2_on_surface))
        text.isEnabled = memory != null && !busy
        discard.visibility = if (changed) View.VISIBLE else View.GONE
        save.visibility = if (changed) View.VISIBLE else View.GONE
        save.isEnabled = !busy && length <= max
        refetch.visibility = if (changed) View.GONE else View.VISIBLE
        refetch.isEnabled = !busy && backend != null
        if (changed && result.visibility != View.VISIBLE) {
            result.setText(R.string.memory_not_sent)
            result.setTextColor(activity.getColor(R.color.txt_2_on_surface))
            result.visibility = View.VISIBLE
        } else if (!changed && result.text.toString() == activity.getString(R.string.memory_not_sent)) {
            result.visibility = View.GONE
        }
    }
}

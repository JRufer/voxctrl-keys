package ai.voxctrl.keys

import ai.voxctrl.keys.core.AgentBackend
import ai.voxctrl.keys.core.AgentSkills
import ai.voxctrl.keys.core.SkillInfo
import ai.voxctrl.keys.core.SkillList
import android.app.Activity
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.text.NumberFormat
import java.util.concurrent.ExecutorService

/**
 * Settings → AI agent → Skills: the skills the user taught the agent. The
 * agent keeps them (per account, shared with the VoxCtrl desktop app); this
 * lists them, opens one's `SKILL.md` to edit or starts a new one from a
 * template, and saves it back. A save names the version it was opened at, so
 * a skill changed elsewhere since is refused rather than overwritten. Nothing
 * is kept on the phone. See docs/agent.md.
 */
class SkillsSection(
    private val activity: Activity,
    private val prefs: Prefs,
    private val network: ExecutorService,
) {
    private val card: View = activity.findViewById(R.id.skills_card)
    private val summary: TextView = activity.findViewById(R.id.skills_summary)
    private val list: LinearLayout = activity.findViewById(R.id.skills_list)
    private val newSkill: Button = activity.findViewById(R.id.btn_skill_new)
    private val fetch: Button = activity.findViewById(R.id.btn_skills_fetch)
    private val editor: View = activity.findViewById(R.id.skill_editor)
    private val editorLabel: TextView = activity.findViewById(R.id.skill_editor_label)
    private val text: EditText = activity.findViewById(R.id.edit_skill)
    private val count: TextView = activity.findViewById(R.id.skill_count)
    private val save: Button = activity.findViewById(R.id.btn_skill_save)
    private val cancel: Button = activity.findViewById(R.id.btn_skill_cancel)
    private val result: TextView = activity.findViewById(R.id.skills_result)

    private var backend: AgentBackend? = null
    private var skills: SkillList? = null
    private var busy = false

    /** The skill open in the editor: [id] null is a new one. */
    private data class Editing(val id: String?, val name: String?, val version: Long?, val original: String)

    private var editing: Editing? = null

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
        newSkill.setOnClickListener { open(Editing(null, null, null, AgentSkills.NEW_SKILL)) }
        fetch.setOnClickListener { backend?.let { fetchList(it) } }
        cancel.setOnClickListener { close() }
        save.setOnClickListener { save() }
        render()
    }

    private val changed: Boolean
        get() = editing?.let { text.text.toString() != it.original } ?: false

    private val agentName: String
        get() = prefs.agentName.ifEmpty { Prefs.DEFAULT_AGENT_NAME }

    /**
     * Lists the skills of [agent], or hides the card when there is no agent
     * to ask. A skill open in the editor is kept.
     */
    fun load(agent: AgentBackend?) {
        backend = agent
        if (agent == null) {
            skills = null
            editing = null
            card.visibility = View.GONE
            return
        }
        card.visibility = View.VISIBLE
        if (editing != null || busy) return
        fetchList(agent)
    }

    private fun fetchList(agent: AgentBackend) {
        run({ agent.skills() }) { list, error ->
            if (list != null) {
                skills = list
            } else {
                skills = null
                show(error, ok = false)
            }
        }
    }

    private fun edit(skill: SkillInfo) {
        val agent = backend ?: return
        result.visibility = View.GONE
        run({ agent.skill(skill.id) }) { opened, error ->
            if (opened == null) {
                show(error, ok = false)
            } else {
                open(Editing(opened.skill.id, opened.skill.name, opened.skill.version, opened.skillMd))
            }
        }
    }

    private fun open(edit: Editing) {
        editing = edit
        filling = true
        text.setText(edit.original)
        filling = false
        result.visibility = View.GONE
        render()
        text.requestFocus()
    }

    private fun close() {
        editing = null
        filling = true
        text.setText("")
        filling = false
        render()
    }

    private fun save() {
        val agent = backend ?: return
        val edit = editing ?: return
        val draft = text.text.toString()
        run({ agent.saveSkill(edit.id, draft, edit.version) }) { saved, error ->
            if (saved == null) {
                // The edit stays open, so nothing typed is lost.
                show(error, ok = false)
                return@run
            }
            close()
            show(
                activity.getString(if (edit.id == null) R.string.skills_created else R.string.skills_saved, saved.name, agentName),
                ok = true,
            )
            fetchList(agent)
        }
    }

    private fun <T> run(call: () -> T, done: (T?, String) -> Unit) {
        busy = true
        render()
        try {
            network.execute {
                val outcome = runCatching(call)
                activity.runOnUiThread {
                    if (activity.isDestroyed) return@runOnUiThread
                    busy = false
                    done(outcome.getOrNull(), outcome.exceptionOrNull()?.message ?: activity.getString(R.string.skills_failed))
                    render()
                }
            }
        } catch (_: Exception) {
            // The screen is closing.
            busy = false
        }
    }

    private fun show(message: String, ok: Boolean) {
        result.text = message
        result.setTextColor(activity.getColor(if (ok) R.color.good_on_surface else R.color.bad_on_surface))
        result.visibility = View.VISIBLE
    }

    private fun render() {
        val known = skills
        val edit = editing
        summary.text = when {
            known == null && busy -> activity.getString(R.string.skills_loading)
            known == null -> ""
            known.skills.isEmpty() -> activity.getString(R.string.skills_none)
            known.limit != null -> activity.getString(R.string.skills_count_limit, known.skills.size, known.limit)
            else -> activity.resources.getQuantityString(R.plurals.skills_count, known.skills.size, known.skills.size)
        }
        renderList(known?.skills.orEmpty(), edit?.id)
        // Not while a new one is already open.
        newSkill.isEnabled = known != null && !busy && !known.atLimit && (edit == null || edit.id != null)
        fetch.isEnabled = backend != null && !busy

        editor.visibility = if (edit != null) View.VISIBLE else View.GONE
        if (edit != null) {
            editorLabel.text = if (edit.name == null) {
                activity.getString(R.string.skills_editor_new)
            } else {
                activity.getString(R.string.skills_editor_edit, edit.name)
            }
            val bytes = AgentSkills.bytes(text.text.toString())
            val numbers = NumberFormat.getIntegerInstance()
            count.text = activity.getString(R.string.skills_bytes, numbers.format(bytes), numbers.format(AgentSkills.MAX_BYTES))
            count.setTextColor(activity.getColor(if (bytes > AgentSkills.MAX_BYTES) R.color.bad_on_surface else R.color.txt_2_on_surface))
            text.isEnabled = !busy
            save.isEnabled = !busy && bytes <= AgentSkills.MAX_BYTES && text.text.isNotBlank() && (edit.id == null || changed)
            cancel.isEnabled = !busy
        }

        val notSaved = activity.getString(R.string.skills_not_saved)
        val atLimit = activity.getString(R.string.skills_at_limit)
        if (changed && result.visibility != View.VISIBLE) {
            result.text = notSaved
            result.setTextColor(activity.getColor(R.color.txt_2_on_surface))
            result.visibility = View.VISIBLE
        } else if (known?.atLimit == true && edit == null && result.visibility != View.VISIBLE) {
            result.text = atLimit
            result.setTextColor(activity.getColor(R.color.txt_2_on_surface))
            result.visibility = View.VISIBLE
        } else if (!changed && result.text.toString() == notSaved) {
            result.visibility = View.GONE
        } else if ((known?.atLimit != true || edit != null) && result.text.toString() == atLimit) {
            result.visibility = View.GONE
        }
    }

    /** One row per skill: its name, description and state, with Edit. */
    private fun renderList(items: List<SkillInfo>, openId: String?) {
        val inflater = LayoutInflater.from(activity)
        while (list.childCount > items.size) list.removeViewAt(list.childCount - 1)
        while (list.childCount < items.size) list.addView(inflater.inflate(R.layout.item_skill, list, false))
        items.forEachIndexed { i, skill ->
            val row = list.getChildAt(i)
            row.findViewById<TextView>(R.id.skill_name).text = skill.name
            row.findViewById<TextView>(R.id.skill_description).apply {
                text = skill.description
                visibility = if (skill.description.isEmpty()) View.GONE else View.VISIBLE
            }
            row.findViewById<TextView>(R.id.skill_state).apply {
                val state = when {
                    !skill.enabled && skill.fromGallery -> R.string.skills_off_from_gallery
                    !skill.enabled -> R.string.skills_off
                    skill.fromGallery -> R.string.skills_from_gallery
                    else -> 0
                }
                if (state == 0) visibility = View.GONE else {
                    setText(state)
                    visibility = View.VISIBLE
                }
            }
            row.findViewById<Button>(R.id.btn_skill_edit).apply {
                contentDescription = activity.getString(R.string.skills_edit_named, skill.name)
                isEnabled = !busy && openId != skill.id
                setOnClickListener { edit(skill) }
            }
        }
    }
}

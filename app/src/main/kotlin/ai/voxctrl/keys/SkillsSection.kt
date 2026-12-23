package ai.voxctrl.keys

import ai.voxctrl.keys.core.AgentBackend
import ai.voxctrl.keys.core.AgentSkills
import ai.voxctrl.keys.core.GallerySkill
import ai.voxctrl.keys.core.SkillInfo
import ai.voxctrl.keys.core.SkillList
import ai.voxctrl.keys.core.SkillSchedule
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import java.text.DateFormatSymbols
import java.text.NumberFormat
import java.util.Calendar
import java.util.concurrent.ExecutorService

/**
 * Settings → Vox AI Agent → What it knows about you → Skills: the skills the user taught the agent, the
 * same layout as the VoxCtrl desktop app. A dropdown of their names; the
 * picked skill's `SKILL.md` fills one box below. An edit shows Save skill
 * and Discard and locks the dropdown until one is tapped; New skill puts a
 * template in the box. Browse skills lists the agent's ready-made ones, to
 * copy into the user's own. Delete skill (under the box while nothing is
 * changed) asks first, then removes the picked skill for good. A save names the version the skill was opened at, so
 * one changed elsewhere since is refused rather than overwritten. Schedule
 * makes a skill run by itself on some days at a time, on the devices where
 * that is on (Run on this phone, [SkillSchedules]). The agent
 * keeps them (per account, shared with the desktop app); nothing is kept on
 * the phone. See docs/agent.md.
 */
class SkillsSection(
    private val activity: Activity,
    private val prefs: Prefs,
    private val network: ExecutorService,
) {
    private val card: View = activity.findViewById(R.id.skills_card)
    private val summary: TextView = activity.findViewById(R.id.skills_summary)
    private val picker: Spinner = activity.findViewById(R.id.spinner_skill)
    private val state: TextView = activity.findViewById(R.id.skill_state)
    private val newSkill: Button = activity.findViewById(R.id.btn_skill_new)
    private val fetch: Button = activity.findViewById(R.id.btn_skills_fetch)
    private val delete: Button = activity.findViewById(R.id.btn_skill_delete)
    private val editor: View = activity.findViewById(R.id.skill_editor)
    private val text: EditText = activity.findViewById(R.id.edit_skill)
    private val count: TextView = activity.findViewById(R.id.skill_count)
    private val save: Button = activity.findViewById(R.id.btn_skill_save)
    private val discard: Button = activity.findViewById(R.id.btn_skill_discard)
    private val result: TextView = activity.findViewById(R.id.skills_result)
    private val browse: Button = activity.findViewById(R.id.btn_skills_browse)
    private val galleryCard: View = activity.findViewById(R.id.gallery_card)
    private val galleryList: ViewGroup = activity.findViewById(R.id.gallery_list)
    private val schedule: Button = activity.findViewById(R.id.btn_skill_schedule)
    private val schedulesCard: View = activity.findViewById(R.id.schedules_card)
    private val runHere: Switch = activity.findViewById(R.id.switch_run_schedules)
    private val schedulesNote: HelpText = activity.findViewById(R.id.schedules_note)

    private var backend: AgentBackend? = null
    private var skills: SkillList? = null
    private var busy = false

    /** The skill whose text is in the box: [id] null is a new one. */
    private data class Open(val id: String?, val version: Long?, val original: String)

    private var open: Open? = null

    /** The agent's ready-made skills; empty until it has said, or when it has none. */
    private var gallery: List<GallerySkill> = emptyList()
    private var browsing = false

    /** The one being added, and why the last one could not be. */
    private var adding: String? = null
    private var notAdded: Pair<String, String>? = null

    /** The dropdown's entries: the skills, then null ("New skill (not saved)") while one is written. */
    private var entries: List<SkillInfo?> = emptyList()

    /** The dropdown position last shown, so a selection made from code is not taken for a pick. */
    private var shown = -1

    /** The skill shown before New skill, to go back to on Discard. */
    private var before: String? = null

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
        picker.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, index: Int, id: Long) {
                if (index == shown) return
                shown = index
                val skill = entries.getOrNull(index) ?: return
                result.visibility = View.GONE
                pick(skill.id)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        newSkill.setOnClickListener { startNew() }
        fetch.setOnClickListener { backend?.let { fetchList(it, open?.id) } }
        delete.setOnClickListener { confirmDelete() }
        discard.setOnClickListener { discardEdit() }
        save.setOnClickListener { saveSkill() }
        browse.setOnClickListener {
            browsing = !browsing
            notAdded = null
            render()
        }
        schedule.setOnClickListener { pickDays() }
        runHere.isChecked = prefs.runSchedules
        runHere.setOnCheckedChangeListener { _, on -> runOnThisPhone(on) }
        render()
    }

    private val isNew: Boolean
        get() = open?.let { it.id == null } ?: false

    private val changed: Boolean
        get() = open?.let { it.id == null || text.text.toString() != it.original } ?: false

    private val agentName: String
        get() = prefs.agentName.ifEmpty { Prefs.DEFAULT_AGENT_NAME }

    /**
     * Lists the skills of [agent], or hides the card when there is no agent
     * to ask. A skill being edited is kept.
     */
    fun load(agent: AgentBackend?) {
        backend = agent
        if (agent == null) {
            skills = null
            open = null
            card.visibility = View.GONE
            gallery = emptyList()
            browsing = false
            showGallery()
            return
        }
        card.visibility = View.VISIBLE
        if (changed || busy) return
        fetchList(agent, open?.id)
    }

    /** Fetches the list, then opens [keep] (or the first skill); [done] is shown once it is open. */
    private fun fetchList(agent: AgentBackend, keep: String?, done: String? = null) {
        val known = gallery
        run({
            val mine = agent.skills()
            // A schedule set here or elsewhere is planned at once.
            SkillSchedules.update(activity.applicationContext, mine.skills)
            // Without the gallery the user's own skills still show.
            mine to known.ifEmpty { runCatching { agent.gallery() }.getOrDefault(emptyList()) }
        }) { found, error ->
            val list = found?.first
            found?.let { gallery = it.second }
            if (list == null) {
                skills = null
                close()
                fillPicker()
                show(error, ok = false)
                return@run
            }
            skills = list
            // An earlier failure (say, before this phone had the data key) no longer applies.
            if (done == null) result.visibility = View.GONE
            val next = list.skills.firstOrNull { it.id == keep } ?: list.skills.firstOrNull()
            if (next == null) {
                close()
                fillPicker()
                done?.let { show(it, ok = true) }
            } else {
                fillPicker(next.id)
                pick(next.id, done)
            }
        }
    }

    /** Fills the box with one skill's text. [done] is shown once it is there. */
    private fun pick(id: String, done: String? = null) {
        val agent = backend ?: return
        run({ agent.skill(id) }) { opened, error ->
            if (opened == null) {
                close()
                show(error, ok = false)
            } else {
                setOpen(Open(opened.skill.id, opened.skill.version, opened.skillMd))
                done?.let { show(it, ok = true) }
            }
        }
    }

    private fun startNew() {
        before = open?.id
        setOpen(Open(null, null, AgentSkills.NEW_SKILL))
        fillPicker()
        result.visibility = View.GONE
        text.requestFocus()
    }

    private fun discardEdit() {
        val edit = open ?: return
        result.visibility = View.GONE
        if (edit.id != null) {
            fill(edit.original)
            return
        }
        // A new skill: back to the one shown before it.
        val back = before?.takeIf { id -> skills?.skills?.any { it.id == id } == true }
        close()
        fillPicker(back)
        back?.let { pick(it) }
    }

    private fun saveSkill() {
        val agent = backend ?: return
        val edit = open ?: return
        val draft = text.text.toString()
        run({ agent.saveSkill(edit.id, draft, edit.version) }) { saved, error ->
            if (saved == null) {
                // The edit stays open, so nothing typed is lost.
                show(error, ok = false)
                return@run
            }
            val done = activity.getString(
                if (edit.id == null) R.string.skills_created else R.string.skills_saved,
                saved.name,
                agentName,
            )
            close()
            fetchList(agent, saved.id, done)
        }
    }

    /** Deleting cannot be undone, so it asks first, naming the skill. */
    private fun confirmDelete() {
        val id = open?.id ?: return
        val name = skills?.skills?.firstOrNull { it.id == id }?.name ?: return
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.skills_delete_title, name))
            .setMessage(activity.getString(R.string.skills_delete_message, agentName))
            .setPositiveButton(R.string.skills_delete) { _, _ -> deleteSkill(id, name) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun deleteSkill(id: String, name: String) {
        val agent = backend ?: return
        // Nothing is open for editing once it is asked, so nothing typed is lost.
        if (open?.id != id || changed) return
        run({ agent.deleteSkill(id) }) { done, error ->
            if (done == null) {
                show(error, ok = false)
                return@run
            }
            close()
            fetchList(agent, null, activity.getString(R.string.skills_deleted, name, agentName))
        }
    }

    // ── Running by themselves ─────────────────────────────────────────────────

    private fun current(): SkillInfo? = open?.id?.let { id -> skills?.skills?.firstOrNull { it.id == id } }

    /** The days a skill runs on, then the time. */
    private fun pickDays() {
        val skill = current() ?: return
        val from = skill.schedule?.let(SkillSchedule::fromCron) ?: SkillSchedule.DEFAULT
        val days = from.days.toMutableSet()
        // The week starts where it does for the user; 0 is Sunday.
        val first = Calendar.getInstance().firstDayOfWeek - 1
        val order = List(7) { (first + it) % 7 }
        val names = DateFormatSymbols.getInstance().weekdays
        val builder = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.schedule_days_title, skill.name))
            .setMultiChoiceItems(order.map { names[it + 1] }.toTypedArray(), order.map { it in days }.toBooleanArray()) { dialog, at, on ->
                if (on) days += order[at] else days -= order[at]
                (dialog as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = days.isNotEmpty()
            }
            .setPositiveButton(R.string.schedule_pick_time) { _, _ ->
                TimePickerDialog(activity, { _, hour, minute ->
                    setSchedule(skill, SkillSchedule(days.toSet(), hour, minute).toCron())
                }, from.hour, from.minute, android.text.format.DateFormat.is24HourFormat(activity)).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
        if (skill.schedule != null) builder.setNeutralButton(R.string.schedule_off) { _, _ -> setSchedule(skill, null) }
        builder.show()
    }

    /** The schedule is a line of the skill's text, so it is saved as an edit of it. */
    private fun setSchedule(skill: SkillInfo, cron: String?) {
        val agent = backend ?: return
        if (busy || changed) return
        run({
            val now = agent.skill(skill.id)
            agent.saveSkill(skill.id, SkillSchedule.inSkill(now.skillMd, cron), now.skill.version)
        }) { saved, error ->
            if (saved == null) {
                show(error, ok = false)
                return@run
            }
            val done = when {
                cron == null -> activity.getString(R.string.schedule_removed, saved.name)
                prefs.runSchedules -> activity.getString(R.string.schedule_saved, saved.name, scheduleText(cron))
                else -> activity.getString(R.string.schedule_saved_not_here, saved.name, scheduleText(cron))
            }
            fetchList(agent, saved.id, done)
        }
    }

    /** "Weekdays at 8:00 AM". */
    private fun scheduleText(cron: String): String {
        val at = SkillSchedule.fromCron(cron) ?: return activity.getString(R.string.schedule_other)
        val time = android.text.format.DateFormat.getTimeFormat(activity).format(
            Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, at.hour)
                set(Calendar.MINUTE, at.minute)
            }.time,
        )
        return when {
            at.everyDay -> activity.getString(R.string.schedule_every_day, time)
            at.onWeekdays -> activity.getString(R.string.schedule_weekdays, time)
            else -> {
                val names = DateFormatSymbols.getInstance().shortWeekdays
                activity.getString(R.string.schedule_some_days, at.days.sorted().joinToString(", ") { names[it + 1] }, time)
            }
        }
    }

    private fun runOnThisPhone(on: Boolean) {
        if (on == prefs.runSchedules) return
        prefs.runSchedules = on
        val context = activity.applicationContext
        val known = skills?.skills.orEmpty()
        network.execute { SkillSchedules.update(context, known) }
        if (on && !ReminderAlarms.allowed(activity) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFY)
        }
        render()
    }

    private fun showSchedules() {
        val skill = current()
        val offered = prefs.schedulesOffered
        schedule.visibility = if (offered && skill?.enabled == true && !changed) View.VISIBLE else View.GONE
        schedule.isEnabled = !busy
        schedule.text = skill?.schedule?.let { activity.getString(R.string.schedule_now, scheduleText(it)) }
            ?: activity.getString(R.string.schedule_set)
        val any = skills?.skills.orEmpty().any { it.schedule != null }
        schedulesCard.visibility = if (offered && (any || prefs.runSchedules)) View.VISIBLE else View.GONE
        schedulesNote.set(
            activity.getString(R.string.schedule_note_short),
            activity.getString(R.string.schedule_note),
            warning = if (prefs.runSchedules && !ReminderAlarms.allowed(activity)) activity.getString(R.string.schedule_no_notifications) else null,
        )
    }

    /** Copies a ready-made skill into the user's own, and opens it. */
    private fun addFromGallery(skill: GallerySkill) {
        val agent = backend ?: return
        if (busy || changed) return
        adding = skill.slug
        notAdded = null
        run({ agent.addGallerySkill(skill.slug) }) { added, error ->
            adding = null
            if (added == null) {
                notAdded = skill.slug to error
                return@run
            }
            fetchList(agent, added.id, activity.getString(R.string.skills_created, added.name, agentName))
        }
    }

    private fun showGallery() {
        browse.visibility = if (gallery.isEmpty()) View.GONE else View.VISIBLE
        browse.setText(if (browsing) R.string.skills_browse_hide else R.string.skills_browse)
        galleryCard.visibility = if (browsing && gallery.isNotEmpty()) View.VISIBLE else View.GONE
        galleryList.removeAllViews()
        if (!browsing) return
        val mine = skills
        for (skill in gallery) {
            val row = activity.layoutInflater.inflate(R.layout.gallery_row, galleryList, false)
            row.findViewById<TextView>(R.id.gallery_name).text = skill.title
            row.findViewById<TextView>(R.id.gallery_description).text = skill.description
            notAdded?.takeIf { it.first == skill.slug }?.let { (_, why) ->
                val line = row.findViewById<TextView>(R.id.gallery_result)
                line.text = why
                line.setTextColor(activity.getColor(R.color.bad_on_surface))
                line.visibility = View.VISIBLE
            }
            val have = mine != null && skill.addedTo(mine.skills)
            val add = row.findViewById<Button>(R.id.btn_gallery_add)
            add.setText(
                when {
                    have -> R.string.gallery_added
                    adding == skill.slug -> R.string.gallery_adding
                    else -> R.string.gallery_add
                },
            )
            if (!have) add.contentDescription = activity.getString(R.string.gallery_add_label, skill.title)
            add.isEnabled = !have && mine != null && !mine.atLimit && !busy && !changed
            add.setOnClickListener { addFromGallery(skill) }
            galleryList.addView(row)
        }
    }

    private fun setOpen(value: Open) {
        open = value
        fill(value.original)
    }

    private fun close() {
        open = null
        fill("")
    }

    private fun fill(value: String) {
        filling = true
        text.setText(value)
        filling = false
        render()
    }

    /** The dropdown's entries for the list as it is, with [selectId] (or the new skill) picked. */
    private fun fillPicker(selectId: String? = open?.id) {
        val list = skills?.skills.orEmpty()
        entries = if (isNew) list + listOf(null) else list
        val labels = if (entries.isEmpty()) {
            listOf(activity.getString(R.string.skills_none_item))
        } else {
            entries.map { skill ->
                when {
                    skill == null -> activity.getString(R.string.skills_new_item)
                    skill.enabled -> skill.name
                    else -> activity.getString(R.string.skills_off_item, skill.name)
                }
            }
        }
        // As in ReplyVoiceSection: the one-line item for the closed box, the
        // taller row for the open list, and setSelection(i) (not (i, false)).
        picker.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_item, labels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        shown = if (isNew) entries.size - 1 else entries.indexOfFirst { it?.id == selectId }.coerceAtLeast(0)
        picker.setSelection(shown)
        render()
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
        showGallery()
        showSchedules()
        val known = skills
        val edit = open
        summary.text = when {
            known == null && busy -> activity.getString(R.string.skills_loading)
            known == null -> ""
            known.skills.isEmpty() -> activity.getString(R.string.skills_none)
            known.limit != null -> activity.getString(R.string.skills_count_limit, known.skills.size, known.limit)
            else -> activity.resources.getQuantityString(R.plurals.skills_count, known.skills.size, known.skills.size)
        }
        picker.visibility = if (known != null && entries.isNotEmpty()) View.VISIBLE else View.GONE
        picker.isEnabled = !busy && !changed

        val current = if (edit == null || isNew) null else entries.firstOrNull { it?.id == edit.id }
        val parts = listOfNotNull(
            current?.description?.takeIf { it.isNotEmpty() },
            current?.takeIf { !it.enabled }?.let { activity.getString(R.string.skills_state_off) },
            current?.takeIf { it.fromGallery }?.let { activity.getString(R.string.skills_state_gallery) },
        )
        state.text = parts.joinToString(" · ")
        state.visibility = if (parts.isEmpty()) View.GONE else View.VISIBLE

        newSkill.isEnabled = known != null && !busy && !known.atLimit && !changed
        fetch.isEnabled = backend != null && !busy && !changed

        editor.visibility = if (edit != null) View.VISIBLE else View.GONE
        val bytes = AgentSkills.bytes(text.text.toString())
        val numbers = NumberFormat.getIntegerInstance()
        count.text = activity.getString(R.string.skills_bytes, numbers.format(bytes), numbers.format(AgentSkills.MAX_BYTES))
        count.setTextColor(activity.getColor(if (bytes > AgentSkills.MAX_BYTES) R.color.bad_on_surface else R.color.txt_2_on_surface))
        text.isEnabled = edit != null && !busy
        save.visibility = if (changed) View.VISIBLE else View.GONE
        discard.visibility = if (changed) View.VISIBLE else View.GONE
        save.isEnabled = !busy && bytes <= AgentSkills.MAX_BYTES && text.text.isNotBlank()
        discard.isEnabled = !busy
        // Under the box in place of Save and Discard: an edit is saved or discarded first.
        delete.visibility = if (edit?.id != null && !changed) View.VISIBLE else View.GONE
        delete.isEnabled = !busy

        val notSaved = activity.getString(R.string.skills_not_saved)
        val atLimit = activity.getString(R.string.skills_at_limit)
        if (changed && result.visibility != View.VISIBLE) {
            result.text = notSaved
            result.setTextColor(activity.getColor(R.color.txt_2_on_surface))
            result.visibility = View.VISIBLE
        } else if (!changed && known?.atLimit == true && result.visibility != View.VISIBLE) {
            result.text = atLimit
            result.setTextColor(activity.getColor(R.color.txt_2_on_surface))
            result.visibility = View.VISIBLE
        } else if (!changed && result.text.toString() == notSaved) {
            result.visibility = View.GONE
        } else if (known?.atLimit != true && result.text.toString() == atLimit) {
            result.visibility = View.GONE
        }
    }

    private companion object {
        const val REQUEST_NOTIFY = 72
    }
}

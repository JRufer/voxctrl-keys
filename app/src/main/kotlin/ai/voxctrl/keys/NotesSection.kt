package ai.voxctrl.keys

import ai.voxctrl.keys.core.RecordedNote
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.format.DateUtils
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView

/**
 * The Recording notes page: a button that records a meeting or a memo
 * ([RecordNotesService]), and the notes made so far. Tapping one shows it in
 * place of the list, with its summary, decisions, suggested to-dos to pick
 * from and transcript, to copy, share or delete. See docs/recording-notes.md.
 */
class NotesSection(
    private val activity: Activity,
    private val prefs: Prefs,
    /** What the page's row says, or whether it shows at all, has changed. */
    private val onChange: () -> Unit,
) {
    private val recordCard: View = activity.findViewById(R.id.notes_record_card)
    private val record: Button = activity.findViewById(R.id.btn_notes_record)
    private val stop: Button = activity.findViewById(R.id.btn_notes_stop)
    private val state: TextView = activity.findViewById(R.id.notes_state)
    private val message: TextView = activity.findViewById(R.id.notes_message)
    private val listCard: View = activity.findViewById(R.id.notes_list_card)
    private val list: ViewGroup = activity.findViewById(R.id.notes_list)
    private val detail: View = activity.findViewById(R.id.note_card)
    private val title: TextView = activity.findViewById(R.id.note_title)
    private val date: TextView = activity.findViewById(R.id.note_date)
    private val problem: TextView = activity.findViewById(R.id.note_problem)
    private val write: Button = activity.findViewById(R.id.btn_note_write)
    private val body: View = activity.findViewById(R.id.note_body)
    private val summary: TextView = activity.findViewById(R.id.note_summary)
    private val decisionsHeading: View = activity.findViewById(R.id.note_decisions_heading)
    private val decisions: TextView = activity.findViewById(R.id.note_decisions)
    private val todosGroup: View = activity.findViewById(R.id.note_todos_group)
    private val todosNote: TextView = activity.findViewById(R.id.note_todos_note)
    private val todos: ViewGroup = activity.findViewById(R.id.note_todos)
    private val addTodos: Button = activity.findViewById(R.id.btn_note_add_todos)
    private val todosResult: TextView = activity.findViewById(R.id.note_todos_result)
    private val transcriptButton: Button = activity.findViewById(R.id.btn_note_transcript)
    private val delete: Button = activity.findViewById(R.id.btn_note_delete)
    private val transcript: TextView = activity.findViewById(R.id.note_transcript)

    private var notes: List<RecordedNote> = emptyList()

    /** The note shown in place of the list; null for the list. */
    private var open: String? = null

    /** Suggested to-dos of the open note ticked but not added yet. */
    private val picked = mutableSetOf<Int>()
    private var adding = false
    private var transcriptOpen = false

    private val clock = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            clock.removeCallbacks(this)
            showRecording()
            if (attached && RecordNotesService.current?.recording == true) clock.postDelayed(this, 1000)
        }
    }

    private var attached = false
    private val changed: () -> Unit = { read() }

    init {
        record.setOnClickListener { start() }
        stop.setOnClickListener { RecordNotesService.stop() }
        write.setOnClickListener { writeAgain() }
        addTodos.setOnClickListener { addPicked() }
        transcriptButton.setOnClickListener {
            transcriptOpen = !transcriptOpen
            render()
        }
        activity.findViewById<Button>(R.id.btn_note_back).setOnClickListener { closeNote() }
        activity.findViewById<Button>(R.id.btn_note_copy).setOnClickListener { copy() }
        activity.findViewById<Button>(R.id.btn_note_share).setOnClickListener { share() }
        delete.setOnClickListener { confirmDelete() }
        render()
    }

    /** Whether the page has anything to offer: an agent that writes notes, or notes made before. */
    fun shown(): Boolean = prefs.notesOffered || RecordNotesService.current != null || Notes.any(activity)

    fun rowSummary(): String = when {
        RecordNotesService.current?.recording == true -> activity.getString(R.string.sum_notes_recording)
        RecordNotesService.current != null -> activity.getString(R.string.notes_finishing)
        notes.isNotEmpty() -> activity.resources.getQuantityString(R.plurals.sum_notes_count, notes.size, notes.size)
        else -> activity.getString(R.string.sum_notes)
    }

    /** The agent has said whether it writes notes, or has been switched off or on. */
    fun refresh() = showRecording()

    /** While the screen is in front the page follows the recording. */
    fun attach(on: Boolean) {
        if (on == attached) return
        attached = on
        if (on) {
            Notes.listen(changed)
            read()
        } else {
            Notes.stopListening(changed)
            clock.removeCallbacks(tick)
        }
    }

    /** Shows one note, from its notification; "" is the list. */
    fun openNote(id: String) {
        open = id.ifEmpty { null }
        picked.clear()
        adding = false
        transcriptOpen = false
        todosResult.visibility = View.GONE
        render()
    }

    /** Back from a note to the list. False when the list is what is showing. */
    fun closeNote(): Boolean {
        if (open == null) return false
        openNote("")
        return true
    }

    private fun read() {
        Notes.worker.execute {
            val found = Notes.store(activity).list()
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                notes = found
                if (found.none { it.id == open } && open != null) openNote("") else render()
                tick.run()
                onChange()
            }
        }
    }

    // ── Recording ─────────────────────────────────────────────────────────────

    private fun start() {
        if (!RecordNotesService.canTranscribe(activity)) {
            say(activity.getString(R.string.notes_needs_dictation))
            return
        }
        // The notification is how the recording is stopped with the screen off.
        val wanted = listOfNotNull(
            Manifest.permission.RECORD_AUDIO.takeIf { !allowed(it) },
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.POST_NOTIFICATIONS.takeIf { !allowed(it) }
            } else {
                null
            },
        )
        if (wanted.isEmpty()) RecordNotesService.start(activity) else activity.requestPermissions(wanted.toTypedArray(), REQUEST_RECORD)
    }

    private fun allowed(permission: String) = activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** Android's answer to the permissions asked for by Record notes. True when it was ours. */
    fun onPermissionResult(requestCode: Int): Boolean {
        if (requestCode != REQUEST_RECORD) return false
        if (allowed(Manifest.permission.RECORD_AUDIO)) {
            RecordNotesService.start(activity)
        } else {
            say(activity.getString(R.string.notes_needs_microphone))
        }
        return true
    }

    private fun say(text: String?) {
        message.text = text
        message.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    private fun showRecording() {
        val now = RecordNotesService.current
        // Out of the way of a note being read, but never while recording.
        recordCard.visibility = if (now != null || (prefs.notesOffered && open == null)) View.VISIBLE else View.GONE
        record.visibility = if (now == null) View.VISIBLE else View.GONE
        stop.visibility = if (now?.recording == true) View.VISIBLE else View.GONE
        state.visibility = if (now == null) View.GONE else View.VISIBLE
        state.text = when {
            now == null -> ""
            now.recording -> activity.getString(
                R.string.notes_recording_time, DateUtils.formatElapsedTime((SystemClock.elapsedRealtime() - now.since) / 1000),
            )
            else -> activity.getString(R.string.notes_finishing_long)
        }
        if (now != null || RecordNotesService.message != null) say(RecordNotesService.message)
    }

    // ── The notes ─────────────────────────────────────────────────────────────

    private fun render() {
        showRecording()
        val note = notes.firstOrNull { it.id == open }
        detail.visibility = if (note == null) View.GONE else View.VISIBLE
        listCard.visibility = if (note == null && notes.isNotEmpty()) View.VISIBLE else View.GONE
        if (note == null) showList() else showNote(note)
    }

    private fun recordingNow(note: RecordedNote) = RecordNotesService.current?.id == note.id

    private fun showList() {
        list.removeAllViews()
        for (note in notes) {
            val row = activity.layoutInflater.inflate(R.layout.settings_row, list, false)
            row.findViewById<View>(R.id.row_icon).visibility = View.GONE
            row.setPadding(0, 0, 0, 0)
            ((row.findViewById<View>(R.id.row_title).parent as View).layoutParams as ViewGroup.MarginLayoutParams).marginStart = 0
            row.findViewById<TextView>(R.id.row_title).text = Notes.title(activity, note)
            row.findViewById<TextView>(R.id.row_summary).text = when {
                recordingNow(note) -> rowSummary()
                Notes.beingWritten(note.id) -> activity.getString(R.string.notes_writing)
                note.notes == null -> activity.getString(R.string.notes_row_unwritten, length(note))
                else -> activity.getString(R.string.notes_row, Notes.date(activity, note), length(note))
            }
            row.setOnClickListener { openNote(note.id) }
            list.addView(row)
        }
    }

    private fun length(note: RecordedNote) =
        if (note.seconds < 60) {
            activity.resources.getQuantityString(R.plurals.notes_seconds, note.seconds, note.seconds)
        } else {
            activity.resources.getQuantityString(R.plurals.notes_minutes, note.seconds / 60, note.seconds / 60)
        }

    private fun showNote(note: RecordedNote) {
        val made = note.notes
        val busy = recordingNow(note) || Notes.beingWritten(note.id)
        title.text = Notes.title(activity, note)
        date.text = activity.getString(R.string.notes_row, Notes.date(activity, note), length(note))

        val told = listOfNotNull(
            when {
                Notes.beingWritten(note.id) -> activity.getString(R.string.notes_writing_long)
                recordingNow(note) -> rowSummary()
                made != null -> null
                note.problem != null -> activity.getString(R.string.notes_problem, note.problem)
                !note.complete -> activity.getString(R.string.notes_cut_short)
                else -> activity.getString(R.string.notes_unwritten)
            },
            note.missed.takeIf { it > 0 }?.let { activity.resources.getQuantityString(R.plurals.notes_missed, it, it) },
        )
        problem.text = told.joinToString("\n\n")
        problem.visibility = if (told.isEmpty()) View.GONE else View.VISIBLE
        write.visibility = if (made == null && !busy && note.transcript.isNotEmpty() && prefs.notesOffered) View.VISIBLE else View.GONE

        body.visibility = if (made == null) View.GONE else View.VISIBLE
        summary.text = made?.summary.orEmpty()
        val decided = made?.decisions.orEmpty()
        decisionsHeading.visibility = if (decided.isEmpty()) View.GONE else View.VISIBLE
        decisions.visibility = decisionsHeading.visibility
        decisions.text = decided.joinToString("\n") { "• $it" }
        showTodos(note)

        delete.isEnabled = !busy
        transcriptButton.visibility = if (note.transcript.isEmpty()) View.GONE else View.VISIBLE
        transcriptButton.setText(if (transcriptOpen) R.string.notes_transcript_hide else R.string.notes_transcript_show)
        transcript.visibility = if (transcriptOpen) View.VISIBLE else View.GONE
        // Up to a few hours of text: laid out only when it is asked for.
        transcript.text = if (transcriptOpen) note.transcript else ""
    }

    private fun showTodos(note: RecordedNote) {
        val suggested = note.notes?.todos.orEmpty()
        val canAdd = prefs.notesOffered && prefs.hostedTaskCreate
        todosGroup.visibility = if (suggested.isEmpty()) View.GONE else View.VISIBLE
        todosNote.visibility = if (canAdd) View.VISIBLE else View.GONE
        todos.removeAllViews()
        suggested.forEachIndexed { at, todo ->
            val box = activity.layoutInflater.inflate(R.layout.note_todo, todos, false) as CheckBox
            val done = at in note.added
            box.text = if (done) activity.getString(R.string.notes_todo_added, todo) else todo
            box.isChecked = done || at in picked
            box.isEnabled = canAdd && !done && !adding
            box.setOnCheckedChangeListener { _, on ->
                if (on) picked += at else picked -= at
                addTodos.isEnabled = picked.isNotEmpty()
            }
            todos.addView(box)
        }
        addTodos.visibility = if (canAdd && suggested.indices.any { it !in note.added }) View.VISIBLE else View.GONE
        addTodos.isEnabled = picked.isNotEmpty() && !adding
    }

    private fun writeAgain() {
        val id = open ?: return
        write.visibility = View.GONE
        Notes.worker.execute { Notes.write(activity.applicationContext, id) }
    }

    /** Adds the ticked to-dos to the agent's list, one by one: one that was added is never sent again. */
    private fun addPicked() {
        val note = notes.firstOrNull { it.id == open } ?: return
        val chosen = picked.sorted()
        val client = prefs.hostedClient() ?: return
        adding = true
        todosResult.visibility = View.GONE
        render()
        Notes.worker.execute {
            var added = 0
            var error: String? = null
            for (at in chosen) {
                try {
                    client.addTask(note.notes?.todos?.getOrNull(at) ?: continue)
                    Notes.store(activity).update(note.id) { it.copy(added = it.added + at) }
                    added++
                } catch (e: Exception) {
                    error = e.message ?: activity.getString(R.string.skills_failed)
                    break
                }
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                if (open == note.id) {
                    adding = false
                    picked.removeAll(chosen.take(added).toSet())
                    todosResult.text = error?.let { activity.getString(R.string.notes_todos_failed, it) }
                        ?: activity.resources.getQuantityString(R.plurals.notes_todos_added, added, added)
                    todosResult.setTextColor(activity.getColor(if (error == null) R.color.good_on_surface else R.color.bad_on_surface))
                    todosResult.visibility = View.VISIBLE
                }
                read()
            }
        }
    }

    private fun asText(): String? = notes.firstOrNull { it.id == open }?.let { note ->
        note.markdown(
            Notes.title(activity, note),
            RecordedNote.Headings(
                activity.getString(R.string.notes_decisions),
                activity.getString(R.string.notes_todos),
                activity.getString(R.string.notes_transcript),
            ),
        )
    }

    private fun copy() {
        val text = asText() ?: return
        activity.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(title.text, text))
    }

    private fun share() {
        val text = asText() ?: return
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, title.text.toString())
            .putExtra(Intent.EXTRA_TEXT, text)
        activity.startActivity(Intent.createChooser(send, null))
    }

    private fun confirmDelete() {
        val note = notes.firstOrNull { it.id == open }?.takeIf { !recordingNow(it) } ?: return
        AlertDialog.Builder(activity)
            .setTitle(R.string.notes_delete_title)
            .setMessage(R.string.notes_delete_message)
            .setPositiveButton(R.string.notes_delete) { _, _ ->
                Notes.worker.execute {
                    Notes.store(activity).delete(note.id)
                    Notes.changed()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private companion object {
        const val REQUEST_RECORD = 71
    }
}

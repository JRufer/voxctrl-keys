package ai.voxctrl.keys

import ai.voxctrl.keys.core.Repeat
import ai.voxctrl.keys.core.ServerClient
import ai.voxctrl.keys.core.Todo
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.ExecutorService

/**
 * The To-dos page: the list Vox AI keeps, by when each is due, to tick,
 * change and add to without asking it. The same list on every device of the
 * account; nothing is kept on the phone. See docs/daily.md.
 */
class TodosSection(
    private val activity: Activity,
    private val prefs: Prefs,
    private val network: ExecutorService,
) {
    private val listCard: View = activity.findViewById(R.id.todos_card)
    private val list: ViewGroup = activity.findViewById(R.id.todos_list)
    private val state: TextView = activity.findViewById(R.id.todos_state)
    private val message: TextView = activity.findViewById(R.id.todos_message)
    private val add: Button = activity.findViewById(R.id.btn_todo_new)
    private val again: Button = activity.findViewById(R.id.btn_todos_fetch)
    private val form: View = activity.findViewById(R.id.todo_card)
    private val formTitle: TextView = activity.findViewById(R.id.todo_heading)
    private val title: EditText = activity.findViewById(R.id.edit_todo_title)
    private val notes: EditText = activity.findViewById(R.id.edit_todo_notes)
    private val due: Button = activity.findViewById(R.id.btn_todo_due)
    private val noDue: Button = activity.findViewById(R.id.btn_todo_no_due)
    private val repeatGroup: View = activity.findViewById(R.id.todo_repeat_group)
    private val repeat: Spinner = activity.findViewById(R.id.spinner_todo_repeat)
    private val save: Button = activity.findViewById(R.id.btn_todo_save)
    private val delete: Button = activity.findViewById(R.id.btn_todo_delete)
    private val problem: TextView = activity.findViewById(R.id.todo_problem)

    private var todos: List<Todo>? = null
    private var busy = false

    /** The to-do in the form: [todo] null is a new one. */
    private class Editing(val todo: Todo?) {
        var dueAt: Instant? = todo?.dueAt
    }

    private var editing: Editing? = null

    init {
        repeat.adapter = ArrayAdapter(
            activity,
            android.R.layout.simple_spinner_item,
            listOf(activity.getString(R.string.todo_repeat_never)) + Repeat.values().map { repeatName(activity, it) },
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        add.setOnClickListener { edit(null) }
        again.setOnClickListener { load() }
        due.setOnClickListener { pickDue() }
        noDue.setOnClickListener {
            editing?.dueAt = null
            render()
        }
        save.setOnClickListener { save() }
        delete.setOnClickListener { confirmDelete() }
        activity.findViewById<Button>(R.id.btn_todo_cancel).setOnClickListener { close() }
        render()
    }

    /** Asks the agent for the list, when the page opens and when the app comes back to it. */
    fun load() {
        if (!prefs.todosOffered || busy) return
        ask({ it.todos() }) { todos = it }
    }

    /** Back from the form to the list. False when the list is what is showing. */
    fun close(): Boolean {
        if (editing == null) return false
        editing = null
        activity.currentFocus?.clearFocus()
        render()
        return true
    }

    private fun edit(todo: Todo?) {
        editing = Editing(todo)
        title.setText(todo?.title.orEmpty())
        notes.setText(todo?.notes.orEmpty())
        repeat.setSelection(todo?.repeat?.let { it.ordinal + 1 } ?: 0)
        say(null)
        render()
        if (todo == null) title.requestFocus()
    }

    private fun pickDue() {
        val now = editing ?: return
        val from = now.dueAt?.atZone(ZoneId.systemDefault())
            ?: ZonedDateTime.now().plusHours(1).withMinute(0).withSecond(0).withNano(0)
        DatePickerDialog(activity, { _, year, month, day ->
            TimePickerDialog(activity, { _, hour, minute ->
                now.dueAt = ZonedDateTime.of(year, month + 1, day, hour, minute, 0, 0, ZoneId.systemDefault()).toInstant()
                render()
            }, from.hour, from.minute, DateFormat.is24HourFormat(activity)).show()
        }, from.year, from.monthValue - 1, from.dayOfMonth).show()
    }

    private fun save() {
        val now = editing ?: return
        val body = try {
            Todo.body(
                title.text.toString(),
                notes.text.toString(),
                now.dueAt,
                Repeat.values().getOrNull(repeat.selectedItemPosition - 1)?.takeIf { now.dueAt != null },
                editing = now.todo != null,
                repeats = prefs.hostedTaskRepeat,
            )
        } catch (e: Exception) {
            return say(e.message)
        }
        change { it.saveTodo(now.todo?.id, body) }
    }

    private fun confirmDelete() {
        val todo = editing?.todo ?: return
        AlertDialog.Builder(activity)
            .setTitle(R.string.todo_delete_title)
            .setMessage(if (todo.repeat == null) R.string.todo_delete_message else R.string.todo_delete_message_repeat)
            .setPositiveButton(R.string.notes_delete) { _, _ -> change { it.deleteTodo(todo.id) } }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Changes something, then shows the list as the agent has it. */
    private fun change(what: (ServerClient) -> Unit) = ask({
        what(it)
        it.todos()
    }) {
        editing = null
        activity.currentFocus?.clearFocus()
        todos = it
        // Its notification moves with it.
        ReminderAlarms.sync(activity)
    }

    private fun <T> ask(call: (ServerClient) -> T, done: (T) -> Unit) {
        if (busy) return
        busy = true
        say(null)
        render()
        try {
            network.execute {
                val answer = runCatching { call(prefs.hostedClient() ?: error(activity.getString(R.string.notes_no_agent))) }
                activity.runOnUiThread {
                    if (activity.isDestroyed) return@runOnUiThread
                    busy = false
                    answer.onSuccess(done).onFailure { say(it.message ?: activity.getString(R.string.skills_failed)) }
                    render()
                }
            }
        } catch (_: Exception) {
            busy = false // The screen is closing.
        }
    }

    private fun say(text: String?) {
        for (line in listOf(message, problem)) {
            line.text = text
            line.visibility = if (text == null) View.GONE else View.VISIBLE
        }
    }

    private fun render() {
        val now = editing
        listCard.visibility = if (now == null) View.VISIBLE else View.GONE
        form.visibility = if (now == null) View.GONE else View.VISIBLE
        add.isEnabled = !busy
        again.isEnabled = !busy
        val known = todos
        state.text = when {
            known == null -> activity.getString(if (busy) R.string.todos_loading else R.string.agent_missing)
            known.isEmpty() -> activity.getString(R.string.todos_none)
            else -> ""
        }
        state.visibility = if (known.isNullOrEmpty()) View.VISIBLE else View.GONE
        if (now == null) showList(known.orEmpty()) else showForm(now)
    }

    private fun showForm(now: Editing) {
        formTitle.setText(if (now.todo == null) R.string.todo_new else R.string.todo_edit)
        due.text = now.dueAt?.let { whenText(activity, it) } ?: activity.getString(R.string.todo_no_due)
        // The agent keeps the time a to-do has: it can be moved, not taken away.
        noDue.visibility = if (now.dueAt != null && now.todo?.dueAt == null) View.VISIBLE else View.GONE
        repeatGroup.visibility = if (prefs.hostedTaskRepeat) View.VISIBLE else View.GONE
        repeat.isEnabled = now.dueAt != null && !busy
        save.isEnabled = !busy
        delete.isEnabled = !busy
        delete.visibility = if (now.todo == null) View.GONE else View.VISIBLE
    }

    private fun showList(todos: List<Todo>) {
        list.removeAllViews()
        val now = ZonedDateTime.now()
        for ((group, these) in todos.groupBy { it.group(now) }.toSortedMap()) {
            val heading = activity.layoutInflater.inflate(R.layout.todo_heading, list, false) as TextView
            heading.setText(
                when (group) {
                    Todo.Group.OVERDUE -> R.string.todos_overdue
                    Todo.Group.TODAY -> R.string.todos_today
                    Todo.Group.LATER -> R.string.todos_later
                    Todo.Group.NO_DATE -> R.string.todos_no_date
                },
            )
            list.addView(heading)
            for (todo in these) list.addView(row(todo))
        }
    }

    private fun row(todo: Todo): View {
        val row = activity.layoutInflater.inflate(R.layout.todo_row, list, false)
        row.findViewById<TextView>(R.id.todo_title).text = todo.title
        val about = listOfNotNull(
            todo.dueAt?.let { whenText(activity, it) },
            todo.repeat?.let { repeatName(activity, it) },
            todo.notes.ifBlank { null },
        )
        val line = row.findViewById<TextView>(R.id.todo_about)
        line.text = about.joinToString(" · ")
        line.visibility = if (about.isEmpty()) View.GONE else View.VISIBLE
        row.findViewById<View>(R.id.todo_text).setOnClickListener { edit(todo) }
        val tick = row.findViewById<CheckBox>(R.id.todo_done)
        tick.isEnabled = !busy
        tick.contentDescription =
            activity.getString(if (todo.repeat == null) R.string.todo_done else R.string.todo_done_once, todo.title)
        tick.setOnClickListener { change { it.finishTodo(todo.id) } }
        return row
    }

    companion object {
        /** "Today, 5:00 PM", "Tue, Dec 29, 9:00 AM". */
        fun whenText(context: Context, at: Instant): String {
            val day = if (DateUtils.isToday(at.toEpochMilli())) {
                context.getString(R.string.todos_today)
            } else {
                DateUtils.formatDateTime(
                    context, at.toEpochMilli(),
                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL,
                )
            }
            return context.getString(R.string.daily_day_and_time, day, DateUtils.formatDateTime(context, at.toEpochMilli(), DateUtils.FORMAT_SHOW_TIME))
        }

        fun repeatName(context: Context, repeat: Repeat): String = context.getString(
            when (repeat) {
                Repeat.DAILY -> R.string.todo_repeat_daily
                Repeat.WEEKDAYS -> R.string.todo_repeat_weekdays
                Repeat.WEEKLY -> R.string.todo_repeat_weekly
                Repeat.MONTHLY -> R.string.todo_repeat_monthly
            },
        )
    }
}

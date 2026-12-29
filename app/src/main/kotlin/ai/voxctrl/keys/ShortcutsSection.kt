package ai.voxctrl.keys

import ai.voxctrl.keys.core.Shortcut
import ai.voxctrl.keys.core.Shortcuts
import android.app.Activity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Settings → Voice shortcuts: names, and what "insert" and the name types.
 * The list, or the form for one of them. Kept on this phone only. See
 * docs/voice-commands.md.
 */
class ShortcutsSection(private val activity: Activity, private val prefs: Prefs) {
    private val listCard: View = activity.findViewById(R.id.shortcuts_card)
    private val list: LinearLayout = activity.findViewById(R.id.shortcuts_list)
    private val none: View = activity.findViewById(R.id.shortcuts_none)
    private val form: View = activity.findViewById(R.id.shortcut_card)
    private val formTitle: TextView = activity.findViewById(R.id.shortcut_heading)
    private val name: EditText = activity.findViewById(R.id.edit_shortcut_name)
    private val text: EditText = activity.findViewById(R.id.edit_shortcut_text)
    private val problem: TextView = activity.findViewById(R.id.shortcut_problem)
    private val delete: Button = activity.findViewById(R.id.btn_shortcut_delete)

    private var open = false

    /** The one being changed; null for a new one. */
    private var editing: Shortcut? = null

    init {
        activity.findViewById<Button>(R.id.btn_shortcut_new).setOnClickListener { edit(null) }
        activity.findViewById<Button>(R.id.btn_shortcut_save).setOnClickListener { save() }
        activity.findViewById<Button>(R.id.btn_shortcut_cancel).setOnClickListener { close() }
        delete.setOnClickListener {
            prefs.shortcuts = prefs.shortcuts - listOfNotNull(editing).toSet()
            close()
        }
        render()
    }

    /** Back from the form to the list. False when the list is what is showing. */
    fun close(): Boolean {
        if (!open) return false
        open = false
        editing = null
        activity.currentFocus?.clearFocus()
        render()
        return true
    }

    private fun edit(shortcut: Shortcut?) {
        open = true
        editing = shortcut
        name.setText(shortcut?.name.orEmpty())
        text.setText(shortcut?.text.orEmpty())
        say(null)
        render()
        if (shortcut == null) name.requestFocus()
    }

    private fun save() {
        val called = Shortcuts.tidyName(name.text.toString())
        val typed = text.text.toString().trim()
        val others = prefs.shortcuts.filter { it != editing }
        when {
            !Shortcuts.sayable(called) -> say(R.string.shortcut_no_name)
            typed.isEmpty() -> say(R.string.shortcut_no_text)
            others.any { Shortcuts.same(it.name, called) } -> say(R.string.shortcut_taken)
            else -> {
                prefs.shortcuts = (others + Shortcut(called, typed)).sortedBy { it.name.lowercase() }
                close()
            }
        }
    }

    private fun say(message: Int?) {
        problem.text = message?.let { activity.getString(it) }
        problem.visibility = if (message == null) View.GONE else View.VISIBLE
    }

    private fun render() {
        listCard.visibility = if (open) View.GONE else View.VISIBLE
        form.visibility = if (open) View.VISIBLE else View.GONE
        formTitle.setText(if (editing == null) R.string.shortcut_new else R.string.shortcut_edit)
        delete.visibility = if (editing == null) View.GONE else View.VISIBLE
        val shortcuts = prefs.shortcuts
        none.visibility = if (shortcuts.isEmpty()) View.VISIBLE else View.GONE
        list.removeAllViews()
        for (shortcut in shortcuts) {
            val row = activity.layoutInflater.inflate(R.layout.settings_row, list, false)
            row.findViewById<View>(R.id.row_icon).visibility = View.GONE
            row.setPadding(0, 0, 0, 0)
            ((row.findViewById<View>(R.id.row_title).parent as View).layoutParams as LinearLayout.LayoutParams).marginStart = 0
            row.findViewById<TextView>(R.id.row_title).text = activity.getString(R.string.shortcut_said, shortcut.name)
            row.findViewById<TextView>(R.id.row_summary).text = shortcut.text.replace('\n', ' ')
            row.setOnClickListener { edit(shortcut) }
            list.addView(row)
        }
    }
}

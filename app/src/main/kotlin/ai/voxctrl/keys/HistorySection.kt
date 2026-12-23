package ai.voxctrl.keys

import ai.voxctrl.keys.core.PastConversation
import ai.voxctrl.keys.core.PastMessages
import ai.voxctrl.keys.core.Retention
import ai.voxctrl.keys.core.ServerClient
import ai.voxctrl.keys.core.Speakable
import android.app.Activity
import android.app.AlertDialog
import android.media.AudioManager
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import java.util.concurrent.ExecutorService

/**
 * The Past conversations page: what was said to Vox AI and what it answered,
 * as the service keeps it, to read, go on with or delete, and how long it is
 * kept. The search looks through the list on the phone. A scheduled skill's
 * notification opens its conversation here and reads the reply aloud.
 * Nothing is kept on the phone. See docs/daily.md.
 */
class HistorySection(
    private val activity: Activity,
    private val prefs: Prefs,
    private val network: ExecutorService,
) {
    private val listCard: View = activity.findViewById(R.id.history_card)
    private val search: EditText = activity.findViewById(R.id.edit_history_search)
    private val list: ViewGroup = activity.findViewById(R.id.history_list)
    private val state: TextView = activity.findViewById(R.id.history_state)
    private val message: TextView = activity.findViewById(R.id.history_message)
    private val again: Button = activity.findViewById(R.id.btn_history_fetch)
    private val keepCard: View = activity.findViewById(R.id.history_keep_card)
    private val keep: Button = activity.findViewById(R.id.btn_history_keep)
    private val detail: View = activity.findViewById(R.id.conversation_card)
    private val title: TextView = activity.findViewById(R.id.conversation_title)
    private val date: TextView = activity.findViewById(R.id.conversation_date)
    private val goOn: Button = activity.findViewById(R.id.btn_conversation_continue)
    private val read: Button = activity.findViewById(R.id.btn_conversation_read)
    private val delete: Button = activity.findViewById(R.id.btn_conversation_delete)
    private val told: TextView = activity.findViewById(R.id.conversation_result)
    private val earlier: Button = activity.findViewById(R.id.btn_conversation_earlier)
    private val messages: ViewGroup = activity.findViewById(R.id.conversation_messages)

    private var conversations: List<PastConversation>? = null
    private var retention: Retention? = null

    /** The conversation shown in place of the list; null for the list. */
    private var open: String? = null
    private var page: PastMessages? = null
    private var busy = false

    /** Wanted while something else was being asked. */
    private var next: (() -> Unit)? = null

    private val player = ReplyPlayer(
        activity.getSystemService(AudioManager::class.java),
        { prefs.agentConfig() },
        onIdle = ::render,
        onFailure = { say(it.serverMessage ?: activity.getString(R.string.history_not_read)) },
        context = activity.applicationContext,
        prefs = prefs,
    )

    init {
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = showList()
        })
        again.setOnClickListener { load() }
        keep.setOnClickListener { pickKeep() }
        goOn.setOnClickListener {
            val id = open ?: return@setOnClickListener
            HostedConversation.sessions.resume(id)
            say(activity.getString(R.string.history_continuing, prefs.agentName.ifEmpty { prefs.hostedName }), ok = true)
        }
        read.setOnClickListener { if (player.speaking) player.stop() else readAloud() }
        delete.setOnClickListener { confirmDelete() }
        earlier.setOnClickListener { showEarlier() }
        activity.findViewById<Button>(R.id.btn_conversation_back).setOnClickListener { close() }
        render()
    }

    /** Asks the agent for the list, when the page opens and when the app comes back to it. */
    fun load() {
        if (!prefs.historyOffered || open != null) return
        ask({ it.conversations() to (retention ?: it.retention()) }) { (found, kept) ->
            conversations = found
            retention = kept
        }
    }

    /** Shows one conversation; [aloud] reads its last reply, as from a notification. */
    fun openConversation(id: String, aloud: Boolean = false) {
        open = id
        page = null
        player.stop()
        ask({ it.conversationMessages(id) to (conversations ?: it.conversations()) }) { (found, all) ->
            conversations = all
            if (open != id) return@ask
            page = found
            if (aloud) readAloud()
        }
    }

    /** Back from a conversation to the list. False when the list is what is showing. */
    fun close(): Boolean {
        if (open == null) return false
        open = null
        page = null
        player.stop()
        say(null)
        render()
        load()
        return true
    }

    /** The page or the app was left. */
    fun pause() = player.stop()

    fun release() = player.release()

    private fun readAloud() {
        val reply = page?.messages?.lastOrNull { !it.fromUser }?.text ?: return
        val sentences = Speakable.Sentences()
        // The line break ends the last sentence.
        sentences.push(reply + "\n").forEach(player::say)
        sentences.finish()?.let(player::say)
        render()
    }

    private fun showEarlier() {
        val id = open ?: return
        val shown = page ?: return
        ask({ it.conversationMessages(id, shown.before) }) {
            if (open == id) page = PastMessages(it.messages + shown.messages, it.before)
        }
    }

    private fun confirmDelete() {
        val id = open ?: return
        AlertDialog.Builder(activity)
            .setTitle(R.string.history_delete_title)
            .setMessage(R.string.history_delete_message)
            .setPositiveButton(R.string.notes_delete) { _, _ ->
                ask({ it.deleteConversation(id) }) {
                    HostedConversation.sessions.forget(id)
                    conversations = conversations?.filter { it.id != id }
                    close()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ── How long it is kept ───────────────────────────────────────────────────

    private fun days(n: Int) = activity.resources.getQuantityString(R.plurals.history_days, n, n)

    private fun pickKeep() {
        val now = retention ?: return
        val choices = now.choices
        AlertDialog.Builder(activity)
            .setTitle(R.string.history_keep_title)
            .setSingleChoiceItems(choices.map(::days).toTypedArray(), choices.indexOf(now.days)) { dialog, at ->
                dialog.dismiss()
                val picked = choices[at]
                when {
                    picked > now.days -> keepFor(picked)
                    picked < now.days -> confirmShorter(picked)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmShorter(days: Int) {
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.history_shorten_title, days(days)))
            .setMessage(activity.getString(R.string.history_shorten_message, days(days)))
            .setPositiveButton(R.string.history_shorten) { _, _ -> keepFor(days) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun keepFor(days: Int) = ask({ it.setRetention(days) to it.conversations() }) { (kept, found) ->
        retention = kept
        conversations = found
    }

    // ── Showing it ────────────────────────────────────────────────────────────

    private fun <T> ask(call: (ServerClient) -> T, done: (T) -> Unit) {
        if (busy) {
            next = { ask(call, done) }
            return
        }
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
                    next?.also { next = null }?.invoke()
                }
            }
        } catch (_: Exception) {
            busy = false // The screen is closing.
        }
    }

    private fun say(text: String?, ok: Boolean = false) {
        for (line in listOf(message, told)) {
            line.text = text
            line.setTextColor(activity.getColor(if (ok) R.color.good_on_surface else R.color.bad_on_surface))
            line.visibility = if (text == null) View.GONE else View.VISIBLE
        }
    }

    private fun titleOf(conversation: PastConversation): String =
        conversation.scheduledSkill?.let { activity.getString(R.string.history_scheduled, it) }
            ?: conversation.preview.ifEmpty { activity.getString(R.string.history_untitled) }

    private fun render() {
        val id = open
        listCard.visibility = if (id == null) View.VISIBLE else View.GONE
        keepCard.visibility = if (id == null && retention != null) View.VISIBLE else View.GONE
        detail.visibility = if (id == null) View.GONE else View.VISIBLE
        again.isEnabled = !busy
        keep.isEnabled = !busy
        retention?.let { keep.text = days(it.days) }
        if (id == null) showList() else showConversation(id)
    }

    private fun showList() {
        val words = search.text.toString().trim()
        val found = conversations.orEmpty().filter { words.isEmpty() || titleOf(it).contains(words, ignoreCase = true) }
        val known = conversations
        search.visibility = if (known.isNullOrEmpty()) View.GONE else View.VISIBLE
        state.text = when {
            known == null -> activity.getString(if (busy) R.string.history_loading else R.string.agent_missing)
            known.isEmpty() -> activity.getString(R.string.history_none)
            found.isEmpty() -> activity.getString(R.string.history_not_found)
            else -> ""
        }
        state.visibility = if (state.text.isEmpty()) View.GONE else View.VISIBLE
        list.removeAllViews()
        for (conversation in found) {
            val row = activity.layoutInflater.inflate(R.layout.settings_row, list, false)
            row.findViewById<View>(R.id.row_icon).visibility = View.GONE
            row.setPadding(0, 0, 0, 0)
            ((row.findViewById<View>(R.id.row_title).parent as View).layoutParams as ViewGroup.MarginLayoutParams).marginStart = 0
            row.findViewById<TextView>(R.id.row_title).apply {
                text = titleOf(conversation)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            row.findViewById<TextView>(R.id.row_summary).text =
                conversation.lastUsed?.let { TodosSection.whenText(activity, it) }.orEmpty()
            row.setOnClickListener { openConversation(conversation.id) }
            list.addView(row)
        }
    }

    private fun showConversation(id: String) {
        val conversation = conversations?.firstOrNull { it.id == id }
        val shown = page
        title.text = conversation?.let(::titleOf) ?: activity.getString(R.string.history_untitled)
        date.text = conversation?.lastUsed?.let { TodosSection.whenText(activity, it) }
            ?: if (busy) activity.getString(R.string.history_loading_one) else ""
        goOn.isEnabled = shown != null && !busy
        delete.isEnabled = !busy
        read.visibility = if (shown?.messages?.any { !it.fromUser } == true) View.VISIBLE else View.GONE
        read.setText(if (player.speaking) R.string.history_stop_reading else R.string.history_read)
        earlier.visibility = if (shown?.before != null) View.VISIBLE else View.GONE
        earlier.isEnabled = !busy
        messages.removeAllViews()
        val agent = prefs.agentName.ifEmpty { prefs.hostedName }
        for (one in shown?.messages.orEmpty()) {
            val row = activity.layoutInflater.inflate(R.layout.conversation_message, messages, false)
            row.findViewById<TextView>(R.id.message_who).text = if (one.fromUser) activity.getString(R.string.history_you) else agent
            row.findViewById<TextView>(R.id.message_text).text = one.text
            messages.addView(row)
        }
    }
}

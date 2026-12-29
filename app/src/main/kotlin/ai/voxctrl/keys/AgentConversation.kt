package ai.voxctrl.keys

import ai.voxctrl.keys.core.AccountRules
import ai.voxctrl.keys.core.AgentCommand
import ai.voxctrl.keys.core.AgentEvent
import ai.voxctrl.keys.core.FieldContext
import ai.voxctrl.keys.core.FieldInfo
import ai.voxctrl.keys.core.FieldCommand
import ai.voxctrl.keys.core.FieldMarker
import ai.voxctrl.keys.core.FieldText
import ai.voxctrl.keys.core.PhoneContext
import ai.voxctrl.keys.core.RemotePc
import ai.voxctrl.keys.core.ServerException
import ai.voxctrl.keys.core.Speakable
import ai.voxctrl.keys.core.StopPress
import ai.voxctrl.keys.core.TurnDelivery
import ai.voxctrl.keys.core.UsageUpdate
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/** What the agent's panel shows. One at a time; [AgentConversation] decides which. */
sealed class AgentUi {
    object Hidden : AgentUi()

    data class Sent(val agent: String) : AgentUi()

    data class Working(val agent: String, val detail: String, val text: String) : AgentUi()

    /** [speech] says why the reply is not being heard, when it is not. */
    data class Replying(val agent: String, val text: String, val speech: String = "") : AgentUi()

    /** The agent waits for a spoken yes or no. */
    data class Approval(val agent: String, val command: String, val description: String) : AgentUi()

    /**
     * The reply window is open: the next dictation goes to the agent. With
     * [holdToReply] the reply only stays on show: it answered a dictation
     * made by holding the mic, so a tap types again and a hold replies.
     */
    data class ReplyWindow(
        val agent: String,
        val text: String,
        val seconds: Int,
        val speech: String = "",
        val holdToReply: Boolean = false,
    ) : AgentUi()

    data class Problem(val agent: String, val message: String) : AgentUi()

    /** Text for the field is arriving: shown, never spoken. */
    data class Writing(val agent: String, val text: String) : AgentUi()

    /**
     * [text] was put into the field. Dictation types again; for [seconds] a
     * hold on the mic goes back to the agent to change it. With [edited] it
     * went in place of the selected text.
     */
    data class Typed(val agent: String, val text: String, val seconds: Int, val edited: Boolean = false) : AgentUi()

    /** The agent's rewrite has been read out and waits for a yes before it replaces the field's text. */
    data class ConfirmRewrite(val agent: String, val text: String) : AgentUi()
}

/** Text the user has selected in the field, and where it began (null when the app doesn't say). */
data class SelectedText(val text: String, val start: Int?)

/** The text field the keyboard is typing into. The assistant sheet has none. */
interface FieldAccess {
    /** Types [text] at the cursor. False when there is no field to type into. */
    fun type(text: String): Boolean

    /** Everything in the field; null when it cannot be read (no field, or a password). */
    fun read(): String?

    /** Where the cursor is in [read]'s text, in characters; null when unknown. */
    fun cursor(): Int?

    /** Puts [text] in place of the last [target] in the field, or of all of it when [target] is null. */
    fun replace(target: String?, text: String): Boolean

    /** The text selected in the field; null when none is, or it cannot be read. */
    fun selection(): SelectedText? = null

    /** Puts [text] in place of [selected], if that is still in the field. False, with nothing changed, when it is not. */
    fun replaceSelected(selected: SelectedText, text: String): Boolean = false

    /** The app and kind of field, never its text; null for a password field or when unknown. */
    fun info(): FieldInfo? = null
}

/**
 * A voice conversation with the AI agent, the one behind the user's VoxCtrl
 * server or a hosted agent service ([Prefs.agentBackend]): deciding which
 * dictations are meant for it, running the turn, speaking the reply and
 * holding the reply window open afterwards.
 *
 * The keyboard and the phone-assistant sheet each hold one. The conversation
 * itself lives with the agent, so both continue the same one (and, through a
 * VoxCtrl server, the desktop app too). Nothing said to the agent or by it is
 * kept here beyond the turn.
 *
 * Every method is called on the main thread, and [onState] is called on it.
 */
class AgentConversation(
    context: Context,
    private val prefs: Prefs,
    /** `keys` or `assistant`: shown beside the turn in the desktop app's History. */
    private val source: String,
    private val onState: (AgentUi) -> Unit,
    /** Where "type that" types. Without one, such requests go to the agent as ordinary messages. */
    private val textField: FieldAccess? = null,
    /** Text went into the field: the keyboard goes back to typing. */
    private val onTyped: () -> Unit = {},
) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val turns = Executors.newSingleThreadExecutor()
    private val controls = Executors.newSingleThreadExecutor()
    private val player = ReplyPlayer(
        context.getSystemService(AudioManager::class.java),
        { prefs.agentConfig() },
        ::onSpeechIdle,
        ::onSpeechFailed,
        context = context.applicationContext,
        prefs = prefs,
    )

    /** Why this turn's reply is not being heard; blank while it is. */
    private var speechProblem = ""

    /** Goes up with every turn, so a finished turn's answers and timers stand down. */
    private var turn = 0
    private var runId: String? = null
    private var approval: AgentEvent.Approval? = null
    private var replyText: String? = null
    private var closing: Runnable? = null

    /** The turn told to stop talking: nothing more of it is spoken. */
    private var quietTurn = -1

    /** The turn whose panel was closed: it runs on out of sight, so the conversation keeps its reply. */
    private var hiddenTurn = -1
    private var denial: Runnable? = null

    /** The agent's last reply, or the last text put into the field for it: what "type that" types. */
    private var lastReply: String? = null

    /** What the agent last put into this field; "make it shorter" means this. */
    private var lastTyped: String? = null

    /** What a rewrite would replace (null: the whole field), and with what. */
    private data class PendingRewrite(val target: String?, val text: String)

    private var pendingRewrite: PendingRewrite? = null

    /** The rewrite turn in progress: what it will replace (null: the whole field). */
    private var rewriting: String? = null

    var ui: AgentUi = AgentUi.Hidden
        private set

    /** True while the next plain dictation belongs to the agent. */
    var replyOpen = false
        private set

    /** True while a spoken yes or no is awaited: an approval, or a rewrite to accept. */
    val approvalPending: Boolean get() = approval != null || pendingRewrite != null

    /** True while a sentence is being fetched or played. */
    val speaking: Boolean get() = player.speaking

    /** True from a turn being sent until its reply has been spoken. */
    val busy: Boolean get() = ui is AgentUi.Sent || ui is AgentUi.Working || ui is AgentUi.Replying || ui is AgentUi.Writing

    private val name: String get() = prefs.agentName.ifBlank { Prefs.DEFAULT_AGENT_NAME }

    /** Set while [handleTranscript] deals with a dictation made by holding the mic; see [heldTurn]. */
    private var handlingHeld = false

    /** The turn sent from a held dictation: its reply opens no reply window, so the mic types again. */
    private var heldTurn = -1

    /** The local action the agent asked for with the approval now waiting (same request id). */
    private var localAction: AgentEvent.LocalAction? = null

    /** The phone action (call, text, event) the approval that follows asks about (same request id). */
    private var phoneAction: AgentEvent.PhoneActionRequest? = null

    /** What a hosted agent last said about the allowance, shown under replies; blank while there is nothing to say. */
    private var usageNote = ""

    /** Under a reply: why it is not heard, or else how much of the allowance is left. */
    /** "Used your location" when the turn used phone signals (docs/agent.md, "Phone info"). */
    private var phoneNote = ""

    private fun note() = speechProblem.ifBlank { listOf(phoneNote, usageNote).filter { it.isNotBlank() }.joinToString(" · ") }

    private fun show(next: AgentUi) {
        // A closed panel stays closed while its turn finishes; an approval
        // or a problem still shows, because those need the user.
        if (hiddenTurn == turn && (next is AgentUi.Sent || next is AgentUi.Working || next is AgentUi.Replying)) return
        ui = next
        onState(next)
    }

    /**
     * Decides what a finished dictation means. True when it was for the agent
     * and has been dealt with, so it must not be typed. [toAgent] is true for
     * a dictation made inside the reply window, while an approval waits, or
     * from the assistant sheet, where everything said is for the agent.
     *
     * [held] is true for a dictation made by holding the mic: it is for the
     * agent, but only this once. A turn it sends opens no reply window, so
     * the next tap types again (the reply stays on show for as long as the
     * window would have been open).
     */
    fun handleTranscript(text: String, toAgent: Boolean, held: Boolean = false): Boolean {
        handlingHeld = held
        try {
            return handle(text, toAgent || held)
        } finally {
            handlingHeld = false
        }
    }

    private fun handle(text: String, toAgent: Boolean): Boolean {
        if (text.isBlank()) return false
        if (approval != null) {
            AgentCommand.parseYesNo(text)?.let {
                answerApproval(it)
                return true
            }
        }
        if (pendingRewrite != null) {
            AgentCommand.parseYesNo(text)?.let {
                answerRewrite(it)
                return true
            }
        }
        // "Hey Carl, type that": the last reply, at the cursor. "Hey Carl,
        // write …": the rest, exactly as said.
        if (textField != null) {
            when (val command = FieldCommand.parseAfterWakeWord(text, name, prefs.agentAlsoHeard)) {
                is FieldCommand.Write -> return write(command.text)
                null -> Unit
                else -> {
                    typeLast()
                    return true
                }
            }
        }
        when (val command = AgentCommand.parse(text, name, prefs.agentAlsoHeard)) {
            is AgentCommand.Stop -> {
                if (!busy && !player.speaking && ui is AgentUi.Hidden) return toAgent
                stop()
                return true
            }
            is AgentCommand.End -> {
                end()
                return true
            }
            is AgentCommand.Send -> {
                forAgent(command.text, command.newConversation)
                return true
            }
            is AgentCommand.Reply -> {
                forAgent(command.text, newConversation = false)
                return true
            }
            null -> Unit
        }
        if (!toAgent) return false
        if (approval != null || pendingRewrite != null) {
            say(app.getString(if (approval != null) R.string.agent_say_yes_or_no else R.string.agent_say_yes_to_use_it))
            return true
        }
        // Everything said while the bar shows the agent as the target goes
        // to it, a wake phrase that led nowhere included ("Vox Control, tell her
        // knees …"): typing it into the field would contradict the bar.
        forAgent(text.trim(), newConversation = false)
        return true
    }

    /** A message for the agent, unless it asks for text in the field ("type that", "make it shorter"). */
    private fun forAgent(text: String, newConversation: Boolean) {
        val field = textField ?: return send(text, newConversation)
        val contents = field.read()
        val selected = field.selection()
        // "Make this shorter" with text selected: that text, whatever else is in the field.
        if (selected != null && FieldCommand.editsSelection(text, name)) {
            if (serverDelivers("rewrite")) edit(text, selected, newConversation)
            return
        }
        when (val command = FieldCommand.parse(text, name, lastTyped != null, canRewrite = contents != null)) {
            is FieldCommand.TypeLast -> typeLast()
            is FieldCommand.Type -> if (serverDelivers("type")) send(command.request, newConversation, TurnDelivery.Type)
            is FieldCommand.Rewrite -> if (serverDelivers("rewrite")) rewrite(command, contents ?: "")
            is FieldCommand.Write -> write(command.text)
            null -> send(text, newConversation)
        }
    }

    /**
     * "Write …": [text] goes in the field exactly as it was said, as a
     * dictation would. Nothing is sent to the agent, and the reply window,
     * if open, stays open.
     */
    private fun write(text: String): Boolean {
        if (textField?.type(text) != true) problem(app.getString(R.string.agent_no_field))
        return true
    }

    /** True when the server can send a reply for the field; otherwise says what is missing. */
    private fun serverDelivers(kind: String): Boolean {
        if (kind in prefs.agentDeliver) return true
        cancelClosing()
        replyOpen = false
        problem(app.getString(R.string.agent_server_cannot_type))
        return false
    }

    private fun rewrite(command: FieldCommand.Rewrite, contents: String) {
        if (contents.isBlank()) {
            cancelClosing()
            replyOpen = false
            problem(app.getString(R.string.agent_field_empty))
            return
        }
        val target = FieldText.rewriteTarget(contents, lastTyped, command.whole)
        send(command.request, newConversation = false, delivery = TurnDelivery.Rewrite(target ?: contents, contents))
        rewriting = target
    }

    /**
     * Has the agent change the [selected] text, and puts the result in its
     * place without asking first: the user pointed at exactly that text, and
     * "scratch that" puts it back.
     */
    private fun edit(request: String, selected: SelectedText, newConversation: Boolean = false) {
        val field = textField?.read()?.takeIf { selected.text in it } ?: selected.text
        send(request, newConversation, TurnDelivery.Rewrite(selected.text, field), editing = selected)
    }

    private fun putInPlace(selected: SelectedText, raw: String) {
        val edited = FieldText.typeable(raw)
        if (edited.isEmpty()) {
            problem(app.getString(R.string.agent_sent_nothing_to_type, name))
            return
        }
        // Kept either way, so "type that" still has it.
        lastReply = edited
        if (textField?.replaceSelected(selected, FieldText.inPlaceOf(selected.text, raw)) == true) {
            typed(edited, edited = true)
        } else {
            problem(app.getString(R.string.agent_selection_changed))
        }
    }

    /** "Type that": the last reply goes into the field without asking the agent again. */
    private fun typeLast() {
        player.stop()
        cancelClosing()
        cancelDenial()
        turn++
        replyOpen = false
        val reply = lastReply
        if (reply.isNullOrBlank()) {
            problem(app.getString(R.string.agent_nothing_to_type, name))
            return
        }
        putInField(reply)
    }

    /** Types [raw] for the agent and goes back to typing, with a chance to change it. */
    private fun putInField(raw: String) {
        val text = FieldText.typeable(raw)
        if (text.isEmpty()) {
            problem(app.getString(R.string.agent_sent_nothing_to_type, name))
            return
        }
        if (textField?.type(text) != true) {
            problem(app.getString(R.string.agent_no_field))
            return
        }
        typed(text)
    }

    /** [text] is now in the field: show it for the reply-window time, and type again meanwhile. */
    private fun typed(text: String, edited: Boolean = false) {
        lastTyped = text
        lastReply = text
        replyOpen = false
        val mine = turn
        val seconds = prefs.replyWindowSecs.coerceAtLeast(MIN_TYPED_SECS)
        show(AgentUi.Typed(name, text, seconds, edited))
        onTyped()
        main.postDelayed({ if (mine == turn && ui is AgentUi.Typed) show(AgentUi.Hidden) }, seconds * 1000L)
    }

    private fun answerRewrite(accept: Boolean) {
        val pending = pendingRewrite ?: return
        pendingRewrite = null
        cancelDenial()
        player.stop()
        if (!accept) {
            // Nothing changes; the reply window stays open to ask for something else.
            say(app.getString(R.string.agent_kept_your_text))
            replyText = pending.text
            show(AgentUi.Replying(name, pending.text))
            onSpeechIdle()
            return
        }
        if (textField?.replace(pending.target, pending.text) == true) {
            typed(pending.text)
        } else {
            problem(app.getString(R.string.agent_could_not_change_field))
        }
    }

    /** The field the keyboard types into changed: "it" no longer means what the agent typed. */
    fun forgetField() {
        lastTyped = null
        if (pendingRewrite != null) {
            pendingRewrite = null
            cancelDenial()
            show(AgentUi.Hidden)
        }
    }

    /**
     * Sends [text] to the agent and follows the turn to its end. [delivery]
     * asks for text to type, or a rewrite of the field, instead of a reply to speak.
     * [editing] is the selected text the rewrite goes in place of, unspoken.
     */
    fun send(
        text: String,
        newConversation: Boolean,
        delivery: TurnDelivery = TurnDelivery.Speak,
        editing: SelectedText? = null,
    ) {
        player.stop()
        cancelClosing()
        cancelDenial()
        val mine = ++turn
        if (handlingHeld) heldTurn = mine
        val writing = delivery is TurnDelivery.Type || editing != null
        // A spoken turn tells the agent what this keyboard can do with the
        // field, so "write Sam a reply", in any words, can come back as text
        // to type. Its reply is not spoken until its start shows which it is.
        val spoken = delivery is TurnDelivery.Speak
        val selected = if (spoken) textField?.selection() else null
        val access = if (!spoken || textField == null) emptySet() else buildSet {
            add("type")
            if ("rewrite" in prefs.agentDeliver && (selected != null || textField.read() != null)) add("rewrite")
        }
        var decided = access.isEmpty()
        // What is already in the field goes along, so "finish this for me" can
        // continue it. An empty or unreadable field sends nothing.
        val context = textField?.takeIf { delivery !is TurnDelivery.Rewrite }?.let { field ->
            val contents = field.read().orEmpty()
            if (contents.isBlank() && selected == null) return@let null
            FieldContext(contents, field.cursor() ?: contents.codePointCount(0, contents.length), selected?.text)
        }
        var markedReply = false
        speechProblem = ""
        phoneNote = ""
        runId = null
        approval = null
        pendingRewrite = null
        rewriting = null
        replyText = null
        replyOpen = false
        show(AgentUi.Sent(name))
        localAction = null
        phoneAction = null
        val fieldInfo = textField?.info()
        val backend = prefs.agentBackend(source, TURN_READ_TIMEOUT_MS, fieldInfo)
        val sentences = Speakable.Sentences()
        val shown = StringBuilder()
        turns.execute {
            var streamed = false
            var cueGiven = false
            // Whether the agent took the turn: before that, a refused token can be renewed and the turn sent again.
            var started = false
            val handler: (AgentEvent) -> Boolean = { event ->
                started = true
                main.post {
                    if (mine != turn) return@post
                    when (event) {
                        is AgentEvent.Started -> {
                            runId = event.runId
                            // A test service says so on every turn: what is said to it is
                            // not end-to-end encrypted, or is but to a machine not attested.
                            val detail = when {
                                !event.devMode -> ""
                                prefs.agentHosted && prefs.hostedSealed -> app.getString(R.string.agent_dev_mode_sealed_short)
                                else -> app.getString(R.string.agent_dev_mode_short)
                            }
                            show(AgentUi.Working(name, detail, ""))
                        }
                        is AgentEvent.LocalAction -> localAction = event
                        is AgentEvent.PhoneActionRequest -> phoneAction = event
                        is AgentEvent.Usage -> usageNote = describeUsage(event.update)
                        is AgentEvent.PhoneUsed -> phoneNote = PhoneContext.usedLine(event.kinds)
                        is AgentEvent.PhoneRequest -> Unit // answered by the hosted agent client itself
                        is AgentEvent.Tool -> {
                            val detail = if (event.preview.isEmpty()) event.tool else "${event.tool}: ${event.preview}"
                            show(AgentUi.Working(name, detail, shown.toString()))
                            if (!cueGiven && !streamed && !writing) {
                                cueGiven = true
                                say(app.getString(R.string.agent_working_on_it))
                            }
                        }
                        is AgentEvent.Delta -> {
                            streamed = true
                            shown.append(event.text)
                            if (!decided) {
                                when (FieldMarker.state(shown.toString())) {
                                    FieldMarker.State.UNDECIDED -> return@post
                                    FieldMarker.State.MARKED -> {
                                        decided = true
                                        markedReply = true
                                    }
                                    FieldMarker.State.PLAIN -> {
                                        decided = true
                                        show(AgentUi.Replying(name, shown.toString(), note()))
                                        sentences.push(shown.toString()).forEach(::say)
                                        return@post
                                    }
                                }
                            }
                            // Text for the field is shown as it arrives, never spoken.
                            if (writing || markedReply) {
                                val body = (FieldMarker.marked(shown.toString()) as? FieldMarker.Marked.Type)?.text
                                    ?: if (markedReply) "" else shown.toString()
                                show(AgentUi.Writing(name, body))
                                return@post
                            }
                            show(AgentUi.Replying(name, shown.toString(), note()))
                            sentences.push(event.text).forEach(::say)
                        }
                        is AgentEvent.Approval -> {
                            approval = event
                            val asked = phoneAction?.takeIf { it.requestId == event.requestId }
                            if (asked != null) {
                                val action = asked.action
                                if (action == null || !asked.allowed) {
                                    // Switched off, or not usable: the phone says no without asking.
                                    answerApproval(false)
                                    return@post
                                }
                                // Asked in the phone's own words, from the request's fields.
                                quietTurn = -1
                                hiddenTurn = -1
                                show(AgentUi.Approval(name, action.headline(), action.question()))
                                say(app.getString(R.string.agent_asks_to, name, Speakable.of(action.question())))
                                scheduleDenial(APPROVAL_WAIT_MS)
                                return@post
                            }
                            // The agent needs a yes or no: heard and seen, even after the panel was closed.
                            quietTurn = -1
                            hiddenTurn = -1
                            show(AgentUi.Approval(name, event.command, event.description))
                            val what = Speakable.of(event.description.ifBlank { event.command })
                            say(app.getString(R.string.agent_wants_to_run, name, what))
                            // Silence never approves anything.
                            scheduleDenial(APPROVAL_WAIT_MS)
                        }
                        is AgentEvent.Done -> Unit // handled below, once
                    }
                }
                true
            }
            val outcome: Any = try {
                try {
                    backend.turn(text, newConversation, delivery, access, context, handler)
                } catch (e: ServerException) {
                    // Vox AI refused its token (it lasts a day, and a new password cuts it off):
                    // renew it from the account and send the turn once more.
                    if (AccountRules.renewOnRefusal(e.failure, prefs.accountManagesAgent, started) &&
                        Accounts.renewAfterRefusal(app)
                    ) {
                        prefs.agentBackend(source, TURN_READ_TIMEOUT_MS, fieldInfo)
                            .turn(text, newConversation, delivery, access, context, handler)
                    } else {
                        throw e
                    }
                }
            } catch (e: ServerException) {
                e
            } catch (e: Exception) {
                ServerException(ai.voxctrl.keys.core.Failure.SERVER_ERROR, e.message ?: "", e)
            }
            main.post {
                if (mine != turn) return@post
                runId = null
                // The turn may have set or changed a reminder or a timer.
                if (outcome is AgentEvent.Done && outcome.status == "completed") ReminderAlarms.sync(app)
                approval = null
                when {
                    outcome is AgentEvent.Done && outcome.status == "completed" && editing != null -> putInPlace(editing, outcome.text)
                    outcome is AgentEvent.Done && outcome.status == "completed" && writing -> putInField(outcome.text)
                    outcome is AgentEvent.Done && outcome.status == "completed" && access.isNotEmpty() &&
                        FieldMarker.marked(outcome.text) !is FieldMarker.Marked.Plain ->
                        when (val marked = FieldMarker.marked(outcome.text)) {
                            is FieldMarker.Marked.Type -> putInField(marked.text)
                            is FieldMarker.Marked.Rewrite -> {
                                val contents = textField?.read()
                                if (selected != null) {
                                    if (serverDelivers("rewrite")) edit(text, selected)
                                } else if (contents == null) {
                                    problem(app.getString(R.string.agent_no_field))
                                } else if (serverDelivers("rewrite")) {
                                    rewrite(FieldCommand.Rewrite(text, whole = !marked.last), contents)
                                }
                            }
                            FieldMarker.Marked.Plain -> Unit
                        }
                    outcome is AgentEvent.Done && outcome.status == "completed" && delivery is TurnDelivery.Rewrite -> {
                        if (streamed) sentences.finish()?.let(::say) else say(Speakable.of(outcome.text))
                        val rewritten = FieldText.typeable(outcome.text)
                        if (rewritten.isEmpty()) {
                            problem(app.getString(R.string.agent_sent_nothing_to_type, name))
                        } else {
                            pendingRewrite = PendingRewrite(rewriting, rewritten)
                            show(AgentUi.ConfirmRewrite(name, rewritten))
                            say(app.getString(R.string.agent_say_yes_to_use_it))
                            // Silence keeps the text as it was.
                            scheduleDenial(APPROVAL_WAIT_MS)
                        }
                    }
                    outcome is AgentEvent.Done && outcome.status == "completed" -> {
                        lastReply = outcome.text
                        // A reply too short to tell before it ended has not been spoken at all yet.
                        if (streamed && decided) sentences.finish()?.let(::say) else say(Speakable.of(outcome.text))
                        replyText = outcome.text
                        show(AgentUi.Replying(name, outcome.text, note()))
                        // The reply window opens when the speech ends; with
                        // nothing to speak, that is now.
                        if (!player.speaking) onSpeechIdle()
                    }
                    outcome is AgentEvent.Done && outcome.status == "cancelled" -> show(AgentUi.Hidden)
                    outcome is AgentEvent.Done -> problem(
                        outcome.error ?: app.getString(R.string.agent_could_not_finish, name),
                    )
                    outcome is ServerException -> problem(
                        outcome.message?.takeIf { it.isNotBlank() }
                            ?: app.getString(R.string.agent_could_not_finish, name),
                    )
                }
            }
        }
    }

    /** A line about the allowance for a hosted agent's `usage.updated`. */
    private fun describeUsage(update: UsageUpdate): String {
        val grace = update.graceTurnsLeft
        val left = update.turnsLeft
        return when {
            grace != null -> app.resources.getQuantityString(R.plurals.agent_usage_grace, grace.toInt(), grace.toInt())
            left != null -> app.resources.getQuantityString(R.plurals.agent_usage_left, left.toInt(), left.toInt())
            else -> ""
        }
    }

    private fun say(sentence: String) {
        if (prefs.speakReplies && quietTurn != turn) player.say(sentence)
    }

    private fun problem(message: String) {
        val mine = turn
        show(AgentUi.Problem(name, message))
        say(Speakable.of(message))
        main.postDelayed({ if (mine == turn && ui is AgentUi.Problem) show(AgentUi.Hidden) }, PROBLEM_MS)
    }

    /**
     * A sentence of the reply could not be spoken. Shown under the reply,
     * never spoken (that would fail the same way). Speech errors used to be
     * dropped, which left a reply that was silent with no reason given.
     */
    private fun onSpeechFailed(failure: SpeechFailure) {
        speechProblem = when (failure.kind) {
            SpeechFailure.Kind.SERVER -> failure.serverMessage?.let { app.getString(R.string.agent_not_spoken_because, it) }
                ?: app.getString(R.string.agent_not_spoken_server)
            SpeechFailure.Kind.FORMAT -> app.getString(R.string.agent_not_spoken_format)
            SpeechFailure.Kind.PLAYBACK -> app.getString(R.string.agent_not_spoken_playback)
            SpeechFailure.Kind.PHONE -> failure.serverMessage?.let { app.getString(R.string.agent_not_spoken_phone_because, it) }
                ?: app.getString(R.string.agent_not_spoken_phone)
            SpeechFailure.Kind.EMPTY -> app.getString(R.string.agent_not_spoken_empty)
        }
        // Speech fails while the reply is being spoken; the reply window,
        // which opens after, picks the reason up from speechProblem.
        (ui as? AgentUi.Replying)?.let { show(it.copy(speech = speechProblem)) }
    }

    /** The reply has been spoken (or speech was stopped): open the reply window. */
    private fun onSpeechIdle() {
        val reply = replyText ?: return
        if (ui !is AgentUi.Replying) return
        replyText = null
        val seconds = prefs.replyWindowSecs
        if (seconds <= 0) {
            show(AgentUi.Hidden)
            return
        }
        val held = heldTurn == turn
        replyOpen = !held
        show(AgentUi.ReplyWindow(name, reply, seconds, note(), holdToReply = held))
        scheduleClosing(seconds * 1000L)
    }

    private fun scheduleClosing(delayMs: Long) {
        cancelClosing()
        val mine = turn
        closing = Runnable { if (mine == turn) closeReplyWindow() }.also { main.postDelayed(it, delayMs) }
    }

    private fun cancelClosing() {
        closing?.let(main::removeCallbacks)
        closing = null
    }

    /** Denies the approval (or rewrite) now waiting if it is still waiting after [delayMs]. */
    private fun scheduleDenial(delayMs: Long) {
        cancelDenial()
        approval?.let { waiting ->
            denial = Runnable { if (approval === waiting) answerApproval(false) }.also { main.postDelayed(it, delayMs) }
            return
        }
        val rewrite = pendingRewrite ?: return
        denial = Runnable {
            if (pendingRewrite === rewrite) {
                pendingRewrite = null
                show(AgentUi.Hidden)
            }
        }.also { main.postDelayed(it, delayMs) }
    }

    private fun cancelDenial() {
        denial?.let(main::removeCallbacks)
        denial = null
    }

    /** A dictation has begun inside the reply window, or to answer an approval: both wait for it. */
    fun holdReplyWindow() {
        cancelClosing()
        cancelDenial()
    }

    /** That dictation came to nothing (discarded, nothing heard): give the window a little longer. */
    fun resumeReplyWindow() {
        if (replyOpen || (ui as? AgentUi.ReplyWindow)?.holdToReply == true) scheduleClosing(RESUME_MS)
        if (approval != null || pendingRewrite != null) scheduleDenial(RESUME_MS * 2)
    }

    /** "Type normally": the next dictation is typed. The conversation stays for "reply to …". */
    fun closeReplyWindow() {
        cancelClosing()
        // Closing a rewrite that waits for a yes keeps the field as it was.
        if (pendingRewrite != null) {
            pendingRewrite = null
            cancelDenial()
            show(AgentUi.Hidden)
            return
        }
        if (ui is AgentUi.Typed) {
            show(AgentUi.Hidden)
            return
        }
        if (!replyOpen && ui !is AgentUi.ReplyWindow) return
        replyOpen = false
        show(AgentUi.Hidden)
    }

    /**
     * The panel's close button (or the assistant sheet put away). Speech stops
     * at once. A turn still running is not stopped: it finishes out of sight
     * and unspoken, so its reply stays in the conversation on the server and
     * "type that" still has it. Otherwise this closes whatever is shown.
     */
    fun dismiss() {
        player.stop()
        if (busy) {
            quietTurn = turn
            replyText = null
            show(AgentUi.Hidden)
            hiddenTurn = turn
            return
        }
        if (ui is AgentUi.Problem) {
            show(AgentUi.Hidden)
            return
        }
        closeReplyWindow()
    }

    private fun answerApproval(approve: Boolean) {
        val pending = approval ?: return
        val run = runId ?: return
        cancelDenial()
        approval = null
        show(AgentUi.Working(name, app.getString(if (approve) R.string.agent_approved else R.string.agent_denied), ""))
        // A local action shares its approval's request id. It runs only after
        // the yes has reached the agent, and only once; a no runs nothing and
        // sends no result.
        val action = localAction?.takeIf { it.requestId == pending.requestId }
        if (action != null) localAction = null
        val phone = phoneAction?.takeIf { it.requestId == pending.requestId }?.takeIf { it.allowed }?.action
        if (phone != null) phoneAction = null
        val backend = prefs.agentBackend(source)
        val mine = turn
        controls.execute {
            val answered = try {
                backend.approval(run, pending.requestId, pending.generation, approve)
                true
            } catch (_: Exception) {
                // The turn's own stream reports what happens next.
                false
            }
            if (approve && answered && phone != null) {
                // Done only now that the yes has reached the agent, and only once.
                main.post {
                    if (mine != turn) return@post
                    val result = PhoneActionRunner.run(app, phone)
                    controls.execute {
                        try {
                            backend.toolResult(run, phone.requestId, result.ok, result.output)
                        } catch (_: Exception) {
                        }
                    }
                }
            } else if (approve && answered && action != null && RemotePc.isPc(action.target)) {
                // A command for the PC: sent through the account on a thread of its own,
                // so a Stop press is not held up while the PC answers (up to 40 s).
                RemoteCommands.send(prefs, action) { ok, output ->
                    try {
                        backend.toolResult(run, action.requestId, ok, output)
                    } catch (_: Exception) {
                    }
                }
            } else if (approve && answered && action != null) {
                main.post {
                    if (mine != turn) return@post
                    val (ok, output) = LocalActions.run(app, action)
                    controls.execute {
                        try {
                            backend.toolResult(run, action.requestId, ok, output)
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    /**
     * Stops the speech, and the rest of this turn's reply is not spoken
     * either: the text keeps arriving on screen. Asked again, or with
     * nothing to hear, stops the agent's run ([StopPress]).
     */
    fun stop() {
        val stage = when (ui) {
            is AgentUi.Replying -> StopPress.Stage.REPLYING
            is AgentUi.Writing -> StopPress.Stage.WRITING
            is AgentUi.Approval -> StopPress.Stage.APPROVAL
            else -> StopPress.Stage.WORKING
        }
        val silencesOnly = StopPress.silencesOnly(stage, player.speaking, quietTurn == turn, prefs.speakReplies)
        silence()
        val run = runId
        if (run != null && !silencesOnly) {
            val backend = prefs.agentBackend(source)
            controls.execute {
                try {
                    backend.stop(run)
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * Stops the speech, and nothing more of this turn is spoken; everything
     * else carries on as it was. A dictation beginning calls this, so the
     * microphone does not record the agent talking.
     */
    fun silence() {
        if (busy) quietTurn = turn
        player.stop()
    }

    /** "Done with …": close everything and end the conversation with the agent. */
    fun end() {
        turn++
        player.stop()
        cancelClosing()
        cancelDenial()
        runId = null
        approval = null
        pendingRewrite = null
        rewriting = null
        lastReply = null
        lastTyped = null
        replyText = null
        replyOpen = false
        localAction = null
        phoneAction = null
        usageNote = ""
        phoneNote = ""
        show(AgentUi.Hidden)
        val backend = prefs.agentBackend(source)
        controls.execute {
            try {
                backend.end()
            } catch (_: Exception) {
            }
        }
    }

    fun release() {
        turn++
        cancelClosing()
        cancelDenial()
        player.release()
        turns.shutdownNow()
        controls.shutdownNow()
    }

    companion object {
        const val SOURCE_KEYS = "keys"
        const val SOURCE_ASSISTANT = "assistant"

        /** The server sends a keep-alive every 10 seconds; three missed means it is gone. */
        private const val TURN_READ_TIMEOUT_MS = 35_000
        private const val PROBLEM_MS = 8_000L
        private const val RESUME_MS = 5_000L

        /** How long an approval waits for a yes or no, from when it is asked. */
        private const val APPROVAL_WAIT_MS = 35_000L

        /** The shortest time text put into the field stays on the panel, for a hold on the mic to change it. */
        private const val MIN_TYPED_SECS = 5
    }
}

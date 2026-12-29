package ai.voxctrl.keys

import ai.voxctrl.keys.core.AgentCommand
import ai.voxctrl.keys.core.AudioFeed
import ai.voxctrl.keys.core.Compatibility
import ai.voxctrl.keys.core.Endpoint
import ai.voxctrl.keys.core.Failure
import ai.voxctrl.keys.core.FieldInfo
import ai.voxctrl.keys.core.FieldText
import ai.voxctrl.keys.core.HandsFree
import ai.voxctrl.keys.core.KeyboardLayout
import ai.voxctrl.keys.core.LiveClips
import ai.voxctrl.keys.core.LiveTranscript
import ai.voxctrl.keys.core.LocalModel
import ai.voxctrl.keys.core.LocalModels
import ai.voxctrl.keys.core.Misspellings
import ai.voxctrl.keys.core.PartsOnScreen
import ai.voxctrl.keys.core.PauseSend
import ai.voxctrl.keys.core.ReplySettle
import ai.voxctrl.keys.core.ScratchThat
import ai.voxctrl.keys.core.ServerClient
import ai.voxctrl.keys.core.ServerException
import ai.voxctrl.keys.core.Shortcuts
import ai.voxctrl.keys.core.Streamed
import ai.voxctrl.keys.core.TextJoiner
import ai.voxctrl.keys.core.Typist
import ai.voxctrl.keys.core.Wav
import ai.voxctrl.keys.core.WordList
import ai.voxctrl.keys.core.WordPairs
import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputMethodManager
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The keyboard: a short bar with a microphone button, and a typing keyboard
 * under it that the bar's keyboard button shows and hides. The keyboard
 * always opens with the typing keyboard hidden.
 *
 * A dictation goes: tap, [Recorder] fills a buffer in memory, tap again, the
 * buffer is sent to the user's VoxCtrl server as a WAV file, and the answer is
 * typed into the app. With live text on, what has been recorded so far is also
 * sent while the user speaks and shown as composing (underlined) text, which
 * the final answer replaces.
 *
 * The microphone is only ever open between those two taps, and it is closed
 * at once if the keyboard is hidden. See docs/architecture.md and
 * docs/privacy.md.
 */
class VoxKeyboardService : InputMethodService() {
    private lateinit var prefs: Prefs
    private lateinit var haptics: Haptics
    private val main = Handler(Looper.getMainLooper())

    /** One thread: requests to the server run one at a time, as the server handles them. */
    private val network: ExecutorService = Executors.newSingleThreadExecutor()

    /**
     * Live-text clips have a thread of their own, so the final upload never
     * waits on the phone for a clip still on its way. Behind one, it waited
     * for a whole extra transcription of the recording so far, seconds on a
     * long dictation, before it was even sent; sent at once, a VoxCtrl server
     * 0.9.20 or newer stops that clip to run the dictation.
     */
    private val liveNetwork: ExecutorService = Executors.newSingleThreadExecutor()

    /**
     * On-device transcription (Settings → Where dictation runs): loading the model
     * and the final transcription, one at a time. Live clips run on
     * [liveNetwork] and are skipped while the engine is busy; the final
     * transcription stops a live clip in progress rather than wait for it.
     */
    private val local: ExecutorService = Executors.newSingleThreadExecutor()

    /**
     * A dictation streamed to the server while it is recorded holds its
     * connection open for as long as the user talks, so it has threads of
     * its own: nothing else waits behind it, and one being given up never
     * holds up the next.
     */
    private val dictationNetwork: ExecutorService = Executors.newCachedThreadPool()

    /**
     * The dictation in progress, when it is being sent to the server as it
     * is recorded (docs/protocol.md, "Streamed dictation"), so a server that
     * isolates the voice does so while the user speaks.
     */
    private var streaming: StreamedDictation? = null

    private class StreamedDictation(val session: Int, val feed: AudioFeed) {
        /** The finished recording, for sending whole if the stream doesn't work out. */
        var wav: ByteArray? = null

        /** What the upload came back with while the user was still talking. */
        var early: Any? = null
    }

    private var bar: KeyboardBar? = null
    private var foldWatcher: FoldWatcher? = null
    private var state: BarState = BarState.Setup

    private var recorder: Recorder? = null

    /**
     * Goes up whenever a dictation starts, is discarded or is abandoned. An
     * answer from the server is used only if this still has the value it had
     * when the request was made, so a late answer can never type into a
     * different field.
     */
    private var generation = 0
    private var liveInFlight = false
    private var lastLiveSamples = 0

    /** Where the current hands-free part began, in samples since the recording began; 0 otherwise. */
    private var partBase = 0

    /** The live text of the dictation in progress, steadied across clips. */
    private var liveTranscript = LiveTranscript()

    /** The character before the cursor when the dictation began, for spacing. */
    private var textBefore: CharSequence? = null

    /** What was typed into this field, for "scratch that". */
    private val scratch = ScratchThat()

    /** A finished recording the server did not answer for, kept in memory for Retry. */
    private var heldAudio: ByteArray? = null

    private var online: Boolean? = null
    private var lastProbeAt = 0L

    /** The conversation with the AI agent, when there is one. */
    private lateinit var conversation: AgentConversation
    private var bubble: ReplyBubble? = null

    /** True while the dictation in progress is a reply to the agent: it is sent there, never typed. */
    private var replyDictation = false

    /**
     * True while the dictation in progress was begun by holding the pill: it
     * goes to the agent this once, and the mic types again afterwards.
     */
    private var heldDictation = false

    /** Ends a dictation to the agent after a pause (Settings → Vox AI Agent → Conversation, "Send after a pause"); null when off. */
    private var pauseSend: PauseSend? = null

    /**
     * Hands-free mode (Settings → Dictation, "Keep listening after "send""):
     * set while a tap recording keeps listening after a lone "send". Each
     * part is cut by the shared rules ([HandsFree]), transcribed where
     * dictation goes, and handed on in order: typed or sent to the agent when
     * it ended with "send" as the command, carried to the next part when not.
     */
    private var handsFree: HandsFree? = null

    /** The on-device model that hears the islands; never the server. */
    private var islandModel: LocalModel? = null
    private var partsSent = 0
    /** The index of the last part, once the recording has stopped; -1 before. */
    private var lastPart = -1
    private var carried = ""
    private val partResults = HashMap<Int, PartResult>()

    /**
     * True once a part of this hands-free recording has gone to the agent:
     * the rest of the recording is a conversation with it. Later parts go to
     * the agent without its name, a pause can end a turn, and the mic is
     * echo-cancelled or muted while a reply plays. See docs/voice-commands.md
     * "Talking with the agent hands-free".
     */
    private var conversing = false

    /** The parts a pause ended: see [HandsFree.afterPause]. */
    private val pauseParts = HashSet<Int>()

    /** Keeps earlier parts' words on screen in front of the live text; see [PartsOnScreen]. */
    private val partsOnScreen = PartsOnScreen()

    /** How long the reply being read aloud has played; see [ReplySettle]. */
    private val replySettle = ReplySettle()

    private sealed class PartResult {
        data class Text(val text: String) : PartResult()
        data class Failed(val state: BarState) : PartResult()
    }

    /** Types for the typing keyboard; see [Typist]. Its word list arrives from a background read. */
    private val typist = Typist(null, FieldEditor())

    /**
     * The agent renamed, turned on or off in Settings: the bar at rest shows
     * it at once ("Hold for …"), even when the keyboard is already open.
     */
    private val agentListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != Prefs.AGENT_NAME && key != Prefs.AGENT_ENABLED) return@OnSharedPreferenceChangeListener
        main.post {
            // A problem on show stays; the next probe redraws it with the new name.
            val showsAgent = state is BarState.Idle || state is BarState.AgentBusy ||
                state is BarState.AgentReply
            if (showsAgent) show(restingState())
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        prefs.listen(agentListener)
        conversation =
            AgentConversation(this, prefs, AgentConversation.SOURCE_KEYS, ::onAgentState, TextField(), ::onAgentTyped)
        haptics = Haptics(this, prefs)
        // Reminders set from another device get their alarms here too.
        if (prefs.agentOn) ReminderAlarms.sync(this)
        typist.onChange = { bar?.refreshTyping() }
        // About 50,000 words, 140,000 pairs and 41,000 misspellings: read off the main thread so the keyboard appears at once.
        Thread({
            val words = try {
                assets.open(PhoneNames.WORD_LIST).bufferedReader().use { WordList.read(it) }
            } catch (_: Exception) {
                null // letters still type; there is just no swipe or suggestions
            }
            val pairs = words?.let {
                try {
                    assets.open(WORD_PAIRS).bufferedReader().use { reader -> WordPairs.read(reader, it) }
                } catch (_: Exception) {
                    null // words are ranked without context
                }
            }
            val misspellings = words?.let {
                try {
                    assets.open(MISSPELLINGS).bufferedReader().use { reader -> Misspellings.read(reader, it) }
                } catch (_: Exception) {
                    null // misspelled swipes are matched by one-slip variants alone
                }
            }
            if (words != null) main.post { typist.useWords(words, pairs, misspellings) }
        }, "voxctrl-words").start()
    }

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.keyboard_bar, null)
        val created = KeyboardBar(
            root = view,
            prefs = prefs,
            haptics = haptics,
            onPill = ::onPillTapped,
            onPillHold = ::onPillHeld,
            onPillRelease = ::onPillReleased,
            pillReady = ::pillReady,
            holdIgnored = ::holdIgnored,
            onKeyboardButton = ::toggleTyping,
            onKeyboardButtonLong = ::showKeyboardPicker,
            onRight = ::discard,
            onBackspace = ::backspace,
            onAgentStop = { conversation.stop() },
            onAgentClose = { conversation.dismiss() },
        )
        bar = created
        created.attach(typist)
        created.setExpanded(expanded)
        foldWatcher?.stop()
        foldWatcher = FoldWatcher(this) { created.setFold(it) }.also { it.start() }
        created.show(state)
        showAgent(conversation.ui)
        return view
    }

    /** The bar is never full-screen: in landscape it stays one row under the app. */
    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // Another field: "make it shorter" no longer means what the agent typed.
        if (!restarting) {
            conversation.forgetField()
            scratch.forget()
        }
        startTyping(info)
        bar?.refreshLayout()
        if (state !is BarState.Listening && state !is BarState.Finishing) {
            show(restingState())
            probe(force = false)
        }
        // Signed in to an account: a fresh agent token every few hours (the next probe uses it).
        Accounts.renewIfDue(this)
        SyncedWords.syncIfDue(this)
        Updater.checkQuietly(this, prefs, network) { version ->
            if (state is BarState.Idle) notice(getString(R.string.update_available_notice, version))
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        abandon()
        typist.finishComposing()
        scratch.forget()
        super.onFinishInputView(finishingInput)
    }

    /** The keyboard went away: next time it opens, it opens as the voice bar alone. */
    override fun onWindowHidden() {
        super.onWindowHidden()
        setExpanded(false)
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // The user moved the cursor or selected text: the word being typed is
        // no longer at the cursor, so it is left as it is.
        if (ownEditsPending > 0 && SystemClock.uptimeMillis() - lastOwnEdit < OWN_EDIT_WINDOW_MS) {
            // The field reporting one of the keyboard's own edits, perhaps an
            // older one than the field now holds: not the user moving the cursor.
            ownEditsPending--
            return
        }
        ownEditsPending = 0
        if (typist.isComposing && (candidatesEnd == -1 || newSelStart != newSelEnd || newSelEnd != candidatesEnd)) {
            currentInputConnection?.finishComposingText()
            typist.forgetComposing()
        } else if (!typist.isComposing) {
            // Next-word predictions were for where the cursor was.
            typist.forgetComposing()
        }
    }

    override fun onDestroy() {
        prefs.stopListening(agentListener)
        abandon()
        conversation.release()
        bubble?.dismiss()
        foldWatcher?.stop()
        network.shutdownNow()
        liveNetwork.shutdownNow()
        dictationNetwork.shutdownNow()
        local.shutdownNow()
        Thread { LocalEngine.release() }.start()
        super.onDestroy()
    }

    // ── Taps ──────────────────────────────────────────────────────────────────

    /**
     * A tap: dictation to type, or a reply while the green reply window or an
     * approval is on show. Holding the pill is how to talk to the agent.
     */
    private fun onPillTapped() {
        haptic()
        when (val current = state) {
            is BarState.Setup, is BarState.Problem -> openSettings(requestMic = false)
            is BarState.NeedsMic -> openSettings(requestMic = true)
            is BarState.Idle, is BarState.AgentReply -> startListening()
            is BarState.AgentBusy -> conversation.stop()
            is BarState.Listening -> finishListening()
            is BarState.Unreachable -> {
                val audio = heldAudio
                if (current.holdsAudio && audio != null) {
                    show(BarState.Finishing)
                    upload(audio)
                } else {
                    show(BarState.Idle(serverName(), null, holdFor()))
                    probe(force = true)
                }
            }
            is BarState.Finishing, is BarState.Notice -> Unit
        }
    }

    /**
     * False while the pill is grey for a moment (finishing a recording, or a
     * notice such as "Didn't catch that"). A press that begins then is never
     * a tap; see [ai.voxctrl.keys.core.PillPress].
     */
    private fun pillReady() = state !is BarState.Finishing && state !is BarState.Notice

    /**
     * Press and hold: what is said until the finger lifts goes to the agent.
     * False where a hold means nothing more than a tap: no agent is set up,
     * or the pill is not ready to record.
     */
    private fun onPillHeld(): Boolean {
        if (!prefs.agentUsable) return false
        if (state !is BarState.Idle && state !is BarState.AgentReply) return false
        haptic()
        startListening(held = true)
        return true
    }

    /**
     * True when a long press on a pill at rest means nothing at all: no agent
     * is set up, so there is nothing to hold for, and lifting does not
     * dictate either. Only a tap dictates then. Elsewhere (a slow press to
     * stop a recording, say) a refused hold stays the tap it began as.
     */
    private fun holdIgnored() = !prefs.agentUsable && state is BarState.Idle

    /** The finger holding the pill lifted: the held dictation is sent to the agent. */
    private fun onPillReleased() {
        if (heldDictation && recorder != null && state is BarState.Listening) finishListening()
    }

    // ── The typing keyboard ───────────────────────────────────────────────────

    private var expanded = false

    private fun toggleTyping() {
        haptic()
        setExpanded(!expanded)
    }

    private fun setExpanded(show: Boolean) {
        if (!show) typist.finishComposing()
        expanded = show
        bar?.setExpanded(show)
    }

    /** A new field: what the typing keyboard may do in it. */
    private fun startTyping(info: EditorInfo?) {
        val type = info?.inputType ?: InputType.TYPE_NULL
        val kind = type and InputType.TYPE_MASK_CLASS
        val variation = type and InputType.TYPE_MASK_VARIATION
        val text = kind == InputType.TYPE_CLASS_TEXT
        val private = text && variation in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        )
        privateField = private
        val noSentences = !text || private || variation in setOf(
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI,
        )
        val noWords = noSentences || type and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0
        val numbers = kind == InputType.TYPE_CLASS_NUMBER || kind == InputType.TYPE_CLASS_PHONE ||
            kind == InputType.TYPE_CLASS_DATETIME
        typist.startField(
            wordMode = !noWords,
            // Swiping works in every text field but a password's, address bars included, as in other keyboards.
            swipe = text && !private,
            // Double-tap space for ". " also works where an app asks for no suggestions, as on Android's own keyboard.
            fullStops = !noSentences,
            autoCaps = text && !private,
            page = if (numbers) KeyboardLayout.Page.SYMBOLS else KeyboardLayout.Page.LETTERS,
        )
    }

    /** The field holds a password: the agent is never given its text. */
    private var privateField = false

    /** The field as the agent conversation sees it: "type that", and rewrites the user said yes to. */
    private inner class TextField : FieldAccess {
        override fun type(text: String): Boolean {
            val connection = currentInputConnection ?: return false
            typist.finishComposing()
            val typed = TextJoiner.join(connection.getTextBeforeCursor(1, 0), text)
            connection.commitText(typed, 1)
            scratch.typed(typed)
            return true
        }

        override fun read(): String? {
            if (privateField) return null
            val request = ExtractedTextRequest().apply { hintMaxChars = MAX_FIELD_CHARS }
            val extracted = currentInputConnection?.getExtractedText(request, 0) ?: return null
            // Only the whole field will do: offsets into part of it would replace the wrong text.
            if (extracted.startOffset != 0) return null
            return extracted.text?.toString()
        }

        override fun cursor(): Int? {
            if (privateField) return null
            val request = ExtractedTextRequest().apply { hintMaxChars = MAX_FIELD_CHARS }
            val extracted = currentInputConnection?.getExtractedText(request, 0) ?: return null
            if (extracted.startOffset != 0 || extracted.selectionEnd < 0) return null
            // ExtractedText counts UTF-16 units; the server counts characters.
            val text = extracted.text?.toString() ?: return null
            val end = extracted.selectionEnd.coerceAtMost(text.length)
            return text.codePointCount(0, end)
        }

        override fun selection(): SelectedText? {
            if (privateField) return null
            val text = selectedText() ?: return null
            if (text.isBlank() || text.length > MAX_FIELD_CHARS) return null
            val request = ExtractedTextRequest().apply { hintMaxChars = MAX_FIELD_CHARS }
            val extracted = currentInputConnection?.getExtractedText(request, 0)
            val start = extracted?.takeIf { it.startOffset == 0 }?.let { minOf(it.selectionStart, it.selectionEnd) }
            return SelectedText(text, start?.takeIf { it >= 0 })
        }

        override fun replaceSelected(selected: SelectedText, text: String): Boolean {
            val connection = currentInputConnection ?: return false
            val range = if (selectedText() == selected.text) null else {
                FieldText.rangeOfSelected(read() ?: return false, selected.text, selected.start) ?: return false
            }
            typist.finishComposing()
            connection.beginBatchEdit()
            connection.finishComposingText()
            if (range != null) connection.setSelection(range.first, range.second)
            connection.commitText(text, 1)
            connection.endBatchEdit()
            scratch.typed(text, replaced = selected.text)
            return true
        }

        override fun info(): FieldInfo? {
            val editor = currentInputEditorInfo ?: return null
            val pkg = editor.packageName ?: return null
            // Android lets a keyboard see the app it is typing into, so its name can be read.
            val label = try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
            } catch (e: PackageManager.NameNotFoundException) {
                null
            }
            return FieldInfo.of(pkg, label, editor.inputType, editor.imeOptions)
        }

        override fun replace(target: String?, text: String): Boolean {
            val connection = currentInputConnection ?: return false
            val contents = read() ?: return false
            val (start, end) = FieldText.rangeOf(contents, target) ?: return false
            typist.finishComposing()
            connection.beginBatchEdit()
            connection.finishComposingText()
            connection.setSelection(start, end)
            connection.commitText(text, 1)
            connection.endBatchEdit()
            return true
        }
    }

    /** Edits the keyboard made whose cursor report has not come back yet; see onUpdateSelection. */
    private var ownEditsPending = 0
    private var lastOwnEdit = 0L

    /** The field the keyboard is typing into, as the [Typist] sees it. */
    private inner class FieldEditor : Typist.Editor {
        private var depth = 0
        private var edited = false

        override fun batch(edits: () -> Unit) {
            val connection = currentInputConnection
            if (depth++ == 0) {
                edited = false
                connection?.beginBatchEdit()
            }
            try {
                edits()
            } finally {
                if (--depth == 0) {
                    connection?.endBatchEdit()
                    if (edited) {
                        ownEditsPending++
                        lastOwnEdit = SystemClock.uptimeMillis()
                    }
                }
            }
        }

        private fun edit() {
            edited = true
            if (depth == 0) {
                ownEditsPending++
                lastOwnEdit = SystemClock.uptimeMillis()
            }
        }

        override fun textBeforeCursor(n: Int): CharSequence? = currentInputConnection?.getTextBeforeCursor(n, 0)

        override fun setComposing(text: String) {
            edit()
            currentInputConnection?.setComposingText(text, 1)
        }

        override fun commit(text: String) {
            edit()
            currentInputConnection?.commitText(text, 1)
        }

        override fun finishComposing() {
            edit()
            currentInputConnection?.finishComposingText()
        }

        override fun deleteBefore() {
            edit()
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
        }

        override fun enter() {
            edit()
            val info = currentInputEditorInfo
            val action = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
            val multiLine = (info?.inputType ?: 0) and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
            val noAction = (info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
            if (info == null || multiLine || noAction || action == EditorInfo.IME_ACTION_NONE ||
                action == EditorInfo.IME_ACTION_UNSPECIFIED
            ) {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            } else {
                currentInputConnection?.performEditorAction(action)
            }
        }

        override fun capsAtCursor(): Boolean {
            val type = currentInputEditorInfo?.inputType ?: return false
            return (currentInputConnection?.getCursorCapsMode(type) ?: 0) != 0
        }
    }

    private fun showKeyboardPicker() {
        haptic()
        getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
    }

    private fun backspace() {
        haptic()
        // Through the typist, so a word being typed loses a letter rather than its underline.
        typist.tapDelete()
    }

    // ── A dictation ───────────────────────────────────────────────────────────

    /** Begins a dictation. [held]: begun by holding the pill, so it goes to the agent whatever the mode. */
    private fun startListening(held: Boolean = false) {
        val onPhone = localModel()
        if (!prefs.serverConfig().configured && onPhone == null) {
            show(BarState.Setup)
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            show(BarState.NeedsMic)
            return
        }
        // The agent stops talking: the press means the user has something to
        // say, and the mic would record the reply.
        conversation.silence()
        val session = ++generation
        endHandsFree()
        dropStream()
        // A dictation for the server goes to it as it is recorded; the
        // recorder hands each chunk over on its own thread, in order.
        val feed = if (onPhone == null) AudioFeed() else null
        val started = Recorder(
            onChunk = { total, level, chunk ->
                feed?.push(chunk)
                main.post { onChunk(session, total, level, chunk) }
            },
            onLimit = { main.post { if (session == generation && state is BarState.Listening) finishListening() } },
        )
        if (!started.start()) {
            show(BarState.Notice(getString(R.string.mic_unavailable)))
            main.postDelayed({ if (state is BarState.Notice) show(restingState()) }, NOTICE_MS)
            return
        }
        // A word being typed is finished as it is; the dictation follows it.
        typist.finishComposing()
        recorder = started
        heldAudio = null
        liveInFlight = false
        lastLiveSamples = 0
        partBase = 0
        liveTranscript = LiveTranscript()
        textBefore = currentInputConnection?.getTextBeforeCursor(1, 0)
        previewing = false
        // Held, inside the reply window, or with an approval waiting,
        // this dictation is the agent's: the window waits for it to finish.
        heldDictation = held && prefs.agentUsable
        replyDictation = prefs.agentUsable && (held || conversation.replyOpen || conversation.approvalPending)
        if (replyDictation) {
            conversation.holdReplyWindow()
            bar?.agentPanel?.holdCountdown()
            bubble?.holdCountdown()
        }
        pauseSend = if (replyDictation) prefs.agentPause() else null
        show(BarState.Listening(if (replyDictation) agentName() else null))
        // Load the phone's model while the user speaks; usually already loaded.
        if (onPhone != null) preload(onPhone)
        // Hands-free: a tap recording that isn't for the agent, with a model
        // on the phone to hear "send" (it is never listened for on a server).
        val hearing = if (prefs.handsFree && !held && !replyDictation) handsFreeModel() else null
        if (hearing != null) {
            handsFree = HandsFree.start(prefs.handsFreeIdleSecs, prefs.handsFreePhrases)
            // For the whole recording: a pause also ends the turn that starts
            // a conversation ("Hey Carl, …"); in dictation it is carried.
            handsFree?.setPauseEnd(if (prefs.agentPauseSend) prefs.agentPauseMs else 0)
            if (handsFree != null) {
                islandModel = hearing
                if (hearing != onPhone) preload(hearing)
            }
        }
        // Hands-free sends a recording in parts, each once it is cut, so it is not streamed.
        if (feed != null) {
            if (handsFree == null) streamDictation(session, feed) else feed.abort()
        }
    }

    /** Starts sending the dictation being recorded to the server; see [StreamedDictation]. */
    private fun streamDictation(session: Int, feed: AudioFeed) {
        val dictation = StreamedDictation(session, feed)
        streaming = dictation
        val client = ServerClient(prefs.serverConfig(), readTimeoutMs = ServerClient.DICTATION_READ_TIMEOUT_MS)
        val prompt = prefs.dictationPrompt
        val language = prefs.language
        dictationNetwork.execute {
            val outcome: Any = try {
                client.transcribeStreaming(feed, prompt, language)
            } catch (e: ServerException) {
                e
            } catch (e: Exception) {
                ServerException(Failure.SERVER_ERROR, e.message ?: "", e)
            }
            main.post { streamDone(dictation, outcome) }
        }
    }

    /** The streamed upload came back, before or after the recording ended. */
    private fun streamDone(dictation: StreamedDictation, outcome: Any) {
        if (streaming !== dictation || dictation.session != generation) return
        val wav = dictation.wav
        if (wav == null) {
            // Still recording (a broken connection, say): settled when it
            // ends. The rest of the recording is not queued for it meanwhile.
            dictation.early = outcome
            dictation.feed.abort()
            return
        }
        streaming = null
        streamSettled(wav, outcome)
    }

    private fun streamSettled(wav: ByteArray, outcome: Any) {
        when {
            outcome is Streamed.Text -> onTranscribed(outcome.text)
            // The server would not take a stream, or the stream broke: the
            // finished recording goes whole, as it always did, with Retry if
            // the server can't be reached at all.
            outcome is Streamed.Refused -> upload(wav)
            outcome is ServerException && outcome.failure == Failure.UNREACHABLE -> upload(wav)
            else -> uploaded(wav, outcome)
        }
    }

    /** Stops sending a streamed dictation that will not be needed. */
    private fun dropStream() {
        streaming?.feed?.abort()
        streaming = null
    }

    /**
     * The recording ended and its stream is finishing: if the upload makes
     * no progress (the network went away), it is given up and the recording
     * sent whole, which says plainly if the server can't be reached.
     */
    private fun watchStream(dictation: StreamedDictation) {
        main.postDelayed({
            if (streaming !== dictation) return@postDelayed
            if (dictation.feed.stalled()) dictation.feed.abort() else if (!dictation.feed.sent) watchStream(dictation)
        }, STREAM_CHECK_MS)
    }

    /**
     * The model that hears hands-free islands: the On this phone model if
     * dictation uses it, else the first downloaded one. Null when the phone
     * can't run one or none is downloaded; then a recording isn't hands-free.
     */
    private fun handsFreeModel(): LocalModel? {
        if (!LocalEngine.supported) return null
        return localModel() ?: LocalModels.ALL.firstOrNull { ModelStore.ready(this, it) }
    }

    private fun onChunk(session: Int, totalSamples: Int, level: Float, chunk: ShortArray) {
        if (session != generation || state !is BarState.Listening) return
        bar?.pushLevel(level)
        bar?.setSeconds(totalSamples / Wav.SAMPLE_RATE)
        // A reply to the agent is never shown in the field, not even as a preview.
        // Counted from the start of the current hands-free part, which is all the recorder still holds.
        val inPart = totalSamples - partBase
        if (prefs.liveText && !replyDictation && LiveClips.shouldSend(inPart, lastLiveSamples, liveInFlight)) {
            sendLiveClip(session, inPart)
        }
        // A question to the agent, then a pause: sent as a tap (or lifting the finger) would.
        if (pauseSend?.push(totalSamples, level) == true) {
            finishListening()
            return
        }
        val hf = handsFree ?: return
        // A reply being read aloud must not be heard as the user. In a
        // conversation the phone's echo canceller may take it out of the mic,
        // and then the user can still be heard, to talk over it; without one,
        // the mic records silence while it plays.
        val speaking = prefs.agentUsable && conversation.speaking
        val rec = recorder
        val settled = replySettle.push(speaking, chunk.size)
        if (conversing && rec != null && rec.echoCancelled) {
            rec.muted = false
            // The reply's first second is muted while the canceller learns it.
            hf.hearOverReply(speaking && settled)
            hf.mute(speaking && !settled)
        } else {
            rec?.muted = conversing && speaking
            hf.hearOverReply(false)
            hf.mute(speaking)
        }
        for (event in hf.push(chunk)) onHandsFree(session, hf, event)
    }

    // ── Hands-free ────────────────────────────────────────────────────────────

    private fun onHandsFree(session: Int, hf: HandsFree, event: HandsFree.Event) {
        if (session != generation || handsFree !== hf) return
        when (event) {
            is HandsFree.Event.Candidate -> hearIsland(session, hf, event)
            is HandsFree.Event.Withdrawn -> bar?.setSending(false)
            is HandsFree.Event.Cut -> cutPart(session, event.partEnd)
            is HandsFree.Event.Paused -> cutPart(session, event.partEnd, byPause = true)
            // The user talked over the reply: nothing more of it is spoken; what they say is their next turn.
            HandsFree.Event.Interrupt -> conversation.silence()
            HandsFree.Event.Idle -> if (state is BarState.Listening) finishListening()
        }
    }

    /** Transcribes the island on the phone, and only there, to hear whether it said "send". */
    private fun hearIsland(session: Int, hf: HandsFree, candidate: HandsFree.Event.Candidate) {
        val model = islandModel ?: return
        val pcm = recorder?.snapshotRange(candidate.islandStart, candidate.islandEnd) ?: return
        val file = ModelStore.file(this, model)
        val threads = prefs.localThreads
        val language = prefs.language
        local.execute {
            val heard = try {
                LocalEngine.load(model, file, threads)
                HandsFree.isIsland(LocalEngine.transcribeIsland(Wav.toFloats(pcm), language), hf.phrases)
            } catch (_: Throwable) {
                false
            }
            main.post {
                if (session != generation || handsFree !== hf) return@post
                // Speaking now still cancels it: the bar says so until the pause has lasted.
                if (heard && state is BarState.Listening) bar?.setSending(true)
                hf.islandHeard(candidate.id, heard)?.let { onHandsFree(session, hf, it) }
            }
        }
    }

    /**
     * "send" was heard and the pause lasted, or ([byPause]) a turn ended
     * with a pause: what was said since the last cut goes as one dictation.
     */
    private fun cutPart(session: Int, partEnd: Int, byPause: Boolean = false) {
        val recording = recorder ?: return
        bar?.setSending(false)
        val pcm = recording.takeUntil(partEnd)
        val index = partsSent++
        // Live text starts again with the next part; this part's words stay
        // on screen in front of it until its transcript comes back.
        partsOnScreen.cut(index, liveTranscript.text)
        liveTranscript = LiveTranscript()
        lastLiveSamples = 0
        partBase = partEnd
        if (byPause) pauseParts += index
        sendPart(session, index, pcm)
    }

    /** Transcribes part [index] where dictation goes: on the phone, or the server or account service. */
    private fun sendPart(session: Int, index: Int, pcm: ShortArray) {
        val onPhone = localModel()
        if (onPhone != null) {
            val file = ModelStore.file(this, onPhone)
            val threads = prefs.localThreads
            val language = prefs.language
            val names = prefs.vocabulary
            local.execute {
                val outcome: Any = try {
                    LocalEngine.load(onPhone, file, threads)
                    PhoneNames.fix(this, LocalEngine.transcribe(Wav.toFloats(pcm), language), names)
                } catch (e: Throwable) {
                    e
                }
                main.post {
                    if (session != generation) return@post
                    partDone(index, if (outcome is String) PartResult.Text(outcome) else PartResult.Failed(BarState.Problem(getString(R.string.local_failed))))
                }
            }
            return
        }
        val wav = Wav.encode(pcm)
        val client = ServerClient(prefs.serverConfig(), readTimeoutMs = ServerClient.DICTATION_READ_TIMEOUT_MS)
        val prompt = prefs.dictationPrompt
        val language = prefs.language
        network.execute {
            val outcome: Any = try {
                client.transcribe(wav, prompt, language)
            } catch (e: ServerException) {
                e
            } catch (e: Exception) {
                ServerException(Failure.SERVER_ERROR, e.message ?: "", e)
            }
            main.post {
                if (session != generation) return@post
                val result = when {
                    outcome is String -> PartResult.Text(outcome)
                    outcome is ServerException && outcome.failure == Failure.UNREACHABLE ->
                        PartResult.Failed(BarState.Unreachable(serverName(), holdsAudio = false))
                    outcome is ServerException -> PartResult.Failed(problemFor(outcome))
                    else -> PartResult.Failed(BarState.Problem(getString(R.string.local_failed)))
                }
                partDone(index, result)
            }
        }
    }

    /** Part [index] has its transcript: hand on every part now ready, in the order they were said. */
    private fun partDone(index: Int, result: PartResult) {
        val hf = handsFree ?: return
        partResults[index] = result
        for (ready in hf.ready(index)) {
            val part = partResults.remove(ready) ?: continue
            partsOnScreen.handled(ready)
            val last = ready == lastPart
            when (part) {
                is PartResult.Failed -> {
                    // A part that wasn't transcribed: say so, and stop listening.
                    generation++
                    recorder?.stop()
                    recorder = null
                    endHandsFree()
                    currentInputConnection?.finishComposingText()
                    show(part.state)
                    return
                }
                is PartResult.Text -> if (last) {
                    val text = HandsFree.joinParts(carried, part.text)
                    val wasConversing = conversing
                    endHandsFree()
                    if (text.isEmpty()) {
                        clearComposing()
                        show(restingState())
                    } else if (wasConversing && prefs.agentUsable) {
                        // The last turn of a conversation is the agent's too.
                        if (!conversationTurn(text)) conversation.handleTranscript(text, true)
                        clearComposing()
                        show(restingState())
                    } else {
                        onTranscribed(text)
                    }
                    return
                } else if (pauseParts.remove(ready)) {
                    // A pause ended the turn: to the agent it goes whatever it
                    // ends with, a "send" taken off; plain dictation is carried.
                    val end = hf.end(carried, part.text)
                    val text = HandsFree.afterPause(end, conversing && prefs.agentUsable) {
                        prefs.agentUsable && AgentCommand.afterWakeWord(it, agentName(), prefs.agentAlsoHeard) != null
                    }
                    if (text == null) {
                        carried = (end as HandsFree.PartEnd.Carry).carry
                    } else {
                        carried = ""
                        deliverPart(text)
                    }
                } else {
                    when (val end = hf.end(carried, part.text)) {
                        is HandsFree.PartEnd.Send -> {
                            carried = ""
                            deliverPart(end.text)
                        }
                        is HandsFree.PartEnd.Carry -> carried = end.carry
                    }
                }
            }
        }
        showParts()
    }

    /**
     * Shows the hands-free dictation so far as composing text: what is
     * carried, the parts still being transcribed, then the live text. Not in
     * a conversation, whose turns go to the agent, not the field.
     */
    private fun showParts() {
        if (handsFree == null || conversing) return
        preview(TextJoiner.join(textBefore, partsOnScreen.shown(carried, liveTranscript.text)))
    }

    /**
     * A part that ended with "send" (or a pause; see [HandsFree.afterPause]): typed,
     * or sent to the agent when it says "Hey Carl, …" or the recording is a
     * conversation with it. The mic stays on.
     */
    private fun deliverPart(text: String) {
        if (text.isEmpty() || handsFree == null) return
        if (conversing && prefs.agentUsable) {
            clearComposing()
            if (conversationTurn(text)) return
            val ends = AgentCommand.parse(text, agentName(), prefs.agentAlsoHeard) is AgentCommand.End
            conversation.handleTranscript(text, true)
            if (ends) stopConversation()
            return
        }
        if (prefs.agentUsable && conversation.handleTranscript(text, false, false)) {
            clearComposing()
            if (AgentCommand.parse(text, agentName(), prefs.agentAlsoHeard) !is AgentCommand.End) startConversation()
            return
        }
        typeDictation(text)
    }

    /**
     * A conversation turn said without the agent's name that ends the
     * conversation ("we're done") or stops the reply ("stop"); true when it
     * was one and has been dealt with. A yes or no to an approval comes first.
     */
    private fun conversationTurn(text: String): Boolean {
        if (conversation.approvalPending) return false
        return when (HandsFree.conversationTurn(text)) {
            HandsFree.ConversationTurn.END -> {
                conversation.end()
                stopConversation()
                true
            }
            HandsFree.ConversationTurn.STOP -> {
                conversation.stop()
                true
            }
            null -> false
        }
    }

    /** Something said in this hands-free recording went to the agent: the rest of it is a conversation. */
    private fun startConversation() {
        val hf = handsFree ?: return
        if (conversing) return
        conversing = true
        recorder?.echoCancelWanted = prefs.handsFreeEchoCancel
        if (state is BarState.Listening) show(BarState.Listening(agentName()))
    }

    /** "We're done": the conversation is over, and so is the recording. What is left of it is dropped. */
    private fun stopConversation() {
        if (handsFree == null) return
        generation++
        recorder?.stop()
        recorder = null
        endHandsFree()
        clearComposing()
        show(restingState())
    }

    /** The recording stopped: the rest is the last part, delivered with what was carried, no "send" needed. */
    private fun finishHandsFree(recording: Recorder) {
        bar?.setSending(false)
        val pcm = recording.takeAll()
        val index = partsSent++
        lastPart = index
        show(BarState.Finishing)
        if (pcm.size < MIN_SAMPLES) partDone(index, PartResult.Text("")) else sendPart(generation, index, pcm)
    }

    private fun endHandsFree() {
        handsFree?.close()
        handsFree = null
        islandModel = null
        partsSent = 0
        lastPart = -1
        carried = ""
        partResults.clear()
        conversing = false
        pauseParts.clear()
        partsOnScreen.clear()
        partBase = 0
        bar?.setSending(false)
    }

    /**
     * Sends what has been said so far, up to the latest pause between words,
     * and shows the answer as composing text.
     */
    private fun sendLiveClip(session: Int, totalSamples: Int) {
        val pcm = recorder?.snapshotPcm() ?: return
        liveInFlight = true
        lastLiveSamples = totalSamples
        val onPhone = localModel()
        val client = ServerClient(prefs.serverConfig())
        val prompt = prefs.dictationPrompt
        val language = prefs.language
        val names = prefs.vocabulary
        val transcript = liveTranscript
        liveNetwork.execute {
            // Nothing said yet: a model given only silence makes words up.
            val end = LiveClips.clipEnd(pcm)
            val text = if (end == null) null else try {
                if (onPhone != null) {
                    // Skipped while the model is loading or busy: the next clip carries more anyway.
                    if (LocalEngine.current == onPhone) {
                        LocalEngine.tryTranscribe(Wav.toFloats(pcm, end), language)?.let { PhoneNames.fix(this, it, names) }
                    } else {
                        null
                    }
                } else {
                    client.transcribe(Wav.encode(pcm, end), prompt, language, live = true)
                }
            } catch (_: Exception) {
                // Live text is a preview; the final upload reports problems. A
                // busy server (503) skipped this clip on purpose: the next one
                // carries more of the recording anyway.
                null
            }
            main.post {
                if (session != generation) return@post
                liveInFlight = false
                // A clip of a hands-free part already cut: its words are no longer the live text.
                if (transcript !== liveTranscript) return@post
                if (state !is BarState.Listening || text.isNullOrEmpty()) return@post
                val shown = transcript.update(text) ?: return@post
                val withParts = if (handsFree != null && !conversing) partsOnScreen.shown(carried, shown) else shown
                preview(TextJoiner.join(textBefore, withParts))
            }
        }
    }

    private fun finishListening() {
        val recording = recorder ?: return
        recording.stop()
        recorder = null
        pauseSend = null
        if (handsFree != null) {
            finishHandsFree(recording)
            return
        }
        if (recording.samples < MIN_SAMPLES) {
            // A slip of the thumb, not a dictation.
            dropStream()
            clearComposing()
            endReplyDictation()
            show(restingState())
            return
        }
        show(BarState.Finishing)
        val onPhone = localModel()
        val dictation = streaming
        when {
            onPhone != null -> {
                dropStream()
                transcribeOnPhone(onPhone, recording.snapshotPcm())
            }
            dictation != null -> {
                val wav = recording.snapshotWav()
                dictation.wav = wav
                val early = dictation.early
                if (early != null) {
                    streaming = null
                    streamSettled(wav, early)
                } else {
                    dictation.feed.end()
                    watchStream(dictation)
                }
            }
            else -> upload(recording.snapshotWav())
        }
    }

    // ── On this phone ─────────────────────────────────────────────────────────

    /** The model to transcribe with on the phone, or null to use the server. */
    private fun localModel(): LocalModel? = ModelStore.forDictation(this, prefs)

    private fun preload(model: LocalModel) {
        if (LocalEngine.current == model) return
        val file = ModelStore.file(this, model)
        val threads = prefs.localThreads
        local.execute {
            try {
                LocalEngine.load(model, file, threads)
            } catch (_: Exception) {
                // Said when the dictation is transcribed.
            }
        }
    }

    /** Transcribes a finished recording with the phone's model and types the answer. */
    private fun transcribeOnPhone(model: LocalModel, pcm: ShortArray) {
        val session = generation
        val file = ModelStore.file(this, model)
        val threads = prefs.localThreads
        val language = prefs.language
        val names = prefs.vocabulary
        // A live clip still running would only make the final wait.
        LocalEngine.abort()
        local.execute {
            val outcome: Any = try {
                LocalEngine.load(model, file, threads)
                PhoneNames.fix(this, LocalEngine.transcribe(Wav.toFloats(pcm), language), names)
            } catch (e: Throwable) {
                e
            }
            main.post {
                if (session != generation) return@post
                if (outcome is String) {
                    onTranscribed(outcome)
                } else {
                    heldAudio = null
                    currentInputConnection?.finishComposingText()
                    endReplyDictation()
                    show(BarState.Problem(getString(R.string.local_failed)))
                }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // The model is a few hundred megabytes; when Android is short of memory, give it back.
        @Suppress("DEPRECATION")
        val short = level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (short && recorder == null && state !is BarState.Finishing) local.execute { LocalEngine.release() }
    }

    /** Sends a finished recording and types the answer. */
    private fun upload(wav: ByteArray) {
        val session = generation
        val client = ServerClient(prefs.serverConfig(), readTimeoutMs = ServerClient.DICTATION_READ_TIMEOUT_MS)
        val prompt = prefs.dictationPrompt
        val language = prefs.language
        network.execute {
            val outcome: Any = try {
                client.transcribe(wav, prompt, language)
            } catch (e: ServerException) {
                e
            } catch (e: Exception) {
                ServerException(Failure.SERVER_ERROR, e.message ?: "", e)
            }
            main.post {
                if (session != generation) return@post
                uploaded(wav, outcome)
            }
        }
    }

    /** What sending [wav] came back with: the transcript, or the recording kept for Retry, or a problem. */
    private fun uploaded(wav: ByteArray, outcome: Any) {
        when {
            outcome is String -> onTranscribed(outcome)
            outcome is ServerException && outcome.failure == Failure.UNREACHABLE -> {
                // Keep the recording, and any live text on screen, for Retry.
                heldAudio = wav
                online = false
                show(BarState.Unreachable(serverName(), holdsAudio = true))
            }
            outcome is ServerException && outcome.failure == Failure.TIMEOUT -> {
                // The server is up but did not answer in time: keep the
                // recording for Retry, and say so rather than "Can't reach".
                heldAudio = wav
                show(BarState.Unreachable(serverName(), holdsAudio = true, label = getString(R.string.server_slow)))
            }
            outcome is ServerException && outcome.failure == Failure.BUSY -> {
                // Nothing was run: the same recording can go again in a
                // moment. The server is up, so this is not "offline".
                heldAudio = wav
                show(BarState.Unreachable(serverName(), holdsAudio = true, label = getString(R.string.server_busy)))
            }
            outcome is ServerException -> {
                heldAudio = null
                // Whatever live text is showing stays, as ordinary text.
                currentInputConnection?.finishComposingText()
                show(problemFor(outcome))
            }
        }
    }

    private fun onTranscribed(text: String) {
        heldAudio = null
        online = true
        lastProbeAt = SystemClock.elapsedRealtime()
        val toAgent = replyDictation
        val held = heldDictation
        heldDictation = false
        if (text.isEmpty()) {
            clearComposing()
            endReplyDictation()
            notice(getString(R.string.nothing_heard))
            return
        }
        // "Hey Carl, …" or "Vox Control, tell Carl …", a reply inside the reply window,
        // or a yes or no to an approval: sent to the agent and never typed.
        if (prefs.agentUsable && conversation.handleTranscript(text, toAgent, held)) {
            replyDictation = false
            clearComposing()
            show(restingState())
            return
        }
        endReplyDictation()
        val done = typeDictation(text)
        show(restingState())
        if (!done) notice(getString(R.string.scratch_nothing))
    }

    /**
     * Types a finished dictation in place of its live text, with its voice
     * shortcuts written out, or does what it says when it is "scratch that".
     * False when there was nothing to scratch.
     */
    private fun typeDictation(text: String): Boolean {
        val connection = currentInputConnection ?: return true
        if (ScratchThat.said(text)) {
            clearComposing()
            // Putting text back would replace what is selected.
            if (selectedText() != null) return false
            val last = scratch.take { connection.getTextBeforeCursor(it, 0) } ?: return false
            connection.beginBatchEdit()
            connection.deleteSurroundingText(last.text.length, 0)
            if (last.replaced.isNotEmpty()) connection.commitText(last.replaced, 1)
            connection.endBatchEdit()
            textBefore = connection.getTextBeforeCursor(1, 0)
            return true
        }
        val typed = TextJoiner.join(textBefore, Shortcuts.expand(text, prefs.shortcuts))
        connection.commitText(typed, 1)
        previewing = false
        scratch.typed(typed)
        textBefore = typed.takeLast(1)
        return true
    }

    /** The right button while listening, or with a recording waiting: throw it away. */
    private fun discard() {
        haptic()
        generation++
        recorder?.stop()
        recorder = null
        endHandsFree()
        dropStream()
        heldAudio = null
        liveInFlight = false
        clearComposing()
        endReplyDictation()
        show(restingState())
    }

    /**
     * The keyboard is going away. The microphone closes now, and nothing that
     * is still on its way back from the server will be typed, because the
     * field it belonged to may be gone. Live text already on screen stays.
     */
    private fun abandon() {
        if (recorder == null && heldAudio == null && state !is BarState.Finishing) return
        generation++
        recorder?.stop()
        recorder = null
        // A keyboard that isn't shown must not keep the mic open; parts on their way are dropped.
        endHandsFree()
        dropStream()
        heldAudio = null
        liveInFlight = false
        currentInputConnection?.finishComposingText()
        endReplyDictation()
        state = restingState()
        bar?.show(state)
    }

    // ── The AI agent ──────────────────────────────────────────────────────────

    private fun agentName() = prefs.agentName.ifBlank { Prefs.DEFAULT_AGENT_NAME }

    /** A dictation that was going to the agent came to nothing: the reply window gets a little longer. */
    private fun endReplyDictation() {
        heldDictation = false
        if (!replyDictation) return
        replyDictation = false
        conversation.resumeReplyWindow()
    }

    /** The agent's text went into the field: the mic types again. A hold goes back to the agent. */
    private fun onAgentTyped() {
        val atRest = state is BarState.Idle || state is BarState.AgentBusy || state is BarState.AgentReply
        if (atRest) show(restingState())
    }

    /** The conversation moved on: redraw its panel, and the pill if the bar is at rest. */
    private fun onAgentState(ui: AgentUi) {
        showAgent(ui)
        val atRest = state is BarState.Idle || state is BarState.AgentBusy || state is BarState.AgentReply
        if (atRest) show(restingState())
    }

    /** In the floating bubble when the user chose it and Android allows it; otherwise above the bar. */
    private fun showAgent(ui: AgentUi) {
        if (ReplyBubble.available(this, prefs)) {
            val floating = bubble ?: ReplyBubble(this, { conversation.stop() }, { conversation.dismiss() })
                .also { bubble = it }
            floating.render(ui)
            bar?.agentPanel?.render(AgentUi.Hidden)
        } else {
            bubble?.dismiss()
            bar?.agentPanel?.render(ui)
        }
    }

    private fun notice(message: String) {
        show(BarState.Notice(message))
        main.postDelayed({ if (state is BarState.Notice) show(restingState()) }, NOTICE_MS)
    }

    /** Live text of the dictation in progress is in the field. */
    private var previewing = false

    /** The text selected in the field, or null. */
    private fun selectedText(): String? = currentInputConnection?.getSelectedText(0)?.toString()?.takeIf { it.isNotEmpty() }

    /**
     * Shows [text] in the field as live text. Not while text is selected: it
     * would replace it, and the dictation may be about it ("Hey Carl, make
     * this shorter"). A dictation meant for the field replaces it at the end.
     */
    private fun preview(text: String) {
        if (!previewing && selectedText() != null) return
        previewing = true
        currentInputConnection?.setComposingText(text, 1)
    }

    private fun clearComposing() {
        // With no live text showing, clearing it would delete selected text.
        if (!previewing && selectedText() != null) return
        previewing = false
        currentInputConnection?.let {
            it.setComposingText("", 1)
            it.finishComposingText()
        }
    }

    // ── The server's status ───────────────────────────────────────────────────

    /** Asks the server whether it is there, at most every [PROBE_INTERVAL_MS] unless [force]d. */
    private fun probe(force: Boolean) {
        val config = prefs.serverConfig()
        if (!config.configured) return
        val now = SystemClock.elapsedRealtime()
        if (!force && online == true && now - lastProbeAt < PROBE_INTERVAL_MS) return
        lastProbeAt = now
        network.execute {
            val failure: ServerException? = try {
                val info = ServerClient(config, readTimeoutMs = PROBE_READ_TIMEOUT_MS).probe()
                if (Compatibility.speaks(info.contract)) {
                    null
                } else {
                    ServerException(Failure.INCOMPATIBLE, getString(R.string.keyboard_too_old, info.version ?: ""))
                }
            } catch (e: ServerException) {
                e
            } catch (e: Exception) {
                ServerException(Failure.UNREACHABLE, e.message ?: "", e)
            }
            // While there, ask whether the server has an AI agent and what it is called.
            // A hosted agent is asked directly, the server's agent only once the server answered.
            val agent = if (failure == null || prefs.agentHosted) {
                try {
                    if (prefs.agentUnlocked && prefs.agentConfigured) {
                        prefs.agentBackend(AgentConversation.SOURCE_KEYS, PROBE_READ_TIMEOUT_MS).status()
                    } else {
                        ai.voxctrl.keys.core.AgentStatus(false, "")
                    }
                } catch (_: Exception) {
                    null // keep what was known; the next probe asks again
                }
            } else {
                null
            }
            main.post {
                if (agent != null) prefs.rememberAgent(agent)
                online = failure == null
                // Only a bar at rest is updated; a dictation in progress finds out for itself.
                if (atRest()) {
                    show(
                        when {
                            failure == null || localModel() != null -> restingState()
                            failure.failure == Failure.UNREACHABLE -> BarState.Unreachable(serverName(), holdsAudio = false)
                            else -> problemFor(failure)
                        },
                    )
                }
            }
        }
    }

    private fun problemFor(failure: ServerException): BarState = when (failure.failure) {
        Failure.NOT_CONFIGURED -> BarState.Setup
        Failure.UNREACHABLE -> BarState.Unreachable(serverName(), holdsAudio = false)
        Failure.TIMEOUT -> BarState.Unreachable(serverName(), holdsAudio = false, label = getString(R.string.server_slow))
        Failure.INCOMPATIBLE -> BarState.Problem(getString(R.string.update_keyboard))
        else -> BarState.Problem(getString(R.string.check_settings))
    }

    /** Nothing is being recorded, sent or shown for a moment: the bar may change under the user. */
    private fun atRest() = state is BarState.Idle || state is BarState.Problem ||
        state is BarState.AgentBusy || state is BarState.AgentReply ||
        (state as? BarState.Unreachable)?.holdsAudio == false

    /** What the bar shows when nothing is happening. */
    private fun restingState(): BarState = when {
        !prefs.serverConfig().configured && localModel() == null -> BarState.Setup
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> BarState.NeedsMic
        prefs.agentUsable && conversation.busy -> BarState.AgentBusy(agentName())
        prefs.agentUsable && conversation.approvalPending -> BarState.AgentReply(agentName(), approval = true)
        prefs.agentUsable && conversation.replyOpen -> BarState.AgentReply(agentName(), approval = false)
        // Dictation on the phone does not need the server: the dot shows ready.
        localModel() != null -> BarState.Idle(serverName(), true, holdFor())
        else -> BarState.Idle(serverName(), online, holdFor())
    }

    /** The agent a hold on the pill talks to, named under "Tap to speak"; null when none is set up. */
    private fun holdFor() = if (prefs.agentUsable) agentName() else null

    private fun serverName() = Endpoint.displayName(prefs.endpoint)

    private fun show(next: BarState) {
        state = next
        bar?.show(next)
    }

    private fun openSettings(requestMic: Boolean) {
        startActivity(
            Intent(this, SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(SettingsActivity.EXTRA_REQUEST_MIC, requestMic),
        )
    }

    private fun haptic() = haptics.tap()

    private companion object {
        /** Shorter than this is a mis-tap: a third of a second. */
        const val MIN_SAMPLES = Wav.SAMPLE_RATE / 3

        /** How often a finished recording's stream is checked for progress; see [AudioFeed.stalled]. */
        const val STREAM_CHECK_MS = 1_000L
        const val PROBE_INTERVAL_MS = 15_000L
        const val PROBE_READ_TIMEOUT_MS = 6_000
        const val NOTICE_MS = 1_600L
        const val WORD_PAIRS = "bigrams_en.txt"
        const val MISSPELLINGS = "misspellings_en.txt"

        /** The most of a field the agent is given to rewrite: the server's limit for one turn. */
        const val MAX_FIELD_CHARS = 20_000

        /** How long the keyboard waits for the field to report its own edits before trusting reports again. */
        const val OWN_EDIT_WINDOW_MS = 1_000L
    }
}

package ai.voxctrl.keys

import ai.voxctrl.keys.core.BarLayout
import ai.voxctrl.keys.core.Compatibility
import ai.voxctrl.keys.core.DictationPlace
import ai.voxctrl.keys.core.Endpoint
import ai.voxctrl.keys.core.Failure
import ai.voxctrl.keys.core.KeyboardPlacement
import ai.voxctrl.keys.core.LocalModels
import ai.voxctrl.keys.core.PairingCode
import ai.voxctrl.keys.core.PairingException
import ai.voxctrl.keys.core.NeuTts
import ai.voxctrl.keys.core.PhoneEngine
import ai.voxctrl.keys.core.Phonon
import ai.voxctrl.keys.core.PocketTts
import ai.voxctrl.keys.core.RecognitionPrompt
import ai.voxctrl.keys.core.ServerClient
import ai.voxctrl.keys.core.ServerBox
import ai.voxctrl.keys.core.ServerException
import ai.voxctrl.keys.core.SetupException
import ai.voxctrl.keys.core.SetupLink
import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.util.concurrent.Executors

/** Milliseconds as seconds for a settings field: "1.5". */
internal fun formatSeconds(ms: Int): String = if (ms % 1000 == 0) (ms / 1000).toString() else "%.1f".format(java.util.Locale.ROOT, ms / 1000.0)

/**
 * The app's screen, opened from the launcher and by the keyboard when
 * something needs fixing.
 *
 * Home shows whether dictation is ready (keyboard, microphone, where it runs, each
 * with its fix), a field to try it in, and the settings in pages grouped by
 * what they are about. On a narrow window (a phone, the Fold's cover screen)
 * a page replaces home and Back returns; on a window 600 dp or wider (an
 * unfolded Fold, a tablet) home stays on the left as a list and the open page
 * shows beside it.
 *
 * Every page is in the one layout, so each settings section finds its views
 * the same way whichever page is showing.
 */
class SettingsActivity : Activity() {
    private lateinit var prefs: Prefs
    private val network = Executors.newSingleThreadExecutor()

    private lateinit var address: EditText
    private lateinit var apiKey: EditText
    private lateinit var unpairButton: Button
    private lateinit var serverStatus: TextView
    private lateinit var networkNote: TextView
    private lateinit var shortcuts: ShortcutsSection
    private lateinit var voiceIsolation: VoiceIsolationSection
    private lateinit var replyVoice: ReplyVoiceSection
    private lateinit var phoneVoice: PhoneVoiceSection
    private lateinit var agent: AgentSection
    private lateinit var account: AccountSection
    private lateinit var onDevice: OnDeviceSection
    private lateinit var modelTest: ModelTestSection
    private lateinit var notes: NotesSection
    private lateinit var todos: TodosSection
    private lateinit var history: HistorySection

    /** True once the user has refused the microphone in a way the system will not ask again about. */
    private var micRefused = false

    // ── Navigation ────────────────────────────────────────────────────────────

    /**
     * The settings pages, in the order their rows are listed. A page with a
     * [parent] is opened from a row on that page instead of from home, and
     * Back returns there. An [icon] of 0 is a row without one.
     */
    enum class Page(val view: Int, val title: Int, val icon: Int, val group: Int, val parent: Page? = null) {
        ACCOUNT(R.id.page_account, R.string.page_account, R.drawable.ic_account, R.id.group_connection),
        PLACE(R.id.page_place, R.string.page_place, R.drawable.ic_on_device, R.id.group_connection),
        DICTATION(R.id.page_dictation, R.string.page_dictation, R.drawable.ic_dictation, R.id.group_typing),
        SHORTCUTS(R.id.page_shortcuts, R.string.page_shortcuts, R.drawable.ic_enter, R.id.group_typing),
        VOICE(R.id.page_voice, R.string.page_voice, R.drawable.ic_voice, R.id.group_typing),
        KEYBOARD(R.id.page_keyboard, R.string.page_keyboard, R.drawable.ic_keyboard, R.id.group_typing),
        AGENT(R.id.page_agent, R.string.page_agent, R.drawable.ic_agent, R.id.group_agent),
        REPLY_VOICE(R.id.page_reply_voice, R.string.page_reply_voice, 0, R.id.group_agent_replies, AGENT),
        CONVERSATION(R.id.page_conversation, R.string.page_conversation, 0, R.id.group_agent_replies, AGENT),
        KNOWS(R.id.page_knows, R.string.page_knows, R.drawable.ic_memory, R.id.group_agent_yours, AGENT),
        MEMORY(R.id.page_memory, R.string.page_memory, R.drawable.ic_memory, R.id.group_agent_knows, KNOWS),
        PERSONALITY(R.id.page_personality, R.string.page_personality, R.drawable.ic_agent, R.id.group_agent_knows, KNOWS),
        SKILLS(R.id.page_skills, R.string.page_skills, R.drawable.ic_assistant, R.id.group_agent_knows, KNOWS),
        CAN_USE(R.id.page_can_use, R.string.page_can_use, R.drawable.ic_on_device, R.id.group_agent_yours, AGENT),
        DEVICES(R.id.page_devices, R.string.page_devices, R.drawable.ic_privacy, R.id.group_agent_yours, AGENT),
        CONNECTION(R.id.page_connection, R.string.page_connection, R.drawable.ic_link, R.id.group_agent_yours, AGENT),
        ASSISTANT(R.id.page_assistant, R.string.page_assistant, R.drawable.ic_assistant, R.id.group_agent),
        NOTES(R.id.page_notes, R.string.page_notes, R.drawable.ic_notes, R.id.group_agent),
        TODOS(R.id.page_todos, R.string.page_todos, R.drawable.ic_check_circle, R.id.group_agent),
        HISTORY(R.id.page_history, R.string.page_history, R.drawable.ic_history, R.id.group_agent),
        UPDATES(R.id.page_updates, R.string.page_updates, R.drawable.ic_update, R.id.group_app),
        MODEL_TEST(R.id.page_model_test, R.string.page_model_test, R.drawable.ic_model_test, R.id.group_app),
        ABOUT(R.id.page_about, R.string.page_about, R.drawable.ic_privacy, R.id.group_app),
    }

    private lateinit var homePane: View
    private lateinit var pagePane: View
    private lateinit var divider: View
    private lateinit var pageTitle: TextView
    private lateinit var backButton: View
    private lateinit var pageScroll: ScrollView
    private val rows = mutableMapOf<Page, View>()

    /** How far down a page was when a page under it was opened, to go back to the same row. */
    private val scrolled = mutableMapOf<Page, Int>()

    /** The page open now; null for home. In the two-pane layout a page is always open. */
    var current: Page? = null
        private set

    /** Home and the open page side by side: the window is 600 dp or wider. */
    private val twoPane: Boolean get() = resources.configuration.screenWidthDp >= TWO_PANE_DP

    private val backCallback: Any? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) OnBackInvokedCallback { back() } else null
    }

    /** Keeps home's summaries in step with every change, wherever it is made. */
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        if (!isDestroyed) {
            runOnUiThread {
                showPlace()
                showWords()
            }
        }
    }

    // ── The server's state, for home ──────────────────────────────────────────

    private sealed interface ServerState {
        object None : ServerState
        object Checking : ServerState
        data class Ok(val name: String, val model: String) : ServerState
        data class Problem(val name: String) : ServerState
    }

    private var serverState: ServerState = ServerState.None

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_settings)
        fitToWindow()

        homePane = findViewById(R.id.home_pane)
        pagePane = findViewById(R.id.page_pane)
        divider = findViewById(R.id.pane_divider)
        pageTitle = findViewById(R.id.page_title)
        backButton = findViewById(R.id.btn_back)
        pageScroll = findViewById(R.id.page_scroll)
        backButton.setOnClickListener { back() }
        buildRows()

        address = findViewById(R.id.edit_address)
        apiKey = findViewById(R.id.edit_key)
        unpairButton = findViewById(R.id.btn_unpair)
        serverStatus = findViewById(R.id.server_status)
        networkNote = findViewById(R.id.network_note)

        findViewById<Button>(R.id.btn_test).setOnClickListener { saveAndTest() }
        unpairButton.setOnClickListener { removePairing() }
        findViewById<Button>(R.id.btn_advanced).setOnClickListener {
            showAdvanced(findViewById<View>(R.id.server_advanced).visibility != View.VISIBLE)
        }
        findViewById<RadioButton>(R.id.pick_phone).setOnClickListener { pickPlace(onPhone = true) }
        findViewById<RadioButton>(R.id.pick_server).setOnClickListener { pickPlace(onPhone = false) }
        findViewById<Button>(R.id.btn_phone_more).setOnClickListener {
            phoneOpen = findViewById<View>(R.id.phone_body).visibility != View.VISIBLE
            showPlace()
        }
        findViewById<Button>(R.id.btn_server_more).setOnClickListener {
            serverOpen = findViewById<View>(R.id.server_body).visibility != View.VISIBLE
            showPlace()
        }

        address.setText(prefs.endpoint)
        apiKey.setText(prefs.apiKey.orEmpty())
        serverStatus.setText(if (prefs.endpoint.isEmpty()) R.string.not_set_up else R.string.saved_not_tested)

        val live = findViewById<Switch>(R.id.switch_live)
        live.isChecked = prefs.liveText
        live.setOnCheckedChangeListener { _, checked -> prefs.liveText = checked }

        val handsFree = findViewById<Switch>(R.id.switch_hands_free)
        handsFree.isChecked = prefs.handsFree
        handsFree.setOnCheckedChangeListener { _, checked -> prefs.handsFree = checked }

        val echo = findViewById<Switch>(R.id.switch_hands_free_echo)
        echo.isChecked = prefs.handsFreeEchoCancel
        echo.setOnCheckedChangeListener { _, checked -> prefs.handsFreeEchoCancel = checked }
        if (!android.media.audiofx.AcousticEchoCanceler.isAvailable()) {
            findViewById<HelpText>(R.id.hands_free_echo_note).set(getString(R.string.hands_free_echo_missing))
        }

        val language = findViewById<EditText>(R.id.edit_language)
        language.setText(prefs.language)
        language.setOnFocusChangeListener { _, focused -> if (!focused) prefs.language = language.text.toString() }

        vocabulary = findViewById(R.id.edit_vocabulary)
        vocabulary.setText(prefs.vocabulary)
        shownWords = prefs.vocabulary
        vocabulary.setOnFocusChangeListener { _, focused -> if (!focused) saveWords() }
        findViewById<Switch>(R.id.switch_sync_words).setOnCheckedChangeListener { _, on ->
            if (on != prefs.syncVocabulary) {
                saveWords()
                SyncedWords.turn(this, on)
                showWords()
            }
        }
        showWords()

        onSelected(R.id.spinner_position, prefs.pillPosition.ordinal) {
            prefs.pillPosition = BarLayout.Position.values()[it]
        }
        onSelected(R.id.spinner_hand, prefs.hand.ordinal) { prefs.hand = KeyboardPlacement.Hand.values()[it] }
        onSelected(R.id.spinner_click, prefs.clickStrength.ordinal) {
            prefs.clickStrength = Haptics.Strength.values()[it]
        }

        shortcuts = ShortcutsSection(this, prefs)
        voiceIsolation = VoiceIsolationSection(this, prefs, network)
        replyVoice = ReplyVoiceSection(this, prefs, network)
        phoneVoice = PhoneVoiceSection(this, prefs, network)
        notes = NotesSection(this, prefs, ::showSummaries)
        todos = TodosSection(this, prefs, network)
        history = HistorySection(this, prefs, network)
        agent = AgentSection(this, prefs, network, ::offerSetup, ::show, ::showSummaries)
        account = AccountSection(this, prefs, ::onAccountChanged)
        UpdateSection(this, prefs, network)
        AboutSection(this, Updater.currentVersion(this))
        onDevice = OnDeviceSection(this, prefs, ::showPlace)
        modelTest = ModelTestSection(this, prefs)
        prefs.listen(prefsListener)

        showNetworkNote()
        showPlace()
        val saved = savedInstanceState?.getString(STATE_PAGE)?.let { name -> Page.values().find { it.name == name } }
        show(saved ?: if (twoPane) Page.PLACE else null)
        if (prefs.endpoint.isNotEmpty()) test() else showSetup()
        if (intent?.getBooleanExtra(EXTRA_REQUEST_MIC, false) == true && !hasMicrophone()) askForMicrophone()
        // Opened from a setup link or a notification; not again when the screen is recreated.
        if (savedInstanceState == null) {
            takeSetupLink(intent)
            takeNote(intent)
            takeConversation(intent)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        current?.let { outState.putString(STATE_PAGE, it.name) }
    }

    private fun onSelected(spinner: Int, initial: Int, save: (Int) -> Unit) {
        val view = findViewById<Spinner>(spinner)
        view.setSelection(initial)
        view.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, index: Int, id: Long) = save(index)
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun buildRows() {
        Page.values().forEach { page ->
            val group = findViewById<ViewGroup>(page.group)
            val row = layoutInflater.inflate(R.layout.settings_row, group, false)
            val icon = row.findViewById<ImageView>(R.id.row_icon)
            if (page.icon != 0) {
                icon.setImageResource(page.icon)
            } else {
                // Among a card's switches: the title lines up with theirs.
                icon.visibility = View.GONE
                row.setPadding(0, 0, 0, 0)
                ((row.findViewById<View>(R.id.row_title).parent as View).layoutParams as LinearLayout.LayoutParams).marginStart = 0
            }
            row.findViewById<TextView>(R.id.row_title).setText(page.title)
            row.setOnClickListener { show(page) }
            group.addView(row)
            rows[page] = row
        }
    }

    /** Back: to the page this one was opened from, or home. */
    private fun back() {
        if (current == Page.SHORTCUTS && shortcuts.close()) return
        if (current == Page.NOTES && notes.closeNote()) return
        if (current == Page.TODOS && todos.close()) return
        if (current == Page.HISTORY && history.close()) return
        show(current?.parent)
    }

    /**
     * What opens for [page]: the agent page in place of one under it that is
     * not to be used now, because Vox AI is locked or its row is not shown.
     */
    private fun allowed(page: Page?): Page? = when {
        page == Page.NOTES && !notes.shown() -> null
        page == Page.TODOS && !prefs.todosOffered -> null
        page == Page.HISTORY && !prefs.historyOffered -> null
        page?.parent == null -> page
        !prefs.agentUnlocked -> Page.AGENT
        page == Page.CAN_USE && !prefs.agentHosted -> Page.AGENT
        else -> page
    }

    /**
     * Opens [page], or goes home for null. In the two-pane layout home is
     * always beside the page, so null there leaves the page as it is.
     */
    fun show(page: Page?) {
        val wide = twoPane
        val target = allowed(page ?: if (wide) current ?: Page.PLACE else null) ?: Page.PLACE.takeIf { wide }
        if (target != current) {
            currentFocus?.clearFocus() // fields that save on losing focus
            Page.values().forEach { findViewById<View>(it.view).visibility = if (it == target) View.VISIBLE else View.GONE }
            current?.let { scrolled[it] = pageScroll.scrollY }
            val at = if (target != null && target == current?.parent) scrolled[target] ?: 0 else 0
            pageScroll.scrollTo(0, 0)
            if (at > 0) pageScroll.post { if (current == target) pageScroll.scrollTo(0, at) }
        }
        if (target == Page.MODEL_TEST && target != current) modelTest.refreshModels()
        if (current == Page.MODEL_TEST && target != current) modelTest.stop()
        if (target == Page.TODOS && target != current) todos.load()
        if (target == Page.HISTORY && target != current) history.load()
        if (current == Page.HISTORY && target != current) history.pause()
        current = target
        target?.let { pageTitle.setText(it.title) }
        // Beside the page, home marks the row it was reached from.
        val top = generateSequence(target) { it.parent }.lastOrNull()
        rows.forEach { (p, row) -> row.isActivated = wide && p == top }

        val home = homePane.layoutParams as LinearLayout.LayoutParams
        if (wide) {
            // The list keeps about two fifths of the window, within readable limits.
            val width = (resources.configuration.screenWidthDp * 0.4f).coerceIn(300f, 400f)
            home.width = (width * resources.displayMetrics.density).toInt()
            home.weight = 0f
        } else {
            home.width = 0
            home.weight = 1f
        }
        homePane.layoutParams = home
        homePane.visibility = if (wide || target == null) View.VISIBLE else View.GONE
        pagePane.visibility = if (target != null) View.VISIBLE else View.GONE
        divider.visibility = if (wide) View.VISIBLE else View.GONE
        val canGoBack = target != null && (!wide || target.parent != null)
        backButton.visibility = if (canGoBack) View.VISIBLE else View.GONE
        pageTitle.setPadding(if (!canGoBack) (16 * resources.displayMetrics.density).toInt() else 0, 0, 0, 0)
        showSummaries()
        listenForBack(canGoBack)
    }

    private fun listenForBack(on: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val callback = backCallback as OnBackInvokedCallback
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback)
        if (on) onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
    }

    // Only Android 10 to 12 come here: 13 and newer use the OnBackInvokedCallback above,
    // which is the one predictive back (on by default from 16) calls.
    @SuppressLint("GestureBackNavigation")
    @Deprecated("Android 13 and newer use the OnBackInvokedCallback above.")
    override fun onBackPressed() {
        if (current != null && (!twoPane || current?.parent != null)) back() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    /** Each row's second line: what its page is set to now. */
    private fun showSummaries() {
        if (rows.isEmpty()) return
        Page.values().forEach { page ->
            rows[page]?.findViewById<TextView>(R.id.row_summary)?.text = summary(page)
        }
        // The server's own agent uses nothing on this phone.
        rows[Page.CAN_USE]?.visibility = if (prefs.agentHosted) View.VISIBLE else View.GONE
        notes.refresh()
        // An agent that writes notes, or notes made before.
        rows[Page.NOTES]?.visibility = if (notes.shown()) View.VISIBLE else View.GONE
        rows[Page.TODOS]?.visibility = if (prefs.todosOffered) View.VISIBLE else View.GONE
        rows[Page.HISTORY]?.visibility = if (prefs.historyOffered) View.VISIBLE else View.GONE
    }

    private fun summary(page: Page): String = when (page) {
        Page.ACCOUNT -> {
            val info = prefs.accountInfo
            when {
                !prefs.signedIn || info == null -> getString(R.string.sum_account)
                info.paused || !info.subscriber -> getString(R.string.sum_account_paused, info.username)
                else -> getString(R.string.sum_account_signed_in, info.username)
            }
        }
        Page.PLACE -> when (place()) {
            DictationPlace.PHONE -> chosenModel().let {
                if (ModelStore.ready(this, it)) getString(R.string.sum_place_phone, it.name) else getString(R.string.sum_place_phone_waiting)
            }
            DictationPlace.SERVICE -> getString(R.string.place_service)
            DictationPlace.SERVER -> serverSummary(prefs.endpoint)
        }
        Page.DICTATION -> listOfNotNull(
            getString(if (prefs.liveText) R.string.sum_live_on else R.string.sum_live_off),
            prefs.language.trim().let {
                if (it.isEmpty()) getString(R.string.sum_language_server) else getString(R.string.sum_language, it)
            },
            prefs.vocabulary.split(',').count { it.isNotBlank() }.takeIf { it > 0 }
                ?.let { getString(R.string.sum_vocabulary, it) },
        ).joinToString(" · ")
        Page.SHORTCUTS -> prefs.shortcuts.size.let {
            if (it == 0) getString(R.string.sum_shortcuts) else resources.getQuantityString(R.plurals.sum_shortcuts_count, it, it)
        }
        Page.VOICE -> getString(if (prefs.voiceIsolation) R.string.sum_voice_on else R.string.sum_voice_off)
        Page.KEYBOARD -> listOf(
            getString(R.string.sum_click, resources.getStringArray(R.array.key_clicks)[prefs.clickStrength.ordinal]),
            resources.getStringArray(R.array.keyboard_hands)[prefs.hand.ordinal],
            getString(
                R.string.sum_mic,
                resources.getStringArray(R.array.mic_positions)[prefs.pillPosition.ordinal].lowercase(),
            ),
        ).joinToString(" · ")
        Page.AGENT -> when {
            !prefs.agentUnlocked -> getString(R.string.sum_agent_locked)
            !prefs.agentEnabled -> getString(R.string.sum_off)
            // An agent is set but the server has not named one, or nothing is set.
            !prefs.agentConfigured || (!prefs.agentHosted && prefs.agentName.isEmpty()) -> getString(R.string.sum_agent_not_set_up)
            else -> getString(R.string.sum_agent_on, prefs.agentName.ifEmpty { prefs.hostedName })
        }
        Page.REPLY_VOICE -> replyVoiceSummary()
        Page.CONVERSATION -> listOf(
            if (prefs.agentPauseSend) {
                getString(R.string.sum_conversation_pause, formatSeconds(prefs.agentPauseMs))
            } else {
                getString(R.string.sum_conversation_no_pause)
            },
            if (prefs.replyWindowSecs > 0) {
                getString(R.string.sum_conversation_window, prefs.replyWindowSecs)
            } else {
                getString(R.string.sum_conversation_no_window)
            },
        ).joinToString(" · ")
        Page.KNOWS -> getString(R.string.sum_knows)
        Page.MEMORY -> getString(R.string.sum_memory)
        Page.PERSONALITY -> getString(R.string.sum_personality)
        Page.SKILLS -> getString(R.string.sum_skills)
        Page.CAN_USE -> getString(if (prefs.accountManagesAgent) R.string.sum_can_use_both else R.string.sum_can_use_phone)
        Page.DEVICES -> agent.devicesSummary() ?: getString(if (prefs.agentHosted) R.string.sum_devices else R.string.sum_devices_backup)
        Page.CONNECTION -> getString(
            when {
                prefs.accountManagesAgent -> R.string.sum_connection_account
                prefs.agentHosted -> R.string.sum_connection_hosted
                else -> R.string.sum_connection_server
            },
        )
        Page.MODEL_TEST -> getString(R.string.sum_model_test)
        Page.ASSISTANT -> if (!prefs.agentUnlocked) getString(R.string.sum_agent_locked) else getString(if (prefs.assistantEnabled) R.string.sum_assistant_on else R.string.sum_off)
        Page.NOTES -> notes.rowSummary()
        Page.TODOS -> getString(R.string.sum_todos)
        Page.HISTORY -> getString(R.string.sum_history)
        Page.UPDATES -> when {
            prefs.updateAvailable.isNotEmpty() -> getString(R.string.sum_updates_available, prefs.updateAvailable)
            prefs.autoUpdateCheck -> getString(R.string.sum_updates_auto, Updater.currentVersion(this))
            else -> getString(R.string.sum_updates, Updater.currentVersion(this))
        }
        Page.ABOUT -> getString(R.string.sum_about)
    }

    /** Where replies are spoken, and in which voice when it is one of this phone's. */
    private fun replyVoiceSummary(): String {
        if (!PhoneVoice.supported || !(prefs.signedIn || prefs.phoneVoice)) return getString(R.string.sum_reply_voice_server)
        val voice = PhoneVoice.setting(prefs)
        return when {
            PocketTts.ownVoiceId(voice) != null || Phonon.ownVoiceId(voice) != null -> getString(R.string.sum_reply_voice_own)
            voice.isNotEmpty() -> voice
            prefs.phoneEngine == PhoneEngine.POCKET -> PocketTts.DEFAULT_VOICE.name
            prefs.phoneEngine == PhoneEngine.NEUTTS -> NeuTts.DEFAULT_VOICE.name
            else -> getString(R.string.phone_voice_default)
        }
    }

    private fun serverSummary(endpoint: String): String {
        if (endpoint.isEmpty()) return getString(R.string.sum_place_server_none)
        val network = when {
            prefs.fingerprint != null -> R.string.sum_net_encrypted
            Endpoint.isHttps(endpoint) -> R.string.sum_net_https
            Endpoint.sendsInTheClear(endpoint) -> R.string.sum_net_public
            Endpoint.networkOf(endpoint) == Endpoint.Network.TAILNET -> R.string.sum_net_tailnet
            else -> R.string.sum_net_local
        }
        return getString(R.string.sum_place_server, Endpoint.displayName(endpoint), getString(network))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeSetupLink(intent)
        takeNote(intent)
        takeConversation(intent)
    }

    /** Opened from a recording's notification: its page, and the note when it is finished. */
    private fun takeNote(intent: Intent?) {
        val id = intent?.getStringExtra(EXTRA_NOTE) ?: return
        show(Page.NOTES)
        notes.openNote(id)
    }

    /** Opened from the notification of a skill that ran by itself: its conversation, read aloud. */
    private fun takeConversation(intent: Intent?) {
        val id = intent?.getStringExtra(EXTRA_CONVERSATION) ?: return
        show(Page.HISTORY)
        if (current == Page.HISTORY) history.openConversation(id, aloud = true)
    }

    // ── Setup links ───────────────────────────────────────────────────────────

    private fun takeSetupLink(intent: Intent?) {
        val data = intent?.data ?: return
        if (intent.action != Intent.ACTION_VIEW || !data.scheme.equals(SetupLink.SCHEME, ignoreCase = true)) return
        // Read once: the link holds a key, so it is not left on the intent.
        intent.data = null
        offerSetup(data.toString())
    }

    /**
     * Shows what a setup link would change and applies it only after a yes
     * (docs/protocol.md, "Setup links"). Nothing is changed or sent before.
     */
    private fun offerSetup(text: String) {
        // The account sets up the server and agent while signed in; a link would fight it.
        if (prefs.signedIn) {
            AlertDialog.Builder(this)
                .setTitle(R.string.setup_title)
                .setMessage(R.string.account_setup_link_refused)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        val link = try {
            SetupLink.parse(text)
        } catch (e: SetupException) {
            AlertDialog.Builder(this)
                .setTitle(R.string.setup_title)
                .setMessage(e.message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        val lines = mutableListOf<String>()
        link.label?.let { lines.add(it) }
        link.agent?.let {
            lines.add(getString(R.string.setup_agent, it.name ?: prefs.hostedName, Endpoint.hostOf(it.url) ?: it.url))
        }
        link.serverEndpoint?.let { lines.add(getString(R.string.setup_server, Endpoint.displayName(it))) }
        if (link.trustTestAttestation) lines.add(getString(R.string.setup_trust_test))
        if (link.agent != null && link.server == null && prefs.endpoint.isEmpty()) {
            lines.add(getString(R.string.setup_no_server))
        }
        lines.add(getString(R.string.setup_warning))
        AlertDialog.Builder(this)
            .setTitle(R.string.setup_title)
            .setMessage(lines.joinToString("\n\n"))
            .setPositiveButton(R.string.setup_apply) { _, _ -> applySetup(link) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun applySetup(link: SetupLink) {
        link.server?.let { server ->
            prefs.endpoint = server.url
            prefs.fingerprint = server.fingerprint
            prefs.apiKey = server.key
            address.setText(server.url)
            apiKey.setText(server.key.orEmpty())
            serverStatus.setText(R.string.paired)
            showNetworkNote()
            test()
        }
        link.agent?.let { agent.applySetup(it, link.trustTestAttestation) }
    }

    override fun onResume() {
        super.onResume()
        showSetup()
        showSummaries()
        voiceIsolation.refresh()
        replyVoice.refresh()
        phoneVoice.refresh()
        phoneVoice.attach(true)
        agent.refresh()
        account.resume()
        SyncedWords.syncIfDue(this)
        onDevice.attach(true)
        notes.attach(true)
        // Something may have been added by voice or on another device.
        if (current == Page.TODOS) todos.load()
        if (current == Page.HISTORY) history.load()
        reminders()
        showHandsFree()
    }

    /** Names and jargon, and the list as the field last showed it. */
    private lateinit var vocabulary: EditText
    private var shownWords = ""

    private fun saveWords() {
        SyncedWords.save(this, shownWords, vocabulary.text.toString())
        // What was typed is saved now, so the field may show the list as it is.
        shownWords = vocabulary.text.toString().trim()
        showWords()
    }

    /** The list as it is, unless the user is changing it, and whether it is synced. */
    private fun showWords() {
        val now = prefs.vocabulary
        if (now != shownWords && vocabulary.text.toString().trim() == shownWords) {
            vocabulary.setText(now)
            shownWords = now
        }
        val sync = prefs.syncVocabulary
        val shown = if (sync || prefs.wordsOffered) View.VISIBLE else View.GONE
        findViewById<Switch>(R.id.switch_sync_words).apply {
            visibility = shown
            isChecked = sync
        }
        findViewById<HelpText>(R.id.sync_words_note).apply {
            visibility = shown
            set(
                getString(R.string.sync_words_note_short),
                getString(R.string.sync_words_note),
                prefs.syncProblem.takeIf { sync && it.isNotEmpty() }?.let { getString(R.string.sync_words_problem, it) },
            )
        }
        // The phone's own transcripts are checked against the whole list.
        val sent = if (prefs.agentUsable && ModelStore.forDictation(this, prefs) == null) RecognitionPrompt.sentOf(now) else null
        findViewById<TextView>(R.id.words_left_out).apply {
            visibility = if (sent == null) View.GONE else View.VISIBLE
            text = sent?.let { getString(R.string.words_left_out, it) }
        }
    }

    /** Hands-free needs a model on the phone to hear "send"; without one the switch says so. */
    private fun showHandsFree() {
        val ready = LocalEngine.supported && LocalModels.ALL.any { ModelStore.ready(this, it) }
        findViewById<Switch>(R.id.switch_hands_free).isEnabled = ready
        findViewById<HelpText>(R.id.hands_free_note).set(
            getString(R.string.hands_free_note_short),
            getString(R.string.hands_free_note) + "\n\n" + getString(R.string.hands_free_conversation_note),
            warning = if (ready) null else getString(R.string.hands_free_needs_model),
        )
    }

    /**
     * Fetches the agent's reminders and timers and, the first time the agent
     * is on, asks Android 13+ for permission to notify when they are due.
     */
    private fun reminders() {
        val p = Prefs(this)
        if (!p.agentOn) return
        ReminderAlarms.sync(this)
        val store = getSharedPreferences("reminder_alarms", MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !ReminderAlarms.allowed(this) &&
            !store.getBoolean("asked", false)
        ) {
            store.edit().putBoolean("asked", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        }
    }

    // ── Account ───────────────────────────────────────────────────────────────

    /**
     * Signing in or out, or the account renewing, may have changed the
     * server and the agent: the pages show the settings as they are now.
     */
    private fun onAccountChanged() {
        address.setText(prefs.endpoint)
        apiKey.setText(prefs.apiKey.orEmpty())
        showNetworkNote()
        agent.reload()
        phoneVoice.refresh()
        if (prefs.endpoint.isNotEmpty()) {
            test()
        } else {
            serverStatus.setText(R.string.not_set_up)
            serverState = ServerState.None
            showSetup()
        }
        showPlace()
        show(current) // a page the account no longer offers closes
    }

    // ── Where dictation runs ──────────────────────────────────────────────────

    /** The settings of a place opened or closed by hand; null while they follow the choice. */
    private var phoneOpen: Boolean? = null
    private var serverOpen: Boolean? = null

    private fun chosenModel() = LocalModels.find(prefs.localModel) ?: LocalModels.MOONSHINE_SMALL

    private fun place() = DictationPlace.of(prefs.onDevice, LocalEngine.supported, prefs.accountManagesSpeech)

    private fun pickPlace(onPhone: Boolean) {
        prefs.onDevice = onPhone
        if (!onPhone) Thread { LocalEngine.release() }.start()
        phoneOpen = null
        serverOpen = null
        showPlace()
    }

    /**
     * The page as things are now, and what home says about it. While an
     * account runs speech the server's card is the account's, with no fields
     * to change it.
     */
    private fun showPlace() {
        onDevice.render()
        val place = place()
        val onPhone = place == DictationPlace.PHONE
        val managed = prefs.accountManagesSpeech
        val phone = findViewById<RadioButton>(R.id.pick_phone)
        phone.isChecked = onPhone
        phone.isEnabled = LocalEngine.supported
        val server = findViewById<RadioButton>(R.id.pick_server)
        server.isChecked = !onPhone
        server.setText(if (managed) R.string.place_service else R.string.place_server)
        findViewById<TextView>(R.id.server_note).text = if (managed) {
            getString(R.string.account_managed_server, Endpoint.displayName(prefs.accountServer))
        } else {
            getString(R.string.place_server_note)
        }
        findViewById<View>(R.id.server_own).visibility = if (managed) View.GONE else View.VISIBLE
        openPlace(R.id.phone_body, R.id.btn_phone_more, LocalEngine.supported, onPhone, phoneOpen)
        openPlace(R.id.server_body, R.id.btn_server_more, true, !onPhone, serverOpen)
        showSetup()
        showSummaries()
    }

    /** The chosen place shows its settings; the other's are behind a button, since both can be in use. */
    private fun openPlace(body: Int, button: Int, usable: Boolean, chosen: Boolean, byHand: Boolean?) {
        val open = usable && (chosen || byHand == true)
        findViewById<View>(body).visibility = if (open) View.VISIBLE else View.GONE
        val more = findViewById<Button>(button)
        more.visibility = if (usable && !chosen) View.VISIBLE else View.GONE
        more.setText(if (open) R.string.place_less else R.string.place_more)
    }

    private fun showAdvanced(open: Boolean) {
        findViewById<View>(R.id.server_advanced).visibility = if (open) View.VISIBLE else View.GONE
        findViewById<Button>(R.id.btn_advanced).setText(if (open) R.string.server_advanced_hide else R.string.server_advanced)
    }

    /** A WAV file chosen for a reply voice, or a soul.md file (the platform's activity results; this app has no AndroidX Activity). */
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (!replyVoice.onActivityResult(requestCode, resultCode, data) &&
            !phoneVoice.onActivityResult(requestCode, resultCode, data) &&
            !agent.onActivityResult(requestCode, resultCode, data)
        ) {
            super.onActivityResult(requestCode, resultCode, data)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Coming back from the keyboard picker changes focus but does not resume.
        if (hasFocus) showSetup()
    }

    override fun onPause() {
        // Fields that save on losing focus may still have it when the app is left.
        prefs.language = findViewById<EditText>(R.id.edit_language).text.toString()
        saveWords()
        voiceIsolation.pause()
        replyVoice.pause()
        phoneVoice.pause()
        phoneVoice.attach(false)
        agent.pause()
        onDevice.attach(false)
        notes.attach(false)
        history.pause()
        modelTest.stop()
        super.onPause()
    }

    override fun onDestroy() {
        prefs.stopListening(prefsListener)
        replyVoice.release()
        phoneVoice.release()
        history.release()
        network.shutdownNow()
        super.onDestroy()
    }

    // ── Setup: keyboard, microphone, dictation ───────────────────────────────────

    private enum class KeyboardState { OFF, ENABLED, READY }

    private fun keyboardState(): KeyboardState {
        val manager = getSystemService(InputMethodManager::class.java)
        val enabled = manager?.enabledInputMethodList?.any { it.packageName == packageName } == true
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        return when {
            current?.startsWith("$packageName/") == true -> KeyboardState.READY
            enabled -> KeyboardState.ENABLED
            else -> KeyboardState.OFF
        }
    }

    private fun hasMicrophone() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Home's setup card: a line each for the keyboard, the microphone and dictation, with the fix for any not ready. */
    private fun showSetup() {
        val keyboard = keyboardState()
        val mic = hasMicrophone()
        val server = serverState
        var missing = 0

        missing += check(
            R.id.check_keyboard, R.string.check_keyboard, keyboard == KeyboardState.READY,
            getString(
                when (keyboard) {
                    KeyboardState.READY -> R.string.check_keyboard_ready
                    KeyboardState.ENABLED -> R.string.check_keyboard_enabled
                    KeyboardState.OFF -> R.string.check_keyboard_off
                },
            ),
            when (keyboard) {
                KeyboardState.READY -> null
                KeyboardState.ENABLED -> R.string.action_choose to {
                    getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
                    Unit
                }
                KeyboardState.OFF -> R.string.action_turn_on to {
                    startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                }
            },
        )
        missing += check(
            R.id.check_mic, R.string.check_mic, mic,
            getString(
                when {
                    mic -> R.string.check_mic_ok
                    micRefused -> R.string.check_mic_denied
                    else -> R.string.check_mic_missing
                },
            ),
            if (mic) null else (if (micRefused) R.string.app_settings else R.string.allow) to ::askForMicrophone,
        )
        val place = place()
        val model = chosenModel()
        val modelReady = LocalEngine.supported && ModelStore.ready(this, model)
        val openPage = { show(Page.PLACE) }
        missing += when {
            place == DictationPlace.PHONE && modelReady ->
                check(R.id.check_dictation, R.string.check_dictation, true, getString(R.string.check_phone_ready, model.name), null)
            place == DictationPlace.PHONE && server == ServerState.None -> {
                val downloading = ModelStore.state(this, model) is ModelStore.State.Downloading
                check(
                    R.id.check_dictation, R.string.check_dictation, false,
                    getString(if (downloading) R.string.check_phone_downloading else R.string.check_phone_missing),
                    if (downloading) null else R.string.action_set_up to openPage,
                    pending = downloading,
                )
            }
            else -> check(
                R.id.check_dictation, R.string.check_dictation,
                DictationPlace.ready(place, modelReady, server is ServerState.Ok),
                when (server) {
                    ServerState.None -> getString(R.string.check_server_none)
                    ServerState.Checking -> getString(R.string.check_server_checking, Endpoint.displayName(prefs.endpoint))
                    is ServerState.Ok -> getString(R.string.check_server_ok, server.name, server.model)
                    is ServerState.Problem -> getString(R.string.check_server_problem, server.name)
                },
                when (server) {
                    ServerState.None -> R.string.action_set_up to openPage
                    is ServerState.Problem -> R.string.action_open to openPage
                    else -> null
                },
                pending = server == ServerState.Checking,
            )
        }

        findViewById<TextView>(R.id.setup_title).text = if (missing == 0) {
            getString(R.string.setup_ready)
        } else {
            resources.getQuantityString(R.plurals.setup_steps_left, missing, missing)
        }
    }

    /** Fills one line of the setup card; returns 1 when it still needs doing. */
    private fun check(
        line: Int,
        title: Int,
        done: Boolean,
        detail: String,
        action: Pair<Int, () -> Unit>?,
        pending: Boolean = false,
    ): Int {
        val view = findViewById<View>(line)
        val icon = view.findViewById<ImageView>(R.id.check_icon)
        icon.setImageResource(if (done) R.drawable.ic_check_circle else R.drawable.ic_alert_circle)
        icon.imageTintList = ColorStateList.valueOf(
            getColor(
                when {
                    done -> R.color.good_on_surface
                    pending -> R.color.settings_text_1
                    else -> R.color.warn_on_surface
                },
            ),
        )
        view.findViewById<TextView>(R.id.check_title).setText(title)
        view.findViewById<TextView>(R.id.check_detail).text = detail
        val button = view.findViewById<Button>(R.id.check_action)
        button.visibility = if (action != null) View.VISIBLE else View.GONE
        action?.let { (label, run) ->
            button.setText(label)
            button.setOnClickListener { run() }
        }
        return if (done) 0 else 1
    }

    private fun askForMicrophone() {
        if (micRefused) {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
            )
        } else {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (agent.onPermissionResult(requestCode, grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)) return
        if (notes.onPermissionResult(requestCode)) {
            showSetup()
            return
        }
        if (requestCode != REQUEST_MIC) return
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        // Refused with no dialog left to show: only the system settings can change it now.
        micRefused = !granted && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        showSetup()
    }

    // ── Server ────────────────────────────────────────────────────────────────

    /** Connects to what is in the server's one box: an address, a pairing code, or a setup link. */
    private fun saveAndTest() {
        val typed = address.text.toString()
        if (SetupLink.looksLikeOne(typed)) {
            address.setText(prefs.endpoint)
            offerSetup(typed)
            return
        }
        if (PairingCode.looksLikeOne(typed)) {
            pair(typed)
            return
        }
        val endpoint = ServerBox.address(typed, prefs.endpoint, paired = prefs.fingerprint != null)
        prefs.endpoint = endpoint
        prefs.apiKey = apiKey.text.toString()
        address.setText(endpoint)
        showNetworkNote()
        if (endpoint.isEmpty()) {
            serverStatus.setText(R.string.not_set_up)
            serverState = ServerState.None
            showSetup()
            return
        }
        test()
    }

    /** Reads a pairing code into the address, key and certificate, then tests the result. */
    private fun pair(text: String) {
        val code: PairingCode
        val addresses: List<String>
        try {
            code = PairingCode.decode(text)
            addresses = ServerBox.addresses(code, prefs.endpoint)
        } catch (e: PairingException) {
            serverStatus.text = e.message
            return
        }
        if (addresses.size == 1) {
            applyPairing(code, addresses[0])
            return
        }
        val (own, fromCode) = addresses
        AlertDialog.Builder(this)
            .setTitle(R.string.pair_which_title)
            .setMessage(getString(R.string.pair_which, Endpoint.displayName(own), Endpoint.displayName(fromCode)))
            .setPositiveButton(getString(R.string.pair_use, Endpoint.displayName(own))) { _, _ -> applyPairing(code, own) }
            .setNegativeButton(getString(R.string.pair_use, Endpoint.displayName(fromCode))) { _, _ -> applyPairing(code, fromCode) }
            .setNeutralButton(android.R.string.cancel, null)
            .show()
    }

    private fun applyPairing(code: PairingCode, endpoint: String) {
        prefs.endpoint = endpoint
        prefs.fingerprint = code.fingerprint
        // A server that needs no key leaves it out of the code.
        prefs.apiKey = code.apiKey
        address.setText(endpoint)
        apiKey.setText(code.apiKey.orEmpty())
        serverStatus.setText(R.string.paired)
        showNetworkNote()
        test()
    }

    private fun removePairing() {
        prefs.fingerprint = null
        serverStatus.setText(R.string.pairing_removed)
        showNetworkNote()
    }

    private fun test() {
        val config = prefs.serverConfig()
        val name = Endpoint.displayName(config.endpoint)
        serverStatus.setText(R.string.testing)
        serverState = ServerState.Checking
        showSetup()
        network.execute {
            var state: ServerState = ServerState.Problem(name)
            var keyRefused = false
            val message = try {
                val info = ServerClient(config).probe()
                val unknown = getString(R.string.unknown)
                if (!Compatibility.speaks(info.contract)) {
                    getString(R.string.keyboard_too_old, info.version ?: unknown)
                } else if (!Compatibility.supports(info.version)) {
                    getString(R.string.server_too_old, info.version ?: unknown, Compatibility.MIN_SERVER_VERSION)
                } else {
                    state = ServerState.Ok(name, info.model ?: unknown)
                    getString(
                        R.string.connected,
                        Endpoint.displayName(config.endpoint),
                        info.model ?: unknown,
                        info.version ?: unknown,
                    )
                }
            } catch (e: ServerException) {
                keyRefused = e.failure == Failure.UNAUTHORIZED
                e.message ?: getString(R.string.cant_reach_server)
            } catch (e: Exception) {
                getString(R.string.cant_reach_server)
            }
            runOnUiThread {
                if (!isDestroyed) {
                    serverStatus.text = message
                    serverState = state
                    if (keyRefused) showAdvanced(true) // where the key is
                    showSetup()
                    voiceIsolation.refresh()
                    replyVoice.refresh()
                    agent.refresh()
                }
            }
        }
    }

    /** Says, for the saved address, whether the audio is protected on its way to the server. */
    private fun showNetworkNote() {
        val endpoint = prefs.endpoint
        val fingerprint = prefs.fingerprint
        unpairButton.visibility = if (fingerprint != null) View.VISIBLE else View.GONE
        networkNote.visibility = if (endpoint.isEmpty()) View.GONE else View.VISIBLE
        if (endpoint.isEmpty()) return
        val warn = Endpoint.sendsInTheClear(endpoint)
        networkNote.text = when {
            fingerprint != null -> getString(R.string.net_encrypted, PairingCode.displayFingerprint(fingerprint).take(23) + "…")
            Endpoint.isHttps(endpoint) -> getString(R.string.net_https)
            warn -> getString(R.string.net_public)
            Endpoint.networkOf(endpoint) == Endpoint.Network.TAILNET -> getString(R.string.net_tailnet)
            else -> getString(R.string.net_local)
        }
        networkNote.setTextColor(
            if (warn) getColor(R.color.warn_on_surface) else serverStatus.currentTextColor,
        )
    }

    /** Keeps the form clear of the system bars and the keyboard, and readable on a wide screen. */
    private fun fitToWindow() {
        val root = findViewById<View>(R.id.settings_root)
        val column = findViewById<View>(R.id.page_column)
        val density = resources.displayMetrics.density
        val side = (16 * density).toInt()
        val maxWidth = (640 * density).toInt()
        column.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val available = right - left
            val pad = maxOf(side, (available - maxWidth) / 2)
            if (column.paddingLeft != pad) {
                column.post { column.setPadding(pad, column.paddingTop, pad, column.paddingBottom) }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime(),
                )
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        } else {
            root.fitsSystemWindows = true
        }
    }

    companion object {
        /** Set by the keyboard when it was tapped without microphone permission. */
        const val EXTRA_REQUEST_MIC = "request_mic"

        /** Set by a recording's notifications: the note to show, or "" for the page. */
        const val EXTRA_NOTE = "note"

        /** Set by a scheduled skill's notification: the conversation its reply is in. */
        const val EXTRA_CONVERSATION = "conversation"
        private const val REQUEST_MIC = 1
        private const val REQUEST_NOTIFICATIONS = 2
        private const val STATE_PAGE = "page"

        /** Window width, in dp, from which home and the open page show side by side. */
        const val TWO_PANE_DP = 600
    }
}

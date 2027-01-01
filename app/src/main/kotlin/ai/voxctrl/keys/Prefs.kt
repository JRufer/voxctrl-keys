package ai.voxctrl.keys

import ai.voxctrl.keys.core.AccountInfo
import ai.voxctrl.keys.core.AgentBackend
import ai.voxctrl.keys.core.BarLayout
import ai.voxctrl.keys.core.Endpoint
import ai.voxctrl.keys.core.FieldInfo
import ai.voxctrl.keys.core.HandsFree
import ai.voxctrl.keys.core.HostedAgent
import ai.voxctrl.keys.core.HostedSettings
import ai.voxctrl.keys.core.LocalTarget
import ai.voxctrl.keys.core.PauseSend
import ai.voxctrl.keys.core.PhoneActions
import ai.voxctrl.keys.core.PhoneContext
import ai.voxctrl.keys.core.PhoneEngine
import ai.voxctrl.keys.core.ServerAgent
import ai.voxctrl.keys.core.ServerClient
import ai.voxctrl.keys.core.KeyboardPlacement
import ai.voxctrl.keys.core.RecognitionPrompt
import ai.voxctrl.keys.core.ServerConfig
import ai.voxctrl.keys.core.VoiceSample
import ai.voxctrl.keys.core.VoxCommands
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The keyboard's settings. Everything is in this app's private preferences;
 * the API key is additionally encrypted with a key held in the Android
 * Keystore, so a copy of the preferences file alone does not reveal it.
 * Nothing here is backed up (see the manifest and docs/privacy.md).
 */
class Prefs(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("voxctrl_keys", Context.MODE_PRIVATE)

    init {
        // Before 0.17.0 an unnamed hosted agent was "Agent", and Settings
        // could save that placeholder as if the user had typed it. An agent
        // with no name is Vox now, so the old placeholder is cleared once.
        if (!prefs.getBoolean(LEGACY_NAME_CHECKED, false)) {
            val edit = prefs.edit().putBoolean(LEGACY_NAME_CHECKED, true)
            if (prefs.getString(HOSTED_NAME, null)?.trim() == LEGACY_DEFAULT_NAME) edit.remove(HOSTED_NAME)
            edit.apply()
        }
        // Before 0.45.0 a hands-free conversation had a pause setting of its
        // own. There is one now, for whenever the user talks to the agent.
        if (prefs.contains(HANDS_FREE_PAUSE_END) || prefs.contains(HANDS_FREE_PAUSE_MS)) {
            val merged = PauseSend.merge(
                agent = PauseSend.Setting(agentPauseSend, agentPauseMs),
                handsFree = PauseSend.Setting(
                    prefs.getBoolean(HANDS_FREE_PAUSE_END, false),
                    prefs.getInt(HANDS_FREE_PAUSE_MS, HandsFree.DEFAULT_PAUSE_MS),
                ),
            )
            prefs.edit()
                .putBoolean(AGENT_PAUSE_SEND, merged.on)
                .putInt(AGENT_PAUSE_MS, merged.ms)
                .remove(HANDS_FREE_PAUSE_END)
                .remove(HANDS_FREE_PAUSE_MS)
                .apply()
        }
    }

    /** Calls [listener] after any setting changes, until [stopListening]. The caller keeps the reference. */
    fun listen(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(listener)

    fun stopListening(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(listener)

    /** The server's `/v1` address, or empty before setup. */
    var endpoint: String
        get() = prefs.getString(ENDPOINT, "") ?: ""
        set(value) = prefs.edit().putString(ENDPOINT, value.trim()).apply()

    /** The paired server's certificate fingerprint; null when not paired with an encrypted server. */
    var fingerprint: String?
        get() = prefs.getString(FINGERPRINT, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit().putString(FINGERPRINT, value).apply()

    var apiKey: String?
        get() = prefs.getString(API_KEY, null)?.let { decrypt(it) }
        set(value) {
            val stored = value?.trim()?.takeIf { it.isNotEmpty() }?.let { encrypt(it) }
            prefs.edit().putString(API_KEY, stored).apply()
        }

    var liveText: Boolean
        get() = prefs.getBoolean(LIVE_TEXT, true)
        set(value) = prefs.edit().putBoolean(LIVE_TEXT, value).apply()

    /**
     * Hands-free mode (Settings → Dictation, "Keep listening after "send""):
     * a tap recording keeps going after a lone "send", which delivers what was
     * said so far. Off by default. See docs/voice-commands.md.
     */
    var handsFree: Boolean
        get() = prefs.getBoolean(HANDS_FREE, false)
        set(value) = prefs.edit().putBoolean(HANDS_FREE, value).apply()

    /** The end phrases, one per line. Only "send" is offered for now. */
    val handsFreePhrases: List<String>
        get() = (prefs.getString(HANDS_FREE_PHRASES, null) ?: HandsFree.DEFAULT_PHRASE)
            .lines().map { it.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { listOf(HandsFree.DEFAULT_PHRASE) }

    /** A hands-free recording stops after this many seconds without speech. */
    val handsFreeIdleSecs: Int
        get() = prefs.getInt(HANDS_FREE_IDLE_SECS, HandsFree.DEFAULT_IDLE_SECS).coerceAtLeast(10)

    /**
     * In a hands-free conversation, record through the phone's echo canceller
     * (the call microphone), so talking over a reply stops it. On by default;
     * off, or where the phone has none, the microphone is muted while the agent speaks.
     */
    var handsFreeEchoCancel: Boolean
        get() = prefs.getBoolean(HANDS_FREE_ECHO_CANCEL, true)
        set(value) = prefs.edit().putBoolean(HANDS_FREE_ECHO_CANCEL, value).apply()

    /** A language code for the server, or empty for the server's own setting. */
    var language: String
        get() = prefs.getString(LANGUAGE, "") ?: ""
        set(value) = prefs.edit().putString(LANGUAGE, value.trim()).apply()

    /** Names and jargon: the recognition prompt of each request to a server, and put right on what the phone itself heard ([PhoneNames]). */
    var vocabulary: String
        get() = prefs.getString(VOCABULARY, "") ?: ""
        set(value) = prefs.edit().putString(VOCABULARY, value.trim()).apply()

    /** Voice shortcuts: "insert" and the name types the text. Kept on this phone only. */
    var shortcuts: List<ai.voxctrl.keys.core.Shortcut>
        get() = ai.voxctrl.keys.core.Shortcuts.parse(prefs.getString(SHORTCUTS, null))
        set(value) = prefs.edit().putString(SHORTCUTS, ai.voxctrl.keys.core.Shortcuts.toJson(value)).apply()

    /** Dictation → Sync with my account: [vocabulary] is the same on all the user's devices ([SyncedWords]). */
    var syncVocabulary: Boolean
        get() = prefs.getBoolean(SYNC_VOCABULARY, false)
        set(value) = prefs.edit().putBoolean(SYNC_VOCABULARY, value).apply()

    /** Why the last sync of [vocabulary] did not work; empty when it did. */
    var syncProblem: String
        get() = prefs.getString(SYNC_PROBLEM, "") ?: ""
        set(value) = prefs.edit().putString(SYNC_PROBLEM, value).apply()

    /** Whose list [vocabulary] is synced with. */
    val wordsAccount: String get() = "$hostedEndpoint|${accountInfo?.username.orEmpty()}"

    /** The list last agreed with [account]; none with another one, so nothing is removed on its word. */
    fun syncedWords(account: String): ai.voxctrl.keys.core.SyncedList =
        prefs.getString(SYNCED_WORDS, null).takeIf { prefs.getString(SYNCED_WITH, null) == account }
            .let { ai.voxctrl.keys.core.SyncedList.parse(it) } ?: ai.voxctrl.keys.core.SyncedList()

    /** The list after a sync and what was agreed, together: one without the other would undo words. */
    fun keepSyncedWords(vocabulary: String, account: String, agreed: ai.voxctrl.keys.core.SyncedList) =
        prefs.edit().putString(VOCABULARY, vocabulary).putString(SYNCED_WITH, account)
            .putString(SYNCED_WORDS, agreed.toJson()).apply()

    fun forgetSyncedWords() =
        prefs.edit().remove(SYNCED_WORDS).remove(SYNCED_WITH).remove(SYNC_PROBLEM).apply()

    /**
     * The recognition prompt for a dictation typed with the keyboard: names
     * and jargon, led by the wake phrases and the agent's name while commands
     * for the agent are on. Null when there is nothing to send.
     */
    val dictationPrompt: String?
        get() = RecognitionPrompt.build(vocabulary, if (agentUsable) agentName else null)

    var pillPosition: BarLayout.Position
        get() = when (prefs.getString(PILL_POSITION, null)) {
            "left" -> BarLayout.Position.LEFT
            "right" -> BarLayout.Position.RIGHT
            else -> BarLayout.Position.CENTER
        }
        set(value) = prefs.edit().putString(PILL_POSITION, value.name.lowercase()).apply()

    /** Which edge the typing keyboard sits against on a wide screen. Order matches the settings' list. */
    var hand: KeyboardPlacement.Hand
        get() = if (prefs.getString(HAND, null) == "left") KeyboardPlacement.Hand.LEFT else KeyboardPlacement.Hand.RIGHT
        set(value) = prefs.edit().putString(HAND, value.name.lowercase()).apply()

    /** How firm the click on every key and button is; see [Haptics]. */
    var clickStrength: Haptics.Strength
        get() = if (prefs.getString(CLICK_STRENGTH, null) == "standard") Haptics.Strength.STANDARD else Haptics.Strength.HEAVY
        set(value) = prefs.edit().putString(CLICK_STRENGTH, value.name.lowercase()).apply()

    /**
     * Keep only the user's own voice in dictation. The server does the
     * isolating, with the voice sample this keyboard gave it; this only
     * decides whether the keyboard names itself on its requests.
     */
    var voiceIsolation: Boolean
        get() = prefs.getBoolean(VOICE_ISOLATION, false)
        set(value) = prefs.edit().putBoolean(VOICE_ISOLATION, value).apply()

    /** This keyboard's id on the server for voice isolation: random, made on first use, never shown. */
    val clientId: String
        get() = prefs.getString(CLIENT_ID, null) ?: VoiceSample.newClientId().also {
            prefs.edit().putString(CLIENT_ID, it).apply()
        }

    /** The server settings for dictation: the client id goes with them only while voice isolation is on. */
    fun serverConfig() = ServerConfig(endpoint, apiKey, fingerprint, clientId = if (voiceIsolation) clientId else null)

    /**
     * The server settings for talking to the AI agent. The client id always
     * goes with them: the server uses it to tell this phone's turns from the
     * desktop's when it fills in the desktop's History.
     */
    fun agentConfig() = ServerConfig(endpoint, apiKey, fingerprint, clientId = clientId)

    /**
     * Where agent turns go: false for the agent behind the VoxCtrl server,
     * true for a hosted agent service the phone talks to directly.
     */
    var agentHosted: Boolean
        get() = prefs.getString(AGENT_PROVIDER, PROVIDER_SERVER) == PROVIDER_HOSTED
        set(value) = prefs.edit().putString(AGENT_PROVIDER, if (value) PROVIDER_HOSTED else PROVIDER_SERVER).apply()

    /** The hosted agent's `/v1` address, or empty. */
    var hostedEndpoint: String
        get() = prefs.getString(HOSTED_ENDPOINT, "") ?: ""
        set(value) = prefs.edit().putString(HOSTED_ENDPOINT, Endpoint.normalizeHosted(value)).apply()

    /** The hosted agent's key (an access token), encrypted like [apiKey]. */
    var hostedKey: String?
        get() = prefs.getString(HOSTED_KEY, null)?.let { decrypt(it) }
        set(value) {
            val stored = value?.trim()?.takeIf { it.isNotEmpty() }?.let { encrypt(it) }
            prefs.edit().putString(HOSTED_KEY, stored).apply()
        }

    /** What the user calls the hosted agent ("Hey Carl, …"); Vox when they have not named it. */
    var hostedName: String
        get() = prefs.getString(HOSTED_NAME, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_HOSTED_NAME
        set(value) = prefs.edit().putString(HOSTED_NAME, value.trim()).apply()

    /** Whether the hosted agent last said it takes local actions; targets are declared only then. */
    var hostedLocalActions: Boolean
        get() = prefs.getBoolean(HOSTED_LOCAL_ACTIONS, false)
        set(value) = prefs.edit().putBoolean(HOSTED_LOCAL_ACTIONS, value).apply()

    /** How many local targets the hosted agent last said it takes on a turn (`features.local_targets_max`). */
    var hostedTargetsMax: Int
        get() = prefs.getInt(HOSTED_TARGETS_MAX, ai.voxctrl.keys.core.HostedCapabilities.OLD_MAX_TARGETS)
        set(value) = prefs.edit().putInt(HOSTED_TARGETS_MAX, value).apply()

    /** Phone signals the hosted agent last said it can ask for (`features.phone_context`). */
    var hostedPhoneKinds: Set<String>
        get() = prefs.getStringSet(HOSTED_PHONE_KINDS, null)?.toSet() ?: emptySet()
        set(value) = prefs.edit().putStringSet(HOSTED_PHONE_KINDS, value).apply()

    /** Settings → Vox AI Agent → What it can use → Location: Vox AI may ask for the phone's approximate location. */
    var phoneLocation: Boolean
        get() = prefs.getBoolean(PHONE_LOCATION, false)
        set(value) = prefs.edit().putBoolean(PHONE_LOCATION, value).apply()

    /** What it can use → Phone's status: Vox AI may ask for battery, network and Do Not Disturb. */
    var phoneDevice: Boolean
        get() = prefs.getBoolean(PHONE_DEVICE, false)
        set(value) = prefs.edit().putBoolean(PHONE_DEVICE, value).apply()

    /** What it can use → App and field type: each turn says which app and kind of field you are typing in. */
    var phoneField: Boolean
        get() = prefs.getBoolean(PHONE_FIELD, false)
        set(value) = prefs.edit().putBoolean(PHONE_FIELD, value).apply()

    /** What it can use → Calendar: Vox AI may read the events in a range of up to a week. */
    var phoneCalendar: Boolean
        get() = prefs.getBoolean(PHONE_CALENDAR, false)
        set(value) = prefs.edit().putBoolean(PHONE_CALENDAR, value).apply()

    /** What it can use → Contacts: Vox AI may look up a named contact's numbers and email addresses. */
    var phoneContacts: Boolean
        get() = prefs.getBoolean(PHONE_CONTACTS, false)
        set(value) = prefs.edit().putBoolean(PHONE_CONTACTS, value).apply()

    /** Phone actions the hosted agent last said it can ask for (`features.phone_actions`). */
    var hostedPhoneActions: Set<String>
        get() = prefs.getStringSet(HOSTED_PHONE_ACTIONS, null)?.toSet() ?: emptySet()
        set(value) = prefs.edit().putStringSet(HOSTED_PHONE_ACTIONS, value).apply()

    /** The hosted agent last said it writes notes from recordings (`features.recording_notes`). */
    var hostedRecordingNotes: Boolean
        get() = prefs.getBoolean(HOSTED_RECORDING_NOTES, false)
        set(value) = prefs.edit().putBoolean(HOSTED_RECORDING_NOTES, value).apply()

    /** The hosted agent last said a to-do can be added without a turn (`features.task_create`). */
    var hostedTaskCreate: Boolean
        get() = prefs.getBoolean(HOSTED_TASK_CREATE, false)
        set(value) = prefs.edit().putBoolean(HOSTED_TASK_CREATE, value).apply()

    /** The hosted agent last said to-dos can repeat (`features.task_repeat`). */
    var hostedTaskRepeat: Boolean
        get() = prefs.getBoolean(HOSTED_TASK_REPEAT, false)
        set(value) = prefs.edit().putBoolean(HOSTED_TASK_REPEAT, value).apply()

    /** The hosted agent last said past conversations can be read (`features.conversation_messages`). */
    var hostedConversationMessages: Boolean
        get() = prefs.getBoolean(HOSTED_CONVERSATION_MESSAGES, false)
        set(value) = prefs.edit().putBoolean(HOSTED_CONVERSATION_MESSAGES, value).apply()

    /** The hosted agent last said skills can have a schedule (`features.skill_schedules`). */
    var hostedSkillSchedules: Boolean
        get() = prefs.getBoolean(HOSTED_SKILL_SCHEDULES, false)
        set(value) = prefs.edit().putBoolean(HOSTED_SKILL_SCHEDULES, value).apply()

    /** The hosted agent last said it keeps one word list for all devices (`features.words_api`). */
    var hostedWords: Boolean
        get() = prefs.getBoolean(HOSTED_WORDS, false)
        set(value) = prefs.edit().putBoolean(HOSTED_WORDS, value).apply()

    /** Skills → Run on this phone: skills with a schedule run here at their time ([SkillSchedules]). */
    var runSchedules: Boolean
        get() = prefs.getBoolean(RUN_SCHEDULES, false)
        set(value) = prefs.edit().putBoolean(RUN_SCHEDULES, value).apply()

    private val hostedReady: Boolean get() = agentOn && agentHosted && agentConfigured

    /** Recording notes can be used: the agent is on and said it writes them. */
    val notesOffered: Boolean get() = hostedReady && hostedRecordingNotes

    /** The to-do list can be shown and changed here. */
    val todosOffered: Boolean get() = hostedReady && hostedTaskCreate

    /** Past conversations can be read here. */
    val historyOffered: Boolean get() = hostedReady && hostedConversationMessages

    /** Skills can be given a schedule, and run by this phone. */
    val schedulesOffered: Boolean get() = hostedReady && hostedSkillSchedules

    /** Names and jargon can be synced with the user's other devices. */
    val wordsOffered: Boolean get() = hostedReady && hostedWords

    /** Settings → Vox AI Agent → What it can use → Calls: Vox AI may start a call, after you say yes. */
    var actionCalls: Boolean
        get() = prefs.getBoolean(ACTION_CALLS, false)
        set(value) = prefs.edit().putBoolean(ACTION_CALLS, value).apply()

    /** What it can use → Texts: Vox AI may start a text in your messaging app, after you say yes. */
    var actionTexts: Boolean
        get() = prefs.getBoolean(ACTION_TEXTS, false)
        set(value) = prefs.edit().putBoolean(ACTION_TEXTS, value).apply()

    /** What it can use → Calendar events: Vox AI may add an event, after you say yes. */
    var actionEvents: Boolean
        get() = prefs.getBoolean(ACTION_EVENTS, false)
        set(value) = prefs.edit().putBoolean(ACTION_EVENTS, value).apply()

    /** What it can use → Directions: Vox AI may open directions in your maps app. */
    var actionDirections: Boolean
        get() = prefs.getBoolean(ACTION_DIRECTIONS, false)
        set(value) = prefs.edit().putBoolean(ACTION_DIRECTIONS, value).apply()

    /** The phone actions switched on in Settings ([PhoneActions.KINDS]). */
    fun phoneActionsOn(): Set<String> = buildSet {
        if (actionCalls) add(PhoneActions.CALL)
        if (actionTexts) add(PhoneActions.TEXT)
        if (actionEvents) add(PhoneActions.EVENT)
        if (actionDirections) add(PhoneActions.DIRECTIONS)
    }

    /** The phone actions to offer on a turn: switched on and known to the hosted agent. */
    fun phoneActionsOffered(): List<String> = PhoneActions.offered(phoneActionsOn(), hostedPhoneActions)

    /** The phone signals switched on in Settings ([PhoneContext.KINDS]). */
    fun phoneSignalsOn(): Set<String> = buildSet {
        if (phoneLocation) add(PhoneContext.LOCATION)
        if (phoneDevice) add(PhoneContext.DEVICE)
        if (phoneCalendar) add(PhoneContext.CALENDAR)
        if (phoneContacts) add(PhoneContext.CONTACTS)
    }

    /** Whether the hosted agent last said it is a test service (not end-to-end encrypted). */
    var hostedDevMode: Boolean
        get() = prefs.getBoolean(HOSTED_DEV_MODE, false)
        set(value) = prefs.edit().putBoolean(HOSTED_DEV_MODE, value).apply()

    /**
     * Whether the hosted agent was last reached through its end-to-end
     * encrypted session ([ai.voxctrl.keys.core.SealedSession]).
     */
    var hostedSealed: Boolean
        get() = prefs.getBoolean(HOSTED_SEALED, false)
        set(value) = prefs.edit().putBoolean(HOSTED_SEALED, value).apply()

    /**
     * "Trust a test server": accept a hosted agent that proves itself only
     * with the development quote. Off by default, as in the desktop app.
     */
    var hostedTrustTestQuote: Boolean
        get() = prefs.getBoolean(HOSTED_TRUST_TEST_QUOTE, false)
        set(value) = prefs.edit().putBoolean(HOSTED_TRUST_TEST_QUOTE, value).apply()

    /** The hosted agent's address and key: a [ServerClient] config, with no pin and no client id. */
    fun hostedConfig() = ServerConfig(hostedEndpoint, hostedKey, null)

    /** The encrypted session with the hosted agent, holding this phone's device key. */
    private fun hostedSealed() =
        HostedConversation.sealed.forService(
            hostedEndpoint, hostedKey, hostedTrustTestQuote, deviceKey(),
            ai.voxctrl.keys.core.Approvals(java.io.File(app.filesDir, "voxagent-approvals.txt")),
        )

    /** The hosted agent's client, for Settings → Vox AI Agent → Devices and backup; null when no hosted agent is set. */
    fun hostedClient(readTimeoutMs: Int = ServerClient.READ_TIMEOUT_MS): ServerClient? =
        if (agentHosted && hostedEndpoint.isNotBlank()) {
            ServerClient(hostedConfig(), readTimeoutMs = readTimeoutMs, sealed = hostedSealed())
        } else {
            null
        }

    /**
     * This phone's key for the hosted agent's data key (docs/protocol.md
     * "Device codes"): a random id and 32-byte seed, made on first use and kept
     * encrypted with the Android Keystore key, never in the clear and never
     * sent. Null when the keystore can't keep it. If the keystore loses its
     * key, a new device key is made and this phone has to be approved again.
     */
    fun deviceKey(): ai.voxctrl.keys.core.DeviceKey? = synchronized(DEVICE_KEY_LOCK) {
        prefs.getString(DEVICE_KEY, null)?.let { decrypt(it) }?.let { stored ->
            val (id, seedHex) = stored.split(":", limit = 2).takeIf { it.size == 2 } ?: return@let null
            val seed = runCatching { ByteArray(32) { seedHex.substring(2 * it, 2 * it + 2).toInt(16).toByte() } }.getOrNull()
            seed?.let { runCatching { ai.voxctrl.keys.core.DeviceKey(id, it) }.getOrNull() }
        } ?: run {
            val random = java.security.SecureRandom()
            val id = ByteArray(8).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
            val seed = ByteArray(32).also { random.nextBytes(it) }
            val sealed = encrypt(id + ":" + seed.joinToString("") { "%02x".format(it) }) ?: return null
            prefs.edit().putString(DEVICE_KEY, sealed).apply()
            ai.voxctrl.keys.core.DeviceKey(id, seed)
        }
    }

    /** True when the chosen kind of agent has somewhere to send turns. */
    val agentConfigured: Boolean
        get() = if (agentHosted) hostedEndpoint.isNotBlank() else agentConfig().configured

    /**
     * Where agent turns go, as chosen in Settings → Vox AI Agent. [source] is
     * `keys` or `assistant`. Speech for the replies comes from the VoxCtrl
     * server either way ([agentConfig]).
     */
    fun agentBackend(
        source: String,
        readTimeoutMs: Int = ServerClient.READ_TIMEOUT_MS,
        /** The field being typed into; told to a hosted agent only with App and field type on. */
        field: FieldInfo? = null,
    ): AgentBackend =
        if (agentHosted) {
            HostedAgent(
                ServerClient(
                    hostedConfig(),
                    readTimeoutMs = readTimeoutMs,
                    sealed = hostedSealed(),
                ),
                HostedConversation.sessions,
                hostedName,
                LocalTarget.PHONE,
                hostedLocalActions,
                maxTargets = hostedTargetsMax,
                moreTargets = { RemoteCommands.offered(this) },
                phoneSignals = { PhoneReader.offered(app, this) },
                readPhone = { kind, query -> PhoneReader.read(app, kind, query) },
                phoneActions = { phoneActionsOffered() },
                openDirections = { PhoneActionRunner.run(app, it) },
                field = field?.takeIf { phoneField },
            )
        } else {
            ServerAgent(ServerClient(agentConfig(), readTimeoutMs = readTimeoutMs), source)
        }

    /**
     * The hosted agent for a skill that runs by itself, null when there is
     * none: with conversations of its own, and nothing on this phone it could
     * change. It may read the calendar and the phone's status when those are
     * on; Android gives no location to an app nobody is using.
     */
    fun scheduledAgent(): HostedAgent? = hostedClient()?.let { client ->
        HostedAgent(
            client,
            ai.voxctrl.keys.core.HostedSessions(),
            hostedName,
            phoneSignals = {
                PhoneReader.offered(app, this).filter { it == PhoneContext.CALENDAR || it == PhoneContext.DEVICE }
            },
            readPhone = { kind, query -> PhoneReader.read(app, kind, query) },
        )
    }

    /**
     * Saves what an agent said about itself: its name (empty when there is
     * none to talk to) and what its replies may be for.
     */
    fun rememberAgent(status: ai.voxctrl.keys.core.AgentStatus) {
        // A hosted agent is called what the user calls it now: a check that
        // began before a rename must not bring the old name back.
        val name = if (status.hosted != null) hostedName else status.name
        agentName = if (status.available) name.ifBlank { DEFAULT_AGENT_NAME } else ""
        agentDeliver = status.deliver
        status.hosted?.let {
            hostedLocalActions = it.localActions
            hostedTargetsMax = it.localTargetsMax
            hostedPhoneKinds = it.phoneContext
            hostedPhoneActions = it.phoneActions
            hostedRecordingNotes = it.recordingNotes
            hostedTaskCreate = it.taskCreate
            hostedTaskRepeat = it.taskRepeat
            hostedConversationMessages = it.conversationMessages
            hostedSkillSchedules = it.skillSchedules
            hostedWords = it.words
            hostedDevMode = it.devMode
            hostedSealed = it.sealed
        }
    }

    /** Send "Hey <agent name>, …" to the agent. Only matters when there is one. */
    var agentEnabled: Boolean
        get() = prefs.getBoolean(AGENT_ENABLED, true)
        set(value) = prefs.edit().putBoolean(AGENT_ENABLED, value).apply()

    /** What the server last said about its agent: its name, or empty when it has none. */
    var agentName: String
        get() = prefs.getString(AGENT_NAME, "") ?: ""
        set(value) = prefs.edit().putString(AGENT_NAME, value.trim()).apply()

    /**
     * Other spellings the speech engine writes for the agent's name ("Karl"
     * for Carl), as the user typed them, comma separated. "Hey Karl" then
     * wakes the agent too.
     */
    var agentAlsoHeardText: String
        get() = prefs.getString(AGENT_ALSO_HEARD, "") ?: ""
        set(value) = prefs.edit().putString(AGENT_ALSO_HEARD, value.trim()).apply()

    /** [agentAlsoHeardText] as a list. */
    val agentAlsoHeard: List<String>
        get() = agentAlsoHeardText.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    /** What the server's agent replies may be for besides speech (`type`, `rewrite`); empty for an older server. */
    var agentDeliver: Set<String>
        get() = prefs.getStringSet(AGENT_DELIVER, emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit().putStringSet(AGENT_DELIVER, value).apply()

    /**
     * Dictation is transcribed on the phone, by [localModel], instead of by
     * the server. Only takes effect once that model is downloaded; see
     * [localReady]. The AI agent still goes where it is set up to go.
     *
     * Until the user chooses, a phone with no server set up is one that
     * dictates by itself; with a server (their own or their account's),
     * dictation goes there.
     */
    var onDevice: Boolean
        get() = prefs.getBoolean(ON_DEVICE, endpoint.isEmpty())
        set(value) = prefs.edit().putBoolean(ON_DEVICE, value).apply()

    /** The [ai.voxctrl.keys.core.LocalModel] id used on the phone. */
    var localModel: String
        get() = prefs.getString(LOCAL_MODEL, null) ?: ai.voxctrl.keys.core.LocalModels.MOONSHINE_SMALL.id
        set(value) = prefs.edit().putString(LOCAL_MODEL, value).apply()

    /** CPU threads for the phone's model. Four suits most phones' big cores; the Model test page tries others. */
    var localThreads: Int
        get() = prefs.getInt(LOCAL_THREADS, DEFAULT_LOCAL_THREADS).coerceIn(1, 8)
        set(value) = prefs.edit().putInt(LOCAL_THREADS, value.coerceIn(1, 8)).apply()

    /**
     * True when agent commands are on, an agent is set up (signed in to an
     * account that provides one, or a VoxCtrl server or hosted agent entered
     * in Settings), and it last said it is there. [agentConfigured] is checked
     * here too because [agentName] is only refreshed by a check that reaches
     * the agent: with nothing set up (say, signed out and dictating on the
     * phone) a name left over from before would otherwise keep the agent on.
     */
    val agentUsable: Boolean get() = agentOn && agentConfigured && agentName.isNotEmpty()

    /**
     * The AI agent may be used at all: always for your own agent, and for Vox
     * AI (the account's agent) only as a subscriber ([AccountRules.agentUnlocked]).
     */
    val agentUnlocked: Boolean
        get() = ai.voxctrl.keys.core.AccountRules.agentUnlocked(signedIn, accountInfo, accountManagesAgent)

    /** Agent commands are switched on and the agent is unlocked. */
    val agentOn: Boolean get() = agentEnabled && agentUnlocked

    /** Seconds after a reply in which the next dictation goes back to the agent; 0 = off. */
    var replyWindowSecs: Int
        get() = prefs.getInt(REPLY_WINDOW, 15).coerceIn(0, 120)
        set(value) = prefs.edit().putInt(REPLY_WINDOW, value.coerceIn(0, 120)).apply()

    /**
     * Send after a pause: a recording for the agent (a held pill, the reply
     * window, an approval, a turn in a hands-free recording, the assistant
     * sheet) ends by itself once the user
     * stops talking for [agentPauseMs]. Off by default. See docs/agent.md
     * "Sending after a pause" and core `PauseSend`.
     */
    var agentPauseSend: Boolean
        get() = prefs.getBoolean(AGENT_PAUSE_SEND, false)
        set(value) = prefs.edit().putBoolean(AGENT_PAUSE_SEND, value).apply()

    /** That pause, in milliseconds, kept to 0.5 to 5 s; 2 s by default. */
    var agentPauseMs: Int
        get() = prefs.getInt(AGENT_PAUSE_MS, PauseSend.DEFAULT_PAUSE_MS)
            .coerceIn(PauseSend.MIN_PAUSE_MS, PauseSend.MAX_PAUSE_MS)
        set(value) = prefs.edit()
            .putInt(AGENT_PAUSE_MS, value.coerceIn(PauseSend.MIN_PAUSE_MS, PauseSend.MAX_PAUSE_MS)).apply()

    /** A new [PauseSend] for a recording to the agent, or null when the setting is off. */
    fun agentPause(): PauseSend? = if (agentPauseSend) PauseSend(agentPauseMs) else null

    var speakReplies: Boolean
        get() = prefs.getBoolean(SPEAK_REPLIES, true)
        set(value) = prefs.edit().putBoolean(SPEAK_REPLIES, value).apply()

    /**
     * Speak agent replies on this phone (Phonon) rather than on the VoxCtrl
     * server. Always the case while signed in to a VoxCtrl account; this is
     * the user's own choice otherwise (docs/on-device.md).
     */
    var phoneVoice: Boolean
        get() = prefs.getBoolean(PHONE_VOICE, false)
        set(value) = prefs.edit().putBoolean(PHONE_VOICE, value).apply()

    /** The on-phone voice picked when not signed in: "" (the model's own) or a catalog voice name. */
    var phoneVoiceName: String
        get() = prefs.getString(PHONE_VOICE_NAME, "").orEmpty()
        set(value) = prefs.edit().putString(PHONE_VOICE_NAME, value).apply()

    /**
     * Which model speaks on this phone: Phonon (the default) or Pocket TTS,
     * which can make a voice of the user's own on the phone ([PhoneEngine]).
     * Kept on this phone only, signed in or not.
     */
    var phoneEngine: PhoneEngine
        get() = PhoneEngine.of(prefs.getString(PHONE_ENGINE, null))
        set(value) = prefs.edit().putString(PHONE_ENGINE, value.setting).apply()

    /** The Pocket TTS voice: a catalog name, or `mine:<id>` for one made on this phone ([PocketTts.choice]). */
    var pocketVoiceName: String
        get() = prefs.getString(POCKET_VOICE_NAME, "").orEmpty()
        set(value) = prefs.edit().putString(POCKET_VOICE_NAME, value).apply()

    /** The NeuTTS voice: a built-in name, or `mine:<id>` for one made on this phone ([NeuVoice]). */
    var neuVoiceName: String
        get() = prefs.getString(NEU_VOICE_NAME, "").orEmpty()
        set(value) = prefs.edit().putString(NEU_VOICE_NAME, value).apply()

    /** Show replies in a floating bubble over other apps instead of a panel in the keyboard. */
    var replyBubble: Boolean
        get() = prefs.getBoolean(REPLY_BUBBLE, false)
        set(value) = prefs.edit().putBoolean(REPLY_BUBBLE, value).apply()

    /** Offer this app to Android as the phone's digital assistant. */
    var assistantEnabled: Boolean
        get() = prefs.getBoolean(ASSISTANT, false)
        set(value) = prefs.edit().putBoolean(ASSISTANT, value).apply()

    /** Ask GitHub once a day whether a newer VoxCtrl Keys is out. Off until the user turns it on. */
    var autoUpdateCheck: Boolean
        get() = prefs.getBoolean(AUTO_UPDATE, false)
        set(value) = prefs.edit().putBoolean(AUTO_UPDATE, value).apply()

    /** When GitHub was last asked, in milliseconds since 1970. */
    var lastUpdateCheck: Long
        get() = prefs.getLong(LAST_UPDATE_CHECK, 0L)
        set(value) = prefs.edit().putLong(LAST_UPDATE_CHECK, value).apply()

    /** A newer version an automatic check found, or empty. */
    var updateAvailable: String
        get() = prefs.getString(UPDATE_AVAILABLE, "") ?: ""
        set(value) = prefs.edit().putString(UPDATE_AVAILABLE, value).apply()

    /** The server settings for managing the voice sample, which always need the client id. */
    fun voiceSampleConfig() = ServerConfig(endpoint, apiKey, fingerprint, clientId = clientId)

    // ── A VoxCtrl account (docs/configuration.md, "Account") ────────────────

    /** The account server last signed in to (`https://host`), kept after signing out for next time. */
    var accountServer: String
        get() = prefs.getString(ACCOUNT_SERVER, "") ?: ""
        set(value) = prefs.edit().putString(ACCOUNT_SERVER, value.trim()).apply()

    /** The session token while signed in, encrypted like [apiKey]; null when signed out. */
    var accountSession: String?
        get() = prefs.getString(ACCOUNT_SESSION, null)?.let { decrypt(it) }
        set(value) {
            val stored = value?.trim()?.takeIf { it.isNotEmpty() }?.let { encrypt(it) }
            prefs.edit().putString(ACCOUNT_SESSION, stored).apply()
        }

    val signedIn: Boolean get() = prefs.getString(ACCOUNT_SESSION, null) != null

    /** Who is signed in, as the account server last said. */
    var accountInfo: AccountInfo?
        get() = prefs.getString(ACCOUNT_INFO, null)?.let { AccountInfo.fromJson(it) }
        set(value) = prefs.edit().putString(ACCOUNT_INFO, value?.let { AccountInfo.toJson(it) }).apply()

    /** The user's own settings that signing in replaced, encrypted (they hold keys); null when none were. */
    var accountBackup: HostedSettings?
        get() = prefs.getString(ACCOUNT_BACKUP, null)?.let { decrypt(it) }?.let { HostedSettings.fromJson(it) }
        set(value) = prefs.edit().putString(ACCOUNT_BACKUP, value?.let { encrypt(it.toJson()) }).apply()

    /** Dictation and voices go to the account's speech server: the server on Settings → Where dictation runs is the account's. */
    var accountManagesSpeech: Boolean
        get() = prefs.getBoolean(ACCOUNT_SPEECH, false)
        set(value) = prefs.edit().putBoolean(ACCOUNT_SPEECH, value).apply()

    /** Agent turns go to the account's hosted agent: its address and key are the account's. */
    var accountManagesAgent: Boolean
        get() = prefs.getBoolean(ACCOUNT_AGENT, false)
        set(value) = prefs.edit().putBoolean(ACCOUNT_AGENT, value).apply()

    /**
     * "Run commands on my PC": while signed in, the agent may use the output
     * commands of the account's PC ([RemoteCommands]). Off by default.
     */
    var remoteCommands: Boolean
        get() = prefs.getBoolean(REMOTE_COMMANDS, false)
        set(value) = prefs.edit().putBoolean(REMOTE_COMMANDS, value).apply()

    /** Whether the agent is offered the PC's targets now: signed in, switched on. */
    val remoteCommandsOn: Boolean get() = remoteCommands && signedIn && accountManagesAgent

    /** When the account was last asked for fresh credentials (ms since the epoch). */
    var accountRenewedAt: Long
        get() = prefs.getLong(ACCOUNT_RENEWED, 0L)
        set(value) = prefs.edit().putLong(ACCOUNT_RENEWED, value).apply()

    /** When the agent token from the account runs out (RFC 3339), if it said. */
    var accountAgentExpires: String?
        get() = prefs.getString(ACCOUNT_AGENT_EXPIRES, null)
        set(value) = prefs.edit().putString(ACCOUNT_AGENT_EXPIRES, value).apply()

    /** Why the last account check failed, or why the account ended (for Settings → Account). */
    var accountProblem: String
        get() = prefs.getString(ACCOUNT_PROBLEM, "") ?: ""
        set(value) = prefs.edit().putString(ACCOUNT_PROBLEM, value).apply()

    /** The account server's word on why hosted speech is missing for now. */
    var accountSpeechProblem: String
        get() = prefs.getString(ACCOUNT_SPEECH_PROBLEM, "") ?: ""
        set(value) = prefs.edit().putString(ACCOUNT_SPEECH_PROBLEM, value).apply()

    /** The settings an account replaces, as they are now. */
    fun hostedSettings() = HostedSettings(
        speechEndpoint = endpoint,
        speechKey = apiKey,
        speechFingerprint = fingerprint,
        agentHosted = agentHosted,
        agentEndpoint = hostedEndpoint,
        agentKey = hostedKey,
        trustTestAttestation = hostedTrustTestQuote,
    )

    /** Puts [s] in place; what an agent said about itself is forgotten when the agent changes. */
    fun applyHostedSettings(s: HostedSettings) {
        val before = hostedSettings()
        if (s == before) return
        val agentChanged = s.agentHosted != before.agentHosted || s.agentEndpoint != before.agentEndpoint
        endpoint = s.speechEndpoint
        apiKey = s.speechKey
        fingerprint = s.speechFingerprint
        agentHosted = s.agentHosted
        hostedEndpoint = s.agentEndpoint
        hostedKey = s.agentKey
        hostedTrustTestQuote = s.trustTestAttestation
        if (agentChanged) {
            // Asked again at the next check; a hosted agent is taken to be there until then.
            agentName = if (s.agentHosted && s.agentEndpoint.isNotBlank()) hostedName else ""
            agentDeliver = emptySet()
        }
    }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String? =
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val sealed = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            Base64.encodeToString(sealed, Base64.NO_WRAP)
        } catch (_: Exception) {
            // A device whose keystore is unusable gets no saved key rather
            // than one stored in the clear; the user is asked to pair again.
            null
        }

    private fun decrypt(stored: String): String? =
        try {
            val sealed = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, sealed, 0, IV_BYTES))
            String(cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }

    companion object {
        /** The name used when an agent gives none: never a product's name. */
        const val DEFAULT_AGENT_NAME = VoxCommands.DEFAULT_NAME
        const val DEFAULT_HOSTED_NAME = VoxCommands.DEFAULT_NAME

        /** The name an unnamed hosted agent had before 0.17.0. */
        private const val LEGACY_DEFAULT_NAME = "Agent"
        private const val LEGACY_NAME_CHECKED = "legacy_agent_name_checked"

        const val DEFAULT_LOCAL_THREADS = 4

        private const val DEVICE_KEY = "hosted_device_key"
        private val DEVICE_KEY_LOCK = Any()
        private const val ON_DEVICE = "on_device"
        private const val LOCAL_MODEL = "local_model"
        private const val LOCAL_THREADS = "local_threads"
        private const val ENDPOINT = "endpoint"
        private const val FINGERPRINT = "fingerprint"
        private const val API_KEY = "api_key_sealed"
        private const val LIVE_TEXT = "live_text"
        private const val HANDS_FREE = "hands_free"
        private const val HANDS_FREE_PHRASES = "hands_free_phrases"
        private const val HANDS_FREE_IDLE_SECS = "hands_free_idle_secs"
        private const val HANDS_FREE_PAUSE_END = "hands_free_pause_end"
        private const val HANDS_FREE_PAUSE_MS = "hands_free_pause_ms"
        private const val HANDS_FREE_ECHO_CANCEL = "hands_free_echo_cancel"
        private const val LANGUAGE = "language"
        private const val VOCABULARY = "vocabulary"
        private const val SHORTCUTS = "shortcuts"
        private const val PILL_POSITION = "pill_position"
        private const val HAND = "keyboard_hand"
        private const val CLICK_STRENGTH = "key_click_strength"
        private const val VOICE_ISOLATION = "voice_isolation"
        private const val CLIENT_ID = "client_id"
        const val AGENT_ENABLED = "agent_enabled"
        const val AGENT_NAME = "agent_name"
        private const val AGENT_DELIVER = "agent_deliver"
        private const val REPLY_WINDOW = "agent_reply_window_secs"
        private const val SPEAK_REPLIES = "agent_speak_replies"
        private const val AGENT_PAUSE_SEND = "agent_pause_send"
        private const val AGENT_PAUSE_MS = "agent_pause_ms"
        private const val REPLY_BUBBLE = "agent_reply_bubble"
        private const val PHONE_VOICE = "phone_voice"
        private const val PHONE_VOICE_NAME = "phone_voice_name"
        private const val PHONE_ENGINE = "phone_engine"
        private const val POCKET_VOICE_NAME = "pocket_voice_name"
        private const val NEU_VOICE_NAME = "neutts_voice_name"
        private const val ASSISTANT = "assistant_enabled"
        private const val AUTO_UPDATE = "update_check_automatically"
        private const val LAST_UPDATE_CHECK = "update_last_check"
        private const val UPDATE_AVAILABLE = "update_available"

        private const val AGENT_PROVIDER = "agent_provider"
        private const val PROVIDER_SERVER = "server"
        private const val PROVIDER_HOSTED = "hosted"
        private const val HOSTED_ENDPOINT = "hosted_endpoint"
        private const val HOSTED_KEY = "hosted_key_sealed"
        private const val HOSTED_NAME = "hosted_name"
        const val AGENT_ALSO_HEARD = "agent_also_heard"
        private const val HOSTED_LOCAL_ACTIONS = "hosted_local_actions"
        private const val HOSTED_TARGETS_MAX = "hosted_targets_max"
        private const val HOSTED_PHONE_KINDS = "hosted_phone_kinds"
        private const val PHONE_LOCATION = "phone_location"
        private const val PHONE_DEVICE = "phone_device"
        private const val PHONE_FIELD = "phone_field"
        private const val PHONE_CALENDAR = "phone_calendar"
        private const val PHONE_CONTACTS = "phone_contacts"
        private const val HOSTED_RECORDING_NOTES = "hosted_recording_notes"
        private const val HOSTED_TASK_CREATE = "hosted_task_create"
        private const val HOSTED_TASK_REPEAT = "hosted_task_repeat"
        private const val HOSTED_CONVERSATION_MESSAGES = "hosted_conversation_messages"
        private const val HOSTED_SKILL_SCHEDULES = "hosted_skill_schedules"
        private const val RUN_SCHEDULES = "run_schedules"
        private const val HOSTED_WORDS = "hosted_words"
        private const val SYNC_VOCABULARY = "sync_vocabulary"
        private const val SYNC_PROBLEM = "sync_vocabulary_problem"
        private const val SYNCED_WORDS = "synced_words"
        private const val SYNCED_WITH = "synced_words_account"
        private const val HOSTED_PHONE_ACTIONS = "hosted_phone_actions"
        private const val ACTION_CALLS = "action_calls"
        private const val ACTION_TEXTS = "action_texts"
        private const val ACTION_EVENTS = "action_events"
        private const val ACTION_DIRECTIONS = "action_directions"
        private const val HOSTED_DEV_MODE = "hosted_dev_mode"
        private const val HOSTED_SEALED = "hosted_sealed"
        private const val HOSTED_TRUST_TEST_QUOTE = "hosted_trust_test_attestation"

        private const val ACCOUNT_SERVER = "account_server"
        private const val REMOTE_COMMANDS = "remote_commands"
        private const val ACCOUNT_SESSION = "account_session_sealed"
        private const val ACCOUNT_INFO = "account_info"
        private const val ACCOUNT_BACKUP = "account_backup_sealed"
        private const val ACCOUNT_SPEECH = "account_manages_speech"
        private const val ACCOUNT_AGENT = "account_manages_agent"
        private const val ACCOUNT_RENEWED = "account_renewed_at"
        private const val ACCOUNT_AGENT_EXPIRES = "account_agent_expires"
        private const val ACCOUNT_PROBLEM = "account_problem"
        private const val ACCOUNT_SPEECH_PROBLEM = "account_speech_problem"

        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "voxctrl_keys_api_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
    }
}

/**
 * The conversation with a hosted agent, shared by the keyboard and the
 * assistant sheet for as long as the app's process lives. Never written to
 * storage: a restarted app starts a new conversation.
 */
object HostedConversation {
    val sessions = ai.voxctrl.keys.core.HostedSessions()

    /** The end-to-end encrypted session with the service, when it offers one. */
    val sealed = ai.voxctrl.keys.core.SealedSessions()
}

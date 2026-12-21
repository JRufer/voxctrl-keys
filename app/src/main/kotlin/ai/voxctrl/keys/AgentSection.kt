package ai.voxctrl.keys

import ai.voxctrl.keys.core.AgentBackend
import ai.voxctrl.keys.core.AgentStatus
import ai.voxctrl.keys.core.Endpoint
import ai.voxctrl.keys.core.HostedCheck
import ai.voxctrl.keys.core.PhoneActions
import ai.voxctrl.keys.core.PhoneContext
import ai.voxctrl.keys.core.ServerException
import ai.voxctrl.keys.core.SetupLink
import ai.voxctrl.keys.core.UsageMeter
import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import java.text.NumberFormat
import java.util.concurrent.ExecutorService

/** The location permission asked for by Phone info → Location (SettingsActivity uses 1 and 2). */
private const val REQUEST_LOCATION = 3

/** The calendar permission asked for by Phone info → Calendar. */
private const val REQUEST_CALENDAR = 4

/** The contacts permission asked for by Phone info → Contacts. */
private const val REQUEST_CONTACTS = 5

/** The phone permission asked for by Phone actions → Calls (optional: without it the dialer opens). */
private const val REQUEST_CALLS = 12

/** The calendar permissions asked for by Phone actions → Calendar events (optional: without them the calendar app opens). */
private const val REQUEST_EVENTS = 13

/**
 * Settings → Vox AI Agent: which agent to talk to (the one behind the VoxCtrl
 * server, or a hosted agent reached directly), how its replies are shown and
 * spoken, and whether this app is offered to Android as the phone's assistant.
 *
 * The server's agent keeps its address and key on the server. A hosted
 * agent's address and key are entered here (the key encrypted, see [Prefs]),
 * with its usage meter. Either way, the agent's soul.md, skills and memory can
 * be edited here ([SoulSection], [SkillsSection], [MemorySection]). See
 * docs/agent.md and docs/assistant.md.
 */
class AgentSection(
    private val activity: Activity,
    private val prefs: Prefs,
    private val network: ExecutorService,
    /** A setup link pasted where an address goes: the activity asks and applies it. */
    private val onSetupLink: (String) -> Unit,
    /** Opens Settings → Account, from the note on a locked agent. */
    private val onOpenAccount: () -> Unit,
) {
    /**
     * The Phone info permission Android is asking for right now, if any. The
     * dialog answers later, so until then [render] must not take the switch
     * back off for lacking a permission it is still asking for.
     */
    private var asking: Int? = null

    private val status: TextView = activity.findViewById(R.id.agent_status)
    private val enabled: Switch = activity.findViewById(R.id.switch_agent)
    private val pauseSend: Switch = activity.findViewById(R.id.switch_agent_pause_send)
    private val pause: EditText = activity.findViewById(R.id.edit_agent_pause)
    private val speak: Switch = activity.findViewById(R.id.switch_agent_speak)
    private val window: EditText = activity.findViewById(R.id.edit_reply_window)
    private val bubble: Switch = activity.findViewById(R.id.switch_agent_bubble)
    private val bubbleNote: TextView = activity.findViewById(R.id.agent_bubble_note)
    private val assistant: Switch = activity.findViewById(R.id.switch_assistant)
    private val assistantNote: TextView = activity.findViewById(R.id.assistant_note)
    private val assistantButton: Button = activity.findViewById(R.id.btn_assistant_settings)
    private val provider: RadioGroup = activity.findViewById(R.id.agent_provider)
    private val hostedGroup: View = activity.findViewById(R.id.hosted_group)
    private val hostedAddress: EditText = activity.findViewById(R.id.edit_hosted_address)
    private val hostedKey: EditText = activity.findViewById(R.id.edit_hosted_key)
    private val hostedName: EditText = activity.findViewById(R.id.edit_hosted_name)
    private val hostedCheck: Button = activity.findViewById(R.id.btn_hosted_check)
    private val hostedUsage: TextView = activity.findViewById(R.id.hosted_usage)
    private val hostedResult: TextView = activity.findViewById(R.id.hosted_result)
    private val hostedTrustTest: Switch = activity.findViewById(R.id.switch_hosted_trust_test)
    private val alsoHeard: EditText = activity.findViewById(R.id.edit_agent_also_heard)
    private val alsoHeardNote: TextView = activity.findViewById(R.id.agent_also_heard_note)
    private val accountNote: TextView = activity.findViewById(R.id.agent_account_note)
    private val remoteGroup: View = activity.findViewById(R.id.remote_commands_group)
    private val remoteCommands: Switch = activity.findViewById(R.id.switch_remote_commands)
    private val hostedConnection: View = activity.findViewById(R.id.hosted_connection)
    private val hostedOwnChecks: View = activity.findViewById(R.id.hosted_own_checks)
    private val phoneCard: View = activity.findViewById(R.id.phone_info_card)
    private val phoneLocation: Switch = activity.findViewById(R.id.switch_phone_location)
    private val phoneLocationNote: TextView = activity.findViewById(R.id.phone_location_note)
    private val phoneDevice: Switch = activity.findViewById(R.id.switch_phone_device)
    private val phoneField: Switch = activity.findViewById(R.id.switch_phone_field)
    private val phoneCalendar: Switch = activity.findViewById(R.id.switch_phone_calendar)
    private val phoneCalendarNote: TextView = activity.findViewById(R.id.phone_calendar_note)
    private val phoneContacts: Switch = activity.findViewById(R.id.switch_phone_contacts)
    private val phoneContactsNote: TextView = activity.findViewById(R.id.phone_contacts_note)
    private val actionsCard: View = activity.findViewById(R.id.phone_actions_card)
    private val actionCalls: Switch = activity.findViewById(R.id.switch_action_calls)
    private val actionCallsNote: TextView = activity.findViewById(R.id.action_calls_note)
    private val actionTexts: Switch = activity.findViewById(R.id.switch_action_texts)
    private val actionTextsNote: TextView = activity.findViewById(R.id.action_texts_note)
    private val actionEvents: Switch = activity.findViewById(R.id.switch_action_events)
    private val actionEventsNote: TextView = activity.findViewById(R.id.action_events_note)
    private val actionDirections: Switch = activity.findViewById(R.id.switch_action_directions)
    private val actionDirectionsNote: TextView = activity.findViewById(R.id.action_directions_note)

    /** Not signed in as a subscriber: these pages show why, and the rest is off. */
    private val locks = listOf(
        Lock(R.id.agent_locked, R.id.agent_locked_text, R.id.agent_btn_account, R.id.agent_body),
        Lock(R.id.assistant_locked, R.id.assistant_locked_text, R.id.assistant_btn_account, R.id.assistant_body),
    )

    private inner class Lock(card: Int, text: Int, button: Int, body: Int) {
        val card: View = activity.findViewById(card)
        val text: TextView = activity.findViewById(text)
        val body: ViewGroup = activity.findViewById(body)

        init {
            activity.findViewById<Button>(button).setOnClickListener { onOpenAccount() }
        }
    }

    /** What the last check found: why the agent can't be used, when it can't. */
    private var lastProblem: String? = null

    /** The soul.md editor, filled from the agent once it answers. */
    private val soul = SoulSection(activity, prefs, network)

    /** Devices: the hosted agent's data key on this phone and the user's others. */
    private val devices = DevicesSection(activity, network) { refresh() }

    /** The skills list and editor, filled from the agent once it answers. */
    private val skills = SkillsSection(activity, prefs, network)

    /** The memory file editor, filled from the agent once it answers. */
    private val memory = MemorySection(activity, prefs, network)

    /** The agent the soul.md, skills, memory and backup cards talk to; null while there is none. */
    private var backupAgent: AgentBackend? = null

    /** Export all and Import; after an import, the soul.md, skills and memory are read again. */
    private val backup = BackupSection(activity, prefs, network) {
        soul.load(backupAgent)
        skills.load(backupAgent)
        memory.load(backupAgent)
    }

    init {
        enabled.isChecked = prefs.agentEnabled
        enabled.setOnCheckedChangeListener { _, checked ->
            prefs.agentEnabled = checked
            render()
        }
        provider.check(if (prefs.agentHosted) R.id.agent_provider_hosted else R.id.agent_provider_server)
        provider.setOnCheckedChangeListener { _, id ->
            val hosted = id == R.id.agent_provider_hosted
            if (hosted == prefs.agentHosted) return@setOnCheckedChangeListener
            prefs.agentHosted = hosted
            // What was known about the other agent no longer applies.
            prefs.agentName = ""
            lastProblem = null
            devices.load(null)
            soul.load(null)
            skills.load(null)
            memory.load(null)
            backup.load(null)
            backupAgent = null
            hostedUsage.visibility = View.GONE
            hostedResult.visibility = View.GONE
            refresh()
        }
        hostedAddress.setText(prefs.hostedEndpoint)
        hostedKey.setText(prefs.hostedKey.orEmpty())
        hostedName.setText(prefs.hostedName)
        // Saved as it is typed, so the keyboard shows the new name at once,
        // even while this screen is still open (its "Try it" box, a split screen).
        hostedName.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                saveName()
                render()
            }
        })
        alsoHeard.setText(prefs.agentAlsoHeardText)
        // Saved as it is typed, like the name: the keyboard reads it for every dictation.
        alsoHeard.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                prefs.agentAlsoHeardText = s?.toString().orEmpty()
            }
        })
        // Signed in, the name is the account's too: sent when the field is left (and when the screen is).
        hostedName.setOnFocusChangeListener { _, focused -> if (!focused) sendNameToAccount() }
        hostedTrustTest.isChecked = prefs.hostedTrustTestQuote
        hostedTrustTest.setOnCheckedChangeListener { _, checked ->
            if (checked == prefs.hostedTrustTestQuote) return@setOnCheckedChangeListener
            prefs.hostedTrustTestQuote = checked
            refresh()
        }
        hostedCheck.setOnClickListener {
            // A setup link pasted into the address box is still a setup link.
            if (SetupLink.looksLikeOne(hostedAddress.text.toString())) {
                val pasted = hostedAddress.text.toString()
                hostedAddress.setText(prefs.hostedEndpoint)
                onSetupLink(pasted)
                return@setOnClickListener
            }
            saveAndTest()
        }
        // On only with Android's permission: revoking it there turns it off here.
        phoneLocation.isChecked = prefs.phoneLocation && PhoneReader.allowed(activity, PhoneContext.LOCATION)
        phoneLocation.setOnCheckedChangeListener { _, checked ->
            prefs.phoneLocation = checked
            if (checked && !PhoneReader.allowed(activity, PhoneContext.LOCATION)) {
                asking = REQUEST_LOCATION
                activity.requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), REQUEST_LOCATION)
            }
            render()
        }
        phoneDevice.isChecked = prefs.phoneDevice
        phoneDevice.setOnCheckedChangeListener { _, checked -> prefs.phoneDevice = checked }
        phoneField.isChecked = prefs.phoneField
        phoneField.setOnCheckedChangeListener { _, checked -> prefs.phoneField = checked }
        phoneCalendar.isChecked = prefs.phoneCalendar && PhoneReader.allowed(activity, PhoneContext.CALENDAR)
        phoneCalendar.setOnCheckedChangeListener { _, checked ->
            prefs.phoneCalendar = checked
            if (checked && !PhoneReader.allowed(activity, PhoneContext.CALENDAR)) {
                asking = REQUEST_CALENDAR
                activity.requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), REQUEST_CALENDAR)
            }
            render()
        }
        // Phone actions work without their permission (the app opens, filled in), so a
        // refused permission leaves the switch on; only the note changes.
        actionCalls.isChecked = prefs.actionCalls
        actionCalls.setOnCheckedChangeListener { _, checked ->
            prefs.actionCalls = checked
            if (checked && !PhoneActionRunner.allowed(activity, PhoneActions.CALL)) {
                activity.requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), REQUEST_CALLS)
            }
            render()
        }
        actionTexts.isChecked = prefs.actionTexts
        actionTexts.setOnCheckedChangeListener { _, checked ->
            prefs.actionTexts = checked
            render()
        }
        actionEvents.isChecked = prefs.actionEvents
        actionEvents.setOnCheckedChangeListener { _, checked ->
            prefs.actionEvents = checked
            if (checked && !PhoneActionRunner.allowed(activity, PhoneActions.EVENT)) {
                activity.requestPermissions(
                    arrayOf(Manifest.permission.WRITE_CALENDAR, Manifest.permission.READ_CALENDAR),
                    REQUEST_EVENTS,
                )
            }
            render()
        }
        actionDirections.isChecked = prefs.actionDirections
        actionDirections.setOnCheckedChangeListener { _, checked ->
            prefs.actionDirections = checked
            render()
        }
        phoneContacts.isChecked = prefs.phoneContacts && PhoneReader.allowed(activity, PhoneContext.CONTACTS)
        phoneContacts.setOnCheckedChangeListener { _, checked ->
            prefs.phoneContacts = checked
            if (checked && !PhoneReader.allowed(activity, PhoneContext.CONTACTS)) {
                asking = REQUEST_CONTACTS
                activity.requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQUEST_CONTACTS)
            }
            render()
        }
        remoteCommands.isChecked = prefs.remoteCommands
        remoteCommands.setOnCheckedChangeListener { _, checked ->
            prefs.remoteCommands = checked
            RemoteCommands.forget()
        }
        pauseSend.isChecked = prefs.agentPauseSend
        pause.isEnabled = prefs.agentPauseSend
        pause.setText(formatSeconds(prefs.agentPauseMs))
        pauseSend.setOnCheckedChangeListener { _, checked ->
            prefs.agentPauseSend = checked
            pause.isEnabled = checked
        }
        pause.setOnFocusChangeListener { _, focused -> if (!focused) savePause() }
        speak.isChecked = prefs.speakReplies
        speak.setOnCheckedChangeListener { _, checked -> prefs.speakReplies = checked }
        window.setText(prefs.replyWindowSecs.toString())
        window.setOnFocusChangeListener { _, focused -> if (!focused) saveWindow() }
        bubble.isChecked = prefs.replyBubble
        bubble.setOnCheckedChangeListener { _, checked ->
            prefs.replyBubble = checked
            if (checked && !Settings.canDrawOverlays(activity)) {
                // Android's own screen for "Display over other apps".
                open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}")))
            }
            render()
        }
        assistant.isChecked = prefs.assistantEnabled
        assistant.setOnCheckedChangeListener { _, checked ->
            prefs.assistantEnabled = checked
            setAssistantComponents(checked)
            // On: go and choose it. Off: go and choose another, if this one was chosen.
            if (checked || isChosenAssistant()) openAssistantSettings()
            render()
        }
        assistantButton.setOnClickListener { openAssistantSettings() }
        // Keep the manifest's switch in step with the setting (a reinstall resets components).
        setAssistantComponents(prefs.assistantEnabled)
        render()
    }

    /**
     * Asks the chosen agent whether it is there (and a hosted one for its
     * usage). Called when the screen is shown and after the server changes.
     */
    fun refresh(test: Boolean = false) {
        render()
        // Locked (not a subscriber): nothing is asked of any agent.
        if (!prefs.agentUnlocked || !prefs.agentConfigured) {
            devices.load(null)
            soul.load(null)
            skills.load(null)
            memory.load(null)
            backup.load(null)
            backupAgent = null
            return
        }
        val backend = prefs.agentBackend(AgentConversation.SOURCE_KEYS, readTimeoutMs = 6_000)
        val hosted = prefs.agentHosted
        val address = prefs.hostedEndpoint
        try {
            network.execute {
                var problem: String? = null
                var check: HostedCheck? = null
                var needsApproval = false
                val agent: AgentStatus? = try {
                    backend.status().also { check = HostedCheck.ofStatus(it) }
                } catch (e: ServerException) {
                    problem = e.message
                    check = HostedCheck.ofFailure(e, address)
                    needsApproval = e.cause is ai.voxctrl.keys.core.NeedsApproval
                    null
                } catch (e: Exception) {
                    problem = e.message
                    check = HostedCheck(false, e.message ?: activity.getString(R.string.hosted_check_failed))
                    null
                }
                val usage: UsageMeter? = if (agent?.available == true) {
                    try {
                        backend.usage()
                    } catch (_: Exception) {
                        null // an older service, or none yet: no meter
                    }
                } else {
                    null
                }
                activity.runOnUiThread {
                    if (hosted != prefs.agentHosted) return@runOnUiThread
                    if (agent != null) prefs.rememberAgent(agent)
                    lastProblem = agent?.problem ?: problem
                    showUsage(usage)
                    backupAgent = if (agent?.available == true) backend else null
                    devices.load(if (hosted && (agent != null || needsApproval)) prefs.hostedClient() else null)
                    soul.load(backupAgent)
                    skills.load(backupAgent)
                    memory.load(backupAgent)
                    backup.load(backupAgent)
                    render(reached = agent != null)
                    if (test && hosted) check?.let { showResult(it) }
                }
            }
        } catch (_: Exception) {
            // The screen is closing.
        }
    }

    /** Android's answer to a permission asked for by a Phone info switch. True when it was ours. */
    fun onPermissionResult(requestCode: Int, granted: Boolean): Boolean {
        if (requestCode == REQUEST_CALLS || requestCode == REQUEST_EVENTS) {
            // The switch stays on either way; the note says what happens without it.
            render()
            return true
        }
        if (requestCode !in setOf(REQUEST_LOCATION, REQUEST_CALENDAR, REQUEST_CONTACTS)) return false
        if (asking == requestCode) asking = null
        if (granted) {
            // The switch asked for it, so the switch is on now.
            when (requestCode) {
                REQUEST_LOCATION -> {
                    prefs.phoneLocation = true
                    phoneLocation.isChecked = true
                }
                REQUEST_CALENDAR -> {
                    prefs.phoneCalendar = true
                    phoneCalendar.isChecked = true
                }
                REQUEST_CONTACTS -> {
                    prefs.phoneContacts = true
                    phoneContacts.isChecked = true
                }
            }
            render()
            return true
        }
        when (requestCode) {
            REQUEST_LOCATION -> {
                prefs.phoneLocation = false
                phoneLocation.isChecked = false
                phoneLocationNote.text = activity.getString(R.string.phone_location_refused)
            }
            REQUEST_CALENDAR -> {
                prefs.phoneCalendar = false
                phoneCalendar.isChecked = false
                phoneCalendarNote.text = activity.getString(R.string.phone_permission_refused, activity.getString(R.string.phone_calendar))
            }
            REQUEST_CONTACTS -> {
                prefs.phoneContacts = false
                phoneContacts.isChecked = false
                phoneContactsNote.text = activity.getString(R.string.phone_permission_refused, activity.getString(R.string.phone_contacts))
            }
        }
        return true
    }

    /** A file chosen for the soul.md or a backup (the platform's activity results). True when it was ours. */
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean =
        soul.onActivityResult(requestCode, resultCode, data) || backup.onActivityResult(requestCode, resultCode, data)

    fun pause() {
        saveWindow()
        savePause()
        saveHosted()
        sendNameToAccount()
    }

    /**
     * Shows the settings as they are now: after signing in or out, the
     * account has changed the agent's address, key and name.
     */
    fun reload() {
        provider.check(if (prefs.agentHosted) R.id.agent_provider_hosted else R.id.agent_provider_server)
        hostedAddress.setText(prefs.hostedEndpoint)
        hostedKey.setText(prefs.hostedKey.orEmpty())
        hostedName.setText(prefs.hostedName)
        hostedTrustTest.isChecked = prefs.hostedTrustTestQuote
        enabled.isChecked = prefs.agentEnabled
        hostedUsage.visibility = View.GONE
        hostedResult.visibility = View.GONE
        lastProblem = null
        devices.load(null)
        soul.load(null)
        skills.load(null)
        memory.load(null)
        backup.load(null)
        backupAgent = null
        refresh()
    }

    /** A name changed here while signed in goes to the account, so the VoxCtrl app answers to it too. */
    private fun sendNameToAccount() {
        if (!prefs.signedIn || !prefs.accountManagesAgent) return
        val name = prefs.hostedName
        if (name == prefs.accountInfo?.agentName) return
        Accounts.setAgentName(activity, name) { error ->
            if (error != null && !activity.isDestroyed) {
                showResult(HostedCheck(false, activity.getString(R.string.account_name_not_saved, error)))
            }
        }
    }

    private fun saveHosted() {
        // The account's address and key are not the fields' to change.
        if (!prefs.accountManagesAgent) {
            prefs.hostedEndpoint = hostedAddress.text.toString()
            prefs.hostedKey = hostedKey.text.toString()
        }
        saveName()
        hostedAddress.setText(prefs.hostedEndpoint)
        hostedName.setText(prefs.hostedName)
    }

    private fun saveName() {
        prefs.hostedName = hostedName.text.toString()
        // A renamed hosted agent answers to its new name at once, not after the next check.
        if (prefs.agentHosted && prefs.agentName.isNotEmpty()) prefs.agentName = prefs.hostedName
    }

    /** Saves the hosted agent's fields, checks what can be checked here, then asks the agent. */
    private fun saveAndTest() {
        saveHosted()
        val wrong = HostedCheck.ofInput(prefs.hostedEndpoint, prefs.hostedKey.orEmpty())
        if (wrong != null) {
            showResult(wrong)
            return
        }
        hostedResult.setTextColor(activity.getColor(R.color.txt_2_on_surface))
        hostedResult.setText(R.string.hosted_testing)
        hostedResult.visibility = View.VISIBLE
        refresh(test = true)
    }

    /**
     * A setup link's agent, after the user said yes: the hosted agent with
     * this address, key and name, then Save and test, so the result shows.
     */
    fun applySetup(agent: SetupLink.Agent, trustTestAttestation: Boolean) {
        hostedAddress.setText(agent.url)
        hostedKey.setText(agent.token)
        agent.name?.let { hostedName.setText(it) }
        prefs.hostedTrustTestQuote = trustTestAttestation
        hostedTrustTest.isChecked = trustTestAttestation
        // A link that sets up an agent means the user wants the agent on.
        enabled.isChecked = true
        // Switching the provider refreshes once; the test below is the one that counts.
        provider.check(R.id.agent_provider_hosted)
        saveAndTest()
    }

    /** Save and test's answer: a green tick or a red cross, and one plain reason. */
    private fun showResult(check: HostedCheck) {
        hostedResult.text = activity.getString(if (check.ok) R.string.hosted_check_ok else R.string.hosted_check_bad, check.message)
        hostedResult.setTextColor(activity.getColor(if (check.ok) R.color.good_on_surface else R.color.bad_on_surface))
        hostedResult.visibility = View.VISIBLE
    }

    private fun showUsage(usage: UsageMeter?) {
        if (usage == null) {
            hostedUsage.visibility = View.GONE
            return
        }
        val numbers = NumberFormat.getIntegerInstance()
        val lines = mutableListOf<String>()
        usage.plan?.let { lines.add(activity.getString(R.string.hosted_plan, it.replaceFirstChar { c -> c.titlecase() })) }
        for ((label, allowance) in listOf(
            R.string.hosted_turns to usage.turns,
            R.string.hosted_searches to usage.searches,
            R.string.hosted_fetches to usage.fetches,
        )) {
            allowance ?: continue
            val limit = allowance.limit
            lines.add(
                if (limit == null) {
                    activity.getString(R.string.hosted_allowance_unlimited, activity.getString(label), numbers.format(allowance.used))
                } else {
                    activity.getString(R.string.hosted_allowance, activity.getString(label), numbers.format(allowance.used), numbers.format(limit))
                },
            )
        }
        usage.periodEnd?.let { lines.add(activity.getString(R.string.hosted_renews, it)) }
        hostedUsage.text = lines.joinToString("\n")
        hostedUsage.visibility = if (lines.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun savePause() {
        val secs = pause.text.toString().replace(',', '.').toDoubleOrNull()
        if (secs != null) prefs.agentPauseMs = (secs * 1000).toInt()
        pause.setText(formatSeconds(prefs.agentPauseMs))
    }

    private fun saveWindow() {
        prefs.replyWindowSecs = window.text.toString().trim().toIntOrNull() ?: prefs.replyWindowSecs
        window.setText(prefs.replyWindowSecs.toString())
    }

    private fun render(reached: Boolean = true) {
        val name = prefs.agentName
        val hosted = prefs.agentHosted
        val wakeName = name.ifEmpty { if (hosted) prefs.hostedName else Prefs.DEFAULT_AGENT_NAME }
        alsoHeardNote.text = activity.getString(R.string.agent_also_heard_note, wakeName)
        hostedGroup.visibility = if (hosted) View.VISIBLE else View.GONE
        val managed = prefs.accountManagesAgent
        provider.visibility = if (managed) View.GONE else View.VISIBLE
        hostedConnection.visibility = if (managed) View.GONE else View.VISIBLE
        hostedOwnChecks.visibility = if (managed) View.GONE else View.VISIBLE
        accountNote.visibility = if (managed) View.VISIBLE else View.GONE
        remoteGroup.visibility = if (managed && prefs.signedIn) View.VISIBLE else View.GONE
        phoneCard.visibility = if (hosted) View.VISIBLE else View.GONE
        actionsCard.visibility = if (hosted) View.VISIBLE else View.GONE
        // Known to be there, but its phone actions list lacks this one: an older agent.
        fun actionNote(note: Int, kind: String, refused: Int? = null) = buildString {
            val withoutPermission = refused != null && prefs.phoneActionsOn().contains(kind) &&
                !PhoneActionRunner.allowed(activity, kind)
            append(activity.getString(if (withoutPermission) refused!! else note))
            if (name.isNotEmpty() && kind !in prefs.hostedPhoneActions) {
                append(' ').append(activity.getString(R.string.phone_signal_not_offered))
            }
        }
        actionCallsNote.text = actionNote(R.string.action_calls_note, PhoneActions.CALL, R.string.action_calls_refused)
        actionTextsNote.text = actionNote(R.string.action_texts_note, PhoneActions.TEXT)
        actionEventsNote.text = actionNote(R.string.action_events_note, PhoneActions.EVENT, R.string.action_events_refused)
        actionDirectionsNote.text = actionNote(R.string.action_directions_note, PhoneActions.DIRECTIONS)
        if (prefs.phoneLocation && asking != REQUEST_LOCATION && !PhoneReader.allowed(activity, PhoneContext.LOCATION)) {
            prefs.phoneLocation = false
            phoneLocation.isChecked = false
        }
        if (prefs.phoneCalendar && asking != REQUEST_CALENDAR && !PhoneReader.allowed(activity, PhoneContext.CALENDAR)) {
            prefs.phoneCalendar = false
            phoneCalendar.isChecked = false
        }
        if (prefs.phoneContacts && asking != REQUEST_CONTACTS && !PhoneReader.allowed(activity, PhoneContext.CONTACTS)) {
            prefs.phoneContacts = false
            phoneContacts.isChecked = false
        }
        // Known to be there, but its phone info list lacks the signal: an older agent.
        fun signalNote(note: Int, kind: String) = buildString {
            append(activity.getString(note))
            if (name.isNotEmpty() && kind !in prefs.hostedPhoneKinds) {
                append(' ').append(activity.getString(R.string.phone_signal_not_offered))
            }
        }
        phoneCalendarNote.text = signalNote(R.string.phone_calendar_note, PhoneContext.CALENDAR)
        phoneContactsNote.text = signalNote(R.string.phone_contacts_note, PhoneContext.CONTACTS)
        phoneLocationNote.text = buildString {
            append(activity.getString(R.string.phone_location_note))
            // Known to be there, but it said nothing about phone info: an older agent.
            if (name.isNotEmpty() && PhoneContext.LOCATION !in prefs.hostedPhoneKinds) {
                append(' ').append(activity.getString(R.string.phone_location_not_offered))
            }
        }
        if (managed) {
            accountNote.text = activity.getString(R.string.account_managed_agent, Endpoint.displayName(prefs.accountServer))
        }
        status.text = if (hosted) {
            val notes = mutableListOf(
                when {
                    !prefs.agentConfigured -> activity.getString(R.string.hosted_needs_setup)
                    !reached -> activity.getString(R.string.hosted_unreachable, lastProblem.orEmpty())
                    name.isEmpty() -> activity.getString(R.string.hosted_not_usable, prefs.hostedName, lastProblem.orEmpty())
                    !prefs.agentEnabled -> activity.getString(R.string.hosted_off, name)
                    else -> activity.getString(R.string.agent_ready, name)
                },
            )
            val sealed = name.isNotEmpty() && prefs.hostedSealed
            // Sealed requests are encrypted end to end whatever the address.
            if (prefs.agentConfigured && !sealed && Endpoint.sendsInTheClear(prefs.hostedEndpoint)) {
                notes.add(activity.getString(R.string.hosted_in_the_clear))
            }
            if (name.isNotEmpty() && prefs.hostedDevMode) {
                notes.add(activity.getString(if (sealed) R.string.hosted_dev_mode_sealed else R.string.hosted_dev_mode))
            }
            notes.joinToString("\n\n")
        } else {
            when {
                !prefs.agentConfig().configured -> activity.getString(R.string.agent_needs_server)
                !reached -> activity.getString(R.string.agent_server_unreachable)
                name.isEmpty() -> activity.getString(R.string.agent_not_on_server)
                !prefs.agentEnabled -> activity.getString(R.string.agent_off, name)
                else -> activity.getString(R.string.agent_ready, name)
            }
        }
        val wantsBubble = prefs.replyBubble
        bubbleNote.setText(
            when {
                wantsBubble && !Settings.canDrawOverlays(activity) -> R.string.agent_bubble_needs_permission
                wantsBubble -> R.string.agent_bubble_on
                else -> R.string.agent_bubble_off
            },
        )
        val chosen = isChosenAssistant()
        assistantNote.setText(
            when {
                !prefs.assistantEnabled -> R.string.assistant_off
                chosen -> R.string.assistant_chosen
                else -> R.string.assistant_not_chosen
            },
        )
        assistantButton.visibility = if (prefs.assistantEnabled || chosen) View.VISIBLE else View.GONE
        showLock()
    }

    /**
     * Vox AI, the account's agent, is for subscribers
     * ([ai.voxctrl.keys.core.AccountRules.agentUnlocked]); your own agent needs
     * no account. While Vox AI is locked a note says why and every control on
     * these pages is off. Done last in [render], after anything that turns controls on.
     */
    private fun showLock() {
        val locked = !prefs.agentUnlocked
        val why = if (prefs.accountInfo?.paused == true) R.string.agent_locked_paused else R.string.agent_locked_not_subscriber
        for (lock in locks) {
            lock.card.visibility = if (locked) View.VISIBLE else View.GONE
            lock.text.setText(why)
            lock.body.alpha = if (locked) 0.45f else 1f
            setEnabledDeep(lock.body, !locked)
        }
        // The pause field is greyed out while "Send after a pause" is off.
        if (!locked) pause.isEnabled = pauseSend.isChecked
    }

    private fun setEnabledDeep(view: View, on: Boolean) {
        view.isEnabled = on
        if (view is ViewGroup) for (i in 0 until view.childCount) setEnabledDeep(view.getChildAt(i), on)
    }

    /** True when Android's digital assistant is this app. */
    private fun isChosenAssistant(): Boolean {
        val current = Settings.Secure.getString(activity.contentResolver, "voice_interaction_service")
        return current?.startsWith("${activity.packageName}/") == true
    }

    /** The assistant services exist in the manifest but are off until the user asks for them. */
    private fun setAssistantComponents(on: Boolean) {
        val state = if (on) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        for (service in listOf(
            AssistantService::class.java,
            AssistantSessionService::class.java,
            AssistantRecognitionService::class.java,
        )) {
            try {
                activity.packageManager.setComponentEnabledSetting(
                    ComponentName(activity, service),
                    state,
                    PackageManager.DONT_KILL_APP,
                )
            } catch (_: Exception) {
                // Left as it was; the note below says what Android reports.
            }
        }
    }

    private fun openAssistantSettings() {
        if (!open(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))) {
            open(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        }
    }

    private fun open(intent: Intent): Boolean =
        try {
            activity.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
}

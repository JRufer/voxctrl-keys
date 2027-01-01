package ai.voxctrl.keys.core

import java.security.SecureRandom

/**
 * A hosted agent service, reached directly with the Runs API (`/v1/runs`):
 * VoxCtrl's hosted agent, or any service that speaks the same API. See
 * docs/protocol.md, "Hosted agents".
 *
 * Only the turn goes there. Dictation and the reply's speech still go to the
 * user's VoxCtrl server. The service's key is the phone's; the conversation
 * id is [sessions]'s, kept in memory only.
 *
 * When the service offers an end-to-end encrypted session (voxagent M6),
 * every call goes through it ([SealedSession], `/v2/sealed`); otherwise the
 * plain `/v1` routes are used. [ServerClient] decides, on the first call.
 */
class HostedAgent(
    private val client: ServerClient,
    private val sessions: HostedSessions,
    /** What the user calls it ("Hey Carl, …"; blank: Vox): the agent is told this name on every turn. */
    private val name: String,
    /** What this phone can do when asked ([LocalTarget]); names and descriptions only, never commands. */
    private val localTargets: List<LocalTarget> = emptyList(),
    /** Whether the service said it takes local actions; targets are declared only then. */
    private val localActions: Boolean = false,
    /** How many targets the service said it takes on a turn ([HostedCapabilities.localTargetsMax]). */
    private val maxTargets: Int = HostedCapabilities.OLD_MAX_TARGETS,
    private val pollIntervalMs: Long = POLL_INTERVAL_MS,
    private val pollLimit: Int = POLL_LIMIT,
    /**
     * More targets, asked for at each turn on the turn's own thread: the
     * account's PC's ([RemotePc]) while "Run commands on my PC" is on.
     */
    private val moreTargets: () -> List<LocalTarget> = { emptyList() },
    /**
     * Phone signals to offer on each turn ([PhoneContext.offered]): the ones
     * switched on here that the service said it understands.
     */
    private val phoneSignals: () -> List<String> = { emptyList() },
    /** Reads one offered signal on the turn's thread (a location fix may take seconds). */
    private val readPhone: (String, PhoneQuery) -> PhoneAnswer = { kind, _ -> PhoneAnswer.off(kind) },
    /**
     * Phone actions to offer on each turn ([PhoneActions.offered]): the ones
     * switched on here that the service said it understands.
     */
    private val phoneActions: () -> List<String> = { emptyList() },
    /** Opens directions (the one action not asked about first), on the turn's thread. */
    private val openDirections: (PhoneAction) -> PhoneAnswer = { PhoneAnswer(false, PhoneActions.off(it.kind)) },
    /** The app and kind of field being typed into, when "App and field type" is on; told with each turn. */
    private val field: FieldInfo? = null,
) : AgentBackend {

    override fun status(): AgentStatus {
        val caps = try {
            client.capabilities()
        } catch (e: ServerException) {
            if (e.failure == Failure.UNAUTHORIZED) throw keyRefused(e)
            // Reached, but proved itself in a way this version cannot check.
            if (e.failure == Failure.INCOMPATIBLE) return AgentStatus(false, name, emptySet(), null, e.message)
            throw e
        }
        val problem = when {
            !caps.runs -> "This service does not offer the Runs API that VoxCtrl Keys uses."
            caps.privacyMode == "prod" && !caps.sealed -> SEALED_NEEDED
            else -> null
        }
        // The keyboard composes the field instructions itself, so typing and
        // rewrites work with any Runs API agent.
        return AgentStatus(problem == null, name, setOf("type", "rewrite"), caps, problem)
    }

    override fun turn(
        input: String,
        newConversation: Boolean,
        delivery: TurnDelivery,
        fieldAccess: Set<String>,
        context: FieldContext?,
        onEvent: (AgentEvent) -> Boolean,
    ): AgentEvent.Done {
        val (sessionId, fresh) = sessions.forTurn(newConversation)
        val (composed, plain) = HostedPrompt.compose(input, delivery, fieldAccess, context)
        return run(sessionId, fresh, composed, plain, onEvent)
    }

    /**
     * Runs the skill called [skill] by itself, in a conversation of its own.
     * What asks for an approval is denied: nobody is there. [onStarted] is
     * called once the agent has taken it on.
     */
    fun runScheduled(skill: String, onStarted: (sessionId: String) -> Unit = {}): ScheduledRun {
        val sessionId = "voxctrl-" + RunsApi.randomHex(16)
        var runId: String? = null
        val done = try {
            run(sessionId, true, PastConversation.SCHEDULED + skill, HostedPrompt.scheduled()) { event ->
                when (event) {
                    is AgentEvent.Started -> if (runId == null) {
                        runId = event.runId
                        onStarted(sessionId)
                    }
                    is AgentEvent.Approval -> runId?.let {
                        try {
                            approval(it, event.requestId, event.generation, approve = false)
                        } catch (_: ServerException) {
                            // The run gives up waiting, which is a no as well.
                        }
                    }
                    else -> Unit
                }
                true
            }
        } catch (e: ServerException) {
            return ScheduledRun(sessionId, runId != null, null, e.message)
        }
        val reply = done.text.trim().takeIf { done.status == "completed" && it.isNotEmpty() }
        return ScheduledRun(sessionId, runId != null, reply, if (reply == null) done.error ?: "$name gave no answer." else null)
    }

    private fun run(
        sessionId: String,
        fresh: Boolean,
        composed: String,
        plain: String,
        onEvent: (AgentEvent) -> Boolean,
    ): AgentEvent.Done {
        val instructions = HostedPrompt.named(name, plain).let { base -> field?.let { "$base\n\n${it.line()}" } ?: base }
        val targets = if (localActions) (localTargets + moreTargets()).distinctBy { it.name }.take(maxTargets) else emptyList()
        val offered = phoneSignals()
        val actions = phoneActions()
        fun start(targets: List<LocalTarget>): String {
            val body = RunsApi.runBody(composed, sessionId, instructions, targets, phoneContext = offered, phoneActions = actions)
            return client.runCreate(body, RunsApi.newIdempotencyKey())
        }
        val runId = try {
            try {
                start(targets)
            } catch (e: ServerException) {
                // It takes fewer than it last said (it went back to an older version).
                // Nothing was started, so ask again with what every version takes.
                if (targets.size <= HostedCapabilities.OLD_MAX_TARGETS || e.status !in setOf(400, 413)) throw e
                start(targets.take(HostedCapabilities.OLD_MAX_TARGETS))
            }
        } catch (e: ServerException) {
            if (e.failure == Failure.UNAUTHORIZED) throw keyRefused(e)
            throw e
        }
        if (!onEvent(AgentEvent.Started(runId, fresh))) return finish(stopped())

        val text = StringBuilder()
        val used = linkedSetOf<String>()
        var lastSeq: Long? = null
        var done: AgentEvent.Done? = null
        var listening = true
        var attempts = 0
        // A dropped stream is picked up again where it left off; after that
        // the run's status says how it ended.
        while (done == null && listening && attempts < STREAM_ATTEMPTS) {
            attempts++
            try {
                client.runEvents(runId, lastSeq) { data ->
                    val fields = Json.parseObject(data) ?: return@runEvents true
                    (fields["seq"] as? Double)?.toLong()?.let { lastSeq = it }
                    when (val event = RunsApi.translate(fields, text)) {
                        null -> true
                        is AgentEvent.Done -> {
                            done = event
                            false
                        }
                        is AgentEvent.PhoneRequest -> {
                            val answer = PhoneContext.answer(event.kind, event.query, offered, readPhone)
                            try {
                                client.runToolResult(runId, event.requestId, answer.ok, answer.output)
                            } catch (e: ServerException) {
                                // The run gives up waiting and the agent asks instead.
                            }
                            if (answer.ok && used.add(event.kind)) {
                                onEvent(AgentEvent.PhoneUsed(used.toSet())).also { listening = it }
                            } else {
                                true
                            }
                        }
                        is AgentEvent.PhoneActionRequest -> {
                            val checked = event.copy(allowed = event.kind in actions)
                            if (PhoneActions.confirmed(event.kind)) {
                                // Asked about first: the keyboard pairs it with the approval that follows.
                                onEvent(checked).also { listening = it }
                            } else {
                                val action = checked.action
                                val answer = when {
                                    !checked.allowed -> PhoneAnswer(false, PhoneActions.off(event.kind))
                                    action == null -> PhoneAnswer(false, "the request could not be used on this phone")
                                    else -> try {
                                        openDirections(action)
                                    } catch (e: Exception) {
                                        PhoneAnswer(false, "no maps app could open it")
                                    }
                                }
                                try {
                                    client.runToolResult(runId, event.requestId, answer.ok, answer.output)
                                } catch (e: ServerException) {
                                    // The run gives up waiting and the agent says so.
                                }
                                if (answer.ok && used.add(event.kind)) {
                                    onEvent(AgentEvent.PhoneUsed(used.toSet())).also { listening = it }
                                } else {
                                    true
                                }
                            }
                        }
                        else -> onEvent(event).also { listening = it }
                    }
                }
            } catch (e: ServerException) {
                if (e.failure != Failure.UNREACHABLE && e.failure != Failure.TIMEOUT) throw e
            }
        }
        if (!listening) return finish(stopped())
        val ending = done ?: poll(runId, text.toString())
        sessions.touch()
        onEvent(ending)
        return ending
    }

    private fun stopped() = AgentEvent.Done("failed", "", "Stopped listening to the agent.")

    private fun finish(done: AgentEvent.Done): AgentEvent.Done {
        sessions.touch()
        return done
    }

    /** The run's own status, asked until it has ended. */
    private fun poll(runId: String, text: String): AgentEvent.Done {
        repeat(pollLimit) {
            val status = try {
                client.runStatus(runId)
            } catch (e: ServerException) {
                if (e.failure != Failure.UNREACHABLE && e.failure != Failure.TIMEOUT) throw e
                null
            }
            when (status?.status) {
                "completed" -> return AgentEvent.Done("completed", status.output ?: text, null)
                "failed" -> return AgentEvent.Done("failed", text, status.error ?: "$name could not finish the turn.")
                "cancelled", "interrupted" -> return AgentEvent.Done("cancelled", text, null)
            }
            Thread.sleep(pollIntervalMs)
        }
        return AgentEvent.Done("timeout", text, "$name did not finish the turn in time.")
    }

    override fun stop(runId: String) = client.runStop(runId)

    override fun approval(runId: String, requestId: String?, generation: Long?, approve: Boolean) =
        client.runApproval(runId, requestId, generation, approve)

    override fun toolResult(runId: String, requestId: String, ok: Boolean, output: String) =
        client.runToolResult(runId, requestId, ok, output)

    override fun end() = sessions.end()

    override fun usage(): UsageMeter? = client.usage()

    override fun soul(): AgentSoul = client.soul()

    override fun reminders(): List<Reminder> = client.reminders()

    override fun saveSoul(text: String, maxChars: Int): AgentSoul = client.saveSoul(text, maxChars)

    override fun memory(): AgentMemory = client.memory()

    override fun saveMemory(text: String, maxChars: Int): AgentMemory = client.saveMemory(text, maxChars)

    override fun skills(): SkillList = client.skills()

    override fun skill(id: String): SkillText = client.skill(id)

    override fun saveSkill(id: String?, skillMd: String, expectedVersion: Long?): SkillInfo =
        client.saveSkill(id, skillMd, expectedVersion)

    override fun deleteSkill(id: String) = client.deleteSkill(id)

    override fun gallery(): List<GallerySkill> = client.gallery()

    override fun addGallerySkill(slug: String): SkillInfo = client.addGallerySkill(slug)

    override fun exportAll(): String = client.exportAll()

    override fun importAll(fileText: String): ImportReport = client.importAll(fileText)

    private fun keyRefused(e: ServerException) = ServerException(
        Failure.UNAUTHORIZED,
        "$name did not accept the key" + (e.message?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "."),
        e,
    )

    companion object {
        /** A production service that did not offer an encrypted session, so nothing is sent to it. */
        const val SEALED_NEEDED =
            "This service says it is in production but offered no end-to-end encrypted session, so nothing is sent to it."
        private const val STREAM_ATTEMPTS = 3
        private const val POLL_INTERVAL_MS = 1_000L
        private const val POLL_LIMIT = 120
    }
}

/** Something this phone can do for a hosted agent, after the user says yes (design doc 8.7). */
data class LocalTarget(val name: String, val description: String) {
    companion object {
        const val CLIPBOARD = "clipboard"

        /** The targets VoxCtrl Keys offers. */
        val PHONE = listOf(LocalTarget(CLIPBOARD, "Copy text to the clipboard on the user's phone"))
    }
}

/**
 * The conversation with a hosted agent: a `session_id` that the keyboard and
 * the assistant sheet share. A new one is made when asked for and after
 * [idleMs] without a turn, as the VoxCtrl desktop app does. Kept in memory
 * only.
 */
class HostedSessions(
    private val idleMs: Long = IDLE_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { "voxctrl-" + RunsApi.randomHex(16) },
) {
    private var id: String? = null
    private var lastUsed = 0L

    /** The conversation for the next turn, and whether it is a new one. */
    @Synchronized
    fun forTurn(startNew: Boolean): Pair<String, Boolean> {
        val now = clock()
        val current = id
        if (!startNew && current != null && now - lastUsed < idleMs) {
            lastUsed = now
            return current to false
        }
        return newId().also {
            id = it
            lastUsed = now
        } to true
    }

    @Synchronized
    fun touch() {
        if (id != null) lastUsed = clock()
    }

    @Synchronized
    fun end() {
        id = null
    }

    /** The next turn goes on with the past conversation [past]. */
    @Synchronized
    fun resume(past: String) {
        id = past
        lastUsed = clock()
    }

    /** The past conversation [past] was deleted, so it is not gone on with. */
    @Synchronized
    fun forget(past: String) {
        if (id == past) id = null
    }

    companion object {
        const val IDLE_MS = 30 * 60 * 1000L
    }
}

/** What a hosted agent says about itself: `GET /v1/capabilities`. */
data class HostedCapabilities(
    val platform: String,
    /** It takes runs, streams their events, and can stop and approve them. */
    val runs: Boolean,
    /** `dev` (a test service, not end-to-end encrypted) or `prod`; null when not said. */
    val privacyMode: String?,
    /** It offers end-to-end encrypted sessions (`/v2`). */
    val sealedTransport: Boolean,
    val localActions: Boolean,
    /** How many local targets it takes on a turn (`features.local_targets_max`). */
    val localTargetsMax: Int = OLD_MAX_TARGETS,
    /** Phone signals it can ask for (`features.phone_context`, such as `location`). */
    val phoneContext: Set<String> = emptySet(),
    /** Phone actions it can ask for (`features.phone_actions`, such as `call`). */
    val phoneActions: Set<String> = emptySet(),
    /** It writes notes from a recording's transcript (`POST /v1/notes`). */
    val recordingNotes: Boolean = false,
    /** A to-do can be added without a turn (`POST /v1/tasks`). */
    val taskCreate: Boolean = false,
    /** To-dos can repeat (`repeat` in `/v1/tasks`). */
    val taskRepeat: Boolean = false,
    /** Past conversations can be read (`GET /v1/conversations/{id}/messages`). */
    val conversationMessages: Boolean = false,
    /** It keeps a skill's schedule, for a device to run ([Cron]). */
    val skillSchedules: Boolean = false,
    /** It keeps one word list for all the user's devices (`/v1/me/words`). */
    val words: Boolean = false,
    /** This phone's calls to it go through an encrypted session ([SealedSession]). */
    val sealed: Boolean = false,
    /** Its hardware attestation was checked. False until voxagent M7: test quotes prove the session, not the machine. */
    val attested: Boolean = false,
) {
    val devMode: Boolean get() = privacyMode == "dev"

    companion object {
        /** What a service that doesn't say takes; it refuses a turn with more. */
        const val OLD_MAX_TARGETS = 32

        /** Most targets ever sent on a turn. */
        const val MAX_TARGETS = 512

        fun parse(body: String): HostedCapabilities? {
            val fields = Json.parseObject(body) ?: return null
            val features = fields["features"] as? Map<*, *> ?: emptyMap<String, Any?>()
            fun on(key: String) = features[key] == true
            return HostedCapabilities(
                platform = fields["platform"] as? String ?: "",
                runs = on("run_submission") && on("run_events_sse") && on("run_stop") && on("run_approval"),
                privacyMode = fields["privacy_mode"] as? String,
                sealedTransport = on("sealed_transport"),
                localActions = on("local_actions"),
                localTargetsMax = (features["local_targets_max"] as? Double)?.toInt()?.coerceIn(0, MAX_TARGETS) ?: OLD_MAX_TARGETS,
                recordingNotes = on("recording_notes"),
                taskCreate = on("task_create"),
                taskRepeat = on("task_repeat"),
                conversationMessages = on("conversation_messages"),
                skillSchedules = on("skill_schedules"),
                words = on("words_api"),
                phoneContext = (features["phone_context"] as? List<*>)?.filterIsInstance<String>()?.toSet() ?: emptySet(),
                phoneActions = (features["phone_actions"] as? List<*>)?.filterIsInstance<String>()?.toSet() ?: emptySet(),
            )
        }
    }
}

/** `GET /v1/runs/{run}`: only what the keyboard reads. */
data class RunStatus(val status: String, val output: String?, val error: String?) {
    companion object {
        fun parse(body: String): RunStatus? {
            val fields = Json.parseObject(body) ?: return null
            val status = fields["status"] as? String ?: return null
            return RunStatus(status, (fields["output"] as? String)?.takeIf { it.isNotEmpty() }, RunsApi.errorText(fields))
        }
    }
}

/** One allowance: used this period, the plan's limit, and what is left. */
data class Allowance(val used: Long, val limit: Long?, val remaining: Long?) {
    companion object {
        fun parse(value: Any?): Allowance? {
            val fields = value as? Map<*, *> ?: return null
            val used = (fields["used"] as? Double)?.toLong() ?: 0L
            val limit = (fields["limit"] as? Double)?.toLong()
            val remaining = (fields["remaining"] as? Double)?.toLong()
                ?: limit?.let { (it - used).coerceAtLeast(0) }
            return Allowance(used, limit, remaining)
        }
    }
}

/** `GET /v1/me/usage`: the plan and its allowances this period. Any part may be missing. */
data class UsageMeter(
    val plan: String?,
    val periodStart: String?,
    val periodEnd: String?,
    val turns: Allowance?,
    val searches: Allowance?,
    val fetches: Allowance?,
    val skillsMax: Long?,
) {
    companion object {
        fun parse(body: String): UsageMeter? {
            val fields = Json.parseObject(body) ?: return null
            return UsageMeter(
                plan = fields["plan"] as? String,
                periodStart = fields["period_start"] as? String,
                periodEnd = fields["period_end"] as? String,
                turns = Allowance.parse(fields["turns"]),
                searches = Allowance.parse(fields["searches"]),
                fetches = Allowance.parse(fields["fetches"]),
                skillsMax = (fields["skills_max"] as? Double)?.toLong(),
            )
        }
    }
}

/**
 * `usage.updated`: sent once 80% of the month's turns are used, and during
 * the grace turns after that.
 */
data class UsageUpdate(
    val turnsUsed: Long?,
    val turnsLimit: Long?,
    /** Turns still allowed in this conversation after the allowance ran out; null while it has not. */
    val graceTurnsLeft: Long?,
    val turnsLeft: Long?,
    val searchesLeft: Long?,
    val fetchesLeft: Long?,
) {
    companion object {
        fun parse(fields: Map<String, Any?>): UsageUpdate {
            fun long(map: Map<*, *>?, key: String) = (map?.get(key) as? Double)?.toLong()
            val remaining = fields["remaining"] as? Map<*, *>
            return UsageUpdate(
                turnsUsed = long(fields, "turns_used"),
                turnsLimit = long(fields, "turns_limit"),
                graceTurnsLeft = long(fields, "grace_turns_left"),
                // An older shape sent the turns left as a bare number.
                turnsLeft = long(remaining, "turns") ?: long(fields, "remaining"),
                searchesLeft = long(remaining, "searches"),
                fetchesLeft = long(remaining, "fetches"),
            )
        }
    }
}

/** The Runs API's wire format: request bodies and events. */
object RunsApi {
    /** VoxCtrl's `MAX_INPUT_CHARS`, which the hosted agent also enforces. */
    const val MAX_INPUT_CHARS = 20_000

    /** The most a tool result's `output` may carry, in UTF-8 bytes. */
    const val MAX_TOOL_OUTPUT_BYTES = 4096

    /** Shown for a tool's preview, as in the desktop app. */
    const val PREVIEW_CHARS = 160

    private val random = SecureRandom()

    fun randomHex(bytes: Int): String {
        val buf = ByteArray(bytes)
        random.nextBytes(buf)
        return buf.joinToString("") { "%02x".format(it) }
    }

    /** `voxctrl-<32 hex>`, as the desktop app sends. */
    fun newIdempotencyKey(): String = "voxctrl-" + randomHex(16)

    fun runBody(
        input: String,
        sessionId: String,
        instructions: String,
        targets: List<LocalTarget>,
        /** The phone's time zone, so the agent is told the time where the person is. */
        clock: Clock = Clock.local(),
        /** The phone's language and region (`en-US`): reply language, units, search country. */
        locale: String? = PhoneContext.localeTag(),
        /** Phone signals the agent may ask for on this turn ([PhoneContext.offered]). */
        phoneContext: List<String> = emptyList(),
        /** Phone actions the agent may ask for on this turn ([PhoneActions.offered]). */
        phoneActions: List<String> = emptyList(),
    ): String {
        val body = StringBuilder()
        body.append("{\"input\":").append(Json.quote(input))
        body.append(",\"session_id\":").append(Json.quote(sessionId))
        body.append(",\"instructions\":").append(Json.quote(instructions))
        body.append(clock.jsonFields())
        if (locale != null) body.append(",\"locale\":").append(Json.quote(locale))
        if (phoneContext.isNotEmpty()) {
            body.append(",\"phone_context\":[")
            body.append(phoneContext.joinToString(",") { Json.quote(it) })
            body.append(']')
        }
        if (phoneActions.isNotEmpty()) {
            body.append(",\"phone_actions\":[")
            body.append(phoneActions.joinToString(",") { Json.quote(it) })
            body.append(']')
        }
        if (targets.isNotEmpty()) {
            body.append(",\"local_targets\":[")
            targets.forEachIndexed { i, t ->
                if (i > 0) body.append(',')
                body.append("{\"name\":").append(Json.quote(t.name))
                body.append(",\"description\":").append(Json.quote(t.description)).append('}')
            }
            body.append(']')
        }
        return body.append('}').toString()
    }

    /** `once` or `deny`: never anything broader. */
    fun approvalBody(requestId: String?, generation: Long?, approve: Boolean): String {
        val body = StringBuilder("{")
        if (requestId != null) body.append("\"request_id\":").append(Json.quote(requestId)).append(',')
        if (generation != null) body.append("\"execution_generation\":").append(generation).append(',')
        return body.append("\"choice\":\"").append(if (approve) "once" else "deny").append("\"}").toString()
    }

    fun toolResultBody(requestId: String, ok: Boolean, output: String): String =
        "{\"request_id\":${Json.quote(requestId)},\"ok\":$ok,\"output\":${Json.quote(cutBytes(output, MAX_TOOL_OUTPUT_BYTES))}}"

    /** [text] cut to at most [max] UTF-8 bytes, never inside a character. */
    fun cutBytes(text: String, max: Int): String {
        if (text.toByteArray(Charsets.UTF_8).size <= max) return text
        var bytes = 0
        var end = 0
        while (end < text.length) {
            val cp = text.codePointAt(end)
            val size = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
            if (bytes + size > max) break
            bytes += size
            end += Character.charCount(cp)
        }
        return text.substring(0, end)
    }

    /**
     * One Runs API event as a step the keyboard acts on; null for the ones it
     * has no use for. Reply text is collected into [text] as it arrives.
     * These are the desktop app's rules (`translate` in `voxctrl-agent`).
     */
    fun translate(event: Map<String, Any?>, text: StringBuilder): AgentEvent? {
        fun field(key: String) = event[key] as? String ?: ""
        return when (event["event"]) {
            "run.started" -> AgentEvent.Started(
                field("run_id"),
                event["conversation_new"] == true,
                devMode = event["dev_mode"] == true,
            )
            "message.delta" -> {
                val delta = field("delta")
                if (delta.isEmpty()) return null
                text.append(delta)
                AgentEvent.Delta(delta)
            }
            "tool.started" -> AgentEvent.Tool(field("tool"), cut(field("preview"), PREVIEW_CHARS))
            "approval.request" -> AgentEvent.Approval(
                listOf("prompt_id", "request_id", "id").firstNotNullOfOrNull { (event[it] as? String)?.takeIf(String::isNotEmpty) },
                listOf("execution_generation", "generation").firstNotNullOfOrNull { (event[it] as? Double)?.toLong() },
                field("command"),
                field("description"),
            )
            "local_action.request" -> {
                val id = field("request_id").takeIf { it.isNotEmpty() } ?: return null
                AgentEvent.LocalAction(id, field("target"), field("text"))
            }
            "phone_context.request" -> {
                val id = field("request_id").takeIf { it.isNotEmpty() } ?: return null
                AgentEvent.PhoneRequest(id, field("kind"), PhoneQuery.of(event["query"]))
            }
            "phone_action.request" -> {
                val id = field("request_id").takeIf { it.isNotEmpty() } ?: return null
                AgentEvent.PhoneActionRequest(id, field("kind"), PhoneAction.of(id, field("kind"), event["action"]))
            }
            "usage.updated" -> AgentEvent.Usage(UsageUpdate.parse(event))
            "run.completed" -> AgentEvent.Done(
                "completed",
                (event["output"] as? String)?.takeIf { it.isNotEmpty() } ?: text.toString(),
                null,
            )
            "run.failed" -> AgentEvent.Done("failed", text.toString(), errorText(event) ?: "The agent could not finish the turn.")
            "run.cancelled", "run.interrupted" -> AgentEvent.Done("cancelled", text.toString(), null)
            else -> null
        }
    }

    /** `error` as a string or as `{message}`. */
    fun errorText(fields: Map<String, Any?>): String? = when (val e = fields["error"]) {
        is String -> e.takeIf { it.isNotEmpty() }
        is Map<*, *> -> (e["message"] as? String)?.takeIf { it.isNotEmpty() }
        else -> null
    }

    private fun cut(text: String, max: Int): String {
        val flat = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        if (flat.codePointCount(0, flat.length) <= max) return flat
        return flat.substring(0, flat.offsetByCodePoints(0, max - 1)) + "…"
    }
}

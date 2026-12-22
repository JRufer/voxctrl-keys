package ai.voxctrl.keys.core

/**
 * Where the keyboard's agent turns go. Two kinds, with the same steps coming
 * back from both:
 *
 * - [ServerAgent]: the agent behind the user's own VoxCtrl server
 *   (`/v1/agent/...`). The server holds the agent's address, key and
 *   conversation, and composes what the agent is told.
 * - [HostedAgent]: a hosted agent service the phone talks to directly with
 *   the Runs API (`/v1/runs`), such as VoxCtrl's hosted agent. The keyboard
 *   holds the key and the conversation id, and composes the instructions
 *   itself, with the same words the VoxCtrl desktop app uses.
 *
 * Calls block: run them off the main thread.
 */
interface AgentBackend {
    /** Whether there is an agent to talk to, and what it is called. */
    fun status(): AgentStatus

    /**
     * Runs one turn. Each step goes to [onEvent] as it arrives; the last is
     * always an [AgentEvent.Done], which is also returned. See
     * [ServerClient.agentTurn] for [delivery], [fieldAccess] and [context].
     */
    fun turn(
        input: String,
        newConversation: Boolean,
        delivery: TurnDelivery,
        fieldAccess: Set<String>,
        context: FieldContext?,
        onEvent: (AgentEvent) -> Boolean,
    ): AgentEvent.Done

    fun stop(runId: String)

    /** Answers an approval: [approve] runs it once, otherwise it is denied. */
    fun approval(runId: String, requestId: String?, generation: Long?, approve: Boolean)

    /** Reports what a local action did on this phone. Only a hosted agent asks for local actions. */
    fun toolResult(runId: String, requestId: String, ok: Boolean, output: String)

    /** Ends the conversation: the next turn starts a new one. */
    fun end()

    /** The plan's allowance, for the usage meter; null when this kind of agent has none. */
    fun usage(): UsageMeter?

    /** The user's soul.md, for the editor in Settings → Agent. Throws [ServerException] when the agent keeps none. */
    fun soul(): AgentSoul

    /** Saves an edited soul.md (blank: the default). The agent's next turn uses it. */
    fun saveSoul(text: String, maxChars: Int): AgentSoul

    /** The user's memory file, for the editor in Settings → Agent. Throws [ServerException] when the agent keeps none. */
    fun memory(): AgentMemory

    /** Saves an edited memory file (blank: empty). The agent's next turn uses it. */
    fun saveMemory(text: String, maxChars: Int): AgentMemory

    /** The reminders and timers still to come, soonest first. Throws [ServerException] when the agent sets none. */
    fun reminders(): List<Reminder>

    /** The skills the user taught the agent, for Settings → Agent. Throws [ServerException] when the agent keeps none. */
    fun skills(): SkillList

    /** One skill with its `SKILL.md` text, to edit. */
    fun skill(id: String): SkillText

    /** Saves a new skill ([id] null) or an edited one, refused when it changed since [expectedVersion]. */
    fun saveSkill(id: String?, skillMd: String, expectedVersion: Long?): SkillInfo

    /** Deletes a skill for good, with its history. One already gone counts as deleted. */
    fun deleteSkill(id: String)

    /** The ready-made skills to browse; empty when this kind of agent has none. */
    fun gallery(): List<GallerySkill>

    /** Copies one into the user's skills, where it can be edited like any other. */
    fun addGallerySkill(slug: String): SkillInfo

    /** Everything the agent keeps for the user, as export JSON to save. Throws [ServerException] when it keeps none. */
    fun exportAll(): String

    /** Restores an export file's text into the agent. Adds, never deletes. */
    fun importAll(fileText: String): ImportReport
}

/** The agent behind the user's VoxCtrl server. [source] is `keys` or `assistant`. */
class ServerAgent(private val client: ServerClient, private val source: String) : AgentBackend {
    override fun status(): AgentStatus = client.agentStatus()

    override fun turn(
        input: String,
        newConversation: Boolean,
        delivery: TurnDelivery,
        fieldAccess: Set<String>,
        context: FieldContext?,
        onEvent: (AgentEvent) -> Boolean,
    ): AgentEvent.Done = client.agentTurn(input, newConversation, source, delivery, fieldAccess, context, onEvent = onEvent)

    override fun stop(runId: String) = client.agentStop(runId)

    override fun approval(runId: String, requestId: String?, generation: Long?, approve: Boolean) =
        client.agentApproval(runId, requestId, generation, approve)

    // The VoxCtrl server never asks this phone for a local action.
    override fun toolResult(runId: String, requestId: String, ok: Boolean, output: String) = Unit

    override fun end() = client.agentEnd()

    override fun usage(): UsageMeter? = null

    // The server passes these on to its hosted agent; a Hermes behind it has none and says so.
    override fun soul(): AgentSoul = client.agentSoul()

    override fun reminders(): List<Reminder> = client.agentReminders()

    override fun saveSoul(text: String, maxChars: Int): AgentSoul = client.saveAgentSoul(text)

    override fun memory(): AgentMemory = client.agentMemory()

    override fun saveMemory(text: String, maxChars: Int): AgentMemory = client.saveAgentMemory(text)

    override fun skills(): SkillList = client.agentSkills()

    override fun skill(id: String): SkillText = client.agentSkill(id)

    override fun saveSkill(id: String?, skillMd: String, expectedVersion: Long?): SkillInfo =
        client.saveAgentSkill(id, skillMd, expectedVersion)

    override fun deleteSkill(id: String) = client.deleteAgentSkill(id)

    // The VoxCtrl server does not pass the gallery on.
    override fun gallery(): List<GallerySkill> = emptyList()

    override fun addGallerySkill(slug: String): SkillInfo =
        throw ServerException(Failure.SERVER_ERROR, "The VoxCtrl server has no ready-made skills.")

    override fun exportAll(): String = client.agentExport()

    override fun importAll(fileText: String): ImportReport = client.agentImport(fileText)
}

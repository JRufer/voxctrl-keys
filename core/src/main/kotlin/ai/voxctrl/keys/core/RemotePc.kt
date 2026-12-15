package ai.voxctrl.keys.core

/**
 * Remote agent commands (docs/agent.md, "Commands on your PC"): the PC
 * signed in to the same account, with its own switch on, offers its output
 * commands; with "Run commands on my PC" on, the hosted agent on the phone
 * sees them as local actions named "PC: <target>". Once the user says yes on
 * the phone, the command goes to the PC through the account server
 * (`POST /account/v1/me/remote/commands`, docs/protocol.md "Accounts") and the
 * PC runs it as if its own agent had asked.
 */
data class RemotePc(
    /** The name the PC signed in with ("VoxCtrl on desk"). */
    val name: String,
    /** The PC's targets as it offers them: ids and labels, never commands. */
    val targets: List<LocalTarget>,
) {
    /** The targets as the phone's agent sees them, apart from the phone's own. */
    fun offered(): List<LocalTarget> = targets.mapNotNull { t ->
        val name = PREFIX + t.name
        if (name.length > MAX_NAME_CHARS) return@mapNotNull null
        val what = t.description.ifBlank { t.name }
        LocalTarget(name, "On the user's PC, not this phone: $what".take(MAX_DESCRIPTION_CHARS))
    }

    companion object {
        /** What the PC's target names start with for the phone's agent. */
        const val PREFIX = "PC: "

        /** The agent's limits for a declared target. */
        const val MAX_NAME_CHARS = 64
        const val MAX_DESCRIPTION_CHARS = 300

        /** Whether a local action is for the PC. */
        fun isPc(target: String): Boolean = target.startsWith(PREFIX)

        /** The PC's own name for a target the agent asked for. */
        fun onPc(target: String): String = target.removePrefix(PREFIX)

        /** `GET /account/v1/me/remote/pc`: `{pc: {name, targets} | null}`. */
        fun parse(body: String): RemotePc? {
            val pc = Json.parseObject(body)?.get("pc") as? Map<*, *> ?: return null
            val targets = (pc["targets"] as? List<*>).orEmpty().mapNotNull { t ->
                val m = t as? Map<*, *> ?: return@mapNotNull null
                val name = (m["name"] as? String)?.takeIf { it.isNotBlank() && it.trim() == it } ?: return@mapNotNull null
                LocalTarget(name, (m["description"] as? String).orEmpty())
            }
            return RemotePc((pc["name"] as? String).orEmpty().trim(), targets)
        }
    }
}

/** How a command on the PC went: what the phone tells its agent. */
data class RemoteOutcome(val ok: Boolean, val output: String) {
    companion object {
        /** `POST /account/v1/me/remote/commands`: `{ok, output, pc}`. */
        fun parse(body: String): RemoteOutcome {
            val m = Json.parseObject(body) ?: return RemoteOutcome(false, "The PC's answer could not be read.")
            val ok = m["ok"] == true
            val output = (m["output"] as? String)?.trim().orEmpty()
                .ifEmpty { if (ok) "Done on the PC." else "It did not work on the PC." }
            return RemoteOutcome(ok, output)
        }
    }
}

/**
 * The PC's targets, asked for at most every [freshMs] (each agent turn wants
 * them). A failure offers none, so a turn never waits on an unreachable PC
 * for long. Thread-safe.
 */
class RemotePcCache(
    private val freshMs: Long = FRESH_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var key: String? = null
    private var at = 0L
    private var targets: List<LocalTarget> = emptyList()

    /**
     * The targets to offer for the account [key] (its server and session):
     * cached while fresh, else from [fetch].
     */
    @Synchronized
    fun offered(key: String, fetch: () -> RemotePc?): List<LocalTarget> {
        val now = clock()
        if (key == this.key && now - at < freshMs) return targets
        targets = try {
            fetch()?.offered().orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        this.key = key
        at = now
        return targets
    }

    /** Ask again next time (the switch moved, or the account changed). */
    @Synchronized
    fun forget() {
        key = null
        targets = emptyList()
    }

    companion object {
        const val FRESH_MS = 30_000L
    }
}

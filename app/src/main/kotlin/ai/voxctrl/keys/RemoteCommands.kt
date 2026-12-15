package ai.voxctrl.keys

import ai.voxctrl.keys.core.AgentEvent
import ai.voxctrl.keys.core.LocalTarget
import ai.voxctrl.keys.core.RemotePc
import ai.voxctrl.keys.core.RemotePcCache
import ai.voxctrl.keys.core.ServerClient

/**
 * "Run commands on my PC" (Settings → AI agent, docs/agent.md "Commands on
 * your PC"): the agent on this phone may use the output commands of the PC
 * signed in to the same account, which runs them as if asked there. Both
 * calls go to the account server ([ServerClient.forAccount]); they block, so
 * call them off the main thread.
 */
object RemoteCommands {
    private val cache = RemotePcCache()
    private val sender = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** [run] on a thread of its own, then [done] there with the outcome. */
    fun send(prefs: Prefs, action: AgentEvent.LocalAction, done: (Boolean, String) -> Unit) {
        sender.execute {
            val (ok, output) = run(prefs, action)
            done(ok, output)
        }
    }

    /** The PC's targets for this turn's agent, or none while switched off. */
    fun offered(prefs: Prefs): List<LocalTarget> {
        if (!prefs.remoteCommandsOn) return emptyList()
        val session = prefs.accountSession ?: return emptyList()
        val server = prefs.accountServer
        return cache.offered("$server\n$session") { ServerClient.forAccount(server, session).accountRemotePc() }
    }

    /** Ask the account server again next turn (the switch moved, or another account). */
    fun forget() = cache.forget()

    /**
     * Has the PC run [action] (a "PC: …" target), which the user approved
     * here. Whether it worked, and what to tell the agent.
     */
    fun run(prefs: Prefs, action: AgentEvent.LocalAction): Pair<Boolean, String> {
        if (!prefs.remoteCommandsOn) return false to "Run commands on my PC is turned off on the phone."
        val session = prefs.accountSession ?: return false to "The phone is signed out of the account."
        return try {
            val outcome = ServerClient.forAccount(prefs.accountServer, session, ServerClient.REMOTE_READ_TIMEOUT_MS)
                .accountRemoteCommand(RemotePc.onPc(action.target), action.text)
            outcome.ok to outcome.output
        } catch (e: Exception) {
            false to (e.message ?: "The PC could not be reached.")
        }
    }
}

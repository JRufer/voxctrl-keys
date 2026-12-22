package ai.voxctrl.keys.core

/**
 * The result of Settings → Vox AI Agent → Connection → Save and test for a hosted agent: it
 * works (green) or it does not (red), with one plain reason. The settings
 * show [message] next to a green or red mark.
 */
data class HostedCheck(val ok: Boolean, val message: String) {
    companion object {
        /** What can be said before anything is sent: an empty address or key, or an address that is not one. */
        fun ofInput(address: String, key: String): HostedCheck? = when {
            address.isBlank() -> HostedCheck(false, "Enter the agent's address.")
            !isAddress(Endpoint.normalizeHosted(address)) ->
                HostedCheck(false, "“${address.trim()}” is not a web address. It looks like agent.example.com or https://agent.example.com.")
            key.isBlank() -> HostedCheck(false, "Enter the agent's key.")
            key.trim().any { it.isWhitespace() } -> HostedCheck(false, "The key has a space in it. Paste it again without spaces.")
            else -> null
        }

        /** What a finished check found. */
        fun ofStatus(status: AgentStatus): HostedCheck {
            if (!status.available) return HostedCheck(false, status.problem ?: "${status.name} can't be used.")
            val how = when {
                status.hosted?.sealed == true -> " Requests are end-to-end encrypted."
                else -> ""
            }
            return HostedCheck(true, "${status.name} accepted the key and is ready.$how")
        }

        /** Why the check failed, by what the user can do about it. */
        fun ofFailure(e: ServerException, address: String): HostedCheck {
            val detail = e.message?.trim().orEmpty()
            val host = Endpoint.hostOf(address) ?: address
            val reason = when (e.failure) {
                Failure.NOT_CONFIGURED -> detail.ifEmpty { "Enter the agent's address." }
                Failure.UNREACHABLE ->
                    "Could not reach $host. Check the address, and that the service is running and reachable from this phone."
                Failure.TIMEOUT -> "$host took too long to answer. Try again in a moment."
                Failure.UNAUTHORIZED -> detail.ifEmpty { "The key was not accepted." } +
                    if (detail.contains("key", ignoreCase = true)) "" else " Check the key."
                Failure.BUSY -> detail.ifEmpty { "The agent is busy. Try again in a moment." }
                else -> detail.ifEmpty { "The agent answered with an error." }
            }
            return HostedCheck(false, reason)
        }

        private fun isAddress(normalized: String): Boolean {
            val uri = try {
                java.net.URI(normalized)
            } catch (_: Exception) {
                return false
            }
            val host = uri.host ?: return false
            return (uri.scheme == "https" || uri.scheme == "http") && host.isNotEmpty() && !host.contains(' ')
        }
    }
}

package ai.voxctrl.keys.core

import java.util.Base64

/** A setup link or code that cannot be used; the message says why, for the user. */
class SetupException(message: String) : Exception(message)

/**
 * Everything VoxCtrl Keys needs, in one link (docs/protocol.md, "Setup
 * links"): the hosted agent's address and key, and optionally a VoxCtrl
 * server's pairing code. Made by the VoxCtrl dashboard for a tester or a
 * subscriber; opened on the phone as
 *
 *     voxkeys://setup#vxsetup_<base64url JSON>
 *
 * or pasted as the bare `vxsetup_…` code. The payload sits in the fragment
 * (after `#`), so it is never sent to any web server, and the app shows what
 * the link would change and asks before applying any of it: a link from
 * someone else could otherwise point the keyboard at their agent.
 *
 * | JSON key | Meaning |
 * |---|---|
 * | `v` | Format version, `1` |
 * | `agent` | `{url, token, name?}`: the hosted agent. Optional |
 * | `server` | `{url, key?, fingerprint?}`: a VoxCtrl server for dictation and speech, or its pairing code (`vxpair_…`, with an address). Optional |
 * | `trust_test_attestation` | Turn on "Trust test attestation", for a test service. Optional, default false |
 * | `label` | What the link is for, shown when asking ("VoxCtrl cloud preview"). Optional |
 *
 * At least one of `agent` and `server` is present. Unknown keys are ignored,
 * so a later version can add some.
 */
data class SetupLink(
    val agent: Agent?,
    val server: Server?,
    val trustTestAttestation: Boolean,
    val label: String?,
) {
    data class Agent(val url: String, val token: String, val name: String?) {
        override fun toString() = "Agent(url=$url, name=$name)" // never the token
    }

    /** A VoxCtrl server: its address as the settings keep it, its API key, and its certificate pin. */
    data class Server(val url: String, val key: String?, val fingerprint: String?) {
        override fun toString() = "Server(url=$url, pinned=${fingerprint != null})" // never the key
    }

    /** The agent's address as the settings keep it (`https://…/v1`). */
    val agentEndpoint: String? get() = agent?.let { Endpoint.normalizeHosted(it.url) }

    /** The server's address as the settings keep it. */
    val serverEndpoint: String? get() = server?.url

    companion object {
        const val SCHEME = "voxkeys"
        const val PREFIX = "vxsetup_"
        const val VERSION = 1
        private const val MAX_CODE_CHARS = 8 * 1024
        private const val MAX_TOKEN_CHARS = 4 * 1024
        private const val MAX_NAME_CHARS = 40

        private const val DAMAGED =
            "The setup link is incomplete or damaged. Ask for it again, or copy the whole link."

        /** A link, or a code, that this class would try to read. */
        fun looksLikeOne(text: String): Boolean {
            val t = text.trim()
            return t.startsWith(PREFIX) || t.startsWith("$SCHEME:", ignoreCase = true) || t.contains("#$PREFIX")
        }

        /**
         * Reads `voxkeys://setup#vxsetup_…`, any other link whose fragment is
         * `vxsetup_…`, or the bare code.
         */
        fun parse(text: String): SetupLink {
            val t = text.trim()
            val code = when {
                t.startsWith(PREFIX) -> t
                t.contains('#') -> t.substringAfter('#')
                else -> throw SetupException("That is not a VoxCtrl Keys setup link.")
            }
            if (!code.startsWith(PREFIX)) throw SetupException("That is not a VoxCtrl Keys setup link.")
            if (code.length > MAX_CODE_CHARS) throw SetupException(DAMAGED)
            val json = try {
                String(Base64.getUrlDecoder().decode(code.removePrefix(PREFIX).trim().trimEnd('=')), Charsets.UTF_8)
            } catch (_: IllegalArgumentException) {
                throw SetupException(DAMAGED)
            }
            val fields = Json.parseObject(json) ?: throw SetupException(DAMAGED)
            val version = (fields["v"] as? Double)?.toInt() ?: throw SetupException(DAMAGED)
            if (version > VERSION) {
                throw SetupException("This setup link is for a newer VoxCtrl Keys. Update the app, then open the link again.")
            }
            val agent = (fields["agent"] as? Map<*, *>)?.let(::agentOf)
            val server = when (val s = fields["server"]) {
                null -> null
                is String -> serverOfPairing(s)
                is Map<*, *> -> serverOf(s)
                else -> throw SetupException(DAMAGED)
            }
            if (agent == null && server == null) throw SetupException("This setup link has nothing to set up.")
            return SetupLink(
                agent = agent,
                server = server,
                trustTestAttestation = fields["trust_test_attestation"] == true,
                label = (fields["label"] as? String)?.trim()?.take(80)?.takeIf { it.isNotEmpty() },
            )
        }

        private fun agentOf(fields: Map<*, *>): Agent {
            val url = (fields["url"] as? String)?.trim().orEmpty()
            val token = (fields["token"] as? String)?.trim().orEmpty()
            val name = (fields["name"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            val check = HostedCheck.ofInput(url, token)
            if (check != null) throw SetupException("The agent in this setup link can't be used: ${check.message}")
            if (token.length > MAX_TOKEN_CHARS) throw SetupException(DAMAGED)
            // A key sent in the clear over the internet is not something a link may set up.
            if (Endpoint.sendsInTheClear(Endpoint.normalizeHosted(url))) {
                throw SetupException("The agent in this setup link is not reached over https://, so it was not set up.")
            }
            if (name != null && (name.length > MAX_NAME_CHARS || name.any { it.isISOControl() })) {
                throw SetupException(DAMAGED)
            }
            return Agent(url, token, name)
        }

        private fun serverOfPairing(pairing: String): Server {
            val code = try {
                PairingCode.decode(pairing)
            } catch (e: PairingException) {
                throw SetupException("The VoxCtrl server in this setup link can't be used: ${e.message}")
            }
            if (code.host.isNullOrBlank()) {
                throw SetupException("The VoxCtrl server in this setup link has no address. Ask for a new link.")
            }
            return checked(Server(code.endpoint(""), code.apiKey, code.fingerprint))
        }

        private fun serverOf(fields: Map<*, *>): Server {
            val fingerprint = (fields["fingerprint"] as? String)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            val typed = (fields["url"] as? String)?.trim().orEmpty()
            if (typed.isEmpty()) {
                throw SetupException("The VoxCtrl server in this setup link has no address. Ask for a new link.")
            }
            val key = (fields["key"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            return checked(Server(Endpoint.normalize(typed, encrypted = fingerprint != null), key, fingerprint))
        }

        private fun checked(server: Server): Server {
            val bad = "The VoxCtrl server in this setup link can't be used"
            if (!server.url.startsWith("http://", ignoreCase = true) && !Endpoint.isHttps(server.url)) {
                throw SetupException("$bad: its address is not a web address.")
            }
            if (server.fingerprint != null) {
                if (!FINGERPRINT.matches(server.fingerprint)) throw SetupException(DAMAGED)
                if (!Endpoint.isHttps(server.url)) throw SetupException("$bad: a pinned certificate needs an https:// address.")
            }
            val key = server.key
            if (key != null && (key.length > MAX_TOKEN_CHARS || key.any { it.isWhitespace() || it.isISOControl() })) {
                throw SetupException(DAMAGED)
            }
            if (key != null && Endpoint.sendsInTheClear(server.url)) {
                throw SetupException("$bad: it is not reached over https://, so its key would cross the internet in the clear.")
            }
            return server
        }

        private val FINGERPRINT = Regex("^[0-9a-f]{64}$")

        /** The code for [link], as the dashboard writes it; for tests and for documenting the format. */
        fun encode(link: SetupLink): String {
            val parts = mutableListOf("\"v\":$VERSION")
            link.agent?.let { a ->
                val name = a.name?.let { ",\"name\":${Json.quote(it)}" } ?: ""
                parts.add("\"agent\":{\"url\":${Json.quote(a.url)},\"token\":${Json.quote(a.token)}$name}")
            }
            link.server?.let { s ->
                val p = mutableListOf("\"url\":${Json.quote(s.url)}")
                s.key?.let { p.add("\"key\":${Json.quote(it)}") }
                s.fingerprint?.let { p.add("\"fingerprint\":${Json.quote(it)}") }
                parts.add("\"server\":{${p.joinToString(",")}}")
            }
            if (link.trustTestAttestation) parts.add("\"trust_test_attestation\":true")
            link.label?.let { parts.add("\"label\":${Json.quote(it)}") }
            val json = "{${parts.joinToString(",")}}"
            return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray(Charsets.UTF_8))
        }
    }
}

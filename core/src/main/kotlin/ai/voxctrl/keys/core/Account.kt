package ai.voxctrl.keys.core

import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/**
 * A VoxCtrl account (docs/protocol.md, "Accounts"): what the account server
 * says about who is signed in, and the hosted speech and agent it hands a
 * subscriber. The server is the hosted service's `voxops`, under `/account`
 * on the agent's public address; the API is the one the VoxCtrl desktop app
 * uses (its docs/account.md). All the multi-user logic stays on that server:
 * this is only its client.
 */
data class AccountInfo(
    val username: String,
    val name: String?,
    val email: String?,
    val plan: String?,
    /** `active` or `paused`. */
    val status: String,
    val subscriber: Boolean,
    /** The account's name for the agent; empty when none is set. */
    val agentName: String,
    /**
     * The voice replies are spoken in, on the phone: empty (the model's own),
     * a [Phonon] catalog voice name, or `custom:<id>` for one of the
     * account's own voices ([AccountVoices]). Shared with the desktop app.
     */
    val replyVoice: String = "",
    /** The account can make a voice from a recording. */
    val voiceCloning: Boolean = false,
) {
    val paused: Boolean get() = status == "paused"

    companion object {
        fun of(fields: Map<*, *>): AccountInfo = AccountInfo(
            username = (fields["username"] as? String).orEmpty(),
            name = (fields["name"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            email = (fields["email"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            plan = (fields["plan"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            status = (fields["status"] as? String) ?: "active",
            subscriber = fields["subscriber"] == true,
            agentName = (fields["agent_name"] as? String)?.trim().orEmpty(),
            replyVoice = (fields["reply_voice"] as? String)?.trim().orEmpty(),
            voiceCloning = fields["voice_cloning"] == true,
        )

        /** Kept on the phone between checks, so Settings can show who is signed in offline. */
        fun toJson(a: AccountInfo): String = listOf(
            "\"username\":${Json.quote(a.username)}",
            "\"name\":${a.name?.let(Json::quote) ?: "null"}",
            "\"email\":${a.email?.let(Json::quote) ?: "null"}",
            "\"plan\":${a.plan?.let(Json::quote) ?: "null"}",
            "\"status\":${Json.quote(a.status)}",
            "\"subscriber\":${a.subscriber}",
            "\"agent_name\":${Json.quote(a.agentName)}",
            "\"reply_voice\":${Json.quote(a.replyVoice)}",
            "\"voice_cloning\":${a.voiceCloning}",
        ).joinToString(",", "{", "}")

        fun fromJson(text: String): AccountInfo? = Json.parseObject(text)?.let(::of)
    }
}

/** What the account hands a subscriber's apps: either part may be missing. */
data class HostedCredentials(val agent: Agent?, val speech: Speech?) {
    data class Agent(val url: String, val token: String, val expiresAt: String?, val trustTestAttestation: Boolean) {
        override fun toString() = "Agent(url=$url, expiresAt=$expiresAt)" // never the token
    }

    data class Speech(val url: String, val key: String?, val fingerprint: String?) {
        override fun toString() = "Speech(url=$url, pinned=${fingerprint != null})" // never the key
    }

    /** The speech server's `/v1` address, as Settings → Where dictation runs keeps one. */
    val speechEndpoint: String? get() = speech?.let { Endpoint.normalize(it.url, encrypted = it.fingerprint != null) }

    /** The agent's `/v1` address, as Settings → Vox AI Agent keeps one. */
    val agentEndpoint: String? get() = agent?.let { Endpoint.normalizeHosted(it.url) }
}

/** `POST /account/v1/login` and `GET /account/v1/me`. */
data class AccountReply(
    /** Only from login. */
    val sessionToken: String?,
    val account: AccountInfo,
    /** Null unless the account is a subscriber. */
    val hosted: HostedCredentials?,
    /** Why hosted speech is missing for now, in the server's words. */
    val speechError: String?,
) {
    override fun toString() = "AccountReply(account=$account, hosted=$hosted)" // never the token

    /** What hosted mode can use: only for a subscriber, and only with something in it. */
    val credentials: HostedCredentials?
        get() = hosted?.takeIf { account.subscriber && (it.agent != null || it.speech != null) }

    companion object {
        fun parse(body: String): AccountReply {
            val fields = Json.parseObject(body) ?: throw AccountException("The account server sent an answer this app can't read.")
            val account = fields["account"] as? Map<*, *>
                ?: throw AccountException("The account server sent an answer this app can't read.")
            val hosted = fields["hosted"] as? Map<*, *>
            val agent = (hosted?.get("agent") as? Map<*, *>)?.let { a ->
                val url = (a["url"] as? String)?.trim().orEmpty()
                val token = (a["token"] as? String)?.trim().orEmpty()
                if (url.isEmpty() || token.isEmpty()) {
                    null
                } else {
                    HostedCredentials.Agent(url, token, a["expires_at"] as? String, a["trust_test_attestation"] == true)
                }
            }
            val speech = (hosted?.get("speech") as? Map<*, *>)?.let { s ->
                val url = (s["url"] as? String)?.trim().orEmpty()
                if (url.isEmpty()) {
                    null
                } else {
                    HostedCredentials.Speech(
                        url,
                        (s["key"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
                        (s["fingerprint"] as? String)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
                    )
                }
            }
            return AccountReply(
                sessionToken = (fields["session_token"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
                account = AccountInfo.of(account),
                hosted = if (hosted == null) null else HostedCredentials(agent, speech),
                speechError = (hosted?.get("speech_error") as? String)?.trim()?.takeIf { it.isNotEmpty() },
            )
        }
    }
}

/** An account call that did not work; the message is for the user. [signedOut]: the session is over. */
class AccountException(message: String, val signedOut: Boolean = false) : Exception(message)

/**
 * The settings that signing in replaces: where dictation and speech go, and
 * which agent turns go to. A copy is kept before the account changes them,
 * and signing out puts the copy back.
 *
 * The agent's name is not here: it is the user's on every device, so a name
 * chosen while signed in stays after signing out.
 */
data class HostedSettings(
    val speechEndpoint: String,
    val speechKey: String?,
    val speechFingerprint: String?,
    val agentHosted: Boolean,
    val agentEndpoint: String,
    val agentKey: String?,
    val trustTestAttestation: Boolean,
) {
    override fun toString() = "HostedSettings(speech=$speechEndpoint, agentHosted=$agentHosted, agent=$agentEndpoint)"

    fun toJson(): String = listOf(
        "\"speech_endpoint\":${Json.quote(speechEndpoint)}",
        "\"speech_key\":${speechKey?.let(Json::quote) ?: "null"}",
        "\"speech_fingerprint\":${speechFingerprint?.let(Json::quote) ?: "null"}",
        "\"agent_hosted\":$agentHosted",
        "\"agent_endpoint\":${Json.quote(agentEndpoint)}",
        "\"agent_key\":${agentKey?.let(Json::quote) ?: "null"}",
        "\"trust_test_attestation\":$trustTestAttestation",
    ).joinToString(",", "{", "}")

    /** With the account's speech server. */
    fun withSpeech(s: HostedCredentials.Speech, endpoint: String) =
        copy(speechEndpoint = endpoint, speechKey = s.key, speechFingerprint = s.fingerprint)

    /** With the account's agent. */
    fun withAgent(a: HostedCredentials.Agent, endpoint: String) =
        copy(agentHosted = true, agentEndpoint = endpoint, agentKey = a.token, trustTestAttestation = a.trustTestAttestation)

    fun withSpeechOf(other: HostedSettings) =
        copy(speechEndpoint = other.speechEndpoint, speechKey = other.speechKey, speechFingerprint = other.speechFingerprint)

    fun withAgentOf(other: HostedSettings) = copy(
        agentHosted = other.agentHosted,
        agentEndpoint = other.agentEndpoint,
        agentKey = other.agentKey,
        trustTestAttestation = other.trustTestAttestation,
    )

    companion object {
        fun fromJson(text: String): HostedSettings? {
            val f = Json.parseObject(text) ?: return null
            return HostedSettings(
                speechEndpoint = f["speech_endpoint"] as? String ?: return null,
                speechKey = f["speech_key"] as? String,
                speechFingerprint = f["speech_fingerprint"] as? String,
                agentHosted = f["agent_hosted"] == true,
                agentEndpoint = f["agent_endpoint"] as? String ?: return null,
                agentKey = f["agent_key"] as? String,
                trustTestAttestation = f["trust_test_attestation"] == true,
            )
        }
    }
}

/**
 * How the settings follow the account: applied while it hands out
 * credentials, given back when it stops (signed out, access paused, no
 * longer a subscriber). The same rules as the desktop app's
 * `voxctrl-config/src/account.rs`, minus what the phone doesn't have.
 */
object HostedMode {
    /** What [reconcile] decided. */
    data class Result(
        val settings: HostedSettings,
        /** The user's own settings, kept while any part is the account's; null when none is. */
        val backup: HostedSettings?,
        val managesSpeech: Boolean,
        val managesAgent: Boolean,
        /** Hosted mode was on and has ended: the user's own settings are back. */
        val ended: Boolean,
    )

    /**
     * [current] settings, the [backup] taken when hosted mode began (null if
     * it hasn't), and what the account says now ([credentials], null when it
     * offers nothing). A part the account no longer offers gets the user's
     * own setting back, so a speech server that is down for a while doesn't
     * leave the phone pointed at it with no key.
     */
    fun reconcile(current: HostedSettings, backup: HostedSettings?, credentials: HostedCredentials?): Result {
        if (credentials == null) {
            return Result(backup ?: current, null, managesSpeech = false, managesAgent = false, ended = backup != null)
        }
        val own = backup ?: current
        var next = current
        next = credentials.speech?.let { next.withSpeech(it, credentials.speechEndpoint!!) } ?: next.withSpeechOf(own)
        next = credentials.agent?.let { next.withAgent(it, credentials.agentEndpoint!!) } ?: next.withAgentOf(own)
        return Result(next, own, credentials.speech != null, credentials.agent != null, ended = false)
    }
}

/** Rules for the account server's address, a password and the agent's name. */
object AccountRules {
    /** The agent token is renewed this often while the keyboard is used (as the desktop app does). */
    const val RENEW_EVERY_MS = 6L * 60 * 60 * 1000

    /**
     * ...and sooner when it is this close to running out. The service's tokens last a day,
     * so a fresh one is not due again until it is 6 hours old.
     */
    const val RENEW_BEFORE_EXPIRY_MS = 18L * 60 * 60 * 1000

    const val MIN_PASSWORD = 10
    const val MAX_AGENT_NAME = 40

    private val LOCAL_HTTP = listOf("http://127.0.0.1", "http://localhost", "http://[::1]", "http://10.0.2.2")

    /**
     * The account server's address, `scheme://host[:port]`, from what was
     * typed (no scheme means https). A password only goes over HTTPS, or
     * plain HTTP to this device or the emulator's host, for development.
     */
    fun server(typed: String): String {
        val t = typed.trim()
        if (t.isEmpty()) throw AccountException("Enter the account server's address, like vox.example.com.")
        val withScheme = if (t.contains("://")) t else "https://$t"
        val origin = origin(withScheme)
            ?: throw AccountException("That is not a web address. Enter it like vox.example.com.")
        val local = LOCAL_HTTP.any { origin == it || origin.startsWith("$it:") }
        if (!origin.startsWith("https://") && !local) {
            throw AccountException("The account server's address must start with https://, so your password is sent encrypted.")
        }
        return origin
    }

    /** `scheme://host[:port]` of a URL, or null when it has none. */
    fun origin(url: String): String? {
        val (scheme, rest) = url.trim().split("://", limit = 2).takeIf { it.size == 2 } ?: return null
        val host = rest.split('/', '?', '#').first()
        val s = scheme.lowercase()
        if (host.isEmpty() || (s != "http" && s != "https")) return null
        return "$s://$host"
    }

    /** The VoxCtrl service's account server (Vox Services, attested, HTTPS ending inside the TD). */
    const val VOX_SERVICE = "https://cloud.voxctrl.com"

    /**
     * Where to look for the account server before one is typed: the hosted
     * agent's address when one is set up, else the VoxCtrl service's.
     */
    fun defaultServer(agentHosted: Boolean, agentEndpoint: String): String =
        if (agentHosted && agentEndpoint.isNotBlank()) origin(agentEndpoint) ?: VOX_SERVICE else VOX_SERVICE

    /** The agent's name as the account takes it, or why not. */
    fun agentName(typed: String): String {
        val name = typed.trim()
        if (name.isEmpty() || name.length > MAX_AGENT_NAME || name.any { it.isISOControl() }) {
            throw AccountException("The agent's name must be 1 to $MAX_AGENT_NAME characters.")
        }
        return name
    }

    /**
     * Whether the AI agent may be used. Your own agent (the one behind your
     * VoxCtrl server, or a hosted agent address you entered) needs no
     * account. Only Vox AI, the agent the account hands out
     * ([managesAgent]: signed in and the account set up the agent), is for
     * subscribers: then it is usable only while the account is one and isn't
     * paused. Otherwise everything under Settings → Vox AI Agent is off, and
     * no turn reaches the agent (docs/agent.md, "Who can use the agent").
     * [info] is what the account server last said.
     */
    fun agentUnlocked(signedIn: Boolean, info: AccountInfo?, managesAgent: Boolean): Boolean =
        !(signedIn && managesAgent) || (info != null && info.subscriber && !info.paused)

    /**
     * Whether a turn the agent refused ([failure]) should wait for fresh credentials and be
     * sent once more: only for the account's own agent ([managesAgent]), and only when the
     * agent had not taken the turn yet ([started]), so nothing runs twice.
     */
    fun renewOnRefusal(failure: Failure?, managesAgent: Boolean, started: Boolean): Boolean =
        failure == Failure.UNAUTHORIZED && managesAgent && !started

    /** Whether to ask the account for fresh credentials now. */
    fun renewalDue(lastRenewedMs: Long, nowMs: Long, agentExpiresAt: String?): Boolean {
        if (nowMs - lastRenewedMs >= RENEW_EVERY_MS || nowMs < lastRenewedMs) return true
        val expires = agentExpiresAt?.let {
            try {
                OffsetDateTime.parse(it).toInstant().toEpochMilli()
            } catch (_: DateTimeParseException) {
                null
            }
        } ?: return false
        return expires - nowMs <= RENEW_BEFORE_EXPIRY_MS
    }
}

package ai.voxctrl.keys.core

import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

/**
 * How [SealedSession] reaches the service: plain HTTP posts under its `/v2`
 * routes. [ServerClient] is the only implementation, so every connection
 * still goes through it.
 */
interface SealedHttp {
    /**
     * Posts [json] to [path] (`/v2/...`, under the service's address). When
     * the answer is a successful `text/event-stream`, each event's `data`
     * goes to [onData] until it answers false, and the reply's body is empty.
     */
    fun post(path: String, json: String, onData: ((String) -> Boolean)? = null): Reply

    /** Intel's collateral to check a TDX [quote] ([Tdx]); fetched from Intel's PCS by [ServerClient]. */
    fun tdxCollateral(quote: ByteArray): Tdx.Collateral =
        throw SealedException("This connection cannot check hardware attestation.")

    /** The signed list of approved builds ([Approvals]), from GitHub by [ServerClient]; null without an answer. */
    fun approvedBuilds(): String? = null

    class Reply(val status: Int, val contentType: String?, val body: String) {
        val isStream: Boolean get() = status == 200 && contentType?.startsWith("text/event-stream") == true
    }
}

/** The service has no `/v2/session` route. */
class NoSealedSessions : SealedException("This service does not offer encrypted sessions.")

/** A `/v1` answer that came back inside the sealed session. */
class InnerResponse(val status: Int, val body: String)

/**
 * An end-to-end encrypted session with a hosted agent's attested enclave
 * (voxagent M6, docs/protocol.md "Sealed transport"): the same `/v1`
 * requests, each sealed for the enclave and sent as `POST /v2/sealed`, so
 * the network, TLS terminators and load balancers in front of the service
 * see only ciphertext.
 *
 * The handshake (`POST /v2/session`, then `/v2/session/{sid}/open`) checks
 * the enclave's quote, then seals the user's key to the enclave's X-Wing
 * public key. No content keys are released: this phone has none yet.
 *
 * The session is kept between turns and opened again when the service has
 * forgotten it (`session_unknown`), after its idle timeout, or when it
 * reaches its maximum age.
 *
 * Quotes: a production service sends an Intel TDX quote, checked in full
 * before the key is sent ([Tdx]: Intel's signatures with collateral from
 * Intel's PCS, an up-to-date platform, an image on the list published with
 * this app or approved since ([Approvals]) and, on dstack, its compose hash). [attested] is then true.
 * The development `test` quote proves the session is bound to the enclave key
 * the service sent, not what hardware runs it: anyone between the phone and
 * the service could make one. So it is refused unless the user turned on
 * "Trust a test server" ([trustTestQuote], off by default, as in the
 * desktop app). The service's own dev/prod claim is not trusted for this,
 * since whoever made the quote could make that too.
 */
class SealedSession(
    private val accessToken: String,
    /** A measurement to insist on, when the user pinned one; null takes any. */
    private val measurement: String? = null,
    /** The user's "Trust a test server": accept the development quote. Off by default. */
    private val trustTestQuote: Boolean = false,
    /** How TDX quotes are judged: the published images, an up-to-date platform. */
    private val tdxPolicy: Tdx.Policy = Tdx.Policy(),
    /** The signed approvals to trust beside them; null trusts only the published images. */
    private val approvals: Approvals? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    /** Whether this service's `/v1` requests go sealed; settled by the first capabilities check. */
    enum class Mode { UNKNOWN, PLAIN, SEALED }

    @Volatile
    var mode: Mode = Mode.UNKNOWN

    /** The kind of quote the open session was proved with (`test` for now); null before a handshake. */
    @Volatile
    var quoteType: String? = null
        private set

    /**
     * This phone's device key, when the app has one: the session then holds
     * the account's data keys ([ensureKeys]). Null opens sessions without
     * keys, as before 0.38.0.
     */
    @Volatile
    var device: DeviceKey? = null

    /** The data keys released to the enclave at each handshake; found by [ensureKeys]. */
    @Volatile
    var keys: List<Pair<Int, ByteArray>> = emptyList()
        private set

    /** The account the open session is for (from the enclave's answer); null before a handshake. */
    @Volatile
    var userId: java.util.UUID? = null
        private set

    /** True only when the open session was proved with a hardware (TDX) quote this app checked. */
    val attested: Boolean get() = quoteType == TDX_QUOTE

    private class Channel(val sid: String, val c2s: ByteArray, val s2c: ByteArray) {
        var idleMs = IDLE_DEFAULT_MS
        var expiresAt = Long.MAX_VALUE

        val next = AtomicLong(0)
        val window = ReplayWindow()

        @Volatile
        var lastUsed = 0L
    }

    private var channel: Channel? = null

    /** The open session's id, or null; for tests and diagnostics. */
    val sessionId: String? @Synchronized get() = channel?.sid

    /** Sends one `/v1` request through the session. */
    fun request(
        http: SealedHttp,
        method: String,
        path: String,
        headers: List<Pair<String, String>> = emptyList(),
        body: String = "",
    ): InnerResponse {
        val (ch, reply) = send(http, innerRequest(method, path, headers, body), null)
        return innerFrom(ch, reply)
    }

    /**
     * A `/v1` event stream through the session: each event's `data` goes to
     * [onData] until it answers false or the stream ends. Returns null after
     * a stream, or the answer when the service did not start one (an error).
     */
    fun events(
        http: SealedHttp,
        path: String,
        headers: List<Pair<String, String>> = emptyList(),
        onData: (String) -> Boolean,
    ): InnerResponse? {
        val inner = innerRequest("GET", path, headers, "")
        val (ch, reply) = send(http, inner) { ch, data -> onData(openEvent(ch, data)) }
        if (reply.isStream) return null
        return innerFrom(ch, reply)
    }

    /** One `/v1` call through this session, for [AccountKeys]. */
    fun api(http: SealedHttp) = AccountKeys.Api { method, path, body ->
        val headers = if (body.isEmpty()) emptyList() else listOf("content-type" to "application/json")
        request(http, method, path, headers, body)
    }

    /** The account id, opening a session first if none is open. */
    fun account(http: SealedHttp): java.util.UUID {
        userId?.let { return it }
        synchronized(this) { channel(http) }
        return userId ?: throw SealedException("The agent did not say which account the session is for.")
    }

    /**
     * With a [device] key and no data keys yet: finds them ([AccountKeys.find],
     * which may throw [NeedsApproval]) and starts a new session that holds
     * them. Does nothing otherwise.
     */
    fun ensureKeys(http: SealedHttp) {
        val d = device ?: return
        if (keys.isNotEmpty()) return
        val found = AccountKeys.find(api(http), d) { account(http) }
        synchronized(this) {
            keys = found
            close()
        }
    }

    /** After this phone was given the data key (recovery code): look again at the next request. */
    @Synchronized
    fun forgetKeys() {
        keys.forEach { it.second.fill(0) }
        keys = emptyList()
        close()
    }

    /** Forgets the session; the next request opens a new one. */
    @Synchronized
    fun close() {
        channel?.let { it.c2s.fill(0); it.s2c.fill(0) }
        channel = null
        quoteType = null
        userId = null
    }

    private fun openEvent(ch: Channel, data: String): String {
        val fields = Json.parseObject(data) ?: throw SealedException("The agent sent an event that is not sealed.")
        val n = (fields["n"] as? Double)?.toLong() ?: throw SealedException("The agent sent an event that is not sealed.")
        val ct = fields["ct"] as? String ?: throw SealedException("The agent sent an event that is not sealed.")
        val plain = Json.parseObject(openFrom(ch, n, ct)) ?: throw SealedException("A sealed event could not be read.")
        return plain["data"] as? String ?: ""
    }

    private fun send(
        http: SealedHttp,
        inner: String,
        onData: ((Channel, String) -> Boolean)?,
    ): Pair<Channel, SealedHttp.Reply> {
        var ch = channel(http)
        var reply = post(http, ch, inner, onData)
        if (reply.status == 401 && errorType(reply.body) == "session_unknown") {
            // The service restarted or forgot us: one new session, one retry.
            synchronized(this) { if (channel === ch) close() }
            ch = channel(http)
            reply = post(http, ch, inner, onData)
            if (reply.status == 401 && errorType(reply.body) == "session_unknown") {
                throw ServerException(
                    Failure.SERVER_ERROR,
                    "The agent lost the encrypted session twice in a row. Try again in a moment.",
                )
            }
        }
        if (reply.status !in 200..299) throw outerError(reply)
        return ch to reply
    }

    private fun post(
        http: SealedHttp,
        ch: Channel,
        inner: String,
        onData: ((Channel, String) -> Boolean)?,
    ): SealedHttp.Reply {
        val n = ch.next.getAndIncrement()
        val ct = VoxagentCrypto.seal(ch.c2s, VoxagentCrypto.Direction.CLIENT_TO_SERVER, ch.sid, n, inner.toByteArray(Charsets.UTF_8))
        val frame = "{\"sid\":${Json.quote(ch.sid)},\"n\":$n,\"ct\":${Json.quote(b64(ct))}}"
        ch.lastUsed = clock()
        return http.post("/v2/sealed", frame, onData?.let { f -> { data: String -> f(ch, data) } })
    }

    private fun innerFrom(ch: Channel, reply: SealedHttp.Reply): InnerResponse {
        val fields = Json.parseObject(reply.body) ?: throw SealedException("The agent's sealed answer could not be read.")
        if (fields["sid"] != ch.sid) throw SealedException("The agent answered for another session.")
        val n = (fields["n"] as? Double)?.toLong() ?: throw SealedException("The agent's sealed answer could not be read.")
        val ct = fields["ct"] as? String ?: throw SealedException("The agent's sealed answer could not be read.")
        val inner = Json.parseObject(openFrom(ch, n, ct)) ?: throw SealedException("The agent's sealed answer could not be read.")
        val status = (inner["status"] as? Double)?.toInt() ?: throw SealedException("The agent's sealed answer could not be read.")
        return InnerResponse(status, inner["body"] as? String ?: "")
    }

    private fun openFrom(ch: Channel, n: Long, ct: String): String {
        if (!ch.window.check(n)) throw SealedException("The agent repeated a sealed message.")
        val bytes = try {
            Base64.getDecoder().decode(ct)
        } catch (e: IllegalArgumentException) {
            throw SealedException("The agent's sealed answer could not be read.")
        }
        val plain = VoxagentCrypto.open(ch.s2c, VoxagentCrypto.Direction.SERVER_TO_CLIENT, ch.sid, n, bytes)
        ch.window.accept(n)
        return String(plain, Charsets.UTF_8)
    }

    /** The open session, or a new one when there is none or it has idled out or aged out. */
    @Synchronized
    private fun channel(http: SealedHttp): Channel {
        val now = clock()
        channel?.let { ch ->
            if (now - ch.lastUsed < ch.idleMs - IDLE_MARGIN_MS && now < ch.expiresAt - IDLE_MARGIN_MS) return ch
            close()
        }
        return handshake(http).also { channel = it }
    }

    private fun handshake(http: SealedHttp): Channel {
        val nonce = ByteArray(32).also { random.nextBytes(it) }
        val started = http.post("/v2/session", "{\"nonce\":${Json.quote(b64(nonce))}}")
        if (started.status == 404) throw NoSealedSessions()
        if (started.status !in 200..299) throw outerError(started)
        val start = Json.parseObject(started.body) ?: throw SealedException("The agent's handshake could not be read.")
        val sid = start["sid"] as? String ?: throw SealedException("The agent's handshake could not be read.")
        val pk = decode(start["enclave_public_key"] as? String)
        val buildId = start["build_id"] as? String ?: ""
        val quote = start["quote"] as? Map<*, *> ?: throw SealedException("The agent sent no attestation quote.")
        val quoteKind = quote["type"] as? String ?: ""
        val rd = VoxagentCrypto.reportData(nonce, pk, buildId)
        checkQuote(http, quoteKind, decode(quote["quote"] as? String), quote["event_log"] as? String, start["measurement"] as? String ?: "", rd)

        val info = VoxagentCrypto.sessionInfo(sid, nonce, rd)
        val sessionOpen = VoxagentCrypto.sessionOpenJson(accessToken, keys)
        val open = try {
            VoxagentCrypto.clientOpen(pk, info, sessionOpen)
        } finally {
            sessionOpen.fill(0)
        }
        val opened = http.post("/v2/session/${pathPart(sid)}/open", "{\"msg\":${Json.quote(b64(open.message))}}")
        if (opened.status !in 200..299) throw outerError(opened)
        val ch = Channel(sid, open.c2s, open.s2c)
        val frame = innerFrame(ch, opened.body)
        val status = Json.parseObject(frame) ?: throw SealedException("The agent's handshake could not be read.")
        if (status["status"] != "open") throw SealedException("The agent did not open the session.")
        val now = clock()
        val idle = (status["idle_timeout_s"] as? Double)?.toLong()?.times(1000) ?: IDLE_DEFAULT_MS
        val maxAge = (status["max_age_s"] as? Double)?.toLong()?.times(1000)
        quoteType = quoteKind
        userId = (status["user_id"] as? String)?.let { runCatching { java.util.UUID.fromString(it) }.getOrNull() }
        // The reply that opened the session was the server's first frame, so
        // its counter is already in [Channel.window].
        ch.idleMs = idle
        if (maxAge != null) ch.expiresAt = now + maxAge
        ch.lastUsed = now
        return ch
    }

    private fun innerFrame(ch: Channel, body: String): String {
        val fields = Json.parseObject(body) ?: throw SealedException("The agent's handshake could not be read.")
        if (fields["sid"] != ch.sid) throw SealedException("The agent answered for another session.")
        val n = (fields["n"] as? Double)?.toLong() ?: throw SealedException("The agent's handshake could not be read.")
        return openFrom(ch, n, fields["ct"] as? String ?: "")
    }

    /**
     * The quote must bind this session: report data = SHA-256(our nonce ‖
     * the enclave key ‖ build id). A TDX quote is checked in full ([Tdx]):
     * Intel's signatures, an up-to-date platform, a published image and, on
     * dstack, its compose hash through the event log. The development `test`
     * quote only when the user trusts it.
     */
    private fun checkQuote(
        http: SealedHttp,
        kind: String,
        raw: ByteArray,
        eventLog: String?,
        gotMeasurement: String,
        reportData: ByteArray,
    ) {
        if (kind == TDX_QUOTE) {
            try {
                val collateral = http.tdxCollateral(raw)
                val now = clock() / 1000
                if (approvals == null) {
                    Tdx.check(tdxPolicy, raw, eventLog, reportData, collateral, now)
                } else {
                    Tdx.check(tdxPolicy, approvals, http::approvedBuilds, raw, eventLog, reportData, collateral, now)
                }
            } catch (e: TdxException) {
                throw ServerException(
                    Failure.INCOMPATIBLE,
                    "This agent's hardware attestation did not check out: ${e.message}. Nothing was sent. " +
                        "If the service was just updated, try again in a few minutes, then update VoxCtrl Keys.",
                )
            }
            return
        }
        if (kind != TEST_QUOTE) {
            throw ServerException(
                Failure.INCOMPATIBLE,
                "This agent proves what it runs with a kind of attestation ($kind) that this version of " +
                    "VoxCtrl Keys cannot check. Update VoxCtrl Keys.",
            )
        }
        if (!trustTestQuote) throw ServerException(Failure.INCOMPATIBLE, TEST_QUOTE_UNTRUSTED)
        val want = TEST_QUOTE_PREFIX + reportData + ByteArray(32)
        if (!java.security.MessageDigest.isEqual(raw, want)) {
            throw SealedException("The agent's attestation does not match this session.")
        }
        if (measurement != null && measurement != gotMeasurement) {
            throw SealedException("The agent is not running the expected build.")
        }
    }

    private fun innerRequest(method: String, path: String, headers: List<Pair<String, String>>, body: String): String {
        require(path.startsWith("/v1/"))
        val h = headers.joinToString(",") { (k, v) -> "[${Json.quote(k.lowercase())},${Json.quote(v)}]" }
        return "{\"method\":${Json.quote(method)},\"path\":${Json.quote(path)},\"headers\":[$h],\"body\":${Json.quote(body)}}"
    }

    private fun errorType(body: String): String? =
        ((Json.parseObject(body)?.get("error") as? Map<*, *>)?.get("type") as? String)

    /** An answer from the `/v2` routes themselves (not the sealed request inside). */
    private fun outerError(reply: SealedHttp.Reply): ServerException {
        val message = (Json.parseObject(reply.body)?.get("error") as? Map<*, *>)?.get("message") as? String
        return when (reply.status) {
            401, 403 -> ServerException(Failure.UNAUTHORIZED, message ?: "The key was not accepted.")
            429, 503 -> ServerException(Failure.BUSY, message ?: "The agent is busy. Try again in a moment.")
            else -> ServerException(
                Failure.SERVER_ERROR,
                message ?: "The agent's encrypted session failed (HTTP ${reply.status}).",
            )
        }
    }

    private fun decode(value: String?): ByteArray =
        try {
            Base64.getDecoder().decode(value ?: throw SealedException("The agent's handshake is missing a field."))
        } catch (e: IllegalArgumentException) {
            throw SealedException("The agent's handshake could not be read.")
        }

    private fun pathPart(sid: String): String {
        if (sid.isEmpty() || sid.length > 128 || !sid.all { it.isLetterOrDigit() || it in "-_." }) {
            throw SealedException("The agent sent a session id that cannot be used.")
        }
        return sid
    }

    private fun b64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

    companion object {
        const val TEST_QUOTE = "test"
        const val TDX_QUOTE = "tdx"
        const val TEST_QUOTE_UNTRUSTED =
            "This service proves itself only with a test attestation, which anyone between your phone and it " +
                "could fake. Nothing was sent. To use it anyway, turn on Trust a test server, under Connection."
        private val TEST_QUOTE_PREFIX = "VOXAGENT-TEST-QUOTE-V1".toByteArray()
        private const val IDLE_DEFAULT_MS = 15 * 60 * 1000L

        /** A session this close to timing out is replaced rather than risked. */
        private const val IDLE_MARGIN_MS = 30 * 1000L
    }
}

/**
 * The encrypted session with the hosted agent, kept for as long as the app's
 * process lives so each turn does not pay for a new handshake. Changing the
 * service's address or key starts a new one. Never written to storage.
 */
class SealedSessions {
    private var service: String? = null
    private var session: SealedSession? = null

    @Synchronized
    fun forService(
        endpoint: String,
        accessToken: String?,
        trustTestQuote: Boolean = false,
        device: DeviceKey? = null,
        approvals: Approvals? = null,
    ): SealedSession {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest((accessToken ?: "").toByteArray())
        val id = endpoint + "\n" + digest.joinToString("") { "%02x".format(it) } + "\n" + trustTestQuote +
            "\n" + device?.holder
        session?.takeIf { service == id }?.let { return it }
        session?.forgetKeys()
        service = id
        return SealedSession(accessToken ?: "", trustTestQuote = trustTestQuote, approvals = approvals).also {
            it.device = device
            session = it
        }
    }
}

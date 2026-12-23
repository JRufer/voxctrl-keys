package ai.voxctrl.keys.core

import ai.voxctrl.keys.core.VoxagentCrypto.Direction
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Base64
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong

/**
 * A hosted agent through its encrypted session, against a stand-in enclave
 * that does what voxagent's `/v2` routes do (`crates/voxagent-api/src/sealed.rs`
 * in JRufer/voxctrl-cloud, M6): the handshake with a test quote, sealed
 * requests and sealed event streams. The stand-in opens what the keyboard
 * seals with the enclave's private key, so a pass means the two ends agree.
 */
class SealedSessionTest {
    private val key = "dev-key"
    private var server: HttpServer? = null

    /** Every request as it crossed the network, for checking what an observer would see. */
    private val wire = Collections.synchronizedList(mutableListOf<String>())

    /** Every `/v1` request the enclave opened: method, path, body. */
    private val inner = Collections.synchronizedList(mutableListOf<Triple<String, String, String>>())

    @After
    fun stop() {
        server?.stop(0)
    }

    private class Live(val sid: String, val c2s: ByteArray, val s2c: ByteArray) {
        val next = AtomicLong(0)
        val window = ReplayWindow()
    }

    private inner class Enclave(
        val privacyMode: String = "dev",
        val plainV1: Boolean = false,
        val quoteType: String = "test",
        val bindQuote: Boolean = true,
        /** Forget the session this many times when a sealed request arrives, as a restarted replica would. */
        var forget: Int = 0,
        /** Send every event twice with the same counter. */
        val replayEvents: Boolean = false,
    ) {
        val hpke = VoxagentCrypto.hpke()
        val pair = hpke.deriveKeyPair(ByteArray(32) { 7 })
        val pk: ByteArray = hpke.serializePublicKey(pair.public)
        val pending = mutableMapOf<String, ByteArray>()
        val live = mutableMapOf<String, Live>()
        var handshakes = 0
        var sessions = 0

        fun caps(sealed: Boolean = true) =
            """{"platform":"voxagent","privacy_mode":"$privacyMode","features":{"run_submission":true,
               "run_events_sse":true,"run_stop":true,"run_approval":true,"local_actions":false,
               "sealed_transport":$sealed}}"""

        fun start(ex: HttpExchange) {
            val nonce = Base64.getDecoder().decode(Json.parseObject(ex.body())!!["nonce"] as String)
            val sid = "r0.s${++sessions}"
            val rd = VoxagentCrypto.reportData(nonce, pk, "build-1")
            pending[sid] = VoxagentCrypto.sessionInfo(sid, nonce, rd)
            val quote = "VOXAGENT-TEST-QUOTE-V1".toByteArray() + (if (bindQuote) rd else ByteArray(32)) + ByteArray(32)
            handshakes++
            ex.reply(
                200,
                """{"sid":"$sid","enclave_public_key":"${b64(pk)}","build_id":"build-1","measurement":"m1",
                   "quote":{"type":"$quoteType","quote":"${b64(quote)}"},"expires_in":30}""",
            )
        }

        fun open(ex: HttpExchange, sid: String) {
            val info = pending.remove(sid) ?: return ex.reply(401, UNKNOWN)
            val msg = Base64.getDecoder().decode(Json.parseObject(ex.body())!!["msg"] as String)
            val ctx = hpke.setupBaseR(msg.copyOfRange(0, VoxagentCrypto.ENC_LEN), pair, info)
            val open = Json.parseObject(String(ctx.open(ByteArray(0), msg.copyOfRange(VoxagentCrypto.ENC_LEN, msg.size))))!!
            if (open["access_token"] != key) return ex.reply(401, """{"error":{"message":"The key was not accepted.","type":"unauthorized"}}""")
            assertEquals(emptyList<Any>(), open["keys"])
            val l = Live(sid, ctx.export("voxagent/v1/c2s".toByteArray(), 32), ctx.export("voxagent/v1/s2c".toByteArray(), 32))
            live[sid] = l
            ex.reply(200, frame(l, """{"status":"open","user_id":"u1","idle_timeout_s":900,"max_age_s":86400}"""))
        }

        fun sealed(ex: HttpExchange) {
            val f = Json.parseObject(ex.body())!!
            val sid = f["sid"] as String
            if (forget > 0) {
                forget--
                live.remove(sid)
            }
            val l = live[sid] ?: return ex.reply(401, UNKNOWN)
            val n = (f["n"] as Double).toLong()
            if (!l.window.check(n)) return ex.reply(400, """{"error":{"message":"This sealed request was already used.","type":"invalid_request"}}""")
            val pt = VoxagentCrypto.open(l.c2s, Direction.CLIENT_TO_SERVER, sid, n, Base64.getDecoder().decode(f["ct"] as String))
            l.window.accept(n)
            val req = Json.parseObject(String(pt))!!
            val method = req["method"] as String
            val path = req["path"] as String
            val body = req["body"] as String
            inner.add(Triple(method, path, body))
            @Suppress("UNCHECKED_CAST")
            val headers = (req["headers"] as List<List<String>>).associate { it[0] to it[1] }
            if (method == "POST") assertEquals("application/json", headers["content-type"])
            if (path == "/v1/runs") assertTrue(headers["idempotency-key"]!!.startsWith("voxctrl-"))
            when {
                path == "/v1/capabilities" -> ex.reply(200, frame(l, innerJson(200, caps())))
                path == "/v1/runs" -> ex.reply(200, frame(l, innerJson(202, """{"run_id":"r_abc-1","status":"queued"}""")))
                path.endsWith("/events") -> {
                    val events = listOf(
                        """{"event":"run.started","seq":1,"run_id":"r_abc-1","dev_mode":true}""",
                        """{"event":"message.delta","seq":2,"delta":"Sealed "}""",
                        """{"event":"message.delta","seq":3,"delta":"hello."}""",
                        """{"event":"run.completed","seq":4,"output":"Sealed hello."}""",
                    )
                    val stream = StringBuilder()
                    for (e in events) {
                        val pn = l.next.getAndIncrement()
                        val plain = """{"event":"message","data":${Json.quote(e)}}"""
                        val ct = VoxagentCrypto.seal(l.s2c, Direction.SERVER_TO_CLIENT, sid, pn, plain.toByteArray())
                        val line = "data: {\"n\":$pn,\"ct\":\"${b64(ct)}\"}\n\n"
                        stream.append(line)
                        if (replayEvents) stream.append(line)
                    }
                    ex.reply(200, stream.toString(), "text/event-stream")
                }
                path == "/v1/me/usage" -> ex.reply(200, frame(l, innerJson(429, """{"error":{"message":"Your plan's turns are used up.","type":"rate_limited"}}""")))
                path.startsWith("/v1/tasks") || path.startsWith("/v1/conversations") || path.startsWith("/v1/me/") ->
                    ex.reply(200, frame(l, daily(method, path)))
                else -> ex.reply(200, frame(l, innerJson(200, """{"status":"completed","output":"From status."}""")))
            }
        }

        fun daily(method: String, path: String): String = when {
            method == "DELETE" && path.endsWith("gone") -> innerJson(404, """{"error":{"message":"Not found."}}""")
            method == "DELETE" -> innerJson(204, "")
            path.contains("full") -> innerJson(429, """{"error":{"message":"You have 500 to-dos."}}""")
            path.startsWith("/v1/tasks") -> innerJson(200, """{"tasks":[{"id":"t1","title":"Call mum","status":"open"}]}""")
            path == "/v1/conversations" -> innerJson(200, """{"conversations":[{"session_id":"s1","preview":"Hi"}]}""")
            path == "/v1/me/settings" -> innerJson(200, """{"message_retention_days":7,"max_message_retention_days":90}""")
            path == "/v1/me/words" && method == "PUT" -> innerJson(409, """{"error":{"message":"Changed on another device."}}""")
            path == "/v1/me/words" -> innerJson(200, """{"words":["Kenz"],"version":3,"max_words":500}""")
            else -> innerJson(200, """{"messages":[{"seq":1,"role":"user","content":"Hi"}],"before":null}""")
        }

        fun frame(l: Live, plaintext: String): String {
            val n = l.next.getAndIncrement()
            val ct = VoxagentCrypto.seal(l.s2c, Direction.SERVER_TO_CLIENT, l.sid, n, plaintext.toByteArray())
            return """{"sid":"${l.sid}","n":$n,"ct":"${b64(ct)}"}"""
        }

        fun innerJson(status: Int, body: String) =
            """{"status":$status,"headers":[["content-type","application/json"]],"body":${Json.quote(body)}}"""
    }

    private fun HttpExchange.body(): String = String(requestBody.readBytes()).also {
        wire.add("$requestMethod ${requestURI.path} auth=${requestHeaders.getFirst("Authorization")} $it")
    }

    private fun HttpExchange.reply(status: Int, body: String, type: String = "application/json") {
        val bytes = body.toByteArray()
        responseHeaders.add("Content-Type", type)
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private fun start(enclave: Enclave, accessToken: String = key, trust: Boolean = true): Pair<HostedAgent, SealedSession> {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/v1/capabilities") { ex ->
            ex.body()
            if (!enclave.plainV1) return@createContext ex.reply(404, "")
            ex.reply(200, enclave.caps())
        }
        http.createContext("/v2/session") { ex ->
            synchronized(enclave) {
                val path = ex.requestURI.path
                if (path == "/v2/session") enclave.start(ex) else enclave.open(ex, path.removePrefix("/v2/session/").removeSuffix("/open"))
            }
        }
        http.createContext("/v2/sealed") { ex -> synchronized(enclave) { enclave.sealed(ex) } }
        http.start()
        server = http
        val session = SealedSession(accessToken, trustTestQuote = trust)
        val config = ServerConfig("http://127.0.0.1:${http.address.port}/v1", accessToken, null)
        val agent = HostedAgent(
            ServerClient(config, readTimeoutMs = 5_000, sealed = session),
            HostedSessions(newId = { "voxctrl-session1" }),
            "Vox agent",
            pollIntervalMs = 10,
            pollLimit = 3,
        )
        return agent to session
    }

    private fun turn(agent: HostedAgent): AgentEvent.Done {
        val events = mutableListOf<AgentEvent>()
        return agent.turn("What is the secret plan?", false, TurnDelivery.Speak, emptySet(), null) { events.add(it); true }
    }

    @Test
    fun `a service that answers only through its enclave is used end to end`() {
        val enclave = Enclave()
        val (agent, session) = start(enclave)
        val status = agent.status()
        assertTrue(status.problem ?: "", status.available)
        assertTrue(status.hosted!!.sealed)
        assertFalse(status.hosted!!.attested)
        assertEquals("test", session.quoteType)

        val done = turn(agent)
        assertEquals("completed", done.status)
        assertEquals("Sealed hello.", done.text)
        assertEquals(1, enclave.handshakes)
        assertTrue(inner.any { it.first == "POST" && it.second == "/v1/runs" && it.third.contains("secret plan") })
        assertTrue(inner.any { it.second == "/v1/runs/r_abc-1/events" })
        // Nothing an observer of the network sees holds the key or the words.
        for (line in wire) {
            assertFalse(line, line.contains(key))
            assertFalse(line, line.contains("secret"))
            assertTrue(line, line.contains("auth=null"))
        }
    }

    @Test
    fun `to-dos and past conversations go through the enclave`() {
        val (agent, session) = start(Enclave())
        val http = server!!.address.port
        agent.status()
        val client = ServerClient(ServerConfig("http://127.0.0.1:$http/v1", key, null), readTimeoutMs = 5_000, sealed = session)
        inner.clear()
        assertEquals("Call mum", client.todos().single().title)
        client.saveTodo(null, Todo.body("Buy milk", "", null, null, editing = false, repeats = true))
        client.saveTodo("t1", Todo.body("Call dad", "", null, null, editing = true, repeats = true))
        client.finishTodo("t1")
        client.deleteTodo("t1")
        client.deleteTodo("gone")
        assertEquals("s1", client.conversations().single().id)
        assertEquals("Hi", client.conversationMessages("s1", before = 5).messages.single().text)
        client.deleteConversation("s1")
        assertEquals(Retention(7, 90), client.retention())
        client.setRetention(7)
        assertEquals(SyncedList(listOf("Kenz"), 3), client.words())
        assertNull(client.saveWords(listOf("Kenz", "Waylin"), 2))
        assertEquals(
            listOf(
                "GET /v1/tasks?status=open ",
                """POST /v1/tasks {"title":"Buy milk","notes":""}""",
                """PATCH /v1/tasks/t1 {"title":"Call dad","notes":"","repeat":null}""",
                """PATCH /v1/tasks/t1 {"status":"done"}""",
                "DELETE /v1/tasks/t1 ",
                "DELETE /v1/tasks/gone ",
                "GET /v1/conversations ",
                "GET /v1/conversations/s1/messages?before=5 ",
                "DELETE /v1/conversations/s1 ",
                "GET /v1/me/settings ",
                """PUT /v1/me/settings {"message_retention_days":7}""",
                "GET /v1/me/words ",
                """PUT /v1/me/words {"words":["Kenz","Waylin"],"expected_version":2}""",
            ),
            inner.map { (method, path, body) -> "$method $path $body" },
        )
        for (call in listOf({ client.deleteTodo("../me") }, { client.finishTodo("full") })) {
            try {
                call()
                fail()
            } catch (e: ServerException) {
                assertTrue(e.message!!, e.message == "That is not an id." || e.message!!.contains("500 to-dos"))
            }
        }
    }

    @Test
    fun `a service that offers a session alongside plain routes is still sealed`() {
        val enclave = Enclave(plainV1 = true)
        val (agent, _) = start(enclave)
        assertTrue(agent.status().hosted!!.sealed)
        assertEquals("completed", turn(agent).status)
        assertTrue(inner.any { it.second == "/v1/runs" })
    }

    @Test
    fun `a forgotten session is opened again and the request retried once`() {
        val enclave = Enclave()
        val (agent, session) = start(enclave)
        agent.status()
        val first = session.sessionId
        enclave.forget = 1
        assertEquals("Sealed hello.", turn(agent).text)
        assertEquals(2, enclave.handshakes)
        assertNotEquals(first, session.sessionId)
    }

    @Test
    fun `a session that keeps being forgotten is an error, not a loop`() {
        val enclave = Enclave()
        val (agent, _) = start(enclave)
        agent.status()
        enclave.forget = 5
        try {
            turn(agent)
            fail()
        } catch (e: ServerException) {
            assertEquals(Failure.SERVER_ERROR, e.failure)
            assertTrue(e.message!!.contains("lost the encrypted session"))
        }
        assertEquals(2, enclave.handshakes)
    }

    @Test
    fun `a hardware quote that does not check out is refused before the key is sent`() {
        val (agent, _) = start(Enclave(quoteType = "tdx"))
        val status = agent.status()
        assertFalse(status.available)
        assertTrue(status.problem!!.contains("hardware attestation did not check out"))
        assertTrue(inner.isEmpty())
        assertFalse(wire.any { it.contains("/open") })
        try {
            turn(agent)
            fail()
        } catch (e: ServerException) {
            assertEquals(Failure.INCOMPATIBLE, e.failure)
        }
    }

    @Test
    fun `an unknown kind of quote needs a newer app`() {
        val (agent, _) = start(Enclave(quoteType = "sev-snp"))
        assertTrue(agent.status().problem!!.contains("Update VoxCtrl Keys"))
        assertFalse(wire.any { it.contains("/open") })
    }

    @Test
    fun `a test quote is refused before the key is sent unless the user trusts it`() {
        val enclave = Enclave()
        val (agent, _) = start(enclave, trust = false)
        val status = agent.status()
        assertFalse(status.available)
        assertEquals(SealedSession.TEST_QUOTE_UNTRUSTED, status.problem)
        assertEquals(1, enclave.handshakes)
        assertFalse(wire.any { it.contains("/open") })
        assertTrue(inner.isEmpty())
        try {
            turn(agent)
            fail()
        } catch (e: ServerException) {
            assertEquals(SealedSession.TEST_QUOTE_UNTRUSTED, e.message)
        }
        assertFalse(wire.any { it.contains("/open") })
    }

    @Test
    fun `a quote that does not bind the session is refused before the key is sent`() {
        val (agent, _) = start(Enclave(bindQuote = false))
        try {
            agent.status()
            fail()
        } catch (e: ServerException) {
            assertEquals(Failure.SERVER_ERROR, e.failure)
            assertTrue(e.message!!.contains("attestation"))
        }
        assertFalse(wire.any { it.contains("/open") })
    }

    @Test
    fun `a production service with only a test quote is refused`() {
        val (agent, session) = start(Enclave(privacyMode = "prod"))
        try {
            agent.status()
            fail()
        } catch (e: ServerException) {
            assertTrue(e.message!!.contains("test attestation"))
        }
        assertEquals(null, session.sessionId)
    }

    @Test
    fun `a refused key says so`() {
        val (agent, _) = start(Enclave(), accessToken = "wrong")
        try {
            agent.status()
            fail()
        } catch (e: ServerException) {
            assertEquals(Failure.UNAUTHORIZED, e.failure)
            assertTrue(e.message!!.startsWith("Vox agent did not accept the key"))
        }
    }

    @Test
    fun `a repeated sealed event is refused`() {
        val (agent, _) = start(Enclave(replayEvents = true))
        agent.status()
        try {
            turn(agent)
            fail()
        } catch (e: ServerException) {
            assertTrue(e.message!!.contains("encrypted session"))
        }
    }

    @Test
    fun `an error inside the session reads like the same error outside it`() {
        val (agent, _) = start(Enclave())
        agent.status()
        try {
            agent.usage()
            fail()
        } catch (e: ServerException) {
            assertEquals(Failure.BUSY, e.failure)
            assertEquals("Your plan's turns are used up.", e.message)
        }
    }

    @Test
    fun `an http address for an https server says to use https`() {
        // What Caddy, nginx or Tailscale answer when plain HTTP reaches their TLS port.
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/") { it.reply(400, "Client sent an HTTP request to an HTTPS server.\n", "text/plain") }
        http.start()
        server = http
        val base = "http://127.0.0.1:${http.address.port}/v1"
        for (sealed in listOf(SealedSession(key, trustTestQuote = true), null)) {
            val agent = HostedAgent(ServerClient(ServerConfig(base, key, null), sealed = sealed), HostedSessions(), "Vox agent")
            try {
                agent.status()
                fail()
            } catch (e: ServerException) {
                assertEquals(Failure.WRONG_SCHEME, e.failure)
                assertEquals(ServerClient.WRONG_SCHEME_HELP, HostedCheck.ofFailure(e, base).message)
            }
        }
    }

    @Test
    fun `one session per service and key`() {
        val sessions = SealedSessions()
        val a = sessions.forService("https://a.example/v1", "k1")
        assertTrue(a === sessions.forService("https://a.example/v1", "k1"))
        assertFalse(a === sessions.forService("https://a.example/v1", "k2"))
        assertFalse(a === sessions.forService("https://b.example/v1", "k1"))
        val trusting = sessions.forService("https://a.example/v1", "k1", trustTestQuote = true)
        assertFalse(trusting === sessions.forService("https://a.example/v1", "k1"))
    }

    companion object {
        const val UNKNOWN = """{"error":{"message":"Start a new secure session.","type":"session_unknown"}}"""

        fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
    }
}

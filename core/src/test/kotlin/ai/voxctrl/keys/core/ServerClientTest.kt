package ai.voxctrl.keys.core

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * The client against a stand-in server that answers the way `voxctrl-server`
 * does (its `http.rs`, and the "API reference" in VoxCtrl's docs/server.md).
 * If the real server changes what it sends or expects, these are the
 * expectations to revisit; see docs/sync-with-voxctrl.md.
 */
class ServerClientTest {
    private val key = "vx_test_key"
    private var server: HttpServer? = null

    /** What the stand-in server saw of the last transcription request. */
    private var seenAuthorization: String? = null
    private var seenContentType: String? = null
    private var seenBody: ByteArray = ByteArray(0)
    private var seenPurpose: String? = null
    private var seenClient: String? = null

    /** The soul.md the stand-in server's hosted agent keeps; null is its default. */
    private var serverSoul: String? = null
    private var serverImport: String? = null

    /** The memory file the stand-in server's hosted agent keeps. */
    private var serverMemory: String = ""

    /** The stand-in server's hosted agent's skill, as last saved. */
    private var serverSkillMd = "---\nname: standup\ndescription: Morning summary\n---\nThree bullets.\n"
    private var serverSkillVersion = 1

    /** The stand-in server's copy of each client's voice sample, as `voxctrl-server` 0.9.25 keeps them. */
    private val samples = mutableMapOf<String, ByteArray>()

    @After
    fun stop() {
        server?.stop(0)
    }

    private fun HttpExchange.reply(status: Int, body: String) {
        val bytes = body.toByteArray()
        responseHeaders.add("Content-Type", "application/json")
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private fun HttpExchange.authorized(): Boolean {
        if (requestHeaders.getFirst("Authorization") == "Bearer $key") return true
        reply(
            401,
            """{"error":{"message":"The API key was not accepted. Check it against the api_key in the server's server.toml.","type":"authentication_error"}}""",
        )
        return false
    }

    private fun install(http: HttpServer, transcript: String = "Hello from the server.", isolation: Boolean = true) {
        http.createContext("/health") {
            it.reply(200, """{"status":"ok","version":"0.9.18","model":"parakeet/tdt-0.6b-v3","cleanup":false,"tts":true,"llm":false}""")
        }
        http.createContext("/v1/models") {
            if (it.authorized()) {
                it.reply(200, """{"object":"list","data":[{"id":"parakeet/tdt-0.6b-v3","object":"model","owned_by":"voxctrl"}]}""")
            }
        }
        http.createContext("/v1/audio/transcriptions") {
            seenAuthorization = it.requestHeaders.getFirst("Authorization")
            seenContentType = it.requestHeaders.getFirst("Content-Type")
            seenPurpose = it.requestHeaders.getFirst("X-VoxCtrl-Purpose")
            seenClient = it.requestHeaders.getFirst("X-VoxCtrl-Client")
            seenBody = it.requestBody.readBytes()
            if (it.authorized()) {
                if (String(seenBody, Charsets.ISO_8859_1).contains("RIFF")) {
                    it.reply(200, """{"text":" $transcript ","language":"en","duration":2.4}""")
                } else {
                    it.reply(400, """{"error":{"message":"The upload is not a WAV file.","type":"invalid_request_error"}}""")
                }
            }
        }
        if (isolation) {
            http.createContext("/v1/voice-sample") {
                if (!it.authorized()) return@createContext
                val client = it.requestHeaders.getFirst("X-VoxCtrl-Client")
                if (client == null) {
                    it.reply(400, """{"error":{"message":"Send an x-voxctrl-client header.","type":"invalid_request_error"}}""")
                    return@createContext
                }
                when (it.requestMethod) {
                    "GET" -> {
                        val seconds = samples[client]?.let { s -> (s.size - 44) / 32000.0 } ?: 0.0
                        it.reply(200, """{"available":true,"enrolled":${samples.containsKey(client)},"seconds":$seconds}""")
                    }
                    "PUT" -> {
                        val body = it.requestBody.readBytes()
                        val text = String(body, Charsets.ISO_8859_1)
                        val start = text.indexOf("RIFF")
                        if (!text.contains("name=\"audio\"") || start < 0) {
                            it.reply(400, """{"error":{"message":"The upload has no 'audio' part.","type":"invalid_request_error"}}""")
                        } else {
                            val end = text.lastIndexOf("\r\n--")
                            samples[client] = body.copyOfRange(start, end)
                            it.reply(200, """{"enrolled":true,"seconds":${(end - start - 44) / 32000.0}}""")
                        }
                    }
                    "DELETE" -> it.reply(200, """{"deleted":${samples.remove(client) != null}}""")
                    else -> it.reply(405, "{}")
                }
            }
        }
        http.createContext("/v1/agent") {
            if (!it.authorized()) return@createContext
            val path = it.requestURI.path
            val body = String(it.requestBody.readBytes(), Charsets.UTF_8)
            seenClient = it.requestHeaders.getFirst("X-VoxCtrl-Client")
            when {
                path == "/v1/agent" -> it.reply(200, """{"available":true,"kind":"hermes","name":"Hermes"}""")
                path == "/v1/agent/reminders" -> {
                    val soon = java.time.Instant.now().plusSeconds(600).toString()
                    it.reply(200, """{"name":"Vox","reminders":[{"id":"t2","title":"Timer: pasta (10 minutes)","due_at":"$soon","timer":true}]}""")
                }
                path == "/v1/agent/memory" -> {
                    if (it.requestMethod == "PUT") serverMemory = (Json.parseObject(body)!!["memory"] as String).trim()
                    it.reply(200, """{"memory":${Json.quote(serverMemory)},"updated_at":null,"max_chars":6000}""")
                }
                path == "/v1/agent/export" -> it.reply(
                    200,
                    """{"format":"voxagent-export-v2","soul":"Be brief.","memory":"# Memory","skills":[],"conversations":[{"session_id":"s1"}]}""",
                )
                path == "/v1/agent/import" -> {
                    serverImport = body
                    it.reply(200, """{"imported":{"soul":true,"memory":true,"memories":2,"skills_added":1},"skipped":[]}""")
                }
                path == "/v1/agent/soul" -> {
                    if (it.requestMethod == "PUT") serverSoul = (Json.parseObject(body)!!["soul"] as String).trim().ifEmpty { null }
                    val soul = serverSoul
                    it.reply(
                        200,
                        if (soul == null) {
                            """{"soul":"# Soul","default":true,"updated_at":null,"max_chars":4000}"""
                        } else {
                            """{"soul":${Json.quote(soul)},"default":false,"updated_at":"2026-12-11T10:00:00Z","max_chars":4000}"""
                        },
                    )
                }
                path == "/v1/agent/skills" && it.requestMethod == "GET" -> it.reply(
                    200,
                    """{"skills":[{"id":"$SKILL_ID","name":"standup","description":"Morning summary","enabled":true,
                       "version":$serverSkillVersion,"gallery_slug":"standup"}],"limit":20}""",
                )
                path == "/v1/agent/skills" -> it.reply(
                    502,
                    """{"error":{"message":"You have reached your plan's limit of 20 skills. Delete one to add another.","type":"upstream_error"}}""",
                )
                // As VoxCtrl 1.0.28 answers: no DELETE on this route yet.
                path == "/v1/agent/skills/$SKILL_ID" && it.requestMethod == "DELETE" -> it.reply(405, "")
                path == "/v1/agent/skills/$SKILL_ID" -> {
                    if (it.requestMethod == "PUT") {
                        serverSkillMd = Json.parseObject(body)!!["skill_md"] as String
                        serverSkillVersion++
                    }
                    val info = """{"id":"$SKILL_ID","name":"standup","description":"Morning summary","enabled":true,"version":$serverSkillVersion}"""
                    it.reply(200, if (it.requestMethod == "PUT") info else """{"skill":$info,"skill_md":${Json.quote(serverSkillMd)}}""")
                }
                path == "/v1/agent/turns" -> {
                    seenAgentBodies.add(body)
                    val events = ": open\n\n" +
                        "event: started\ndata: {\"type\":\"started\",\"run_id\":\"run_abc123\",\"new_conversation\":true}\n\n" +
                        "event: tool\ndata: {\"type\":\"tool\",\"tool\":\"terminal\",\"preview\":\"ls /backups\"}\n\n" +
                        ": keep-alive\n\n" +
                        "event: delta\ndata: {\"type\":\"delta\",\"text\":\"The backup \"}\n\n" +
                        "event: approval\ndata: {\"type\":\"approval\",\"request_id\":\"p1\",\"generation\":3,\"command\":\"rm -rf /old\",\"description\":\"Delete old backups\"}\n\n" +
                        "event: delta\ndata: {\"type\":\"delta\",\"text\":\"ran at 2 a.m.\"}\n\n" +
                        "event: done\ndata: {\"type\":\"done\",\"status\":\"completed\",\"text\":\"The backup ran at 2 a.m.\"}\n\n"
                    val bytes = events.toByteArray()
                    it.responseHeaders.add("Content-Type", "text/event-stream")
                    it.sendResponseHeaders(200, bytes.size.toLong())
                    it.responseBody.use { out -> out.write(bytes) }
                }
                path.startsWith("/v1/agent/turns/") || path == "/v1/agent/conversation" -> {
                    seenAgentControls.add("${it.requestMethod} $path $body")
                    it.reply(200, "{}")
                }
                else -> it.reply(404, "{}")
            }
        }
        http.createContext("/v1/audio/speech") {
            if (!it.authorized()) return@createContext
            seenSpeechBody = String(it.requestBody.readBytes(), Charsets.UTF_8)
            val wav = Wav.encode(ShortArray(800) { n -> (n % 40).toShort() })
            it.responseHeaders.add("Content-Type", "audio/wav")
            it.sendResponseHeaders(200, wav.size.toLong())
            it.responseBody.use { out -> out.write(wav) }
        }
        http.start()
        server = http
    }

    private val seenAgentBodies = mutableListOf<String>()
    private val seenAgentControls = mutableListOf<String>()
    private var seenSpeechBody: String? = null

    @Test
    fun anAgentTurnStreamsItsStepsAndEndsWithTheWholeReply() {
        val client = ServerClient(ServerConfig(plainServer(), key, null, clientId = "ab".repeat(16)))
        assertEquals(AgentStatus(true, "Hermes"), client.agentStatus())
        val seen = mutableListOf<AgentEvent>()
        val done = client.agentTurn("Did the \"backup\" run?", newConversation = false, source = "keys") {
            seen.add(it)
            true
        }
        assertEquals(AgentEvent.Done("completed", "The backup ran at 2 a.m.", null), done)
        assertEquals(
            listOf(
                AgentEvent.Started("run_abc123", true),
                AgentEvent.Tool("terminal", "ls /backups"),
                AgentEvent.Delta("The backup "),
                AgentEvent.Approval("p1", 3L, "rm -rf /old", "Delete old backups"),
                AgentEvent.Delta("ran at 2 a.m."),
                done,
            ),
            seen,
        )
        val sent = Json.parseObject(seenAgentBodies.single())!!
        assertEquals("Did the \"backup\" run?", sent["input"])
        assertEquals("keys", sent["source"])
        assertEquals(false, sent["new_conversation"])
        assertEquals("ab".repeat(16), seenClient)
        // The phone's time zone goes with the turn, so the agent gets the person's time.
        val clock = Clock.local()
        assertEquals(clock.timeZone, sent["time_zone"])
        assertEquals(clock.utcOffsetMinutes!!.toLong(), (sent["utc_offset_minutes"] as Number).toLong())
    }

    @Test
    fun typeAndRewriteTurnsSayWhatTheReplyIsFor() {
        val client = ServerClient(ServerConfig(plainServer(), key, null))
        client.agentTurn("type a shorter version", false, "keys", TurnDelivery.Type) { true }
        client.agentTurn("make it formal", false, "keys", TurnDelivery.Rewrite("hey \"sam\"", "Note: hey \"sam\"")) { true }
        val type = Json.parseObject(seenAgentBodies[0])!!
        assertEquals("type", type["deliver"])
        assertEquals(null, type["field"])
        val rewrite = Json.parseObject(seenAgentBodies[1])!!
        assertEquals("rewrite", rewrite["deliver"])
        val field = rewrite["field"] as Map<*, *>
        assertEquals("hey \"sam\"", field["target"])
        assertEquals("Note: hey \"sam\"", field["text"])
        // A spoken turn sends neither, as before.
        client.agentTurn("hi", false, "keys") { true }
        assertEquals(null, Json.parseObject(seenAgentBodies[2])!!["deliver"])
        assertEquals(null, Json.parseObject(seenAgentBodies[2])!!["field_access"])
        client.agentTurn("write Sam a reply", false, "keys", fieldAccess = setOf("rewrite", "type")) { true }
        assertEquals(listOf("type", "rewrite"), Json.parseObject(seenAgentBodies[3])!!["field_access"])
        // The field's text goes along so the agent can finish it; an empty field adds nothing.
        client.agentTurn("finish this", false, "keys", fieldAccess = setOf("type"), context = FieldContext("Dear Sam,", 9)) { true }
        val sentField = Json.parseObject(seenAgentBodies[4])!!["field"] as Map<*, *>
        assertEquals("Dear Sam,", sentField["text"])
        assertEquals(9L, (sentField["cursor"] as Number).toLong())
        client.agentTurn("write a haiku", false, "keys", fieldAccess = setOf("type"), context = FieldContext("  ", 0)) { true }
        assertEquals(null, Json.parseObject(seenAgentBodies[5])!!["field"])
        assertEquals(null, sentField["selection"])
        client.agentTurn("what is this", false, "keys", fieldAccess = setOf("type"), context = FieldContext("Dear \"Sam\"", 9, "\"Sam\"")) { true }
        assertEquals("\"Sam\"", (Json.parseObject(seenAgentBodies[6])!!["field"] as Map<*, *>)["selection"])
    }

    @Test
    fun approvalsStopsAndEndingsGoToTheirRoutes() {
        val client = ServerClient(ServerConfig(plainServer(), key, null))
        client.agentApproval("run_abc123", "p1", 3L, approve = false)
        client.agentStop("run_abc123")
        client.agentEnd()
        assertEquals(
            listOf(
                """POST /v1/agent/turns/run_abc123/approval {"approve":false,"request_id":"p1","generation":3}""",
                "POST /v1/agent/turns/run_abc123/stop {}",
                "DELETE /v1/agent/conversation ",
            ),
            seenAgentControls,
        )
        // A run id is the server's, and only a plain one is put in a path.
        assertEquals(Failure.SERVER_ERROR, failureOf { client.agentStop("../health") }.failure)
    }

    @Test
    fun theServersAgentsRemindersPassThrough() {
        val agent = ServerAgent(ServerClient(ServerConfig(plainServer(), key, null)), "keys")
        val reminders = agent.reminders()
        assertEquals(listOf("t2"), reminders.map { it.id })
        assertTrue(reminders[0].timer)
        assertEquals("Timer done" to "pasta (10 minutes) · Vox", reminders[0].notification("Vox"))
    }

    @Test
    fun theMemoryFileOfTheServersAgentPassesThrough() {
        val agent = ServerAgent(ServerClient(ServerConfig(plainServer(), key, null)), "keys")
        val first = agent.memory()
        assertEquals("", first.text)
        assertEquals(6000, first.maxChars)
        val saved = agent.saveMemory("## Places\r\n- Home: Huntsville", first.maxChars)
        assertEquals("## Places\n- Home: Huntsville", saved.text)
        assertEquals("## Places\n- Home: Huntsville", serverMemory)
        assertEquals("## Places\n- Home: Huntsville", agent.memory().text)
    }

    @Test
    fun theSoulOfTheServersAgentPassesThrough() {
        val agent = ServerAgent(ServerClient(ServerConfig(plainServer(), key, null)), "keys")
        val first = agent.soul()
        assertTrue(first.isDefault)
        assertEquals("# Soul", first.text)
        assertEquals(4000, first.maxChars)
        val saved = agent.saveSoul("Talk like a\r\nship's captain.", first.maxChars)
        assertFalse(saved.isDefault)
        assertEquals("Talk like a\nship's captain.", serverSoul)
        assertEquals("Talk like a\nship's captain.", agent.soul().text)
        assertTrue(agent.saveSoul("  ", 4000).isDefault)
    }

    @Test
    fun theSkillsOfTheServersAgentPassThrough() {
        val agent = ServerAgent(ServerClient(ServerConfig(plainServer(), key, null)), "keys")
        val list = agent.skills()
        assertEquals(20, list.limit)
        assertEquals(listOf("standup"), list.skills.map { it.name })
        assertTrue(list.skills[0].fromGallery)
        val text = agent.skill(SKILL_ID)
        assertEquals(1L, text.skill.version)
        val saved = agent.saveSkill(SKILL_ID, text.skillMd.replace("Three", "Two"), text.skill.version)
        assertEquals(2L, saved.version)
        assertTrue(serverSkillMd.contains("Two bullets."))
        // The agent's refusal, passed on by the server, is shown as it is.
        val refused = failureOf { agent.saveSkill(null, AgentSkills.NEW_SKILL, null) }
        assertTrue(refused.message!!.contains("plan's limit of 20 skills"))
        // A server that can't delete yet says so, rather than a bare 405.
        assertTrue(failureOf { agent.deleteSkill(SKILL_ID) }.message!!.contains("can't delete skills yet"))
    }

    @Test
    fun theServersAgentIsExportedAndImportedThroughIt() {
        val agent = ServerAgent(ServerClient(ServerConfig(plainServer(), key, null)), "keys")
        val export = agent.exportAll()
        assertTrue(AgentBackup.isExport(export))
        val report = agent.importAll(export)
        assertEquals("Imported personality, memory, 2 memories and 1 new skill.", AgentBackup.summary(report))
        val sent = Json.parseObject(serverImport!!)!!
        assertEquals("Be brief.", sent["soul"])
        assertEquals(null, sent["conversations"])
        // A file that is not an export never leaves the phone.
        serverImport = null
        assertTrue(failureOf { agent.importAll("""{"soul":"x"}""") }.message!!.contains("not an agent export"))
        assertEquals(null, serverImport)
    }

    @Test
    fun aServerWithoutAnAgentSaysSoAndSpeechComesBackAsWav() {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/v1/agent") { it.reply(404, "{}") }
        http.start()
        try {
            val none = ServerClient(ServerConfig("http://127.0.0.1:${http.address.port}/v1", key, null))
            assertEquals(AgentStatus(false, ""), none.agentStatus())
            assertTrue(failureOf { none.agentSoul() }.message!!.contains("too old to keep a personality"))
            assertTrue(failureOf { none.agentMemory() }.message!!.contains("too old to keep a memory file"))
            assertTrue(failureOf { none.agentSkills() }.message!!.contains("too old to keep your skills"))
            assertTrue(failureOf { none.agentExport() }.message!!.contains("too old to export"))
        } finally {
            http.stop(0)
        }
        val client = ServerClient(ServerConfig(plainServer(), key, null))
        val wav = client.speech("Hello \"there\".")
        assertEquals("RIFF", String(wav, 0, 4, Charsets.ISO_8859_1))
        assertEquals("Hello \"there\".", Json.parseObject(seenSpeechBody!!)!!["input"])
        assertEquals(null, Json.parseObject(seenSpeechBody!!)!!["agent_voice"])

        // An agent's reply asks for the voice shared from the desktop app.
        client.speech("Done.", agentVoice = true)
        val asked = Json.parseObject(seenSpeechBody!!)!!
        assertEquals("Done.", asked["input"])
        assertEquals(true, asked["agent_voice"])
        assertEquals("wav", asked["response_format"])
    }

    private fun plainServer(isolation: Boolean = true): String {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        install(http, isolation = isolation)
        return "http://127.0.0.1:${http.address.port}/v1"
    }

    private fun wav() = Wav.encode(ShortArray(1600) { (it % 50).toShort() })

    private fun failureOf(block: () -> Unit): ServerException {
        try {
            block()
        } catch (e: ServerException) {
            return e
        }
        fail("expected a ServerException")
        throw AssertionError()
    }

    @Test
    fun probeReportsWhatTheServerOffers() {
        val info = ServerClient(ServerConfig(plainServer(), key, null)).probe()
        assertEquals("0.9.18", info.version)
        assertEquals("parakeet/tdt-0.6b-v3", info.model)
        assertTrue(info.tts)
        assertFalse(info.cleanup)
        assertTrue(Compatibility.supports(info.version))
    }

    @Test
    fun probeWithAWrongKeyShowsTheServersOwnMessage() {
        val error = failureOf { ServerClient(ServerConfig(plainServer(), "vx_wrong", null)).probe() }
        assertEquals(Failure.UNAUTHORIZED, error.failure)
        assertTrue(error.message!!.startsWith("The API key was not accepted."))
    }

    @Test
    fun transcribeUploadsAWavAsMultipartAndReturnsTheTrimmedText() {
        val client = ServerClient(ServerConfig(plainServer(), key, null))
        assertEquals("Hello from the server.", client.transcribe(wav(), prompt = "VoxCtrl, Tailscale", language = "en"))
        assertEquals("Bearer $key", seenAuthorization)
        assertTrue(seenContentType!!.startsWith("multipart/form-data; boundary="))
        val body = String(seenBody, Charsets.ISO_8859_1)
        assertTrue(body.contains("name=\"file\"; filename=\"dictation.wav\""))
        assertTrue(body.contains("Content-Type: audio/wav"))
        assertTrue(body.contains("name=\"response_format\"\r\n\r\njson"))
        assertTrue(body.contains("name=\"prompt\"\r\n\r\nVoxCtrl, Tailscale"))
        assertTrue(body.contains("name=\"language\"\r\n\r\nen"))
        val boundary = seenContentType!!.substringAfter("boundary=")
        assertTrue(body.endsWith("\r\n--$boundary--\r\n"))
    }

    @Test
    fun aStreamedDictationSendsEachChunkAsItIsRecorded() {
        val client = ServerClient(ServerConfig(plainServer(), key, null))
        val feed = AudioFeed()
        val chunks = List(5) { n -> ShortArray(1600) { (n * 100 + it % 50).toShort() } }
        val recorder = Thread {
            for (chunk in chunks) {
                feed.push(chunk)
                Thread.sleep(20)
            }
            feed.end()
        }
        recorder.start()
        val answer = client.transcribeStreaming(feed, prompt = "VoxCtrl", language = "en")
        recorder.join()
        assertEquals(Streamed.Text("Hello from the server."), answer)
        assertTrue(feed.sent)
        val body = String(seenBody, Charsets.ISO_8859_1)
        assertTrue(body.contains("name=\"prompt\"\r\n\r\nVoxCtrl"))
        assertTrue(body.contains("name=\"file\"; filename=\"dictation.wav\""))
        val start = body.indexOf("RIFF")
        val end = body.lastIndexOf("\r\n--")
        val wav = seenBody.copyOfRange(start, end)
        // Length unknown when the upload began: "to the end", as the desktop app sends it.
        assertEquals(-1, readInt32(wav, 4))
        assertEquals(-1, readInt32(wav, 40))
        // Otherwise the header of a finished recording, and every sample in order.
        val expected = Wav.encode(chunks.fold(ShortArray(0)) { all, c -> all + c })
        assertTrue(expected.copyOfRange(8, 40).contentEquals(wav.copyOfRange(8, 40)))
        assertTrue(expected.copyOfRange(44, expected.size).contentEquals(wav.copyOfRange(44, wav.size)))
    }

    @Test
    fun aServerThatWillNotTakeAStreamIsAskedForTheWholeRecording() {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/v1/audio/transcriptions") {
            it.requestBody.readBytes()
            it.reply(411, """{"error":{"message":"Length required"}}""")
        }
        http.start()
        server = http
        val feed = AudioFeed()
        feed.push(ShortArray(1600))
        feed.end()
        val client = ServerClient(ServerConfig("http://127.0.0.1:${http.address.port}/v1", key, null))
        assertEquals(Streamed.Refused, client.transcribeStreaming(feed))
    }

    @Test
    fun aStreamedDictationWithAWrongKeyIsNotSentAgain() {
        val feed = AudioFeed()
        feed.push(ShortArray(1600))
        feed.end()
        val error = failureOf { ServerClient(ServerConfig(plainServer(), "vx_wrong", null)).transcribeStreaming(feed) }
        assertEquals(Failure.UNAUTHORIZED, error.failure)
    }

    @Test
    fun anAbortedStreamStopsAtOnce() {
        val feed = AudioFeed()
        feed.push(ShortArray(1600))
        val client = ServerClient(ServerConfig(plainServer(), key, null))
        Thread {
            Thread.sleep(200)
            feed.abort()
        }.start()
        val started = System.nanoTime()
        val error = failureOf { client.transcribeStreaming(feed) }
        assertEquals(Failure.UNREACHABLE, error.failure)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 3_000)
    }

    @Test
    fun aStreamToNothingListeningIsUnreachable() {
        val port = ServerSocket(0).use { it.localPort }
        val feed = AudioFeed()
        feed.end()
        val error = failureOf { ServerClient(ServerConfig("http://127.0.0.1:$port/v1", key, null)).transcribeStreaming(feed) }
        assertEquals(Failure.UNREACHABLE, error.failure)
    }

    private fun readInt32(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8) or
            ((bytes[at + 2].toInt() and 0xFF) shl 16) or ((bytes[at + 3].toInt() and 0xFF) shl 24)

    @Test
    fun aSilentRecordingTranscribesToNothingNotBlankAudio() {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        install(http, transcript = "[BLANK_AUDIO]")
        val client = ServerClient(ServerConfig("http://127.0.0.1:${http.address.port}/v1", key, null))
        assertEquals("", client.transcribe(wav()))
    }

    @Test
    fun aServerThatTakesTooLongIsSlowNotUnreachable() {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/v1/audio/transcriptions") {
            it.requestBody.readBytes()
            Thread.sleep(1_500)
            it.reply(200, """{"text":"late"}""")
        }
        http.start()
        server = http
        val endpoint = "http://127.0.0.1:${http.address.port}/v1"
        val impatient = ServerClient(ServerConfig(endpoint, key, null), readTimeoutMs = 300)
        val error = failureOf { impatient.transcribe(wav()) }
        assertEquals(Failure.TIMEOUT, error.failure)
        // Given long enough, the same server answers.
        assertEquals("late", ServerClient(ServerConfig(endpoint, key, null), readTimeoutMs = 5_000).transcribe(wav()))
    }

    @Test
    fun nothingListeningIsUnreachable() {
        val port = ServerSocket(0).use { it.localPort }
        val error = failureOf { ServerClient(ServerConfig("http://127.0.0.1:$port/v1", key, null)).transcribe(wav()) }
        assertEquals(Failure.UNREACHABLE, error.failure)
    }

    @Test
    fun theClientIdIsSentOnlyWhenVoiceIsolationIsOn() {
        val endpoint = plainServer()
        ServerClient(ServerConfig(endpoint, key, null)).transcribe(wav())
        assertNull(seenClient)
        ServerClient(ServerConfig(endpoint, key, null, clientId = "0123456789abcdef0123456789abcdef")).transcribe(wav())
        assertEquals("0123456789abcdef0123456789abcdef", seenClient)
    }

    @Test
    fun aVoiceSampleIsEnrolledCheckedAndRemoved() {
        val id = VoiceSample.newClientId()
        val client = ServerClient(ServerConfig(plainServer(), key, null, clientId = id))
        assertEquals(VoiceSampleStatus(available = true, enrolled = false, seconds = 0.0), client.voiceSampleStatus())

        val sample = Wav.encode(ShortArray(16_000 * 10) { (it % 300 - 150).toShort() })
        client.putVoiceSample(sample)
        assertTrue(samples.getValue(id).contentEquals(sample))
        val status = client.voiceSampleStatus()
        assertTrue(status.enrolled)
        assertEquals(10.0, status.seconds, 0.01)

        // Another keyboard's sample is its own.
        val other = ServerClient(ServerConfig(server!!.let { "http://127.0.0.1:${it.address.port}/v1" }, key, null, clientId = VoiceSample.newClientId()))
        assertFalse(other.voiceSampleStatus().enrolled)

        client.deleteVoiceSample()
        assertFalse(client.voiceSampleStatus().enrolled)
    }

    @Test
    fun aServerWithoutVoiceIsolationSaysSoAndHasNothingToRemove() {
        val client = ServerClient(ServerConfig(plainServer(isolation = false), key, null, clientId = VoiceSample.newClientId()))
        assertFalse(client.voiceSampleStatus().available)
        client.deleteVoiceSample()
    }

    @Test
    fun voiceSampleCallsNeedAClientId() {
        val client = ServerClient(ServerConfig(plainServer(), key, null))
        assertEquals(Failure.NOT_CONFIGURED, failureOf { client.voiceSampleStatus() }.failure)
    }

    @Test
    fun probeReadsWhetherTheServerIsolatesVoices() {
        assertFalse("0.9.18 has no voice_isolation field", ServerClient(ServerConfig(plainServer(), key, null)).probe().voiceIsolation)
    }

    @Test
    fun aLiveClipIsMarkedAndADictationIsNot() {
        val client = ServerClient(ServerConfig(plainServer(), key, null))
        client.transcribe(wav(), live = true)
        assertEquals("live", seenPurpose)
        client.transcribe(wav())
        assertNull(seenPurpose)
    }

    @Test
    fun aBusyServerIsNotAnErrorInTheSettings() {
        // What VoxCtrl 0.9.20 answers a dictation when 8 are already waiting,
        // and a live clip whenever the model is busy.
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/v1/audio/transcriptions") {
            it.requestBody.readBytes()
            it.responseHeaders.add("Retry-After", "1")
            it.reply(
                503,
                """{"error":{"message":"The server is busy: 8 dictations are already waiting. Try again in a moment.","type":"server_busy"}}""",
            )
        }
        http.start()
        server = http
        val client = ServerClient(ServerConfig("http://127.0.0.1:${http.address.port}/v1", key, null))
        val error = failureOf { client.transcribe(wav()) }
        assertEquals(Failure.BUSY, error.failure)
        assertTrue(error.message!!.startsWith("The server is busy"))
    }

    @Test
    fun probeReadsTheContractRevisionWhenTheServerSendsOne() {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/health") {
            it.reply(
                200,
                """{"status":"ok","version":"2.0.0","contract":2,"min_client":"2.0.0","model":"parakeet/tdt-0.6b-v3","cleanup":false,"tts":false,"llm":false}""",
            )
        }
        http.createContext("/v1/models") {
            it.reply(200, """{"object":"list","data":[{"id":"parakeet/tdt-0.6b-v3"}]}""")
        }
        http.start()
        server = http
        val info = ServerClient(ServerConfig("http://127.0.0.1:${http.address.port}/v1", key, null)).probe()
        assertEquals(2, info.contract)
        assertFalse(Compatibility.speaks(info.contract))
        http.stop(0)
        // A server from before 0.9.19 sends no contract at all.
        assertNull(ServerClient(ServerConfig(plainServer(), key, null)).probe().contract)
    }

    @Test
    fun transcribeLeavesOutEmptyOptionalFields() {
        ServerClient(ServerConfig(plainServer(), key, null)).transcribe(wav())
        val body = String(seenBody, Charsets.ISO_8859_1)
        assertFalse(body.contains("name=\"prompt\""))
        assertFalse(body.contains("name=\"language\""))
    }

    @Test
    fun aServerErrorCarriesTheServersMessage() {
        val client = ServerClient(ServerConfig(plainServer(), key, null))
        val error = failureOf { client.transcribe("not audio".toByteArray()) }
        assertEquals(Failure.SERVER_ERROR, error.failure)
        assertEquals("The upload is not a WAV file.", error.message)
    }

    @Test
    fun aServerThatIsNotThereIsUnreachable() {
        val port = ServerSocket(0).use { it.localPort }
        val client = ServerClient(ServerConfig("http://127.0.0.1:$port/v1", key, null), connectTimeoutMs = 1000)
        assertEquals(Failure.UNREACHABLE, failureOf { client.probe() }.failure)
        assertEquals(Failure.UNREACHABLE, failureOf { client.transcribe(wav()) }.failure)
    }

    @Test
    fun nothingIsSentBeforeAnAddressIsEntered() {
        val error = failureOf { ServerClient(ServerConfig("", null, null)).transcribe(wav()) }
        assertEquals(Failure.NOT_CONFIGURED, error.failure)
    }

    // ── Encrypted servers ─────────────────────────────────────────────────────

    private fun testKeyStore(): KeyStore =
        KeyStore.getInstance("PKCS12").apply {
            ServerClientTest::class.java.getResourceAsStream("/test-server.p12").use { load(it, "changeit".toCharArray()) }
        }

    /** An HTTPS stand-in with a self-made certificate; returns its endpoint and fingerprint. */
    private fun encryptedServer(): Pair<String, String> {
        val store = testKeyStore()
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(store, "changeit".toCharArray())
        }
        val context = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
        val https = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        https.httpsConfigurator = HttpsConfigurator(context)
        install(https)
        val fingerprint = ServerClient.fingerprintOf(store.getCertificate("server").encoded)
        return "https://127.0.0.1:${https.address.port}/v1" to fingerprint
    }

    @Test
    fun aPairedClientReachesItsServerOverHttps() {
        val (endpoint, fingerprint) = encryptedServer()
        val client = ServerClient(ServerConfig(endpoint, key, fingerprint.uppercase()))
        assertEquals("0.9.18", client.probe().version)
        assertEquals("Hello from the server.", client.transcribe(wav()))
    }

    @Test
    fun aDifferentCertificateIsRefused() {
        val (endpoint, _) = encryptedServer()
        val client = ServerClient(ServerConfig(endpoint, key, "00".repeat(32)))
        val error = failureOf { client.transcribe(wav()) }
        assertEquals(Failure.CERTIFICATE_MISMATCH, error.failure)
        assertNull("the audio must not have been sent", seenAuthorization)
    }

    @Test
    fun anUnpairedClientDoesNotTrustASelfMadeCertificate() {
        val (endpoint, _) = encryptedServer()
        val error = failureOf { ServerClient(ServerConfig(endpoint, key, null)).probe() }
        assertEquals(Failure.UNREACHABLE, error.failure)
    }

    @Test
    fun aPairedClientNeverFallsBackToPlainHttp() {
        val endpoint = plainServer()
        val client = ServerClient(ServerConfig(endpoint, key, "ab".repeat(32)))
        assertEquals(Failure.REFUSED_DOWNGRADE, failureOf { client.transcribe(wav()) }.failure)
        assertNull(seenAuthorization)
    }

    private companion object {
        const val SKILL_ID = "6f1c2a9e-0000-4000-8000-000000000001"
    }
}

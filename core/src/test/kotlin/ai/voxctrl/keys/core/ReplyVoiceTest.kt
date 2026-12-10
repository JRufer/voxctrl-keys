package ai.voxctrl.keys.core

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress

/**
 * The reply voice calls against a stand-in that answers the way
 * `voxctrl-server` 1.0.16 does for a per-user key (`http.rs`: `speech_status`,
 * `list_voices`, `put_voice`, `share_agent_voice`).
 */
class ReplyVoiceTest {
    private val key = "vxu_" + "a".repeat(64)
    private val client = "0123456789abcdef0123456789abcdef"
    private var server: HttpServer? = null

    private val stored = linkedMapOf<String, Pair<String?, String>>() // name -> (transcript, fingerprint)
    private var agentVoice: Pair<String?, String?>? = null
    private var seenPaths = mutableListOf<String>()

    /** Act as a server before 1.0.16: a per-user key cannot set a reply voice. */
    private var old = false

    @After
    fun stop() {
        server?.stop(0)
    }

    private fun HttpExchange.reply(status: Int, body: String) {
        val bytes = body.toByteArray()
        responseHeaders.add("Content-Type", "application/json")
        sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) responseBody.use { it.write(bytes) } else close()
    }

    private fun HttpExchange.ok(): Boolean {
        seenPaths.add("$requestMethod ${requestURI.rawPath}")
        if (requestHeaders.getFirst("Authorization") == "Bearer $key") return true
        reply(401, """{"error":{"message":"The API key was not accepted.","type":"authentication_error"}}""")
        return false
    }

    private fun HttpExchange.needsClient(): Boolean {
        if (requestHeaders.getFirst("X-VoxCtrl-Client") == client) return true
        reply(400, """{"error":{"message":"Send an X-VoxCtrl-Client header.","type":"invalid_request_error"}}""")
        return false
    }

    private fun start(): String {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/v1/audio/speech") {
            if (it.ok()) {
                it.reply(
                    200,
                    """{"available":true,"engine":"piper","voice":"en-us-amy-low","custom_voices":true,"engines":[
                       {"id":"piper","name":"Piper","voices":["en-us-amy-low"],"default_voice":"en-us-amy-low","custom_voices":false},
                       {"id":"pocket-tts","name":"Pocket-TTS","voices":["alba"],"default_voice":"alba","custom_voices":true}]}""",
                )
            }
        }
        http.createContext("/v1/voices") {
            if (!it.ok() || !it.needsClient()) return@createContext
            val path = it.requestURI.path // decoded
            if (path == "/v1/voices") {
                val list = stored.entries.joinToString(",") { (n, v) -> """{"name":${Json.quote(n)},"fingerprint":"${v.second}"}""" }
                it.reply(200, """{"voices":[$list]}""")
                return@createContext
            }
            val name = path.removePrefix("/v1/voices/")
            when (it.requestMethod) {
                "PUT" -> {
                    val body = String(it.requestBody.readBytes(), Charsets.ISO_8859_1)
                    if (!body.contains("RIFF")) {
                        it.reply(400, """{"error":{"message":"The voice clip must be a WAV file.","type":"invalid_request_error"}}""")
                        return@createContext
                    }
                    fun part(field: String) =
                        Regex("name=\"$field\"\r\n\r\n([^\r]*)\r\n").find(body)?.groupValues?.get(1)
                    stored[name] = part("transcript") to (part("fingerprint") ?: "")
                    it.reply(200, """{"name":${Json.quote(name)}}""")
                }
                "DELETE" -> it.reply(200, """{"deleted":${stored.remove(name) != null}}""")
            }
        }
        http.createContext("/v1/agent/voice") {
            if (!it.ok()) return@createContext
            if (old) {
                if (it.requestMethod == "GET") {
                    it.reply(200, """{"shared":false,"engine":null,"voice":null}""")
                } else {
                    it.reply(403, """{"error":{"message":"This key is for dictation and speech only.","type":"permission_error"}}""")
                }
                return@createContext
            }
            when (it.requestMethod) {
                "GET" -> {
                    val v = agentVoice
                    it.reply(
                        200,
                        if (v == null) {
                            """{"shared":false,"engine":null,"voice":null}"""
                        } else {
                            """{"shared":true,"engine":${v.first?.let(Json::quote) ?: "null"},"voice":${v.second?.let(Json::quote) ?: "null"}}"""
                        },
                    )
                }
                "PUT" -> {
                    val body = Json.parseObject(String(it.requestBody.readBytes())) ?: emptyMap()
                    val voice = body["voice"] as? String
                    val custom = voice?.removePrefix("custom:")?.takeIf { voice.startsWith("custom:") }
                    if (custom != null && (it.requestHeaders.getFirst("X-VoxCtrl-Client") != client || custom !in stored)) {
                        it.reply(400, """{"error":{"message":"The voice \"$custom\" has not been uploaded.","type":"invalid_request_error"}}""")
                        return@createContext
                    }
                    agentVoice = body["engine"] as? String to voice
                    it.reply(200, """{"shared":true}""")
                }
                "DELETE" -> {
                    agentVoice = null
                    it.reply(200, """{"shared":false,"engine":null,"voice":null}""")
                }
            }
        }
        http.start()
        server = http
        return "http://127.0.0.1:${http.address.port}/v1"
    }

    private fun clientFor(endpoint: String, withClient: Boolean = true) =
        ServerClient(ServerConfig(endpoint, key, null, clientId = if (withClient) client else null))

    private fun wav() = Wav.encode(ShortArray(16_000) { (it % 80).toShort() })

    @Test
    fun theOfferListsEnginesAndWhichCanClone() {
        val offer = clientFor(start()).speechOffer()
        assertTrue(offer.available && offer.customVoices)
        assertEquals(listOf("piper", "pocket-tts"), offer.engines.map { it.id })
        assertFalse(offer.engines[0].customVoices)
        assertTrue(offer.engines[1].customVoices)
        assertEquals(listOf("alba"), offer.engines[1].voices)
    }

    @Test
    fun aRecordedVoiceIsUploadedWithItsTranscriptAndPicked() {
        val api = clientFor(start())
        val clip = wav()
        api.putVoice("My voice", clip, "  The quick brown fox.  ")
        assertTrue("PUT /v1/voices/My%20voice" in seenPaths)
        assertEquals(listOf(UploadedVoice("My voice", ReplyVoice.fingerprint(clip))), api.voices())
        assertEquals("The quick brown fox.", stored["My voice"]?.first)

        api.setAgentVoice(AgentVoiceSetting("pocket-tts", "custom:My voice"))
        assertEquals(AgentVoiceSetting("pocket-tts", "custom:My voice"), api.agentVoice())

        api.setAgentVoice(AgentVoiceSetting(null, null))
        assertEquals(AgentVoiceSetting(null, null), api.agentVoice())
        assertTrue(api.agentVoice()!!.isDefault)

        api.deleteVoice("My voice")
        assertTrue(api.voices().isEmpty())
    }

    @Test
    fun anUploadedVoiceNeedsTheClientId() {
        val api = clientFor(start(), withClient = false)
        try {
            api.setAgentVoice(AgentVoiceSetting("pocket-tts", "custom:Me"))
            fail("a custom voice without a client id")
        } catch (e: ServerException) {
            assertEquals(Failure.NOT_CONFIGURED, e.failure)
        }
        // A built-in voice needs none.
        api.setAgentVoice(AgentVoiceSetting("pocket-tts", "alba"))
        assertEquals(AgentVoiceSetting("pocket-tts", "alba"), api.agentVoice())
    }

    @Test
    fun anOlderServerSaysItCannotSetAReplyVoiceForThisKey() {
        old = true
        val api = clientFor(start())
        assertEquals(AgentVoiceSetting(null, null), api.agentVoice())
        try {
            api.setAgentVoice(AgentVoiceSetting("pocket-tts", "alba"))
            fail("refused")
        } catch (e: ServerException) {
            assertEquals(ServerClient.REPLY_VOICE_UNSUPPORTED, e.message)
        }
    }

    @Test
    fun badNamesAreNotSent() {
        val api = clientFor(start())
        try {
            api.putVoice("../etc", wav(), null)
            fail("a path in the name")
        } catch (e: ServerException) {
            assertTrue(seenPaths.none { it.startsWith("PUT") })
        }
    }

    // ── The picker ────────────────────────────────────────────────────────────

    private val offer = SpeechOffer(
        available = true,
        engines = listOf(
            SpeechEngine("piper", "Piper", listOf("en-us-amy-low"), "en-us-amy-low", customVoices = false),
            SpeechEngine("pocket-tts", "Pocket-TTS", listOf("alba"), "alba", customVoices = true),
        ),
        customVoices = true,
    )

    @Test
    fun choicesPutTheDefaultThenUploadedThenBuiltIn() {
        val choices = ReplyVoice.choices(offer, listOf(UploadedVoice("Me", "")), "Server default")
        assertEquals(
            listOf("Server default", "Me (Pocket-TTS)", "Piper: en-us-amy-low", "Pocket-TTS: alba"),
            choices.map { it.label },
        )
        assertEquals(AgentVoiceSetting("pocket-tts", "custom:Me"), choices[1].setting)
        assertTrue(choices[1].uploaded)
        assertNull(choices[0].engine)
    }

    @Test
    fun theCurrentSettingIsFoundOrReportedMissing() {
        val choices = ReplyVoice.choices(offer, listOf(UploadedVoice("Me", "")), "Default")
        assertEquals(0, ReplyVoice.indexOf(choices, null))
        assertEquals(0, ReplyVoice.indexOf(choices, AgentVoiceSetting(null, null)))
        assertEquals(1, ReplyVoice.indexOf(choices, AgentVoiceSetting("pocket-tts", "custom:Me")))
        assertEquals(3, ReplyVoice.indexOf(choices, AgentVoiceSetting(null, "alba")))
        assertEquals(-1, ReplyVoice.indexOf(choices, AgentVoiceSetting("pocket-tts", "custom:Gone")))
    }

    @Test
    fun anUploadedVoiceIsSpokenByAnEngineThatClones() {
        assertEquals("pocket-tts", ReplyVoice.engineFor(offer, AgentVoiceSetting("piper", "en-us-amy-low")))
        assertEquals("pocket-tts", ReplyVoice.engineFor(offer, null))
        assertNull(ReplyVoice.engineFor(offer.copy(engines = offer.engines.take(1)), null))
    }

    @Test
    fun namesAreCleanedToWhatTheServerTakes() {
        assertEquals("My voice", ReplyVoice.cleanName("  My   voice! "))
        assertEquals("etc", ReplyVoice.cleanName("../etc"))
        assertEquals("Zo_2-b", ReplyVoice.cleanName("Zoë_2-b"))
        assertNull(ReplyVoice.cleanName("…/"))
        assertEquals(64, ReplyVoice.cleanName("a".repeat(100))!!.length)
    }

    @Test
    fun onlyWavFilesAreTakenAndFingerprintsAreShort() {
        assertTrue(ReplyVoice.isWav(wav()))
        assertFalse(ReplyVoice.isWav("ID3 this is an mp3 file, not a wav file at all......".toByteArray()))
        assertEquals(16, ReplyVoice.fingerprint(wav()).length)
    }
}

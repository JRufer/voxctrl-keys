package ai.voxctrl.keys.core

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress

/**
 * The account's own reply voices against a stand-in for the account server
 * (`voxops` `voices.rs` in the voxctrl-cloud repository).
 */
class AccountVoicesTest {
    private val session = "vxs_" + "cd".repeat(32)
    private var server: HttpServer? = null
    private val file = ByteArray(300) { it.toByte() }
    private var replyVoice = ""
    private var made: ByteArray? = null
    private var query: String? = null
    private val voices = mutableListOf<String>()

    @After
    fun stop() {
        server?.stop(0)
    }

    private fun HttpExchange.reply(status: Int, body: String) {
        val bytes = body.toByteArray()
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private fun list(): String {
        val entries = voices.map { """{"id":"$it","name":"Me","setting":"custom:$it","sha256":"${"a".repeat(64)}","bytes":300}""" } +
            """{"id":"../bad","name":"x"}"""
        return """{"reply_voice":${Json.quote(replyVoice)},"cloning":true,"max":2,"voices":[${entries.joinToString(",")}]}"""
    }

    private fun start(): String {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fun signedIn(e: HttpExchange): Boolean {
            if (e.requestHeaders.getFirst("Authorization") == "Bearer $session") return true
            e.reply(401, """{"error":{"message":"Signed out. Sign in again."}}""")
            return false
        }
        http.createContext("/account/v1/me/voices") {
            if (!signedIn(it)) return@createContext
            val path = it.requestURI.path.removePrefix("/account/v1/me/voices").trim('/')
            when {
                it.requestMethod == "GET" && path.isEmpty() -> it.reply(200, list())
                it.requestMethod == "POST" -> {
                    query = it.requestURI.rawQuery
                    made = it.requestBody.readBytes()
                    assertEquals("audio/wav", it.requestHeaders.getFirst("Content-Type"))
                    voices += "Gv0ice"
                    it.reply(201, """{"id":"Gv0ice","name":"My voice","setting":"custom:Gv0ice"}""")
                }
                it.requestMethod == "GET" && path == "Gv0ice/file" -> {
                    it.sendResponseHeaders(200, file.size.toLong())
                    it.responseBody.use { out -> out.write(file) }
                }
                it.requestMethod == "DELETE" && path == "Gv0ice" -> {
                    voices.remove("Gv0ice")
                    if (replyVoice == "custom:Gv0ice") replyVoice = ""
                    it.reply(200, list())
                }
                else -> it.reply(404, """{"error":{"message":"No such voice."}}""")
            }
        }
        http.createContext("/account/v1/me/reply-voice") {
            if (!signedIn(it)) return@createContext
            replyVoice = Json.parseObject(String(it.requestBody.readBytes()))?.get("voice") as String
            it.reply(200, """{"reply_voice":${Json.quote(replyVoice)}}""")
        }
        http.start()
        server = http
        return "http://127.0.0.1:${http.address.port}"
    }

    @Test
    fun makeDownloadPickAndRemoveAVoice() {
        val client = ServerClient.forAccount(start(), session)
        assertEquals(emptyList<AccountVoices.Voice>(), client.accountVoices().voices)
        val recording = ByteArray(400_000) { (it % 7).toByte() }
        assertEquals("custom:Gv0ice", client.accountMakeVoice("My voice", recording, consent = true))
        assertEquals("name=My+voice&consent=true", query)
        assertArrayEquals(recording, made)
        val listed = client.accountVoices()
        assertTrue(listed.cloning)
        assertEquals(1, listed.voices.size)
        assertEquals("custom:Gv0ice", listed.voices[0].setting)
        assertEquals("a".repeat(64), listed.voices[0].sha256)
        assertEquals(listed.voices[0], listed.find("custom:Gv0ice"))
        assertFalse(listed.full)
        assertArrayEquals(file, client.accountVoiceFile("Gv0ice"))
        assertEquals("custom:Gv0ice", client.accountSetReplyVoice("custom:Gv0ice"))
        val left = client.accountDeleteVoice("Gv0ice")
        assertEquals(emptyList<AccountVoices.Voice>(), left.voices)
        assertEquals("", left.replyVoice)
    }

    @Test
    fun noVoiceIsMadeWithoutConsent() {
        val client = ServerClient.forAccount(start(), session)
        try {
            client.accountMakeVoice("Me", ByteArray(10), consent = false)
            fail("made a voice without consent")
        } catch (e: AccountException) {
            assertFalse(e.signedOut)
        }
        assertNull(made)
    }

    @Test
    fun aMissingVoiceFileOrEndedSessionSaysSo() {
        val address = start()
        try {
            ServerClient.forAccount(address, "vxs_old").accountVoiceFile("Gv0ice")
            fail("downloaded with an ended session")
        } catch (e: AccountException) {
            assertTrue(e.signedOut)
        }
        try {
            ServerClient.forAccount(address, session).accountVoiceFile("nope")
            fail("downloaded a voice that is not there")
        } catch (e: AccountException) {
            assertFalse(e.signedOut)
        }
    }

    @Test
    fun accountInfoCarriesTheReplyVoice() {
        val info = AccountInfo.of(Json.parseObject("""{"username":"j","reply_voice":"Maeve","voice_cloning":true}""")!!)
        assertEquals("Maeve", info.replyVoice)
        assertTrue(info.voiceCloning)
        assertEquals(info, AccountInfo.fromJson(AccountInfo.toJson(info)))
        assertEquals("", AccountInfo.of(Json.parseObject("""{"username":"j"}""")!!).replyVoice)
        assertEquals("Me", AccountVoices.cleanName("  Me "))
        assertNull(AccountVoices.cleanName(""))
        assertNull(AccountVoices.cleanName("a\nb"))
    }
}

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
 * Remote agent commands against a stand-in for the account server (`voxops`
 * `remote.rs` in the voxctrl-cloud repository).
 */
class RemotePcTest {
    private val session = "vxs_" + "ef".repeat(32)
    private var server: HttpServer? = null
    private var pc: String? = null
    private var sent: Map<String, Any?>? = null
    private var answer: Pair<Int, String> = 200 to """{"ok":true,"output":"Sent to journal on the PC.","pc":"Desk"}"""

    @After
    fun stop() {
        server?.stop(0)
    }

    private fun HttpExchange.reply(status: Int, body: String) {
        val bytes = body.toByteArray()
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private fun start(): String {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fun signedIn(e: HttpExchange): Boolean {
            if (e.requestHeaders.getFirst("Authorization") == "Bearer $session") return true
            e.reply(401, """{"error":{"message":"Signed out. Sign in again."}}""")
            return false
        }
        http.createContext("/account/v1/me/remote/pc") {
            if (!signedIn(it)) return@createContext
            it.reply(200, """{"pc":${pc ?: "null"}}""")
        }
        http.createContext("/account/v1/me/remote/commands") {
            if (!signedIn(it)) return@createContext
            assertEquals("POST", it.requestMethod)
            sent = Json.parseObject(String(it.requestBody.readBytes()))
            it.reply(answer.first, answer.second)
        }
        http.start()
        server = http
        return "http://127.0.0.1:${http.address.port}"
    }

    @Test
    fun thePcsTargetsAreOfferedApartFromThePhones() {
        val client = ServerClient.forAccount(start(), session)
        assertNull(client.accountRemotePc())
        pc = """{"name":"Desk","targets":[{"name":"journal","description":"Adds a line to my journal"},{"name":"notes"},{"name":" bad"},{"name":"${"x".repeat(70)}"}]}"""
        val got = client.accountRemotePc()!!
        assertEquals("Desk", got.name)
        assertEquals(listOf("journal", "notes", "x".repeat(70)), got.targets.map { it.name })
        val offered = got.offered()
        // Named by the PC's label; no label: its id; too long once prefixed: left out.
        assertEquals(listOf("PC: Adds a line to my journal", "PC: notes"), offered.map { it.name })
        assertEquals("On the user's PC, not this phone: Adds a line to my journal", offered[0].description)
        assertEquals("On the user's PC, not this phone: notes", offered[1].description)
        assertEquals("journal", got.idFor("PC: Adds a line to my journal"))
        assertEquals("notes", got.idFor("PC: notes"))
        assertNull(got.idFor("PC: journal"))
        assertTrue(RemotePc.isPc("PC: journal"))
        assertFalse(RemotePc.isPc(LocalTarget.CLIPBOARD))
        assertEquals("journal", RemotePc.onPc("PC: journal"))
    }

    @Test
    fun theAgentSeesTheCommandsNamesNotTheirIds() {
        val pc = RemotePc(
            "Desk",
            listOf(
                LocalTarget("t_1734101", "Journal"),
                LocalTarget("t_1734102", "Notes"),
                LocalTarget("t_1734103", "notes"),
                LocalTarget("t_1734104", "  Shopping\n list "),
                LocalTarget("t_1734105", "x".repeat(61)),
            ),
        )
        // Repeated and too-long labels fall back to the id, so every name is unique.
        assertEquals(
            listOf("PC: Journal", "PC: t_1734102", "PC: t_1734103", "PC: Shopping list", "PC: t_1734105"),
            pc.offered().map { it.name },
        )
        assertEquals("t_1734101", pc.idFor("PC: Journal"))
        assertEquals("t_1734104", pc.idFor("PC: Shopping list"))
        assertEquals("t_1734103", pc.idFor("PC: t_1734103"))

        // The cache maps back with the PC it last fetched, and strips "PC: " when it has none.
        val cache = RemotePcCache()
        assertEquals("Journal", cache.idFor("PC: Journal"))
        cache.offered("a") { pc }
        assertEquals("t_1734101", cache.idFor("PC: Journal"))
        cache.forget()
        assertEquals("Journal", cache.idFor("PC: Journal"))
    }

    @Test
    fun aCommandGoesToThePcAndItsOutcomeComesBack() {
        val client = ServerClient.forAccount(start(), session, ServerClient.REMOTE_READ_TIMEOUT_MS)
        assertEquals(RemoteOutcome(true, "Sent to journal on the PC."), client.accountRemoteCommand("journal", "Called the plumber"))
        assertEquals(mapOf("target" to "journal", "text" to "Called the plumber"), sent)

        // Refusals are outcomes the agent can speak.
        answer = 409 to """{"error":{"message":"Your PC isn't connected."}}"""
        assertEquals(RemoteOutcome(false, "Your PC isn't connected."), client.accountRemoteCommand("journal", "x"))
        answer = 200 to """{"ok":false,"output":""}"""
        assertEquals(RemoteOutcome(false, "It did not work on the PC."), client.accountRemoteCommand("journal", "x"))

        // Signed out is not: the app signs out.
        try {
            ServerClient.forAccount(server!!.address.let { "http://127.0.0.1:${it.port}" }, "vxs_other").accountRemoteCommand("journal", "x")
            fail("signed out")
        } catch (e: AccountException) {
            assertTrue(e.signedOut)
        }
    }

    @Test
    fun theTargetsAreAskedForAtMostEveryThirtySeconds() {
        var now = 1_000L
        var asked = 0
        val cache = RemotePcCache(clock = { now })
        val fetch = {
            asked++
            RemotePc("Desk", listOf(LocalTarget("journal", "")))
        }
        assertEquals(listOf("PC: journal"), cache.offered("a", fetch).map { it.name })
        assertEquals(listOf("PC: journal"), cache.offered("a", fetch).map { it.name })
        assertEquals(1, asked)
        now += RemotePcCache.FRESH_MS
        cache.offered("a", fetch)
        assertEquals(2, asked)
        cache.offered("b", fetch)
        assertEquals("another account asks again", 3, asked)
        cache.forget()
        cache.offered("b", fetch)
        assertEquals(4, asked)
        // A PC that can't be reached offers nothing, and isn't asked again at once.
        now += RemotePcCache.FRESH_MS
        assertEquals(emptyList<LocalTarget>(), cache.offered("b") { throw AccountException("down") })
        assertEquals(emptyList<LocalTarget>(), cache.offered("b", fetch))
        assertEquals(4, asked)
    }
}

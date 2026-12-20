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
 * Account sign-in against a stand-in for the hosted service's account server
 * (`voxops` `accounts.rs` in the voxctrl-cloud repository), and the rules for
 * what signing in changes and signing out gives back.
 */
class AccountTest {
    private var server: HttpServer? = null
    private val session = "vxs_" + "ab".repeat(32)
    private var agentName = ""
    private var subscriber = true
    private var seen = mutableListOf<String>()
    private var seenBody = ""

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

    private fun view(withToken: Boolean): String {
        val token = if (withToken) "\"session_token\":\"$session\"," else ""
        val hosted = if (!subscriber) {
            "null"
        } else {
            """{"agent":{"url":"https://agent.example.com","token":"vxt_agent","expires_at":"2026-12-18T12:00:00Z","trust_test_attestation":true},
               "speech":{"url":"https://speech.example.com","key":"vxu_user","fingerprint":null}}"""
        }
        return """{$token"account":{"username":"josh","name":"Josh","email":"j@example.com","plan":"tester",
            "status":"${if (subscriber) "active" else "paused"}","subscriber":$subscriber,"agent_name":"$agentName"},
            "hosted":$hosted}"""
    }

    private fun start(): String {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fun signedIn(e: HttpExchange): Boolean {
            if (e.requestHeaders.getFirst("Authorization") == "Bearer $session") return true
            e.reply(401, """{"error":{"message":"Signed out. Sign in again."}}""")
            return false
        }
        http.createContext("/account/v1/login") {
            seen.add("${it.requestMethod} login")
            seenBody = String(it.requestBody.readBytes())
            if (seenBody.contains("\"password\":\"right password\"")) {
                it.reply(200, view(withToken = true))
            } else {
                it.reply(401, """{"error":{"message":"Wrong username or password."}}""")
            }
        }
        http.createContext("/account/v1/me") {
            seen.add("${it.requestMethod} me")
            if (signedIn(it)) it.reply(200, view(withToken = false))
        }
        http.createContext("/account/v1/me/agent-name") {
            seenBody = String(it.requestBody.readBytes())
            seen.add("${it.requestMethod} agent-name")
            if (signedIn(it)) {
                agentName = Json.parseObject(seenBody)?.get("name") as String
                it.reply(200, """{"agent_name":${Json.quote(agentName)}}""")
            }
        }
        http.createContext("/account/v1/me/password") {
            seen.add("${it.requestMethod} password")
            if (signedIn(it)) it.reply(403, """{"error":{"message":"The current password is wrong."}}""")
        }
        http.createContext("/account/v1/logout") {
            seen.add("${it.requestMethod} logout")
            if (signedIn(it)) it.reply(200, "{}")
        }
        http.start()
        server = http
        return "http://127.0.0.1:${http.address.port}"
    }

    @Test
    fun signsInAndReadsTheHostedCredentials() {
        val address = start()
        val reply = ServerClient.forAccount(address, null).accountLogin(" josh ", "right password", "VoxCtrl Keys on Pixel")
        assertEquals(session, reply.sessionToken)
        assertTrue(seenBody.contains("\"username\":\"josh\""))
        assertTrue(seenBody.contains("\"device\":\"VoxCtrl Keys on Pixel\""))
        assertEquals("josh", reply.account.username)
        assertTrue(reply.account.subscriber)
        val creds = reply.credentials!!
        assertEquals("https://speech.example.com/v1", creds.speechEndpoint)
        assertEquals("vxu_user", creds.speech!!.key)
        assertNull(creds.speech!!.fingerprint)
        assertEquals("https://agent.example.com/v1", creds.agentEndpoint)
        assertEquals("vxt_agent", creds.agent!!.token)
        assertTrue(creds.agent!!.trustTestAttestation)
        assertFalse(reply.toString().contains(session))
        assertFalse(creds.toString().contains("vxt_agent"))
    }

    @Test
    fun aWrongPasswordSaysSoAndIsNotASignOut() {
        val address = start()
        try {
            ServerClient.forAccount(address, null).accountLogin("josh", "wrong", "x")
            fail("signed in with a wrong password")
        } catch (e: AccountException) {
            assertEquals("Wrong username or password.", e.message)
            assertFalse(e.signedOut)
        }
    }

    @Test
    fun anEndedSessionIsASignOut() {
        val address = start()
        try {
            ServerClient.forAccount(address, "vxs_old").accountMe()
            fail("a stale session was accepted")
        } catch (e: AccountException) {
            assertTrue(e.signedOut)
            assertEquals("Signed out. Sign in again.", e.message)
        }
    }

    @Test
    fun meRenameChangePasswordAndLogout() {
        val address = start()
        val client = ServerClient.forAccount(address, session)
        assertEquals("josh", client.accountMe().account.username)
        assertEquals("Jarvis", client.accountSetAgentName("Jarvis"))
        assertEquals("Jarvis", client.accountMe().account.agentName)
        try {
            client.accountChangePassword("nope", "a new long password")
            fail("password changed with the wrong current one")
        } catch (e: AccountException) {
            assertEquals("The current password is wrong.", e.message)
            assertFalse(e.signedOut)
        }
        client.accountLogout()
        assertEquals(listOf("GET me", "PUT agent-name", "GET me", "POST password", "POST logout"), seen)
    }

    @Test
    fun aPausedAccountOffersNothingToUse() {
        subscriber = false
        val address = start()
        val reply = ServerClient.forAccount(address, session).accountMe()
        assertTrue(reply.account.paused)
        assertNull(reply.credentials)
    }

    @Test
    fun aServerWithoutAccountsSaysSo() {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.start()
        server = http
        try {
            ServerClient.forAccount("http://127.0.0.1:${http.address.port}", null).accountLogin("a", "b", "c")
            fail("no account server, yet signed in")
        } catch (e: AccountException) {
            assertEquals("This server doesn't offer VoxCtrl accounts. Check the address.", e.message)
        }
    }

    @Test
    fun speechErrorAndPartialCredentials() {
        val reply = AccountReply.parse(
            """{"account":{"username":"a","subscriber":true,"status":"active","agent_name":""},
               "hosted":{"agent":{"url":"https://agent.example.com","token":"t","expires_at":"2026-12-18T12:00:00Z"},"speech":null,
               "speech_error":"Speech isn't available right now. Try again later."}}""",
        )
        assertEquals("Speech isn't available right now. Try again later.", reply.speechError)
        assertNull(reply.credentials!!.speech)
        assertEquals("", reply.account.agentName)
    }

    // ── What signing in changes ──────────────────────────────────────────────

    private val own = HostedSettings(
        speechEndpoint = "http://homeserver:8787/v1",
        speechKey = "vx_home",
        speechFingerprint = null,
        agentHosted = false,
        agentEndpoint = "",
        agentKey = null,
        trustTestAttestation = false,
    )

    private val both = HostedCredentials(
        HostedCredentials.Agent("https://agent.example.com", "vxt_1", null, false),
        HostedCredentials.Speech("https://speech.example.com", "vxu_1", "ab".repeat(32)),
    )

    @Test
    fun signingInAppliesAndSigningOutRestores() {
        val on = HostedMode.reconcile(own, null, both)
        assertEquals(own, on.backup)
        assertTrue(on.managesSpeech && on.managesAgent)
        assertEquals("https://speech.example.com/v1", on.settings.speechEndpoint)
        assertEquals("ab".repeat(32), on.settings.speechFingerprint)
        assertTrue(on.settings.agentHosted)
        assertEquals("https://agent.example.com/v1", on.settings.agentEndpoint)
        assertEquals("vxt_1", on.settings.agentKey)

        // A renewal: a fresh token, and the backup is still the user's own settings.
        val renewed = HostedMode.reconcile(on.settings, on.backup, both.copy(agent = both.agent!!.copy(token = "vxt_2")))
        assertEquals(own, renewed.backup)
        assertEquals("vxt_2", renewed.settings.agentKey)

        val off = HostedMode.reconcile(renewed.settings, renewed.backup, null)
        assertEquals(own, off.settings)
        assertNull(off.backup)
        assertTrue(off.ended)
    }

    @Test
    fun aPartTheAccountStopsOfferingComesBack() {
        val on = HostedMode.reconcile(own, null, both)
        val speechDown = HostedMode.reconcile(on.settings, on.backup, both.copy(speech = null))
        assertFalse(speechDown.managesSpeech)
        assertEquals(own.speechEndpoint, speechDown.settings.speechEndpoint)
        assertEquals(own.speechKey, speechDown.settings.speechKey)
        assertEquals("vxt_1", speechDown.settings.agentKey)
        assertEquals(own, speechDown.backup)
    }

    @Test
    fun signingOutWhenNothingWasAppliedChangesNothing() {
        val r = HostedMode.reconcile(own, null, null)
        assertEquals(own, r.settings)
        assertFalse(r.ended)
    }

    @Test
    fun theBackupSurvivesJson() {
        val withNulls = own.copy(speechKey = null)
        assertEquals(own, HostedSettings.fromJson(own.toJson()))
        assertEquals(withNulls, HostedSettings.fromJson(withNulls.toJson()))
        val info = AccountInfo("josh", "Josh \"J\"", null, "tester", "active", true, "Vox")
        assertEquals(info, AccountInfo.fromJson(AccountInfo.toJson(info)))
    }

    // ── Rules ────────────────────────────────────────────────────────────────

    @Test
    fun aPasswordOnlyGoesEncrypted() {
        assertEquals("https://vox.example.com", AccountRules.server("vox.example.com"))
        assertEquals("https://vox.example.com:10000", AccountRules.server("https://vox.example.com:10000/v1"))
        assertEquals("http://127.0.0.1:8092", AccountRules.server("http://127.0.0.1:8092"))
        assertEquals("http://10.0.2.2:8092", AccountRules.server("http://10.0.2.2:8092"))
        assertEquals("http://[::1]:40123", AccountRules.server("http://[::1]:40123"))
        for (bad in listOf("http://vox.example.com", "http://localhost.evil.com", "", "ftp://x")) {
            try {
                AccountRules.server(bad)
                fail("accepted $bad")
            } catch (_: AccountException) {
            }
        }
    }

    @Test
    fun theAccountServerDefaultsToTheHostedAgent() {
        assertEquals("https://agent.example.com", AccountRules.defaultServer(true, "https://agent.example.com/v1"))
        assertEquals("https://cloud.voxctrl.com", AccountRules.defaultServer(false, "https://agent.example.com/v1"))
        assertEquals("https://cloud.voxctrl.com", AccountRules.defaultServer(true, ""))
    }

    @Test
    fun agentNames() {
        assertEquals("Jarvis", AccountRules.agentName("  Jarvis "))
        for (bad in listOf("", "   ", "x".repeat(41), "a\nb")) {
            try {
                AccountRules.agentName(bad)
                fail("accepted '$bad'")
            } catch (_: AccountException) {
            }
        }
    }

    @Test
    fun renewal() {
        val hour = 60L * 60 * 1000
        val now = java.time.Instant.parse("2026-12-11T12:00:00Z").toEpochMilli()
        assertFalse(AccountRules.renewalDue(now - hour, now, "2026-12-18T12:00:00Z"))
        assertTrue(AccountRules.renewalDue(now - 6 * hour, now, "2026-12-18T12:00:00Z"))
        assertTrue(AccountRules.renewalDue(now - hour, now, "2026-12-12T06:00:00Z"))
        assertTrue(AccountRules.renewalDue(now - hour, now, "2026-12-12T06:00:00+00:00"))
        assertFalse(AccountRules.renewalDue(now - hour, now, "not a time"))
        assertTrue(AccountRules.renewalDue(now + hour, now, null)) // the clock went back
        // A day-long token renewed an hour ago is not due again; one 6 hours old is.
        assertFalse(AccountRules.renewalDue(now - hour, now, "2026-12-12T11:00:00Z"))
        assertTrue(AccountRules.renewalDue(now - hour, now, "2026-12-12T06:00:00Z"))
    }

    @Test
    fun aRefusedTokenIsRenewedOnlyForTheAccountsAgentBeforeTheTurnStarts() {
        assertTrue(AccountRules.renewOnRefusal(Failure.UNAUTHORIZED, managesAgent = true, started = false))
        assertFalse(AccountRules.renewOnRefusal(Failure.UNAUTHORIZED, managesAgent = true, started = true))
        assertFalse(AccountRules.renewOnRefusal(Failure.UNAUTHORIZED, managesAgent = false, started = false))
        assertFalse(AccountRules.renewOnRefusal(Failure.UNREACHABLE, managesAgent = true, started = false))
        assertFalse(AccountRules.renewOnRefusal(null, managesAgent = true, started = false))
    }

    @Test
    fun ownAgentNeedsNoAccountVoxAiNeedsASubscriber() {
        val active = AccountInfo("ada", null, null, "plus", "active", subscriber = true, agentName = "")
        // Your own agent (the VoxCtrl server's, or a hosted address you entered): no account needed.
        assertTrue(AccountRules.agentUnlocked(signedIn = false, info = null, managesAgent = false))
        assertTrue(AccountRules.agentUnlocked(signedIn = false, info = active, managesAgent = true)) // signed out, flags left over
        assertTrue(AccountRules.agentUnlocked(signedIn = true, info = active.copy(subscriber = false), managesAgent = false))
        assertTrue(AccountRules.agentUnlocked(signedIn = true, info = active.copy(status = "paused"), managesAgent = false))
        // Vox AI, the account's agent: subscribers only.
        assertTrue(AccountRules.agentUnlocked(signedIn = true, info = active, managesAgent = true))
        assertFalse(AccountRules.agentUnlocked(signedIn = true, info = null, managesAgent = true))
        assertFalse(AccountRules.agentUnlocked(signedIn = true, info = active.copy(subscriber = false), managesAgent = true))
        assertFalse(AccountRules.agentUnlocked(signedIn = true, info = active.copy(status = "paused"), managesAgent = true))
    }
}

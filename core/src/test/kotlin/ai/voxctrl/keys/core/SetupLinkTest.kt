package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64

class SetupLinkTest {
    private val token = "eyJhbGciOiJFZERTQSJ9.eyJzdWIiOiJ0In0.c2ln"
    private val agentOnly = SetupLink(SetupLink.Agent("https://agent.example.ts.net", token, "Vox"), null, true, "VoxCtrl cloud preview")

    private fun code(json: String) = SetupLink.PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())

    private fun refused(text: String, containing: String) {
        try {
            SetupLink.parse(text)
            fail("expected a refusal for $text")
        } catch (e: SetupException) {
            assertTrue(e.message, e.message!!.contains(containing))
        }
    }

    @Test
    fun `the link, any https link with the code in its fragment, and the bare code all read the same`() {
        val c = SetupLink.encode(agentOnly)
        for (text in listOf("voxkeys://setup#$c", "https://jrufer.com/voxctrl/setup#$c", c, "  $c\n")) {
            val link = SetupLink.parse(text)
            assertEquals(agentOnly, link)
            assertEquals("https://agent.example.ts.net/v1", link.agentEndpoint)
            assertTrue(SetupLink.looksLikeOne(text))
        }
        assertFalse(SetupLink.looksLikeOne("https://agent.example.ts.net"))
        assertFalse(SetupLink.looksLikeOne("vxpair_abc"))
    }

    @Test
    fun `a server pairing code comes along`() {
        val server = PairingCode("box.tailnet.ts.net", 8000, "srv-key", "a".repeat(64))
        val link = SetupLink.parse(SetupLink.encode(SetupLink(null, server, false, null)))
        assertEquals(server, link.server)
        assertEquals("https://box.tailnet.ts.net:8000/v1", link.serverEndpoint)
        assertNull(link.agent)
        assertFalse(link.trustTestAttestation)
    }

    @Test
    fun `unknown keys are ignored and a newer version asks for an update`() {
        val ok = SetupLink.parse(code("""{"v":1,"agent":{"url":"agent.example.com","token":"k123","later":1},"speech":{}}"""))
        assertEquals("agent.example.com", ok.agent!!.url)
        refused(code("""{"v":2,"agent":{"url":"agent.example.com","token":"k"}}"""), "newer VoxCtrl Keys")
    }

    @Test
    fun `what can't be used is refused with a reason`() {
        refused("https://agent.example.com", "not a VoxCtrl Keys setup link")
        refused("voxkeys://setup#vxsetup_%%%", "damaged")
        refused(code("""{"v":1}"""), "nothing to set up")
        refused(code("""{"agent":{"url":"a.example.com","token":"k"}}"""), "damaged")
        refused(code("""{"v":1,"agent":{"url":"agent.example.com","token":""}}"""), "Enter the agent's key")
        refused(code("""{"v":1,"agent":{"url":"http://agent.example.com","token":"k"}}"""), "https://")
        refused(code("""{"v":1,"server":"vxpair_bad"}"""), "VoxCtrl server")
        val noHost = PairingCode.PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString("""{"p":8000}""".toByteArray())
        refused(code("""{"v":1,"server":"$noHost"}"""), "no address")
    }

    @Test
    fun `a private address may be plain http, as a home server is`() {
        val link = SetupLink.parse(code("""{"v":1,"agent":{"url":"http://100.101.102.103:8080","token":"k"}}"""))
        assertEquals("http://100.101.102.103:8080/v1", link.agentEndpoint)
    }

    @Test
    fun `the token never shows in a printed link`() {
        assertFalse(SetupLink.parse(SetupLink.encode(agentOnly)).toString().contains(token))
    }
}

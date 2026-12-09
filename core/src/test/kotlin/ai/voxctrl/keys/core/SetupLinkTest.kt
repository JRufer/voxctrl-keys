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
    fun `a VoxCtrl server comes along, behind ordinary https or pinned`() {
        val server = SetupLink.Server("https://voxctrl.tailnet.ts.net/v1", "srv-key", null)
        val link = SetupLink.parse(SetupLink.encode(SetupLink(null, server, false, null)))
        assertEquals(server, link.server)
        assertEquals("https://voxctrl.tailnet.ts.net/v1", link.serverEndpoint)
        assertNull(link.agent)
        assertFalse(link.trustTestAttestation)
        assertFalse(link.server.toString().contains("srv-key"))

        val pinned = SetupLink.parse(code("""{"v":1,"server":{"url":"box.lan:8787","key":"k","fingerprint":"${"A".repeat(64)}"}}"""))
        assertEquals(SetupLink.Server("https://box.lan:8787/v1", "k", "a".repeat(64)), pinned.server)
    }

    @Test
    fun `a server pairing code with an address is still accepted`() {
        val pairing = PairingCode.PREFIX + Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"h":"box.tailnet.ts.net","p":8000,"k":"srv-key","f":"${"a".repeat(64)}"}""".toByteArray())
        val link = SetupLink.parse(code("""{"v":1,"server":"$pairing"}"""))
        assertEquals(SetupLink.Server("https://box.tailnet.ts.net:8000/v1", "srv-key", "a".repeat(64)), link.server)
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
        refused(code("""{"v":1,"server":{"key":"k"}}"""), "no address")
        refused(code("""{"v":1,"server":{"url":"http://voxctrl.example.com","key":"k"}}"""), "in the clear")
        refused(code("""{"v":1,"server":{"url":"http://box.lan:8787","fingerprint":"${"a".repeat(64)}"}}"""), "https://")
        refused(code("""{"v":1,"server":{"url":"https://box.lan","fingerprint":"abc"}}"""), "damaged")
        refused(code("""{"v":1,"server":7}"""), "damaged")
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

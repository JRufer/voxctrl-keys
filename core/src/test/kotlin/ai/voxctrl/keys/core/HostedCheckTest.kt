package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Save and test's green or red answer for a hosted agent, and its reason. */
class HostedCheckTest {
    @Test
    fun `missing or malformed settings are caught before anything is sent`() {
        assertEquals("Enter the agent's address.", HostedCheck.ofInput(" ", "k")!!.message)
        assertEquals("Enter the agent's key.", HostedCheck.ofInput("agent.example.com", " ")!!.message)
        assertTrue(HostedCheck.ofInput("not an address", "k")!!.message.contains("is not a web address"))
        assertTrue(HostedCheck.ofInput("agent.example.com", "abc def")!!.message.contains("space"))
        assertNull(HostedCheck.ofInput("agent.example.com", "vxa-phone-1"))
        assertNull(HostedCheck.ofInput("http://100.64.0.5:8080", "eyJ.a.b"))
    }

    @Test
    fun `a usable agent is green and says when requests are encrypted`() {
        val caps = HostedCapabilities("voxagent", true, "dev", true, false, sealed = true)
        val ok = HostedCheck.ofStatus(AgentStatus(true, "Vox", setOf("type"), caps, null))
        assertTrue(ok.ok)
        assertEquals("Vox accepted the key and is ready. Requests are end-to-end encrypted.", ok.message)
        val plain = HostedCheck.ofStatus(AgentStatus(true, "Vox", setOf("type"), caps.copy(sealed = false), null))
        assertEquals("Vox accepted the key and is ready.", plain.message)
    }

    @Test
    fun `an unusable agent is red with its problem`() {
        val bad = HostedCheck.ofStatus(AgentStatus(false, "Vox", emptySet(), null, SealedSession.TEST_QUOTE_UNTRUSTED))
        assertFalse(bad.ok)
        assertEquals(SealedSession.TEST_QUOTE_UNTRUSTED, bad.message)
    }

    @Test
    fun `failures say what to do`() {
        val address = "https://agent.example.com/v1"
        assertEquals(
            "Could not reach agent.example.com. Check the address, and that the service is running and reachable from this phone.",
            HostedCheck.ofFailure(ServerException(Failure.UNREACHABLE, "x"), address).message,
        )
        assertEquals(
            "Vox did not accept the key: The token has expired.",
            HostedCheck.ofFailure(ServerException(Failure.UNAUTHORIZED, "Vox did not accept the key: The token has expired."), address).message,
        )
        assertEquals(
            "The agent answered with an error.",
            HostedCheck.ofFailure(ServerException(Failure.SERVER_ERROR, ""), address).message,
        )
        assertFalse(HostedCheck.ofFailure(ServerException(Failure.BUSY, "Busy."), address).ok)
    }
}

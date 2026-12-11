package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules are VoxCtrl's `voxctrl-commands` crate, which has its own tests;
 * these check that the keyboard reaches that code through JNI and reads its
 * answers right, with a sample of the same cases.
 */
class AgentCommandTest {
    private fun send(text: String) = AgentCommand.Send(text, newConversation = false)

    @Test
    fun theLibraryIsLoaded() {
        assertTrue("libvoxcommands was not loaded", VoxCommands.available)
    }

    @Test
    fun heyAndTheNameSendsWhateverFollows() {
        assertEquals(send("what's on my calendar today?"), AgentCommand.parse("Hey Carl, what's on my calendar today?", "Carl"))
        assertEquals(send("Turn off the lights"), AgentCommand.parse("Okay, hey Carl. Turn off the lights", "Carl"))
        assertEquals(send("what's the time"), AgentCommand.parse("Hey Karl, what's the time", "Carl", listOf("Karl")))
        // With no name, "Hey Vox" is the agent's.
        assertEquals(send("what's on my calendar?"), AgentCommand.parse("Hey Vox, what's on my calendar?", ""))
    }

    @Test
    fun heyAndTheNameWithACommand() {
        assertEquals(AgentCommand.Stop, AgentCommand.parse("Hey Carl, stop.", "Carl"))
        assertEquals(AgentCommand.End, AgentCommand.parse("Hey Carl, we're done.", "Carl"))
        assertEquals(
            AgentCommand.Send("What's on my calendar?", newConversation = true),
            AgentCommand.parse("Hey Carl, new conversation. What's on my calendar?", "Carl"),
        )
        assertEquals(send("finish the report outline"), AgentCommand.parse("Hey Carl, finish the report outline", "Carl"))
    }

    @Test
    fun voxControlStillReachesANamedAgent() {
        assertEquals(send("hello"), AgentCommand.parse("Vox Control, tell Carl hello", "Carl"))
        assertEquals(
            AgentCommand.Reply("yes, use the second one"),
            AgentCommand.parse("Vox Control, reply to Hermes: yes, use the second one", "Hermes"),
        )
        assertEquals(AgentCommand.End, AgentCommand.parse("Vox Control, done with Hermes.", "Hermes"))
        assertEquals(send("the build is green"), AgentCommand.parse("Hey Vaughn, tell Hermes the build is green", "Hermes"))
    }

    @Test
    fun ordinaryDictationIsLeftAlone() {
        for (said in listOf(
            "Carl, what's the weather",
            "I said hey Carl to him",
            "Hey Vox, hello",
            "Tell Carl the build is green",
            "Vox Control, tell Hermes what time it is",
        )) {
            assertNull(said, AgentCommand.parse(said, "Carl"))
        }
    }

    @Test
    fun yesAndNoForApprovals() {
        assertEquals(true, AgentCommand.parseYesNo("yes, go ahead"))
        assertEquals(false, AgentCommand.parseYesNo("don't do it"))
        assertNull(AgentCommand.parseYesNo("maybe"))
    }

    @Test
    fun theWakePhraseIsFoundWhereverItIsSaid() {
        assertEquals(" tell Carl hi", AgentCommand.afterWakeWord("Vox Control tell Carl hi", "Carl"))
        assertEquals(" what time is it", AgentCommand.afterWakeWord("Hey Carl what time is it", "Carl"))
        assertNull(AgentCommand.afterWakeWord("Hey Vox what time is it", "Carl"))
        assertNull(AgentCommand.afterWakeWord("They voxelize notes and models", "Carl"))
    }

    @Test
    fun theNameAndWhatTheAgentIsTold() {
        assertEquals("Carl", VoxCommands.wakeName(" Carl "))
        assertEquals("Vox", VoxCommands.wakeName(""))
        assertTrue(VoxCommands.identity("Carl").startsWith("Your name is Carl."))
    }
}

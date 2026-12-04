package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The same cases as `agent_command.rs` in the VoxCtrl repository: a phrase
 * that reaches Hermes from the desktop must reach it from the phone.
 */
class AgentCommandTest {
    private fun send(text: String) = AgentCommand.Send(text, newConversation = false)

    @Test
    fun theWaysPeopleSaySendThisToHermes() {
        for (said in listOf(
            "Hey Vox, send this to Hermes: check whether the backup ran",
            "Hey Vox tell Hermes check whether the backup ran",
            "hey vox, ask hermes, check whether the backup ran",
            "Vox Control, can you please send this to Hermes. check whether the backup ran",
            "Okay, hey Vox, message Hermes check whether the backup ran",
            "VoxCtrl Hermes, check whether the backup ran",
        )) {
            assertEquals(said, send("check whether the backup ran"), AgentCommand.parse(said, "Hermes"))
        }
    }

    @Test
    fun mishearingsOfTheNameStillReachIt() {
        for (said in listOf(
            "Hey Vox, tell her mess the build is green",
            "Hey Vox, tell Hermies the build is green",
            "Hey Vox, tell Hermès the build is green",
            "Hey Vox, tell Hermis the build is green",
            "Hey box, tell Hermes the build is green",
        )) {
            assertEquals(said, send("the build is green"), AgentCommand.parse(said, "Hermes"))
        }
    }

    @Test
    fun repliesNewConversationsEndingsAndStops() {
        assertEquals(
            AgentCommand.Reply("yes, use the second one"),
            AgentCommand.parse("Hey Vox, reply to Hermes: yes, use the second one", "Hermes"),
        )
        assertEquals(
            AgentCommand.Send("What's on my calendar?", newConversation = true),
            AgentCommand.parse("Hey Vox, new Hermes conversation. What's on my calendar?", "Hermes"),
        )
        assertEquals(
            AgentCommand.Send("what's on my calendar", newConversation = true),
            AgentCommand.parse("Hey Vox, start a new conversation with Hermes, what's on my calendar", "Hermes"),
        )
        for (said in listOf("Hey Vox, done with Hermes.", "Hey Vox, end the Hermes conversation", "hey vox goodbye hermes")) {
            assertEquals(said, AgentCommand.End, AgentCommand.parse(said, "Hermes"))
        }
        for (said in listOf("Hey Vox, stop.", "Hey Vox stop talking", "Vox control, be quiet")) {
            assertEquals(said, AgentCommand.Stop, AgentCommand.parse(said, "Hermes"))
        }
    }

    @Test
    fun ordinaryDictationAndOtherCommandsAreLeftAlone() {
        for (said in listOf(
            "Tell Hermes the build is green",
            "I asked Hermes about it yesterday",
            "Hey Vox, notes I emailed Hermes yesterday about the build",
            "Hey Vox, add this to my notes: tell Hermes about the build",
            "Hey Vox, tell Hermes",
            "Hey Vox, stop the presses and tell everyone",
        )) {
            assertNull(said, AgentCommand.parse(said, "Hermes"))
        }
    }

    @Test
    fun anotherAgentNameWorksTheSameWay() {
        assertEquals(send("what time it is"), AgentCommand.parse("Hey Vox, ask Jarvis what time it is", "Jarvis"))
        assertEquals(send("what time it is"), AgentCommand.parse("Hey Vox, ask Jarvas what time it is", "Jarvis"))
        assertNull(AgentCommand.parse("Hey Vox, tell all of them hello", "Al"))
    }

    @Test
    fun yesAndNoForApprovals() {
        for (yes in listOf("Yes.", "yeah", "Approve", "Go ahead.", "Okay", "yes, go ahead")) {
            assertEquals(yes, true, AgentCommand.parseYesNo(yes))
        }
        for (no in listOf("No.", "nope", "Deny", "don't do it", "Cancel.")) {
            assertEquals(no, false, AgentCommand.parseYesNo(no))
        }
        for (neither in listOf("", "yes and also delete the logs", "what does that do", "maybe")) {
            assertNull(neither, AgentCommand.parseYesNo(neither))
        }
    }

    @Test
    fun theWakeWordIsFoundWhereverItIsSaid() {
        assertEquals(" tell Hermes hi", AgentCommand.afterWakeWord("Hey Vox tell Hermes hi"))
        assertEquals(", notes buy milk", AgentCommand.afterWakeWord("So, VoxCtrl, notes buy milk"))
        assertNull(AgentCommand.afterWakeWord("They voxelize notes and models"))
        assertNull(AgentCommand.afterWakeWord("an ordinary sentence"))
    }
}

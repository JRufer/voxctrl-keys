package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The VoxCtrl desktop app's tests for the same rules (crates/voxctrl-text/src/lib.rs), case for case. */
class TranscriptGuardTest {
    @Test
    fun aWordLoopedByADecoderIsCollapsedToOne() {
        val looped = "send it to ${"the ".repeat(40)}team"
        assertEquals("send it to the team", TranscriptGuard.collapseRepetitionLoops(looped))
        assertTrue(TranscriptGuard.hasRepetitionLoop(looped))
    }

    @Test
    fun aLoopedPhraseIsCollapsedToOne() {
        assertEquals(
            "I think so. And then we left.",
            TranscriptGuard.collapseRepetitionLoops("I think so. I think so. I think so. I think so. And then we left."),
        )
        assertEquals("thank you", TranscriptGuard.collapseRepetitionLoops("thank you thank you thank you thank you"))
    }

    @Test
    fun whatPeopleActuallySayIsLeftAlone() {
        for (said in listOf(
            "no no no no, that is not what I meant",
            "it was very very very very good",
            "ha ha ha ha",
            "bye bye, bye bye, see you",
            "that that is is that that is not is not",
            "one two three one two three one two three",
            "",
        )) {
            assertSame("changed: $said", said, TranscriptGuard.collapseRepetitionLoops(said))
            assertFalse("flagged: $said", TranscriptGuard.hasRepetitionLoop(said))
        }
    }

    @Test
    fun caseAndPunctuationDoNotHideALoop() {
        assertEquals("OKAY! Let's go.", TranscriptGuard.collapseRepetitionLoops("Okay, okay okay. Okay okay OKAY! Let's go."))
    }

    @Test
    fun aTranscriptWithoutALoopKeepsItsSpacing() {
        val said = "first line\nsecond  line"
        assertEquals(said, TranscriptGuard.collapseRepetitionLoops(said))
    }

    @Test
    fun severalLoopsInOneTranscriptAreEachCollapsed() {
        val looped = "${"so ".repeat(9)}and then ${"we went ".repeat(6)}done"
        assertEquals("so and then we went done", TranscriptGuard.collapseRepetitionLoops(looped))
    }

    @Test
    fun collapsingIsIdempotent() {
        val once = TranscriptGuard.collapseRepetitionLoops("start ${"loop ".repeat(30)}end")
        assertEquals(once, TranscriptGuard.collapseRepetitionLoops(once))
    }

    @Test
    fun silenceHallucinationsAreDropped() {
        // crates/voxctrl-inference/src/postprocess.rs test_silence_hallucinations
        assertTrue(TranscriptGuard.isSilenceHallucination("Thank you."))
        assertTrue(TranscriptGuard.isSilenceHallucination("  thanks for watching!"))
        assertTrue(TranscriptGuard.isSilenceHallucination("Thank you for watching"))
        assertFalse(TranscriptGuard.isSilenceHallucination("Thank you for the update."))
        assertEquals("", TranscriptGuard.clean(" Thank you. "))
        assertEquals("send it to the team", TranscriptGuard.clean(" send it to ${"the ".repeat(9)}team "))
        assertEquals("Hello there.", TranscriptGuard.clean("Hello there."))
    }
}

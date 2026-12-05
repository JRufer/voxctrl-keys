package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveTranscriptTest {
    @Test
    fun showsEachAnswerWhileTheyAgree() {
        val live = LiveTranscript()
        assertEquals("Send the", live.update("Send the"))
        assertEquals("Send the report", live.update("Send the report"))
        assertEquals("Send the report to Dana.", live.update("Send the report to Dana."))
    }

    @Test
    fun wordsTwoAnswersAgreedOnAreNotTakenBackByAWorseAnswer() {
        val live = LiveTranscript()
        live.update("Meet me at the")
        live.update("Meet me at the station")
        // A misheard clip that loses the start keeps what was settled.
        assertEquals("Meet me at the station at noon", live.update("the station at noon"))
        // One that rewrites it wholesale does not erase it either.
        assertNull(live.update("Mid me add a stay shun at noon"))
        assertEquals("Meet me at the station at noon", live.text)
    }

    @Test
    fun startsAgainWhenTheSettledWordsWereTheMistake() {
        val live = LiveTranscript()
        live.update("Recognize speech")
        live.update("Recognize speech")
        assertNull(live.update("Wreck a nice beach"))
        assertEquals("Wreck a nice beach today", live.update("Wreck a nice beach today"))
    }

    @Test
    fun theWordsAfterTheSettledOnesStillChange() {
        val live = LiveTranscript()
        live.update("I think we")
        live.update("I think we should go")
        assertEquals("I think we should know", live.update("I think we should know"))
        assertEquals("I think we should know tomorrow", live.update("I think we should know tomorrow"))
    }

    @Test
    fun takesTheNewestPunctuationForSettledWords() {
        val live = LiveTranscript()
        live.update("Hello. There")
        live.update("Hello. There is")
        assertEquals("Hello, there is a problem.", live.update("Hello, there is a problem."))
    }

    @Test
    fun ignoresWhatModelsSayForSilence() {
        val live = LiveTranscript()
        assertNull(live.update("Thank you."))
        assertNull(live.update("[BLANK_AUDIO]"))
        assertNull(live.update("  (music)  "))
        assertNull(live.update(""))
        assertEquals("Call home", live.update("[BLANK_AUDIO] Call home"))
        assertEquals("Call home", live.text)
    }
}

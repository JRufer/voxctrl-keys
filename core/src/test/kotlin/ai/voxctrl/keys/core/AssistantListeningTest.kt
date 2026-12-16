package ai.voxctrl.keys.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantListeningTest {
    @Test
    fun aRecordingTheUserStartedNeverStopsByItself() {
        for (heard in listOf(true, false)) {
            for (ms in listOf(0L, 1_600L, 7_000L, 60_000L, 290_000L)) {
                assertFalse("heard=$heard ms=$ms", AssistantListening.givesUp(startedByUser = true, heardSpeech = heard, listeningMs = ms))
            }
        }
    }

    @Test
    fun anAutomaticListenWithNothingSaidGivesUp() {
        assertFalse(AssistantListening.givesUp(startedByUser = false, heardSpeech = false, listeningMs = 6_999L))
        assertTrue(AssistantListening.givesUp(startedByUser = false, heardSpeech = false, listeningMs = AssistantListening.NOTHING_SAID_MS))
    }

    @Test
    fun anAutomaticListenOnceSpokenRunsUntilTheTap() {
        // A pause after speech used to end the recording at 1.6 s.
        for (ms in listOf(1_600L, 7_000L, 60_000L)) {
            assertFalse(AssistantListening.givesUp(startedByUser = false, heardSpeech = true, listeningMs = ms))
        }
    }
}

package ai.voxctrl.keys.core

import ai.voxctrl.keys.core.StopPress.Stage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StopPressTest {
    @Test
    fun theFirstPressWhileSpeakingOnlySilences() {
        for (stage in Stage.entries) {
            assertTrue(stage.name, StopPress.silencesOnly(stage, speaking = true, silenced = false, speakReplies = true))
        }
    }

    @Test
    fun theFirstPressBetweenSentencesStillOnlySilences() {
        // Nothing plays this instant, but the rest of the reply would be read aloud.
        assertTrue(StopPress.silencesOnly(Stage.REPLYING, speaking = false, silenced = false, speakReplies = true))
        assertTrue(StopPress.silencesOnly(Stage.WORKING, speaking = false, silenced = false, speakReplies = true))
    }

    @Test
    fun theSecondPressStopsTheRun() {
        for (stage in Stage.entries) {
            assertFalse(stage.name, StopPress.silencesOnly(stage, speaking = false, silenced = true, speakReplies = true))
        }
    }

    @Test
    fun withNothingToHearThePressStopsTheRun() {
        assertFalse(StopPress.silencesOnly(Stage.REPLYING, speaking = false, silenced = false, speakReplies = false))
        assertFalse(StopPress.silencesOnly(Stage.WORKING, speaking = false, silenced = false, speakReplies = false))
        assertFalse(StopPress.silencesOnly(Stage.WRITING, speaking = false, silenced = false, speakReplies = true))
        assertFalse(StopPress.silencesOnly(Stage.APPROVAL, speaking = false, silenced = false, speakReplies = true))
    }
}

package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PauseSendTest {
    private val chunk = Wav.SAMPLE_RATE / 10 // the recorder's tenth of a second

    /** Feeds [levels], one per chunk; returns the chunk index (from 0) that sent, or -1. */
    private fun run(pause: PauseSend, levels: List<Float>, startAt: Int = 0): Int {
        var total = startAt
        var sentAt = -1
        levels.forEachIndexed { i, level ->
            total += chunk
            if (pause.push(total, level)) {
                assertEquals("sent twice", -1, sentAt)
                sentAt = i
            }
        }
        return sentAt
    }

    private fun quiet(n: Int) = List(n) { 0.05f }
    private fun speech(n: Int) = List(n) { 0.6f }

    @Test
    fun twoSecondsOfQuietAfterAQuestionSends() {
        val sentAt = run(PauseSend(2_000), quiet(5) + speech(15) + quiet(30))
        // Speech ends after chunk 19; twenty quiet chunks later is chunk 39.
        assertEquals(39, sentAt)
    }

    @Test
    fun aShorterPauseInsideTheQuestionDoesNotSend() {
        val levels = speech(10) + quiet(19) + speech(10) + quiet(5)
        assertEquals(-1, run(PauseSend(2_000), levels))
    }

    @Test
    fun nothingSaidNeverSends() {
        assertEquals(-1, run(PauseSend(2_000), quiet(600)))
    }

    @Test
    fun aClickBeforeSpeakingIsNotAQuestion() {
        // One loud chunk (0.1 s) is under the 0.3 s of speech needed.
        assertEquals(-1, run(PauseSend(2_000), quiet(3) + speech(1) + quiet(100)))
        assertTrue(run(PauseSend(2_000), quiet(3) + speech(3) + quiet(30)) >= 0)
    }

    @Test
    fun noiseAsLoudAsSpeechNeverPauses() {
        assertEquals(-1, run(PauseSend(2_000), speech(600)))
    }

    @Test
    fun sendsOnlyOnce() {
        val pause = PauseSend(500)
        assertTrue(run(pause, speech(5) + quiet(10)) >= 0)
        assertEquals(-1, run(pause, speech(5) + quiet(10), startAt = 15 * chunk))
    }

    @Test
    fun thePauseIsKeptBetweenHalfASecondAndFive() {
        assertEquals(4 + 5, run(PauseSend(100), speech(5) + quiet(20)))
        assertEquals(4 + 50, run(PauseSend(60_000), speech(5) + quiet(100)))
    }

    @Test
    fun unevenChunksCountBySamples() {
        val pause = PauseSend(2_000)
        assertFalse(pause.push(8_000, 0.7f)) // half a second of speech in one read
        assertFalse(pause.push(8_000 + 31_999, 0.0f))
        assertTrue(pause.push(8_000 + 32_000, 0.0f))
    }

    // One setting from the two there were before 0.45.0.
    private fun merged(agent: Pair<Boolean, Int>, handsFree: Pair<Boolean, Int>) = PauseSend.merge(
        PauseSend.Setting(agent.first, agent.second),
        PauseSend.Setting(handsFree.first, handsFree.second),
    )

    @Test
    fun theMergedSettingIsOnIfEitherWas() {
        assertEquals(PauseSend.Setting(false, 2_000), merged(false to 2_000, false to 1_500))
        assertEquals(PauseSend.Setting(true, 3_000), merged(true to 3_000, false to 1_500))
        assertEquals(PauseSend.Setting(true, 1_500), merged(false to 2_000, true to 1_500))
    }

    @Test
    fun withBothOnTheLongerPauseIsKept() {
        assertEquals(PauseSend.Setting(true, 2_000), merged(true to 2_000, true to 1_500))
        assertEquals(PauseSend.Setting(true, 4_000), merged(true to 2_000, true to 4_000))
    }

    @Test
    fun aMergedPauseStaysWithinTheLimits() {
        assertEquals(PauseSend.Setting(true, 5_000), merged(false to 2_000, true to 9_000))
        assertEquals(PauseSend.Setting(true, 500), merged(true to 100, false to 1_500))
    }
}

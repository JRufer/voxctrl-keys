package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** The same cases as the desktop app's `voice_sample` tests, so the two judge alike. */
class VoiceSampleTest {
    /** Speech-like bursts ([talk] seconds on, 0.3 s off) over a quiet hiss. */
    private fun talking(seconds: Double, talk: Double, level: Double): ShortArray {
        val n = (seconds * 16_000).toInt()
        var seed = 1L
        return ShortArray(n) { i ->
            seed = (seed * 1_664_525 + 1_013_904_223) and 0xFFFF_FFFFL
            val hiss = ((seed shr 9).toDouble() / (1L shl 23) - 1.0) * 0.001
            val t = i / 16_000.0
            val on = (t % (talk + 0.3)) < talk
            val s = hiss + if (on) level * sin(2 * PI * 180 * t) else 0.0
            (s.coerceIn(-1.0, 1.0) * 32767).toInt().toShort()
        }
    }

    @Test
    fun twentySecondsOfSteadyTalkingIsAdequate() {
        val report = VoiceSample.assess(talking(20.0, 2.0, 0.2))
        assertTrue(report.toString(), report.adequate)
        assertTrue(report.toString(), report.speechSeconds > 15)
        assertEquals(20.0, report.seconds, 0.01)
    }

    @Test
    fun tooLittleTalkingIsNot() {
        val audio = talking(5.0, 2.0, 0.2) + ShortArray(16_000 * 15)
        assertEquals(VoiceSample.Problem.TOO_LITTLE_SPEECH, VoiceSample.assess(audio).problem)
    }

    @Test
    fun silenceQuietAndClippingAreEachNamed() {
        assertEquals(VoiceSample.Problem.NO_VOICE, VoiceSample.assess(ShortArray(16_000 * 20)).problem)
        assertEquals(VoiceSample.Problem.TOO_QUIET, VoiceSample.assess(talking(20.0, 2.0, 0.008)).problem)
        assertEquals(VoiceSample.Problem.CLIPPING, VoiceSample.assess(talking(20.0, 2.0, 1.6)).problem)
    }

    @Test
    fun onlyThePartRecordedIsJudged() {
        val buffer = talking(20.0, 2.0, 0.2) + ShortArray(16_000 * 10)
        val report = VoiceSample.assess(buffer, 16_000 * 20)
        assertEquals(20.0, report.seconds, 0.01)
        assertTrue(report.adequate)
    }

    @Test
    fun clientIdsAreRandomHexTheServerAccepts() {
        val id = VoiceSample.newClientId()
        assertEquals(32, id.length)
        assertTrue(id.all { it in "0123456789abcdef" })
        assertNotEquals(id, VoiceSample.newClientId())
    }
}

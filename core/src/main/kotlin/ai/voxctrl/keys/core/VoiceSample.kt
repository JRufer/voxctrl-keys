package ai.voxctrl.keys.core

import java.security.SecureRandom
import kotlin.math.log10

/**
 * The voice sample that voice isolation learns the user's voice from, and the
 * check that it is good enough.
 *
 * The server's model needs only three seconds of the user's voice, but picks
 * the clearest three from what it is given, so the keyboard records twenty
 * seconds of ordinary talking and checks that they hold enough speech, at a
 * usable level, without distortion. The thresholds are the VoxCtrl desktop
 * app's (`voxctrl_audio::voice_sample` in the VoxCtrl repository), so a
 * sample one accepts the other would too.
 */
object VoiceSample {
    /** How long the keyboard records for, in seconds. */
    const val RECORD_SECONDS = 20

    /** Least speech (not pauses or silence) a sample must hold, in seconds. */
    const val MIN_SPEECH_SECONDS = 8.0

    /** Speech quieter than this (RMS of the voiced frames, dBFS) is too far from the microphone. */
    const val MIN_SPEECH_DBFS = -42.0

    /** More than this share of samples at full scale means the input is clipping. */
    const val MAX_CLIPPED_SHARE = 0.002

    /** A frame counts as speech when it is this many dB above the noise floor. */
    private const val SPEECH_MARGIN_DB = 10.0

    /** 10 ms at 16 kHz. */
    private const val FRAME = 160

    /** What [assess] found. [problem] is null when the sample is good enough. */
    data class Report(
        val seconds: Double,
        val speechSeconds: Double,
        val speechDbfs: Double,
        val clippedShare: Double,
        val problem: Problem?,
    ) {
        val adequate: Boolean get() = problem == null
    }

    /** Why a sample is not good enough, most important first; the app words each for the user. */
    enum class Problem { NO_VOICE, TOO_LITTLE_SPEECH, TOO_QUIET, CLIPPING }

    private fun db(power: Double) = 10.0 * log10(power + 1e-12)

    /** Judges the first [length] samples of [pcm] (16 kHz mono 16-bit). */
    fun assess(pcm: ShortArray, length: Int = pcm.size): Report {
        require(length in 0..pcm.size) { "length is outside the buffer" }
        val seconds = length.toDouble() / Wav.SAMPLE_RATE
        val frames = DoubleArray(length / FRAME) { f ->
            var sum = 0.0
            for (i in f * FRAME until (f + 1) * FRAME) {
                val s = pcm[i] / 32768.0
                sum += s * s
            }
            sum / FRAME
        }
        // Noise floor: the 10th-percentile frame, ignoring digital silence.
        val live = frames.filter { db(it) > -90.0 }.sorted()
        val floor = live.getOrElse(live.size / 10) { 0.0 }
        val floorDb = db(floor)
        val voiced = frames.filter { db(it) >= floorDb + SPEECH_MARGIN_DB }
        val speechSeconds = voiced.size.toDouble() * FRAME / Wav.SAMPLE_RATE
        val speechDbfs = db(if (voiced.isEmpty()) 0.0 else voiced.average())
        var clipped = 0
        for (i in 0 until length) if (pcm[i] >= 32_440 || pcm[i] <= -32_440) clipped++
        val clippedShare = if (length == 0) 0.0 else clipped.toDouble() / length

        val problem = when {
            voiced.isEmpty() || speechDbfs < -60.0 -> Problem.NO_VOICE
            speechSeconds < MIN_SPEECH_SECONDS -> Problem.TOO_LITTLE_SPEECH
            speechDbfs < MIN_SPEECH_DBFS -> Problem.TOO_QUIET
            clippedShare > MAX_CLIPPED_SHARE -> Problem.CLIPPING
            else -> null
        }
        return Report(seconds, speechSeconds, speechDbfs, clippedShare, problem)
    }

    /**
     * A new id for this keyboard on a server: 32 random hex digits, made once
     * and kept. Random rather than derived from the device, so it identifies
     * nothing; it only keeps this keyboard's voice sample apart from others'.
     */
    fun newClientId(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(16).also { random.nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

package ai.voxctrl.keys.core

import kotlin.math.log10

/**
 * When to send the server a clip for live text.
 *
 * Live text works the way the desktop app's does with a remote engine: while
 * the user is speaking, the client sends what has been recorded so far to the
 * ordinary transcription endpoint, waits for the answer, shows it, and sends
 * the next. One request is in flight at a time, so the load follows how fast
 * the server answers.
 *
 * A clip ends at the latest pause between words, not at whatever the
 * microphone caught last ([clipEnd]): a speech model given half a word guesses
 * at it, and that guess is most of what made live text wrong. A clip with no
 * speech in it is not sent at all, because models given only silence or
 * breathing tend to answer with stock phrases ("Thank you.").
 */
object LiveClips {
    /** New audio needed since the last clip before another is worth sending. */
    const val MIN_NEW_SAMPLES = Wav.SAMPLE_RATE * 6 / 10 // 0.6 s

    /** Nothing is sent until there is this much audio: shorter clips transcribe to noise. */
    const val MIN_FIRST_SAMPLES = Wav.SAMPLE_RATE * 8 / 10 // 0.8 s

    /**
     * Past this much audio live text stops updating and the words appear when
     * the user stops: re-sending a long recording several times a second would
     * load the server for little gain.
     */
    const val MAX_LIVE_SAMPLES = Wav.SAMPLE_RATE * 45 // 45 s

    fun shouldSend(recordedSamples: Int, lastSentSamples: Int, requestInFlight: Boolean): Boolean {
        if (requestInFlight) return false
        if (recordedSamples < MIN_FIRST_SAMPLES || recordedSamples > MAX_LIVE_SAMPLES) return false
        return recordedSamples - lastSentSamples >= MIN_NEW_SAMPLES
    }

    /** How far back from the newest audio [clipEnd] looks for a pause. */
    const val PAUSE_LOOKBACK_SAMPLES = Wav.SAMPLE_RATE * 12 / 10 // 1.2 s

    /** The shortest quiet stretch that counts as a gap between words. */
    const val MIN_PAUSE_SAMPLES = Wav.SAMPLE_RATE * 8 / 100 // 80 ms

    /** 20 ms frames for measuring loudness. */
    private const val FRAME = Wav.SAMPLE_RATE / 50

    /** Quieter than this (dBFS) is never speech, however quiet the room. */
    private const val SPEECH_FLOOR_DBFS = -55.0

    /**
     * Where the next live clip of the first [length] samples of [pcm] should
     * end: the middle of the latest pause in the last [PAUSE_LOOKBACK_SAMPLES],
     * so the clip holds whole words only, or [length] when the user has been
     * talking without a break. Null when there is no speech before that point
     * yet, so the clip is not worth sending.
     */
    fun clipEnd(pcm: ShortArray, length: Int = pcm.size): Int? {
        require(length in 0..pcm.size) { "length is outside the buffer" }
        val count = length / FRAME
        if (count == 0) return null
        val db = DoubleArray(count) { f ->
            var sum = 0.0
            for (i in f * FRAME until (f + 1) * FRAME) {
                val s = pcm[i] / 32768.0
                sum += s * s
            }
            10.0 * log10(sum / FRAME + 1e-12)
        }
        val sorted = db.sorted()
        val floor = sorted[count / 10]
        val loud = sorted[(count * 9) / 10]
        // With pauses in the recording, `floor` is the room and anything a few
        // dB above it is voice. Without any, `floor` is itself speech, and only
        // a real dip well below the loud frames counts as quiet.
        val quiet = maxOf(minOf(floor + 6.0, loud - 15.0), SPEECH_FLOOR_DBFS)

        val minRun = MIN_PAUSE_SAMPLES / FRAME
        val earliest = maxOf(0, count - PAUSE_LOOKBACK_SAMPLES / FRAME)
        var end = length
        var run = 0
        for (f in count - 1 downTo earliest) {
            if (db[f] < quiet) {
                run++
            } else {
                if (run >= minRun) {
                    // The quiet run is frames f+1 .. f+run: cut in its middle.
                    end = (f + 1 + run / 2) * FRAME
                    break
                }
                run = 0
            }
        }
        // Still quiet all the way back: cut in the middle of what was looked at.
        if (end == length && run >= minRun) end = (earliest + run / 2) * FRAME

        val endFrame = minOf(count, (end + FRAME - 1) / FRAME)
        val voiced = (0 until endFrame).any { db[it] >= quiet && db[it] >= SPEECH_FLOOR_DBFS }
        return if (voiced) end else null
    }
}

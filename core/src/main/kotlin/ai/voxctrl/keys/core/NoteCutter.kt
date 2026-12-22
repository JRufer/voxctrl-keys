package ai.voxctrl.keys.core

import kotlin.math.log10

/**
 * Where to cut a long recording into parts, so each can be transcribed and
 * its audio dropped while the recording goes on (docs/recording-notes.md).
 *
 * A part is at least [MIN_SAMPLES] long and ends in the first pause after
 * that. Somebody who talks without one is cut at [MAX_SAMPLES] at the latest,
 * at the quietest moment of the last [LOOKBACK_SAMPLES], which is most often
 * between two words. Feed it the recorder's chunks in order ([push]).
 */
class NoteCutter {
    /** Samples heard since the recording began, up to the last whole frame. */
    private var heard = 0

    /** Samples of an unfinished frame. */
    private var energy = 0.0
    private var inFrame = 0

    /** Loudness of each [FRAME] of the current part, in dBFS. */
    private val frames = ArrayList<Double>()

    /** Where the current part began, in samples since the recording did. */
    private var partStart = 0

    /** Takes the next [chunk]; answers where to cut (samples since the recording began), or null for not yet. */
    fun push(chunk: ShortArray): Int? {
        for (sample in chunk) {
            val s = sample / 32768.0
            energy += s * s
            if (++inFrame == FRAME) {
                frames += 10.0 * log10(energy / FRAME + 1e-12)
                heard += FRAME
                energy = 0.0
                inFrame = 0
            }
        }
        val length = heard - partStart
        if (length < MIN_SAMPLES) return null
        val pause = PAUSE_SAMPLES / FRAME
        val quiet = quietBelow()
        if ((frames.size - pause until frames.size).all { frames[it] <= quiet }) return cut(frames.size - pause / 2)
        if (length < MAX_SAMPLES) return null
        val window = GAP_SAMPLES / FRAME
        val first = frames.size - LOOKBACK_SAMPLES / FRAME
        var best = first
        var least = Double.MAX_VALUE
        for (at in first..frames.size - window) {
            var sum = 0.0
            for (i in at until at + window) sum += frames[i]
            if (sum < least) {
                least = sum
                best = at
            }
        }
        return cut(best + window / 2)
    }

    private fun cut(frame: Int): Int {
        partStart += frame * FRAME
        frames.subList(0, frame).clear()
        return partStart
    }

    /** As [LiveClips] judges it: a little above the room, and well below the voice. */
    private fun quietBelow(): Double {
        val sorted = frames.sorted()
        val room = sorted[sorted.size / 10]
        val voice = sorted[sorted.size * 9 / 10]
        return maxOf(minOf(room + 6.0, voice - 15.0), SPEECH_FLOOR_DBFS)
    }

    companion object {
        /** Long enough for the speech model to have context. */
        const val MIN_SAMPLES = Wav.SAMPLE_RATE * 12

        /** Speech models are trained on clips up to about half a minute. */
        const val MAX_SAMPLES = Wav.SAMPLE_RATE * 28

        /** A pause this long ends a part. */
        const val PAUSE_SAMPLES = Wav.SAMPLE_RATE * 4 / 10

        private const val LOOKBACK_SAMPLES = Wav.SAMPLE_RATE * 10
        private const val GAP_SAMPLES = Wav.SAMPLE_RATE / 10
        private const val FRAME = Wav.SAMPLE_RATE / 50
        private const val SPEECH_FLOOR_DBFS = -55.0
    }
}

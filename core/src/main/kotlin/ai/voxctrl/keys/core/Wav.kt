package ai.voxctrl.keys.core

/**
 * WAV encoding for what the keyboard records: 16 kHz, mono, 16-bit PCM. That
 * is the format the VoxCtrl desktop app sends and the one the server takes
 * without converting (see docs/protocol.md).
 */
object Wav {
    const val SAMPLE_RATE = 16_000
    private const val HEADER_BYTES = 44

    /** The first [length] samples of [pcm] as a complete WAV file. */
    fun encode(pcm: ShortArray, length: Int = pcm.size, sampleRate: Int = SAMPLE_RATE): ByteArray {
        require(length in 0..pcm.size) { "length is outside the buffer" }
        val dataBytes = length * 2
        val out = ByteArray(HEADER_BYTES + dataBytes)
        ascii(out, 0, "RIFF")
        int32(out, 4, 36 + dataBytes)
        ascii(out, 8, "WAVE")
        ascii(out, 12, "fmt ")
        int32(out, 16, 16) // fmt chunk size
        int16(out, 20, 1) // PCM
        int16(out, 22, 1) // mono
        int32(out, 24, sampleRate)
        int32(out, 28, sampleRate * 2) // byte rate
        int16(out, 32, 2) // block align
        int16(out, 34, 16) // bits per sample
        ascii(out, 36, "data")
        int32(out, 40, dataBytes)
        var at = HEADER_BYTES
        for (i in 0 until length) {
            val s = pcm[i].toInt()
            out[at++] = (s and 0xFF).toByte()
            out[at++] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }

    /**
     * The header of a WAV file streamed while it is recorded: its length is
     * not known yet, so the RIFF and data sizes say `0xFFFFFFFF`, "to the
     * end", as the desktop app's streamed upload does. The samples follow
     * as [pcmBytes].
     */
    fun streamingHeader(sampleRate: Int = SAMPLE_RATE): ByteArray {
        val out = encode(ShortArray(0), 0, sampleRate)
        int32(out, 4, -1)
        int32(out, 40, -1)
        return out
    }

    /** Samples as little-endian 16-bit bytes, the body of a WAV data chunk. */
    fun pcmBytes(pcm: ShortArray): ByteArray {
        val out = ByteArray(pcm.size * 2)
        for (i in pcm.indices) {
            val s = pcm[i].toInt()
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }

    /** The sound in a WAV file: 16-bit PCM samples, interleaved when there is more than one channel. */
    class Pcm(val sampleRate: Int, val channels: Int, val data: ByteArray)

    /**
     * Reads a 16-bit PCM WAV file, as `voxctrl-server` sends speech. Null for
     * anything else (another sample format, a truncated file), so a caller
     * can say the reply could not be played instead of playing noise.
     */
    fun decode(wav: ByteArray): Pcm? {
        if (wav.size < 12 || tag(wav, 0) != "RIFF" || tag(wav, 8) != "WAVE") return null
        var at = 12
        var sampleRate = 0
        var channels = 0
        var bits = 0
        var format = 0
        while (at + 8 <= wav.size) {
            val id = tag(wav, at)
            val size = readInt32(wav, at + 4)
            val body = at + 8
            if (size < 0) return null
            when (id) {
                "fmt " -> {
                    if (body + 16 > wav.size) return null
                    format = readInt16(wav, body)
                    channels = readInt16(wav, body + 2)
                    sampleRate = readInt32(wav, body + 4)
                    bits = readInt16(wav, body + 14)
                }
                "data" -> {
                    // 1 = PCM; 0xFFFE = extensible, which for 16 bits is PCM too.
                    if ((format != 1 && format != 0xFFFE) || bits != 16 || channels !in 1..2 || sampleRate <= 0) return null
                    // A streamed file may say its data runs to the end without knowing the length.
                    val end = minOf(wav.size.toLong(), body.toLong() + size.toLong()).toInt()
                    val length = (end - body) / (2 * channels) * (2 * channels)
                    if (length <= 0) return null
                    return Pcm(sampleRate, channels, wav.copyOfRange(body, body + length))
                }
            }
            // Chunks are padded to an even length.
            val next = body.toLong() + size.toLong() + (size and 1)
            if (next > wav.size) return null
            at = next.toInt()
        }
        return null
    }

    /** Shorter than this, speech the server sent is too short to be a sentence (seconds). */
    const val SHORTEST_SPEECH_SECONDS = 0.2

    /** Below this peak (about -40 dBFS) the whole clip is silence, not speech. */
    const val SILENT_PEAK = 328

    /**
     * True when speech the server sent holds nothing to hear: under
     * [SHORTEST_SPEECH_SECONDS] long, or silent all through. A speech engine
     * can answer that way for a voice it could not clone, and playing it
     * would look like playback stopping at once with no reason given.
     */
    fun isEmptySpeech(pcm: Pcm): Boolean {
        val frames = pcm.data.size / (2 * pcm.channels)
        if (frames < SHORTEST_SPEECH_SECONDS * pcm.sampleRate) return true
        var i = 0
        while (i + 1 < pcm.data.size) {
            val s = ((pcm.data[i + 1].toInt() shl 8) or (pcm.data[i].toInt() and 0xff)).toShort().toInt()
            if (s >= SILENT_PEAK || s <= -SILENT_PEAK) return false
            i += 2
        }
        return true
    }

    private fun tag(bytes: ByteArray, at: Int): String =
        if (at + 4 <= bytes.size) String(bytes, at, 4, Charsets.ISO_8859_1) else ""

    private fun readInt32(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8) or
            ((bytes[at + 2].toInt() and 0xFF) shl 16) or ((bytes[at + 3].toInt() and 0xFF) shl 24)

    private fun readInt16(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    /** How long [samples] samples last, in seconds. */
    /** 16-bit samples as the floats in [-1, 1] a model on the phone takes. */
    fun toFloats(pcm: ShortArray, length: Int = pcm.size): FloatArray =
        FloatArray(length) { pcm[it] / 32768f }

    /** A decoded 16 kHz mono WAV's samples as floats, or null for any other format. */
    fun floatsOf(pcm: Pcm): FloatArray? {
        if (pcm.sampleRate != SAMPLE_RATE || pcm.channels != 1) return null
        val n = pcm.data.size / 2
        return FloatArray(n) {
            val lo = pcm.data[2 * it].toInt() and 0xff
            val hi = pcm.data[2 * it + 1].toInt()
            ((hi shl 8) or lo).toShort() / 32768f
        }
    }

    fun seconds(samples: Int, sampleRate: Int = SAMPLE_RATE): Double = samples.toDouble() / sampleRate

    private fun ascii(out: ByteArray, at: Int, text: String) {
        for (i in text.indices) out[at + i] = text[i].code.toByte()
    }

    private fun int32(out: ByteArray, at: Int, value: Int) {
        out[at] = (value and 0xFF).toByte()
        out[at + 1] = ((value shr 8) and 0xFF).toByte()
        out[at + 2] = ((value shr 16) and 0xFF).toByte()
        out[at + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun int16(out: ByteArray, at: Int, value: Int) {
        out[at] = (value and 0xFF).toByte()
        out[at + 1] = ((value shr 8) and 0xFF).toByte()
    }
}

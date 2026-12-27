package ai.voxctrl.keys.speech

import java.io.IOException

/**
 * The JNI functions of `libvoxneutts.so` (native/voxneutts): Neuphonic's
 * NeuTTS. Text and paths are UTF-8 bytes. Only [ai.voxctrl.keys.NeuVoice]
 * calls these, one at a time.
 */
internal object NeuTtsNative {
    /** Opens the model with [threads] threads; [data] is the folder of its number and acronym lists. */
    @JvmStatic
    @Throws(IOException::class)
    external fun nOpen(backbone: ByteArray, decoder: ByteArray, data: ByteArray, threads: Int): Long

    /** Opens the voice file at [path] as [name]; [transcript] is what its recording says. */
    @JvmStatic
    @Throws(IOException::class)
    external fun nAddVoice(handle: Long, name: ByteArray, path: ByteArray, transcript: ByteArray, language: ByteArray)

    /** Speaks [text] in the open voice [name]. True when all of it was spoken. */
    @JvmStatic
    @Throws(IOException::class)
    external fun nSpeak(handle: Long, name: ByteArray, text: ByteArray, language: ByteArray, sink: PhononNative.PcmSink): Boolean

    /** Makes the voice in [pcm] and writes it to [out]. Returns the runtime's warnings (`NEUTTS_VOICE_WARN_*`). */
    @JvmStatic
    @Throws(IOException::class)
    external fun nMakeVoice(
        handle: Long, encoder: ByteArray, pcm: FloatArray, rate: Int, transcript: ByteArray, language: ByteArray, out: ByteArray,
    ): Int

    /** Whether this build of the runtime could send usage reports: false, they are compiled out. */
    @JvmStatic
    external fun nReports(): Boolean

    @JvmStatic
    external fun nFree(handle: Long)
}

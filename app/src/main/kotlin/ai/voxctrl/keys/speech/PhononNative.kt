package ai.voxctrl.keys.speech

import java.io.IOException

/**
 * The JNI functions of `libvoxphonon.so` (native/voxphonon): Gradium's Phonon
 * text-to-speech, the same runtime and model VoxCtrl desktop uses. Only
 * [ai.voxctrl.keys.PhoneVoice] calls these, one at a time.
 */
internal object PhononNative {
    /** Called with each piece of 24 kHz mono audio as it is made; false stops. */
    fun interface PcmSink {
        fun onPcm(samples: FloatArray): Boolean
    }

    /** Loads the model in [dir] with [threads] threads; a handle for the calls below. */
    @JvmStatic
    @Throws(IOException::class)
    external fun nLoad(dir: String, threads: Int): Long

    /** Registers the voice file at [path] as [name]. */
    @JvmStatic
    @Throws(IOException::class)
    external fun nAddVoice(handle: Long, name: String, path: String)

    /** Speaks [text] in [voice] (null: the model's own). True when all of it was spoken. */
    @JvmStatic
    @Throws(IOException::class)
    external fun nSpeak(handle: Long, text: String, voice: String?, sink: PcmSink): Boolean

    @JvmStatic
    external fun nSampleRate(handle: Long): Int

    @JvmStatic
    external fun nFree(handle: Long)
}

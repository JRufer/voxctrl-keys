package ai.voxctrl.keys

import ai.voxctrl.keys.core.NeuTts
import ai.voxctrl.keys.core.Phonon
import ai.voxctrl.keys.core.PocketTts
import ai.voxctrl.keys.core.RecognitionPrompt
import ai.voxctrl.keys.core.ServerClient
import ai.voxctrl.keys.core.Wav
import ai.voxctrl.keys.speech.NeuTtsNative
import ai.voxctrl.keys.speech.PhononNative
import android.content.Context
import android.os.Build
import java.io.File
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The experimental NeuTTS reply voice (`libvoxneutts.so`, [NeuTts]).
 * [PhoneVoice] sends speech here when it is the voice model picked; the
 * settings make voices of the user's own with it. See docs/on-device.md,
 * "NeuTTS (experimental)".
 */
object NeuVoice {
    private const val ASSETS = "neutts"

    /** `NEUTTS_VOICE_WARN_TRANSCRIPT` in neutts.h: the words don't seem to be what the recording says. */
    private const val WARN_TRANSCRIPT = 1 shl 4

    private val lock = ReentrantLock()
    private var handle = 0L

    private val library: Boolean by lazy {
        try {
            System.loadLibrary("voxneutts")
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** Whether this phone can run it: the CPU the library is built for (x86-64 needs AVX2). */
    val supported: Boolean by lazy {
        when (Build.SUPPORTED_ABIS.firstOrNull()) {
            "arm64-v8a" -> LocalEngine.cpuHas("asimddp", "fphp") && library
            "x86_64" -> LocalEngine.cpuHas("avx2", "fma", "f16c") && library
            else -> false
        }
    }

    /** The licence the app shows before the first download. */
    fun licence(context: Context): String = context.assets.open("$ASSETS/LICENSE.txt").bufferedReader().use { it.readText().trim() }

    /**
     * The runtime reads files, which assets are not: they are copied out
     * once per app version, beside the model.
     */
    private fun runtimeDir(context: Context): File {
        val dir = File(ModelStore.root(context), "${NeuTts.DIR}/runtime")
        val done = File(dir, "version")
        val version = Updater.currentVersion(context)
        if (runCatching { done.readText() }.getOrNull() == version) return dir
        dir.deleteRecursively()
        fun copy(asset: String, to: File) {
            val inside = context.assets.list(asset).orEmpty()
            if (inside.isEmpty()) {
                to.parentFile?.mkdirs()
                context.assets.open(asset).use { input -> to.outputStream().use { input.copyTo(it) } }
            } else {
                inside.forEach { copy("$asset/$it", File(to, it)) }
            }
        }
        copy("$ASSETS/data", File(dir, "data"))
        copy("$ASSETS/voices", File(dir, "voices"))
        done.writeText(version)
        return dir
    }

    private fun openLocked(context: Context): Long {
        if (!supported) throw IOException("This phone can't run NeuTTS")
        if (handle == 0L) {
            handle = NeuTtsNative.nOpen(
                ModelStore.file(context, NeuTts.BACKBONE).path.toByteArray(),
                ModelStore.file(context, NeuTts.DECODER).path.toByteArray(),
                File(runtimeDir(context), "data").path.toByteArray(),
                // As Phonon: leaves the rest of the CPU to the keyboard.
                Phonon.threads(Runtime.getRuntime().availableProcessors()),
            )
        }
        return handle
    }

    /** As [PhoneVoice.speak], in the voice [setting] names: a built-in one, or `mine:<id>`. */
    fun speak(context: Context, setting: String, text: String, onPcm: (FloatArray) -> Boolean): Boolean = lock.withLock {
        val own = PocketTts.ownVoiceId(setting)?.let { id -> info(context, id)?.let { id to it } }
        val h = openLocked(context)
        val key: ByteArray
        val language: String
        if (own != null) {
            val (id, info) = own
            key = PocketTts.ownSetting(id).toByteArray()
            language = info.language
            NeuTtsNative.nAddVoice(h, key, ownFile(context, id).path.toByteArray(), info.transcript.toByteArray(), language.toByteArray())
        } else {
            // A removed own voice speaks in the default voice.
            val voice = NeuTts.voice(setting)
            key = voice.name.toByteArray()
            language = voice.language
            val file = File(runtimeDir(context), "voices/${voice.fileName}")
            NeuTtsNative.nAddVoice(h, key, file.path.toByteArray(), voice.transcript.toByteArray(), language.toByteArray())
        }
        NeuTts.pieces(text, NeuTts.maxChars(language)).all { piece ->
            NeuTtsNative.nSpeak(h, key, piece.toByteArray(), language.toByteArray(), PhononNative.PcmSink { onPcm(it) })
        }
    }

    // ── Voices of the user's own ─────────────────────────────────────────────

    private fun ownFile(context: Context, id: String) = File(ModelStore.root(context), NeuTts.ownVoicePath(id))

    private fun infoFile(context: Context, id: String) = File(ModelStore.root(context), NeuTts.ownInfoPath(id))

    private fun info(context: Context, id: String): NeuTts.OwnInfo? {
        if (!ownFile(context, id).exists()) return null
        return runCatching { NeuTts.OwnInfo.decode(infoFile(context, id).readText()) }.getOrNull()
    }

    /** The voices made on this phone, oldest first. */
    fun ownVoices(context: Context): List<PhoneVoice.OwnVoice> =
        File(ModelStore.root(context), "${NeuTts.DIR}/own").listFiles { f -> f.name.endsWith(".mtv") }.orEmpty()
            .map { it.name.removeSuffix(".mtv") }
            .filter(PocketTts::isId)
            .sortedBy { it.removePrefix("v").toLongOrNull() ?: 0L }
            .mapNotNull { id -> info(context, id)?.let { PhoneVoice.OwnVoice(id, it.name) } }

    /** The Pocket TTS voices (their ids) that already have a NeuTTS voice made from their recording. */
    fun madeFromPocket(context: Context): Set<String> =
        ownVoices(context).mapNotNull { info(context, it.id)?.madeFrom?.ifEmpty { null } }.toSet()

    /**
     * [recording] (WAV, MP3, M4A, FLAC or Ogg) as the sample a voice is made
     * from: 24 kHz, cut in a pause when it is long ([NeuTts.sample]).
     * Throws with a message for the user when it can't be used.
     */
    fun sample(recording: ByteArray): FloatArray {
        // The decoder is Phonon's library, which this loads.
        if (!PhoneVoice.supported) throw IOException("This phone can't read a voice sample")
        val pcm = NeuTts.sample(PhononNative.nDecodeVoiceSample(recording, NeuTts.SAMPLE_RATE, NeuTts.MAX_SECONDS + 5))
        if (!NeuTts.longEnough(pcm.size)) throw IOException("The recording needs at least ${NeuTts.MIN_SECONDS} seconds of speech")
        return pcm
    }

    /** Whether [transcribe] would send the recording to the speech server. */
    fun transcribesOnServer(context: Context, prefs: Prefs): Boolean =
        ModelStore.forDictation(context, prefs) == null && prefs.serverConfig().configured

    /**
     * What is said in [sample], by whatever turns dictation into text now:
     * the model on this phone, else the speech server. An English-only model
     * is passed over for another language. Blocks.
     */
    fun transcribe(context: Context, prefs: Prefs, sample: FloatArray, language: String): String {
        // The decoder reads WAV at any rate, so it also makes the 16 kHz that recognition takes.
        val pcm = PhononNative.nDecodeVoiceSample(wav(sample), Wav.SAMPLE_RATE, NeuTts.MAX_SECONDS + 1)
        val model = ModelStore.forDictation(context, prefs)?.takeIf { language == "en" || it.languageFor(language) != null }
        val text = if (model != null) {
            LocalEngine.transcribeWith(model, ModelStore.file(context, model), prefs.localThreads, pcm, language)
        } else {
            ServerClient(prefs.serverConfig(), readTimeoutMs = ServerClient.DICTATION_READ_TIMEOUT_MS)
                .transcribe(Wav.encode(shorts(pcm)), RecognitionPrompt.build(prefs.vocabulary, null), language)
        }
        return NeuTts.cleanLine(text)
    }

    private fun shorts(pcm: FloatArray) = ShortArray(pcm.size) { (pcm[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }

    private fun wav(pcm: FloatArray) = Wav.encode(shorts(pcm), pcm.size, NeuTts.SAMPLE_RATE)

    class Made(val voice: PhoneVoice.OwnVoice, /** The runtime doubts that the words are what was said. */ val doubtful: Boolean)

    /**
     * Makes a voice from [sample] and the words said in it, on the phone.
     * Only the voice file is kept, not the recording. Needs [NeuTts.MODEL].
     * Blocks for a few seconds.
     */
    fun makeOwnVoice(context: Context, info: NeuTts.OwnInfo, sample: FloatArray): Made {
        val id = PocketTts.newId(System.currentTimeMillis())
        val file = ownFile(context, id)
        file.parentFile?.mkdirs()
        val warnings = try {
            lock.withLock {
                NeuTtsNative.nMakeVoice(
                    openLocked(context), ModelStore.file(context, NeuTts.ENCODER).path.toByteArray(), sample, NeuTts.SAMPLE_RATE,
                    NeuTts.cleanLine(info.transcript).toByteArray(), info.language.toByteArray(), file.path.toByteArray(),
                )
            }
        } catch (e: IOException) {
            file.delete()
            throw e
        }
        infoFile(context, id).writeText(info.encode())
        return Made(PhoneVoice.OwnVoice(id, info.name), warnings and WARN_TRANSCRIPT != 0)
    }

    fun deleteOwnVoice(context: Context, id: String) {
        if (!PocketTts.isId(id)) return
        ownFile(context, id).delete()
        infoFile(context, id).delete()
    }

    /** Frees the model, and with it the voices opened. */
    fun release() = lock.withLock {
        if (handle != 0L) NeuTtsNative.nFree(handle)
        handle = 0L
    }
}

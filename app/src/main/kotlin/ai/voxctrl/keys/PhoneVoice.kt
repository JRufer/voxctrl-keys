package ai.voxctrl.keys

import ai.voxctrl.keys.core.ModelDownload
import ai.voxctrl.keys.core.ModelPack
import ai.voxctrl.keys.core.NeuTts
import ai.voxctrl.keys.core.PhoneEngine
import ai.voxctrl.keys.core.Phonon
import ai.voxctrl.keys.core.PocketTts
import ai.voxctrl.keys.core.Wav
import ai.voxctrl.keys.core.ServerClient
import ai.voxctrl.keys.speech.PhononNative
import android.content.Context
import android.os.Build
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The phone's own reply voice: Gradium's Phonon model (`libvoxphonon.so`,
 * built from native/voxphonon), the same runtime, model and voices as
 * VoxCtrl desktop. See docs/on-device.md, "Reply voice on this phone".
 *
 * With it, agent replies are made into speech on the phone, so no reply
 * audio crosses the network. It is used whenever the user is signed in to
 * a VoxCtrl account, or turned it on under Settings → Vox AI Agent → Reply voice, and the model
 * (65 MB, [Phonon.MODEL]) is downloaded; until then the VoxCtrl server speaks.
 *
 * The user can pick Kyutai's Pocket TTS instead ([Prefs.phoneEngine],
 * 236 MB, [PocketTts.MODEL]), the same library loading another checkpoint:
 * it speaks in Kyutai's voices or in voices of the user's own, made on the
 * phone from a sample ([makeOwnVoice]) and never uploaded.
 *
 * NeuTTS, the experimental third choice, is a library of its own
 * ([NeuVoice]); speech is passed on to it from here.
 *
 * One model is kept loaded once used, and one sentence is spoken at a time.
 */
object PhoneVoice {
    private val lock = ReentrantLock()
    private var handle = 0L
    private var loadedFrom: String? = null
    private val registered = mutableSetOf<String>()

    private val library: Boolean by lazy {
        try {
            System.loadLibrary("voxphonon")
            true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Whether this phone can run the model: the same CPU check as on-device
     * transcription ([LocalEngine.supported]): arm64 with the dot-product and
     * half-float instructions the library is built for, or an x86-64 emulator.
     */
    val supported: Boolean by lazy {
        when (Build.SUPPORTED_ABIS.firstOrNull()) {
            "arm64-v8a" -> LocalEngine.cpuHas("asimddp", "fphp") && library
            "x86_64" -> library
            else -> false
        }
    }

    /** The download for [engine]. */
    fun model(engine: PhoneEngine): ModelPack = when (engine) {
        PhoneEngine.PHONON -> Phonon.MODEL
        PhoneEngine.POCKET -> PocketTts.MODEL
        PhoneEngine.NEUTTS -> NeuTts.MODEL
    }

    fun modelReady(context: Context, engine: PhoneEngine): Boolean = ModelStore.ready(context, model(engine))

    fun modelReady(context: Context, prefs: Prefs): Boolean = modelReady(context, prefs.phoneEngine)

    /** Whether replies are spoken on this phone now (see [Phonon.speaksOnPhone]). */
    fun speaksHere(context: Context, prefs: Prefs): Boolean =
        Phonon.speaksOnPhone(prefs.signedIn, prefs.phoneVoice, supported, modelReady(context, prefs))

    /**
     * The voice replies are spoken in. With Phonon: the account's when
     * signed in, else the phone's own pick. With Pocket TTS or NeuTTS: always
     * this phone's pick, as their voices exist only here.
     */
    fun setting(prefs: Prefs): String = when {
        prefs.phoneEngine == PhoneEngine.POCKET -> prefs.pocketVoiceName
        prefs.phoneEngine == PhoneEngine.NEUTTS -> prefs.neuVoiceName
        prefs.signedIn -> prefs.accountInfo?.replyVoice.orEmpty()
        else -> prefs.phoneVoiceName
    }

    private fun modelDir(context: Context, engine: PhoneEngine) =
        File(ModelStore.root(context), if (engine == PhoneEngine.POCKET) PocketTts.DIR else Phonon.DIR)

    /** The own voice's file, once downloaded. */
    fun ownVoiceFile(context: Context, id: String) = File(ModelStore.root(context), Phonon.ownVoicePath(id))

    /**
     * The file for [choice], fetching it first when missing: a catalog voice
     * from Hugging Face (256 KB), an own voice from the account. Null for the
     * model's own voice, or when it can't be had now (the model's own is used).
     */
    private fun voiceFile(context: Context, prefs: Prefs, choice: Phonon.Choice): File? = when (choice) {
        Phonon.Choice.Default -> null
        is Phonon.Choice.Catalog -> {
            val file = ModelStore.file(context, choice.voice.file)
            if (file.length() != choice.voice.file.bytes) {
                runCatching { ModelDownload().download(choice.voice.file, file, { _, _ -> }) }
            }
            file.takeIf { it.length() == choice.voice.file.bytes }
        }
        is Phonon.Choice.Own -> {
            val file = ownVoiceFile(context, choice.id)
            if (!file.exists()) runCatching { fetchOwnVoice(context, prefs, choice.id) }
            file.takeIf { it.exists() }
        }
    }

    /**
     * Downloads the account's own voice [id] to the phone, unless it is here.
     * Blocks: call it off the main thread.
     */
    fun fetchOwnVoice(context: Context, prefs: Prefs, id: String) {
        val file = ownVoiceFile(context, id)
        if (file.exists()) return
        val session = prefs.accountSession ?: return
        val bytes = ServerClient.forAccount(prefs.accountServer, session).accountVoiceFile(id)
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        part.writeBytes(bytes)
        if (!ModelDownload.looksRight(part, file.name)) {
            part.delete()
            throw java.io.IOException("Not a voice file")
        }
        part.renameTo(file)
    }

    /**
     * Speaks [text] in the voice of [setting] with the engine picked in
     * [prefs], handing each piece of 24 kHz mono audio to [onPcm] (false
     * stops). True when all of it was spoken. Loads the model on first use.
     * Blocks: call it off the main thread.
     */
    fun speak(context: Context, prefs: Prefs, setting: String, text: String, onPcm: (FloatArray) -> Boolean): Boolean =
        when (prefs.phoneEngine) {
            PhoneEngine.PHONON -> speakPhonon(context, prefs, setting, text, onPcm)
            PhoneEngine.POCKET -> speakPocket(context, setting, text, onPcm)
            PhoneEngine.NEUTTS -> NeuVoice.speak(context, setting, text, onPcm)
        }

    private fun speakPhonon(context: Context, prefs: Prefs, setting: String, text: String, onPcm: (FloatArray) -> Boolean): Boolean {
        val choice = Phonon.choice(setting)
        val file = voiceFile(context, prefs, choice)
        return lock.withLock {
            val h = loadLocked(context, PhoneEngine.PHONON)
            val name = when (choice) {
                Phonon.Choice.Default -> null
                is Phonon.Choice.Catalog -> choice.voice.name
                is Phonon.Choice.Own -> setting.trim()
            }?.takeIf { file != null }
            if (name != null && name !in registered) {
                PhononNative.nAddVoice(h, name, file!!.path)
                registered += name
            }
            PhononNative.nSpeak(h, text, name, PhononNative.PcmSink { onPcm(it) })
        }
    }

    private fun speakPocket(context: Context, setting: String, text: String, onPcm: (FloatArray) -> Boolean): Boolean {
        // A removed own voice speaks in the default voice.
        val choice = PocketTts.choice(setting).let {
            if (it is PocketTts.Choice.Own && !ownSample(context, it.id).exists()) PocketTts.Choice.Catalog(PocketTts.DEFAULT_VOICE) else it
        }
        val catalog = (choice as? PocketTts.Choice.Catalog)?.voice
        if (catalog != null) fetchVoice(context, catalog.file)
        return lock.withLock {
            val h = loadLocked(context, PhoneEngine.POCKET)
            val name = when (choice) {
                is PocketTts.Choice.Catalog -> choice.voice.file.path.substringAfterLast('/').removeSuffix(".safetensors")
                is PocketTts.Choice.Own -> PocketTts.ownSetting(choice.id)
            }
            if (name !in registered) {
                when (choice) {
                    is PocketTts.Choice.Catalog -> {
                        // Missing (no network): the model speaks in a voice it already has.
                        val file = ModelStore.file(context, choice.voice.file)
                        if (file.length() == choice.voice.file.bytes) {
                            PhononNative.nAddVoice(h, name, file.path)
                            registered += name
                        }
                    }
                    is PocketTts.Choice.Own -> {
                        // Made into a voice again from its sample once per load: about a second.
                        val pcm = PhononNative.nDecodeVoiceSample(ownSample(context, choice.id).readBytes(), PocketTts.SAMPLE_RATE, PocketTts.MAX_SECONDS)
                        PhononNative.nAddVoicePcm(h, name, pcm)
                        registered += name
                    }
                }
            }
            PhononNative.nSpeak(h, text, name, PhononNative.PcmSink { onPcm(it) })
        }
    }

    /** Downloads a 256-512 KB catalog voice file when it is missing; failures leave it missing. */
    private fun fetchVoice(context: Context, voice: ai.voxctrl.keys.core.ModelFile) {
        val file = ModelStore.file(context, voice)
        if (file.length() != voice.bytes) runCatching { ModelDownload().download(voice, file, { _, _ -> }) }
    }

    // ── Voices of the user's own, made on the phone with Pocket TTS ──────────

    private fun ownSample(context: Context, id: String) = File(ModelStore.root(context), PocketTts.ownSamplePath(id))

    private fun ownName(context: Context, id: String) = File(ModelStore.root(context), PocketTts.ownNamePath(id))

    /** A voice made on this phone: [setting] is what [Prefs.pocketVoiceName] or [Prefs.neuVoiceName] saves. */
    data class OwnVoice(val id: String, val name: String) {
        val setting: String get() = PocketTts.ownSetting(id)
    }

    /** The voices made on this phone, oldest first. */
    fun ownVoices(context: Context): List<OwnVoice> {
        val dir = File(ModelStore.root(context), "${PocketTts.DIR}/own")
        return dir.listFiles { f -> f.name.endsWith(".wav") }.orEmpty()
            .map { it.name.removeSuffix(".wav") }
            .filter(PocketTts::isId)
            .sortedBy { it.removePrefix("v").toLongOrNull() ?: 0L }
            .map { id -> OwnVoice(id, runCatching { ownName(context, id).readText().trim() }.getOrNull().orEmpty().ifEmpty { id }) }
    }

    /**
     * Makes a voice named [name] from [recording] (a WAV, MP3, M4A, FLAC or
     * Ogg file in memory) with Pocket TTS, on the phone: the sample is cut to
     * at most [PocketTts.MAX_SECONDS] at 24 kHz, made into a voice once to
     * check it works, and kept as a WAV beside the model. Returns the new
     * voice. Throws with a message for the user when the recording can't be
     * read, is shorter than [PocketTts.MIN_SECONDS], or the model is missing.
     * Blocks for a few seconds: call it off the main thread.
     */
    fun makeOwnVoice(context: Context, name: String, recording: ByteArray): OwnVoice {
        check(modelReady(context, PhoneEngine.POCKET)) { "Download the Pocket TTS model first" }
        val pcm = PhononNative.nDecodeVoiceSample(recording, PocketTts.SAMPLE_RATE, PocketTts.MAX_SECONDS)
        if (!PocketTts.longEnough(pcm.size)) throw java.io.IOException("The recording needs at least ${PocketTts.MIN_SECONDS} seconds of speech")
        val id = PocketTts.newId(System.currentTimeMillis())
        val setting = PocketTts.ownSetting(id)
        lock.withLock {
            val h = loadLocked(context, PhoneEngine.POCKET)
            check(PhononNative.nCanClone(h)) { "This model can't make voices" }
            PhononNative.nAddVoicePcm(h, setting, pcm)
            registered += setting
        }
        val shorts = ShortArray(pcm.size) { (pcm[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }
        val sample = ownSample(context, id)
        sample.parentFile?.mkdirs()
        ownName(context, id).writeText(name)
        sample.writeBytes(Wav.encode(shorts, shorts.size, PocketTts.SAMPLE_RATE))
        return OwnVoice(id, name)
    }

    /** The recording kept for a voice made with Pocket TTS, a WAV: NeuTTS can make its own voice from it. */
    fun ownRecording(context: Context, id: String): ByteArray = ownSample(context, id).readBytes()

    /** Deletes a voice made on this phone. */
    fun deleteOwnVoice(context: Context, id: String) {
        if (!PocketTts.isId(id)) return
        ownSample(context, id).delete()
        ownName(context, id).delete()
    }

    private fun loadLocked(context: Context, engine: PhoneEngine): Long {
        check(supported) { "This phone can't run the on-phone voice" }
        val dir = modelDir(context, engine)
        if (handle != 0L && loadedFrom == dir.path) return handle
        releaseLocked()
        if (engine == PhoneEngine.POCKET) {
            // Pocket TTS ships no config in ptts' format: write ours beside the weights.
            val config = File(dir, "config.json")
            if (!config.exists() || config.readText() != PocketTts.CONFIG_JSON) config.writeText(PocketTts.CONFIG_JSON)
        }
        val threads = Phonon.threads(Runtime.getRuntime().availableProcessors())
        handle = PhononNative.nLoad(dir.path, threads)
        loadedFrom = dir.path
        return handle
    }

    /** Frees the model (Settings deleted it, or memory is wanted back). */
    fun release() {
        lock.withLock { releaseLocked() }
        NeuVoice.release()
    }

    private fun releaseLocked() {
        if (handle != 0L) PhononNative.nFree(handle)
        handle = 0L
        loadedFrom = null
        registered.clear()
    }
}

package ai.voxctrl.keys

import ai.voxctrl.keys.core.ModelDownload
import ai.voxctrl.keys.core.Phonon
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
 * a VoxCtrl account, or turned it on under Settings → Voice, and the model
 * (65 MB, [Phonon.MODEL]) is downloaded; until then the VoxCtrl server speaks.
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

    fun modelReady(context: Context): Boolean = ModelStore.ready(context, Phonon.MODEL)

    /** Whether replies are spoken on this phone now (see [Phonon.speaksOnPhone]). */
    fun speaksHere(context: Context, prefs: Prefs): Boolean =
        Phonon.speaksOnPhone(prefs.signedIn, prefs.phoneVoice, supported, modelReady(context))

    /** The voice replies are spoken in: the account's when signed in, else the phone's own pick. */
    fun setting(prefs: Prefs): String = if (prefs.signedIn) prefs.accountInfo?.replyVoice.orEmpty() else prefs.phoneVoiceName

    private fun modelDir(context: Context) = File(ModelStore.root(context), Phonon.DIR)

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
     * Speaks [text] in the voice of [setting], handing each piece of 24 kHz
     * mono audio to [onPcm] (false stops). True when all of it was spoken.
     * Loads the model on first use. Blocks: call it off the main thread.
     */
    fun speak(context: Context, prefs: Prefs, setting: String, text: String, onPcm: (FloatArray) -> Boolean): Boolean {
        val choice = Phonon.choice(setting)
        val file = voiceFile(context, prefs, choice)
        return lock.withLock {
            val h = loadLocked(context)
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

    private fun loadLocked(context: Context): Long {
        check(supported) { "This phone can't run the on-phone voice" }
        val dir = modelDir(context).path
        if (handle != 0L && loadedFrom == dir) return handle
        releaseLocked()
        val threads = Phonon.threads(Runtime.getRuntime().availableProcessors())
        handle = PhononNative.nLoad(dir, threads)
        loadedFrom = dir
        return handle
    }

    /** Frees the model (Settings deleted it, or memory is wanted back). */
    fun release() = lock.withLock { releaseLocked() }

    private fun releaseLocked() {
        if (handle != 0L) PhononNative.nFree(handle)
        handle = 0L
        loadedFrom = null
        registered.clear()
    }
}

package ai.voxctrl.keys

import ai.voxctrl.keys.core.LocalModel
import ai.voxctrl.keys.core.LocalModels
import ai.voxctrl.keys.core.TranscriptGuard
import android.os.Build
import android.os.SystemClock
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The phone's own speech recognition: one [LocalModel] at a time, loaded
 * through transcribe.cpp (`libvoxkeys_local.so`, built from
 * app/src/main/cpp) and kept loaded for the next dictation.
 *
 * One model, one session, one run at a time. The keyboard's final
 * transcription [stops][abort] a live-text run in progress rather than wait
 * for it, and a live-text clip that finds the engine busy is skipped
 * ([tryTranscribe]). The weights are memory-mapped, so Android can drop
 * their pages under pressure and read them back from the file.
 */
object LocalEngine {
    class Loaded(val model: LocalModel, val path: String, val threads: Int, val handle: Long)

    private val lock = ReentrantLock()

    @Volatile
    private var loaded: Loaded? = null

    private val library: Boolean by lazy {
        try {
            System.loadLibrary("voxkeys_local")
            true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Whether this phone can run a model at all: an arm64 CPU with the dot
     * product instructions the library was built for (ARMv8.2, every Fold),
     * or the x86-64 emulator. Checked before the library is loaded, so an
     * older phone is told so rather than crashing on an unknown instruction.
     */
    val supported: Boolean by lazy {
        // The primary ABI is the one the app's native library was installed for:
        // an x86-64 emulator also lists arm64-v8a, for translated apps.
        when (Build.SUPPORTED_ABIS.firstOrNull()) {
            "arm64-v8a" -> cpuFeatures().let { "asimddp" in it && "fphp" in it } && library
            "x86_64" -> library
            else -> false
        }
    }

    /** Whether the CPU lists every one of [features] in /proc/cpuinfo. */
    fun cpuHas(vararg features: String): Boolean = cpuFeatures().let { found -> features.all { it in found } }

    private fun cpuFeatures(): Set<String> = try {
        File("/proc/cpuinfo").readLines()
            .filter { it.startsWith("Features") || it.startsWith("flags") } // arm64, x86-64
            .flatMap { it.substringAfter(':').trim().split(' ') }
            .toSet()
    } catch (_: Exception) {
        emptySet()
    }

    /** transcribe.cpp's version, for the Model test page. */
    fun version(): String = if (supported) nativeVersion() else "unavailable"

    /** The model loaded now, if any. */
    val current: LocalModel? get() = loaded?.model

    /**
     * Loads [model] from [file] with [threads] threads, freeing any other
     * model first so two are never in memory together (as the desktop's
     * Cohere sidecar does). Returns how long loading took, or 0 when it was
     * already loaded. Blocks; call it off the main thread.
     */
    fun load(model: LocalModel, file: File, threads: Int): Long = lock.withLock {
        check(supported) { "This phone can't run on-device models" }
        val now = loaded
        if (now != null && now.path == file.path && now.threads == threads) return 0
        releaseLocked()
        val started = SystemClock.elapsedRealtime()
        val handle = nativeLoad(file.path, threads)
        loaded = Loaded(model, file.path, threads, handle)
        SystemClock.elapsedRealtime() - started
    }

    /**
     * Transcribes 16 kHz mono [pcm] with the loaded model, waiting for any
     * run in progress. [language] is the user's setting; the model is given
     * it only if it knows it. The result has been through [TranscriptGuard].
     * Throws when nothing is loaded or the run failed or was [abort]ed.
     */
    fun transcribe(pcm: FloatArray, language: String?): String = lock.withLock { runLocked(pcm, language) }

    /**
     * [load] and [transcribe] in one go, for a recording's notes
     * ([RecordNotesService]): the keyboard may load another model, or free
     * this one, between two parts.
     */
    fun transcribeWith(model: LocalModel, file: File, threads: Int, pcm: FloatArray, language: String?): String = lock.withLock {
        load(model, file, threads)
        runLocked(pcm, language)
    }

    /**
     * Hands-free mode's island (a second or so that may be "send"): as
     * [transcribe], but a live clip in progress is stopped rather than waited
     * for, because a skipped island would be a missed "send".
     */
    fun transcribeIsland(pcm: FloatArray, language: String?): String {
        if (!lock.tryLock()) {
            abort()
            lock.lock()
        }
        return try {
            runLocked(pcm, language)
        } finally {
            lock.unlock()
        }
    }

    /** As [transcribe], but null at once if the engine is busy or the wait passes [waitMs]. */
    fun tryTranscribe(pcm: FloatArray, language: String?, waitMs: Long = 0): String? {
        if (!lock.tryLock(waitMs, TimeUnit.MILLISECONDS)) return null
        return try {
            runLocked(pcm, language)
        } finally {
            lock.unlock()
        }
    }

    private fun runLocked(pcm: FloatArray, language: String?): String {
        val engine = loaded ?: throw IllegalStateException("No model loaded")
        val raw = nativeTranscribe(engine.handle, pcm, engine.model.languageFor(language), engine.model == LocalModels.COHERE_NANO)
        return TranscriptGuard.clean(raw)
    }

    /** transcribe.cpp's split of the last run: load, mel, encode, decode, in ms; zeros when not measured. */
    fun timings(): FloatArray = lock.withLock { loaded?.let { nativeTimings(it.handle) } ?: FloatArray(4) }

    /** Stops the run in progress, from any thread; it throws "Stopped". */
    fun abort() {
        loaded?.let { nativeAbort(it.handle) }
    }

    /** Frees the model, once any run in progress has stopped. */
    fun release() {
        abort()
        lock.withLock { releaseLocked() }
    }

    /** Frees the model if it is the one in [file], before that file is deleted. */
    fun releaseIfLoaded(file: File) {
        if (loaded?.path == file.path) release()
    }

    private fun releaseLocked() {
        loaded?.let { nativeFree(it.handle) }
        loaded = null
    }

    @JvmStatic private external fun nativeVersion(): String
    @JvmStatic private external fun nativeLoad(path: String, threads: Int): Long
    @JvmStatic private external fun nativeTranscribe(handle: Long, pcm: FloatArray, language: String?, clean: Boolean): String
    @JvmStatic private external fun nativeTimings(handle: Long): FloatArray
    @JvmStatic private external fun nativeAbort(handle: Long)
    @JvmStatic private external fun nativeFree(handle: Long)
}

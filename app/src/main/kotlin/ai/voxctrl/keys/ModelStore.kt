package ai.voxctrl.keys

import ai.voxctrl.keys.core.LocalModel
import ai.voxctrl.keys.core.LocalModels
import ai.voxctrl.keys.core.ModelDownload
import ai.voxctrl.keys.core.ModelFile
import ai.voxctrl.keys.core.ModelPack
import ai.voxctrl.keys.core.NeuTts
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.Executors

/**
 * The phone's downloaded models: where they are, which are whole, and the
 * one download that may be running. A model is a [ModelPack]: one file for
 * a transcription model, the four files of the on-phone reply voice
 * ([ai.voxctrl.keys.core.Phonon.MODEL]), or one catalog voice.
 *
 * Models live in the app's no-backup folder (`noBackupFilesDir/models`): a
 * few hundred megabytes that can be downloaded again are never put in a
 * backup. Downloads run one at a time on their own thread, in the app's
 * process, so they carry on when the settings page is left; a download
 * that is stopped (or the app closed) resumes from where it got to.
 */
object ModelStore {
    /** What a model's row shows. [done] and [total] in bytes. */
    sealed interface State {
        object Missing : State
        data class Partial(val done: Long, val total: Long) : State
        data class Downloading(val done: Long, val total: Long) : State
        object Ready : State
        data class Failed(val message: String) : State
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "voxctrl-models") }
    private val listeners = mutableSetOf<() -> Unit>()

    // Main thread only.
    private val running = mutableMapOf<String, State.Downloading>()
    private val failed = mutableMapOf<String, String>()

    @Volatile
    private var cancelled: String? = null

    /** The models folder. */
    fun root(context: Context) = File(context.noBackupFilesDir, "models")

    fun file(context: Context, file: ModelFile) = File(root(context), file.path)

    private fun part(context: Context, file: ModelFile) = File(root(context), file.path + ".part")

    private fun whole(context: Context, file: ModelFile) = file(context, file).length() == file.bytes

    fun ready(context: Context, model: ModelPack): Boolean = model.files.all { whole(context, it) }

    /** The model that turns speech into text on this phone, or null when the server does it. */
    fun forDictation(context: Context, prefs: Prefs): LocalModel? =
        LocalModels.find(prefs.localModel)?.takeIf { prefs.onDevice && LocalEngine.supported && ready(context, it) }

    /** Bytes of [model] on the phone: whole files and parts. */
    private fun have(context: Context, model: ModelPack): Long =
        model.files.sumOf { if (whole(context, it)) it.bytes else part(context, it).length() }

    /** Main thread. */
    fun state(context: Context, model: ModelPack): State {
        running[model.id]?.let { return it }
        failed[model.id]?.let { return State.Failed(it) }
        if (ready(context, model)) return State.Ready
        val have = have(context, model)
        return if (have > 0) State.Partial(have, model.totalBytes) else State.Missing
    }

    /** Space the downloaded models and voices take, in bytes. */
    fun used(context: Context): Long =
        root(context).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Main thread. Called on the main thread after any change, until [unlisten]. */
    fun listen(listener: () -> Unit) {
        listeners += listener
    }

    fun unlisten(listener: () -> Unit) {
        listeners -= listener
    }

    private fun changed() = listeners.toList().forEach { it() }

    /** Main thread. Starts (or resumes) [model]'s download, queued behind any other. */
    fun download(context: Context, model: ModelPack) {
        if (running.containsKey(model.id) || ready(context, model)) return
        val app = context.applicationContext
        failed.remove(model.id)
        running[model.id] = State.Downloading(have(app, model), model.totalBytes)
        if (cancelled == model.id) cancelled = null
        changed()
        worker.execute {
            val error = try {
                val download = ModelDownload(userAgent = "VoxCtrl-Keys/${Updater.currentVersion(app)}")
                var before = 0L
                for (f in model.files) {
                    if (!whole(app, f)) {
                        val earlier = before
                        download.download(
                            f,
                            file(app, f),
                            { done, _ ->
                                main.post {
                                    if (running.containsKey(model.id)) running[model.id] = State.Downloading(earlier + done, model.totalBytes)
                                    changed()
                                }
                            },
                            { cancelled == model.id },
                        )
                    }
                    before += f.bytes
                }
                null
            } catch (e: Exception) {
                if (cancelled == model.id) null else e.message ?: e.javaClass.simpleName
            }
            main.post {
                running.remove(model.id)
                if (error != null) failed[model.id] = error
                if (cancelled == model.id) cancelled = null
                changed()
            }
        }
    }

    /** Main thread. Stops [model]'s download; what it got so far is kept for next time. */
    fun cancel(model: ModelPack) {
        if (!running.containsKey(model.id)) return
        cancelled = model.id
    }

    /** Main thread. Deletes [model] and any part of it, freeing it first if it is loaded. */
    fun delete(context: Context, model: ModelPack) {
        cancel(model)
        val app = context.applicationContext
        failed.remove(model.id)
        worker.execute {
            if (model is LocalModel) LocalEngine.releaseIfLoaded(file(app, model)) else PhoneVoice.release()
            // NeuTTS's voice maker is of no use without its model.
            val files = if (model === NeuTts.MODEL) model.files + NeuTts.ENCODER_PACK.files else model.files
            for (f in files) {
                file(app, f).delete()
                part(app, f).delete()
            }
            main.post { changed() }
        }
    }
}

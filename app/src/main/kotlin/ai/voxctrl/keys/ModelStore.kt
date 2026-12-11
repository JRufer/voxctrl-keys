package ai.voxctrl.keys

import ai.voxctrl.keys.core.LocalModel
import ai.voxctrl.keys.core.LocalModels
import ai.voxctrl.keys.core.ModelDownload
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.Executors

/**
 * The phone's downloaded models: where they are, which are whole, and the
 * one download that may be running.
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

    private fun dir(context: Context) = File(context.noBackupFilesDir, "models")

    fun file(context: Context, model: LocalModel) = File(dir(context), model.file)

    private fun part(context: Context, model: LocalModel) = File(dir(context), model.file + ".part")

    fun ready(context: Context, model: LocalModel): Boolean = file(context, model).length() == model.bytes

    /** Main thread. */
    fun state(context: Context, model: LocalModel): State {
        running[model.id]?.let { return it }
        failed[model.id]?.let { return State.Failed(it) }
        if (ready(context, model)) return State.Ready
        val part = part(context, model).length()
        return if (part > 0) State.Partial(part, model.bytes) else State.Missing
    }

    /** Space the downloaded models take, in bytes. */
    fun used(context: Context): Long = LocalModels.ALL.sumOf { file(context, it).length() + part(context, it).length() }

    /** Main thread. Called on the main thread after any change, until [unlisten]. */
    fun listen(listener: () -> Unit) {
        listeners += listener
    }

    fun unlisten(listener: () -> Unit) {
        listeners -= listener
    }

    private fun changed() = listeners.toList().forEach { it() }

    /** Main thread. Starts (or resumes) [model]'s download, queued behind any other. */
    fun download(context: Context, model: LocalModel) {
        if (running.containsKey(model.id) || ready(context, model)) return
        val app = context.applicationContext
        failed.remove(model.id)
        running[model.id] = State.Downloading(part(app, model).length(), model.bytes)
        if (cancelled == model.id) cancelled = null
        changed()
        worker.execute {
            val error = try {
                ModelDownload(userAgent = "VoxCtrl-Keys/${Updater.currentVersion(app)}").download(
                    model,
                    file(app, model),
                    { done, total -> main.post { if (running.containsKey(model.id)) running[model.id] = State.Downloading(done, total); changed() } },
                    { cancelled == model.id },
                )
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
    fun cancel(model: LocalModel) {
        if (!running.containsKey(model.id)) return
        cancelled = model.id
    }

    /** Main thread. Deletes [model] and any part of it, freeing it first if it is loaded. */
    fun delete(context: Context, model: LocalModel) {
        cancel(model)
        val app = context.applicationContext
        failed.remove(model.id)
        worker.execute {
            val file = file(app, model)
            LocalEngine.releaseIfLoaded(file)
            file.delete()
            part(app, model).delete()
            main.post { changed() }
        }
    }
}

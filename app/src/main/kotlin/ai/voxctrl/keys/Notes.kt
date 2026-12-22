package ai.voxctrl.keys

import ai.voxctrl.keys.core.NoteStore
import ai.voxctrl.keys.core.NoteWriter
import ai.voxctrl.keys.core.RecordedNote
import ai.voxctrl.keys.core.ServerClient
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import java.io.File
import java.util.concurrent.Executors

/**
 * The phone's recording notes, shared by [RecordNotesService], which makes
 * them, and [NotesSection], which shows them (docs/recording-notes.md).
 *
 * They are kept as text in the app's no-backup folder: on this phone and
 * nowhere else, until the user deletes them.
 */
object Notes {
    private val main = Handler(Looper.getMainLooper())

    /** Reads and writes notes, and waits for the agent to write one, off the main thread. */
    val worker = Executors.newSingleThreadExecutor { Thread(it, "voxctrl-notes") }

    // Main thread only.
    private val listeners = mutableSetOf<() -> Unit>()

    /** The notes the agent is writing now. */
    private val writing = mutableSetOf<String>()

    @Volatile
    private var opened: NoteStore? = null

    fun store(context: Context): NoteStore = opened ?: synchronized(this) {
        opened ?: NoteStore(folder(context)).also { opened = it }
    }

    private fun folder(context: Context) = File(context.applicationContext.noBackupFilesDir, "notes")

    /** Whether there is any note, without reading them. */
    fun any(context: Context): Boolean = !folder(context).list().isNullOrEmpty()

    fun listen(listener: () -> Unit) {
        listeners += listener
    }

    fun stopListening(listener: () -> Unit) {
        listeners -= listener
    }

    /** Whether a screen is showing notes now, so a notification would say it twice. */
    val watched: Boolean get() = listeners.isNotEmpty()

    /** Something about the notes changed. From any thread. */
    fun changed() {
        main.post { listeners.toList().forEach { it() } }
    }

    fun beingWritten(id: String): Boolean = synchronized(writing) { id in writing }

    /**
     * Has the agent write the notes on a finished recording, and saves them,
     * or why it could not. Each piece is saved as it comes, so trying again
     * asks only for the rest. Blocks. Null when the note has been deleted.
     */
    fun write(context: Context, id: String): RecordedNote? {
        val store = store(context)
        if (synchronized(writing) { !writing.add(id) }) return store.find(id)
        try {
            val note = store.update(id) { it.copy(complete = true, problem = null) } ?: return null
            changed()
            val problem = try {
                val prefs = Prefs(context)
                val client = prefs.takeIf { it.notesOffered }?.hostedClient(ServerClient.NOTES_READ_TIMEOUT_MS)
                    ?: throw IllegalStateException(context.getString(R.string.notes_no_agent))
                val notes = NoteWriter(client::recordingNotes, client::combineNotes).write(note.transcript, note.pieces) { done ->
                    store.update(id) { it.copy(pieces = done) }
                }
                return store.update(id) { it.copy(notes = notes, pieces = emptyList()) }
            } catch (e: Exception) {
                e.message?.ifBlank { null } ?: context.getString(R.string.skills_failed)
            }
            return store.update(id) { it.copy(problem = problem) }
        } finally {
            synchronized(writing) { writing.remove(id) }
            changed()
        }
    }

    /** What a note is called: the agent's title, or when it was recorded. */
    fun title(context: Context, note: RecordedNote): String =
        note.notes?.title?.ifEmpty { null } ?: context.getString(R.string.notes_untitled, date(context, note))

    fun date(context: Context, note: RecordedNote): String = DateUtils.formatDateTime(
        context,
        note.startedAt,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
    )
}

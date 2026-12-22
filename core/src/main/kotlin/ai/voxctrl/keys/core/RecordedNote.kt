package ai.voxctrl.keys.core

import java.io.File
import java.io.IOException

/** What the hosted agent makes of a transcript, or of the notes on its pieces: `POST /v1/notes`. */
data class NoteSummary(
    val title: String,
    val summary: String,
    val decisions: List<String>,
    /** What somebody said would be done: suggestions, added to the to-do list only when the user picks them. */
    val todos: List<String>,
) {
    fun toMap(): Map<String, Any?> =
        mapOf("title" to title, "summary" to summary, "decisions" to decisions, "todos" to todos)

    companion object {
        /** Null without a summary in it. */
        fun from(fields: Map<*, *>?): NoteSummary? {
            val summary = (fields?.get("summary") as? String)?.trim()?.ifEmpty { null } ?: return null
            fun list(key: String) = (fields[key] as? List<*>).orEmpty()
                .filterIsInstance<String>().map { it.trim() }.filter { it.isNotEmpty() }
            return NoteSummary((fields["title"] as? String).orEmpty().trim(), summary, list("decisions"), list("todos"))
        }
    }
}

/**
 * One recording as the phone keeps it: its transcript and, once written, the
 * notes on it. Text only; the audio was dropped as it was transcribed. Kept
 * on this phone and nowhere else ([NoteStore]).
 */
data class RecordedNote(
    /** When the recording began, in milliseconds since the epoch: also its name in the store. */
    val startedAt: Long,
    /** How long it was. */
    val seconds: Int = 0,
    val transcript: String = "",
    /** The recording has stopped and every part of it has been transcribed. */
    val complete: Boolean = false,
    /** Parts that could not be transcribed. */
    val missed: Int = 0,
    /** The notes on the pieces done so far, so that trying again carries on from there ([NoteWriter]). */
    val pieces: List<NoteSummary> = emptyList(),
    val notes: NoteSummary? = null,
    /** Which of the suggested to-dos have been added, by position. */
    val added: Set<Int> = emptySet(),
    /** Why the notes could not be written; null when nothing went wrong. */
    val problem: String? = null,
) {
    val id: String get() = startedAt.toString()

    fun toJson(): String = Json.write(
        mapOf(
            "started_at" to startedAt,
            "seconds" to seconds,
            "transcript" to transcript,
            "complete" to complete,
            "missed" to missed,
            "pieces" to pieces.map { it.toMap() },
            "notes" to notes?.toMap(),
            "added" to added.sorted(),
            "problem" to problem,
        ),
    )

    /** With another part's [text] at the end of the transcript. */
    fun withPart(text: String): RecordedNote {
        val part = text.trim()
        return if (part.isEmpty()) this else copy(transcript = if (transcript.isEmpty()) part else "$transcript $part")
    }

    /** The note as text to copy or share, with [headings] for its sections; [title] stands in until it has one. */
    fun markdown(title: String, headings: Headings): String = buildString {
        append("# ").append(notes?.title?.ifEmpty { null } ?: title).append('\n')
        notes?.let {
            append('\n').append(it.summary).append('\n')
            section(headings.decisions, it.decisions, "- ")
            section(headings.todos, it.todos, "- [ ] ")
        }
        if (transcript.isNotEmpty()) append("\n## ").append(headings.transcript).append("\n\n").append(transcript).append('\n')
    }

    private fun StringBuilder.section(heading: String, items: List<String>, bullet: String) {
        if (items.isEmpty()) return
        append("\n## ").append(heading).append("\n\n")
        items.forEach { append(bullet).append(it).append('\n') }
    }

    data class Headings(val decisions: String, val todos: String, val transcript: String)

    companion object {
        fun from(json: String): RecordedNote? {
            val fields = Json.parseObject(json) ?: return null
            fun int(key: String) = (fields[key] as? Double)?.toInt() ?: 0
            return RecordedNote(
                startedAt = (fields["started_at"] as? Double)?.toLong() ?: return null,
                seconds = int("seconds"),
                transcript = fields["transcript"] as? String ?: "",
                complete = fields["complete"] == true,
                missed = int("missed"),
                pieces = (fields["pieces"] as? List<*>).orEmpty().mapNotNull { NoteSummary.from(it as? Map<*, *>) },
                notes = NoteSummary.from(fields["notes"] as? Map<*, *>),
                added = (fields["added"] as? List<*>).orEmpty().filterIsInstance<Double>().map { it.toInt() }.toSet(),
                problem = fields["problem"] as? String,
            )
        }
    }
}

/**
 * The phone's notes: one JSON file each in [folder], which the app keeps out
 * of backups. A save replaces the file whole, so a phone that dies while
 * recording keeps every part saved before.
 */
class NoteStore(private val folder: File) {
    /** Newest first. A file that can't be read is left out. */
    @Synchronized
    fun list(): List<RecordedNote> = folder.listFiles().orEmpty()
        .filter { it.name.endsWith(SUFFIX) }
        .mapNotNull(::read)
        .sortedByDescending { it.startedAt }

    @Synchronized
    fun find(id: String): RecordedNote? = file(id).takeIf { it.isFile }?.let(::read)

    @Synchronized
    fun save(note: RecordedNote) {
        folder.mkdirs()
        val part = File(folder, note.id + ".tmp")
        part.writeText(note.toJson())
        if (!part.renameTo(file(note.id))) throw IOException("The note could not be saved.")
    }

    /** Saves [change] made to the note as it is now; null when it has been deleted. */
    @Synchronized
    fun update(id: String, change: (RecordedNote) -> RecordedNote): RecordedNote? {
        val changed = change(find(id) ?: return null)
        save(changed)
        return changed
    }

    @Synchronized
    fun delete(id: String) {
        file(id).delete()
    }

    private fun file(id: String): File {
        require(id.isNotEmpty() && id.all { it.isDigit() }) { "not a note" }
        return File(folder, id + SUFFIX)
    }

    private fun read(file: File): RecordedNote? = try {
        RecordedNote.from(file.readText())
    } catch (_: IOException) {
        null
    }

    private companion object {
        const val SUFFIX = ".json"
    }
}

/**
 * Has a transcript turned into notes: in pieces the service takes, then
 * those combined into one. Each call is a turn of the plan, so the pieces
 * done are handed to [progress] as they come, and are not asked for again
 * when a later call fails and the user tries again.
 */
class NoteWriter(
    private val summarise: (String) -> NoteSummary,
    private val combine: (List<NoteSummary>) -> NoteSummary,
) {
    fun write(transcript: String, done: List<NoteSummary>, progress: (List<NoteSummary>) -> Unit): NoteSummary {
        val pieces = split(transcript)
        require(pieces.isNotEmpty()) { "nothing to write notes from" }
        val notes = done.take(pieces.size).toMutableList()
        for (piece in pieces.drop(notes.size)) {
            notes += summarise(piece)
            progress(notes.toList())
        }
        return if (notes.size == 1) notes[0] else combine(notes)
    }

    companion object {
        /** The most characters in a piece: the service takes 16,000. */
        const val MAX_PIECE = 15_000

        /**
         * [transcript] in pieces of about the same length, none over
         * [MAX_PIECE], each ending with a sentence where there is one to end.
         */
        fun split(transcript: String): List<String> {
            val pieces = mutableListOf<String>()
            var rest = transcript.trim()
            while (rest.length > MAX_PIECE) {
                val even = rest.length / ((rest.length + MAX_PIECE - 1) / MAX_PIECE)
                val end = (even until MAX_PIECE).firstOrNull { rest[it - 1] in ".?!。？！" && (rest[it] == ' ' || rest[it - 1] in "。？！") }
                    ?: rest.lastIndexOf(' ', MAX_PIECE).takeIf { it >= even }
                    ?: MAX_PIECE
                pieces += rest.substring(0, end).trim()
                rest = rest.substring(end).trim()
            }
            if (rest.isNotEmpty()) pieces += rest
            return pieces
        }
    }
}

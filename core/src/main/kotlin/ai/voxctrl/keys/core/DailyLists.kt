package ai.voxctrl.keys.core

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeParseException

/** How often a to-do comes back; [wire] is the agent's word for it. */
enum class Repeat(val wire: String) {
    DAILY("daily"), WEEKDAYS("weekdays"), WEEKLY("weekly"), MONTHLY("monthly");

    companion object {
        fun of(wire: Any?): Repeat? = values().firstOrNull { it.wire == wire }
    }
}

/** One open to-do, as a hosted agent keeps it (`GET /v1/tasks`). */
data class Todo(
    val id: String,
    val title: String,
    val notes: String,
    /** When; for a repeating one, the next time. */
    val dueAt: Instant?,
    val repeat: Repeat?,
) {
    enum class Group { OVERDUE, TODAY, LATER, NO_DATE }

    fun group(now: ZonedDateTime): Group = when {
        dueAt == null -> Group.NO_DATE
        dueAt < now.toInstant() -> Group.OVERDUE
        dueAt.atZone(now.zone).toLocalDate() == now.toLocalDate() -> Group.TODAY
        else -> Group.LATER
    }

    companion object {
        /** The open to-dos, soonest first, then the ones without a time. Timers are not among them. */
        fun parseList(body: String): List<Todo>? {
            val tasks = Json.parseObject(body)?.get("tasks") as? List<*> ?: return null
            return tasks.mapNotNull {
                val task = it as? Map<*, *> ?: return@mapNotNull null
                if ((task["status"] ?: "open") != "open" || task["created_from"] == "timer") return@mapNotNull null
                Todo(
                    id = (task["id"] as? String)?.takeIf(::plainId) ?: return@mapNotNull null,
                    title = task["title"] as? String ?: return@mapNotNull null,
                    notes = task["notes"] as? String ?: "",
                    dueAt = instant(task["due_at"]),
                    repeat = Repeat.of(task["repeat"]),
                )
            }.sortedWith(compareBy(nullsLast()) { it.dueAt })
        }

        /**
         * What a new or edited to-do is sent as. What the agent would refuse
         * is refused here. A due time cannot be taken away again: without one
         * the agent keeps the one it has. [repeats] is false for an agent that
         * does not know the word.
         */
        fun body(
            title: String,
            notes: String,
            dueAt: Instant?,
            repeat: Repeat?,
            editing: Boolean,
            repeats: Boolean,
            zone: String? = Clock.local().timeZone,
        ): String {
            if (title.isBlank()) throw ServerException(Failure.SERVER_ERROR, "Write what there is to do.")
            if (repeat != null && dueAt == null) {
                throw ServerException(Failure.SERVER_ERROR, "A to-do that repeats needs a date and time.")
            }
            val fields = linkedMapOf<String, Any?>("title" to title.trim(), "notes" to notes.trim())
            if (dueAt != null) fields["due_at"] = dueAt.toString()
            // Null stops a repeat.
            if (repeats && (repeat != null || editing)) fields["repeat"] = repeat?.wire
            // It keeps its time of day when the clocks change.
            if (repeats && repeat != null && zone != null) fields["time_zone"] = zone
            return Json.write(fields)
        }

        const val MAX_TITLE = 300
        const val MAX_NOTES = 2000
    }
}

/** A past conversation, to tell it from the others (`GET /v1/conversations`). */
data class PastConversation(
    val id: String,
    /** How its first message starts. */
    val preview: String,
    val lastUsed: Instant?,
) {
    /** The skill whose schedule started it, as a title ("Morning briefing"); null when the person did. */
    val scheduledSkill: String?
        get() = preview.takeIf { it.startsWith(SCHEDULED) }?.removePrefix(SCHEDULED)?.let(::skillTitle)

    companion object {
        /** What a scheduled run's first message starts with, on every device. */
        const val SCHEDULED = "Scheduled: "

        /** "morning-briefing" as a person writes it. */
        fun skillTitle(name: String): String =
            name.split('-', '_').filter { it.isNotEmpty() }.joinToString(" ").replaceFirstChar { it.uppercase() }

        /** Newest first, as the agent lists them. */
        fun parseList(body: String): List<PastConversation>? {
            val list = Json.parseObject(body)?.get("conversations") as? List<*> ?: return null
            return list.mapNotNull {
                val fields = it as? Map<*, *> ?: return@mapNotNull null
                PastConversation(
                    id = (fields["session_id"] as? String)?.takeIf(::plainId) ?: return@mapNotNull null,
                    preview = (fields["preview"] as? String).orEmpty().trim(),
                    lastUsed = instant(fields["last_used_at"]),
                )
            }
        }
    }
}

/** Messages of a conversation, oldest first; [before] asks for the ones before them, null when there are none. */
data class PastMessages(val messages: List<Message>, val before: Long?) {
    data class Message(val fromUser: Boolean, val text: String)

    companion object {
        fun parse(body: String): PastMessages? {
            val fields = Json.parseObject(body) ?: return null
            val list = fields["messages"] as? List<*> ?: return null
            return PastMessages(
                list.mapNotNull {
                    val message = it as? Map<*, *> ?: return@mapNotNull null
                    Message(message["role"] == "user", message["content"] as? String ?: return@mapNotNull null)
                },
                (fields["before"] as? Double)?.toLong(),
            )
        }
    }
}

/** How many days the agent keeps messages, and the most the plan allows (`GET /v1/me/settings`). */
data class Retention(val days: Int, val max: Int) {
    /** The lengths to choose from: always the one it is now and the longest. */
    val choices: List<Int> get() = (listOf(1, 7, 30) + days + max).filter { it <= max || it == days }.distinct().sorted()

    companion object {
        fun parse(body: String): Retention? {
            val fields = Json.parseObject(body) ?: return null
            return Retention(
                (fields["message_retention_days"] as? Double)?.toInt() ?: return null,
                (fields["max_message_retention_days"] as? Double)?.toInt() ?: return null,
            )
        }
    }
}

/** An id that goes into a path: nothing that could change which path it is. */
internal fun plainId(id: String): Boolean =
    id.length in 1..128 && ".." !in id && id != "." &&
        id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "-_.:" }

private fun instant(text: Any?): Instant? = try {
    (text as? String)?.let { OffsetDateTime.parse(it).toInstant() }
} catch (_: DateTimeParseException) {
    null
}

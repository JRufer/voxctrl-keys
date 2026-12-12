package ai.voxctrl.keys.core

import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/**
 * A reminder or timer the hosted agent set ("remind me at 5 to call mum",
 * "set a 10 minute timer"). The agent keeps them as tasks with a due time; the
 * phone fetches them and shows a notification when one is due (docs/agent.md,
 * "Reminders and timers"). Nothing is pushed: the phone asks.
 */
data class Reminder(
    /** The agent's task id. */
    val id: String,
    /** What to remind the person of. */
    val title: String,
    /** When, in milliseconds since the epoch. */
    val dueAtMillis: Long,
    /** A countdown timer rather than a reminder. */
    val timer: Boolean,
) {
    /** The notification's title and text. */
    fun notification(agent: String): Pair<String, String> =
        if (timer) "Timer done" to "${title.removePrefix("Timer: ")} · $agent"
        else "Reminder" to "$title · $agent"

    companion object {
        /** One more than this late is not shown (the phone was off). */
        const val LATE_GRACE_MS = 15 * 60 * 1000L

        private fun millis(text: Any?): Long? = try {
            (text as? String)?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() }
        } catch (_: DateTimeParseException) {
            null
        }

        private fun clean(text: Any?): String =
            (text as? String).orEmpty().filter { !it.isISOControl() }.take(300).trim()

        private fun keep(list: List<Reminder>, nowMillis: Long): List<Reminder> =
            list.filter { it.title.isNotEmpty() && it.dueAtMillis + LATE_GRACE_MS > nowMillis }.sortedBy { it.dueAtMillis }

        /** From a hosted agent's `GET /v1/tasks`: its open tasks with a due time. */
        fun fromTasks(body: String, nowMillis: Long): List<Reminder> {
            val tasks = Json.parseObject(body)?.get("tasks") as? List<*> ?: return emptyList()
            return keep(
                tasks.mapNotNull { t ->
                    val task = t as? Map<*, *> ?: return@mapNotNull null
                    if ((task["status"] ?: "open") != "open") return@mapNotNull null
                    Reminder(
                        task["id"] as? String ?: return@mapNotNull null,
                        clean(task["title"]),
                        millis(task["due_at"]) ?: return@mapNotNull null,
                        task["created_from"] == "timer",
                    )
                },
                nowMillis,
            )
        }

        /** From a VoxCtrl server's `GET /v1/agent/reminders` (VoxCtrl 1.0.26). */
        fun fromServer(body: String, nowMillis: Long): List<Reminder> {
            val list = Json.parseObject(body)?.get("reminders") as? List<*> ?: return emptyList()
            return keep(
                list.mapNotNull { r ->
                    val item = r as? Map<*, *> ?: return@mapNotNull null
                    Reminder(
                        item["id"] as? String ?: return@mapNotNull null,
                        clean(item["title"]),
                        millis(item["due_at"]) ?: return@mapNotNull null,
                        item["timer"] == true,
                    )
                },
                nowMillis,
            )
        }
    }
}

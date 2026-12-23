package ai.voxctrl.keys.core

import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * The times a five-field cron line stands for: how a skill's schedule is kept
 * in its `SKILL.md`. The agent only keeps it; the device the person chose
 * runs it, in its own local time (docs/daily.md). The same reading as
 * `Cron` in `crates/voxctrl-agent/src/schedule.rs` in the VoxCtrl repository.
 */
class Cron private constructor(
    private val minutes: Set<Int>,
    private val hours: Set<Int>,
    private val days: Set<Int>,
    private val months: Set<Int>,
    /** 0 is Sunday. */
    private val weekdays: Set<Int>,
    /** Cron runs on either when both a day of the month and a weekday are given. */
    private val eitherDay: Boolean,
) {
    private fun onDay(at: ZonedDateTime): Boolean {
        val day = at.dayOfMonth in days
        val weekday = at.dayOfWeek.value % 7 in weekdays
        return at.monthValue in months && if (eitherDay) day || weekday else day && weekday
    }

    private fun fallsOn(at: ZonedDateTime) = at.minute in minutes && at.hour in hours && onDay(at)

    /** The latest time it fell on in the [GRACE] before [now], read in [now]'s time zone. */
    fun lastDue(now: ZonedDateTime): Instant? {
        val minute = now.withSecond(0).withNano(0)
        return (0 until GRACE.toMinutes()).firstNotNullOfOrNull { back ->
            minute.minusMinutes(back).takeIf(::fallsOn)?.toInstant()
        }
    }

    /** The first time it falls on after [now]; null when there is none within four years (a 30 February). */
    fun next(now: ZonedDateTime): Instant? {
        for (ahead in 0L..4 * 366) {
            val day = now.toLocalDate().plusDays(ahead)
            if (!onDay(day.atTime(LocalTime.NOON).atZone(now.zone))) continue
            for (hour in hours.sorted()) {
                for (minute in minutes.sorted()) {
                    val at = day.atTime(hour, minute).atZone(now.zone)
                    // A time the clocks skip that night moves on an hour: not this one.
                    if (at.hour == hour && at.isAfter(now)) return at.toInstant()
                }
            }
        }
        return null
    }

    companion object {
        /** A phone that was off or offline still runs a schedule this long after its time. */
        val GRACE: Duration = Duration.ofHours(1)

        /** Null when it is not one: numbers, `*`, `-`, `/` and `,` only. */
        fun parse(line: String): Cron? {
            val fields = line.trim().split(Regex("\\s+"))
            if (fields.size != 5) return null
            return Cron(
                minutes = field(fields[0], 0, 59) ?: return null,
                hours = field(fields[1], 0, 23) ?: return null,
                days = field(fields[2], 1, 31) ?: return null,
                months = field(fields[3], 1, 12) ?: return null,
                // Sunday is 0 and 7.
                weekdays = field(fields[4], 0, 7)?.map { it % 7 }?.toSet() ?: return null,
                eitherDay = !fields[2].startsWith("*") && !fields[4].startsWith("*"),
            )
        }

        private fun field(text: String, min: Int, max: Int): Set<Int>? {
            val out = mutableSetOf<Int>()
            for (part in text.split(',')) {
                val step = if ('/' in part) number(part.substringAfter('/'))?.takeIf { it > 0 } ?: return null else 1
                val range = part.substringBefore('/')
                val from: Int
                val to: Int
                when {
                    range == "*" -> {
                        from = min
                        to = max
                    }
                    '-' in range -> {
                        from = number(range.substringBefore('-')) ?: return null
                        to = number(range.substringAfter('-')) ?: return null
                    }
                    else -> {
                        from = number(range) ?: return null
                        to = if (step > 1) max else from
                    }
                }
                if (from < min || to > max || from > to) return null
                out += from..to step step
            }
            return out
        }

        private fun number(text: String): Int? =
            text.takeIf { it.length in 1..4 && it.all { c -> c in '0'..'9' } }?.toInt()
    }
}

/** Days of the week (0 is Sunday) and a time: the schedules the Schedule row sets. */
data class SkillSchedule(val days: Set<Int>, val hour: Int, val minute: Int) {
    val everyDay: Boolean get() = days.size == 7
    val onWeekdays: Boolean get() = days == WEEKDAYS

    fun toCron(): String {
        val on = when {
            everyDay -> "*"
            onWeekdays -> "1-5"
            else -> days.sorted().joinToString(",")
        }
        return "$minute $hour * * $on"
    }

    companion object {
        val WEEKDAYS = setOf(1, 2, 3, 4, 5)
        val DEFAULT = SkillSchedule(WEEKDAYS, 8, 0)
        private val SIMPLE = Regex("""(\d{1,2}) (\d{1,2}) \* \* ([\d,*-]+)""")

        /** A cron line as days and a time; null when it says something those cannot. */
        fun fromCron(cron: String): SkillSchedule? {
            val line = cron.trim().replace(Regex("\\s+"), " ")
            if (Cron.parse(line) == null) return null
            val (minute, hour, on) = SIMPLE.matchEntire(line)?.destructured ?: return null
            val days = on.split(',').flatMap { part ->
                if (part == "*") return@flatMap 0..6
                part.substringBefore('-').toInt()..part.substringAfter('-').toInt()
            }.map { it % 7 }.toSet()
            return SkillSchedule(days, hour.toInt(), minute.toInt())
        }

        /** [skillMd] with its `schedule` set to [cron], or without one. */
        fun inSkill(skillMd: String, cron: String?): String {
            if (cron != null && Cron.parse(cron) == null) {
                throw ServerException(Failure.SERVER_ERROR, "That is not a time to run at.")
            }
            val lines = skillMd.replace("\r\n", "\n").split('\n')
            val end = lines.drop(1).indexOfFirst { it.trimEnd() == "---" } + 1
            if (lines.first().trimEnd() != "---" || end == 0) {
                throw ServerException(
                    Failure.SERVER_ERROR, "The skill does not start with its name and description between two --- lines.",
                )
            }
            val head = lines.take(end).filterNot { it.startsWith("schedule:") }
            val line = cron?.let { "schedule: \"${it.trim().replace(Regex("\\s+"), " ")}\"" }
            return (head + listOfNotNull(line) + lines.drop(end)).joinToString("\n")
        }
    }
}

/**
 * Which skills this phone runs by itself, and when each last ran: what is
 * kept between one alarm and the next. Every change makes a new plan; the
 * app stores it with [toJson].
 */
data class SchedulePlan(val entries: List<Entry> = emptyList()) {
    data class Entry(
        val id: String,
        /** The skill's name, "morning-briefing". */
        val name: String,
        val cron: String,
        /** Times up to this one do not count: the schedule, or running it here, is newer. */
        val since: Long,
        /** The time it last ran for. */
        val ran: Long? = null,
        /** When a run last could not start. */
        val tried: Long? = null,
    )

    /**
     * The plan for a fresh list of skills. A schedule that is new to this
     * phone, or was changed, starts with its next time, not the one just gone.
     */
    fun with(skills: List<SkillInfo>, now: Instant): SchedulePlan = SchedulePlan(
        skills.filter { it.enabled }.mapNotNull { skill ->
            val cron = skill.schedule?.takeIf { Cron.parse(it) != null } ?: return@mapNotNull null
            entries.firstOrNull { it.id == skill.id && it.cron == cron }?.copy(name = skill.name)
                ?: Entry(skill.id, skill.name, cron, now.toEpochMilli())
        },
    )

    /** The runs to start at [now], with the time each was due. */
    fun due(now: ZonedDateTime): List<Pair<Entry, Long>> = entries.mapNotNull { entry ->
        waiting(entry, now)?.takeIf { entry.tried == null || now.toInstant().toEpochMilli() - entry.tried >= RETRY_MS }
            ?.let { entry to it }
    }

    /** The time [entry] is due for and has not run for. A skill never runs more than once an hour: each is a turn. */
    private fun waiting(entry: Entry, now: ZonedDateTime): Long? =
        Cron.parse(entry.cron)?.lastDue(now)?.toEpochMilli()
            ?.takeIf { it > entry.since && (entry.ran == null || it - entry.ran >= GAP_MS) }

    /** When to look again: the next time any of them is due, or a failed start is tried again. */
    fun nextLook(now: ZonedDateTime): Long? = entries.mapNotNull { entry ->
        if (waiting(entry, now) != null) {
            maxOf(now.toInstant().toEpochMilli(), (entry.tried ?: 0) + RETRY_MS)
        } else {
            Cron.parse(entry.cron)?.next(now)?.toEpochMilli()
        }
    }.minOrNull()

    /** [id] is being run for the time [at], so it is not run for it again. */
    fun started(id: String, at: Long): SchedulePlan = change(id) { it.copy(ran = at, tried = null) }

    /** The agent did not take on the run due at [at]: it stays due until [tooLate]. */
    fun refused(id: String, now: Instant): SchedulePlan = change(id) { it.copy(tried = now.toEpochMilli()) }

    private fun change(id: String, how: (Entry) -> Entry) = SchedulePlan(entries.map { if (it.id == id) how(it) else it })

    fun toJson(): String = Json.write(
        entries.map {
            mapOf("id" to it.id, "name" to it.name, "cron" to it.cron, "since" to it.since, "ran" to it.ran, "tried" to it.tried)
        },
    )

    companion object {
        const val RETRY_MS = 5 * 60 * 1000L
        private const val GAP_MS = 60 * 60 * 1000L

        /** Whether a run due at [at] is not tried again after failing at [now]. */
        fun tooLate(at: Long, now: Instant): Boolean = now.toEpochMilli() + RETRY_MS - at >= Cron.GRACE.toMillis()

        fun parse(text: String?): SchedulePlan {
            val list = try {
                Json.parse(text ?: "[]") as? List<*>
            } catch (_: Json.ParseException) {
                null
            }
            return SchedulePlan(
                list.orEmpty().mapNotNull {
                    val entry = it as? Map<*, *> ?: return@mapNotNull null
                    Entry(
                        id = entry["id"] as? String ?: return@mapNotNull null,
                        name = entry["name"] as? String ?: return@mapNotNull null,
                        cron = entry["cron"] as? String ?: return@mapNotNull null,
                        since = (entry["since"] as? Double)?.toLong() ?: return@mapNotNull null,
                        ran = (entry["ran"] as? Double)?.toLong(),
                        tried = (entry["tried"] as? Double)?.toLong(),
                    )
                },
            )
        }
    }
}

/** How a skill that ran by itself went. */
data class ScheduledRun(
    /** The conversation it is kept in, its own. */
    val sessionId: String,
    /** The agent took it on: it counts as a turn, so it is not tried again. */
    val started: Boolean,
    /** The reply; null when there is none. */
    val reply: String?,
    /** Why there is none. */
    val error: String? = null,
)

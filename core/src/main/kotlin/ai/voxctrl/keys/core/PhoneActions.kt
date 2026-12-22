package ai.voxctrl.keys.core

import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Things Vox AI may do on this phone when asked (docs/protocol.md, "Phone
 * actions"): start a call, start a text, add a calendar event, or open
 * directions in the phone's maps app. Each has its own switch in Settings →
 * Vox AI Agent → What it can use, off by default, and the phone refuses any
 * action whose switch is off, whatever the server asks.
 *
 * Calls, texts and events are confirmed first: the phone builds the question
 * from the request's own fields ([PhoneAction.question]), not from the
 * server's wording, and acts only after the yes reached the server.
 * Directions only open an app, so they are not asked about.
 */
object PhoneActions {
    const val CALL = "call"
    const val TEXT = "text"
    const val EVENT = "event"
    const val DIRECTIONS = "directions"

    /** Every action this version can take, in the order they are offered. */
    val KINDS = listOf(CALL, TEXT, EVENT, DIRECTIONS)

    /** The actions to offer on a turn: switched on here and known to the server (`features.phone_actions`). */
    fun offered(switchedOn: Set<String>, serverKinds: Set<String>): List<String> =
        KINDS.filter { it in switchedOn && it in serverKinds }

    /** Whether [kind] is asked about on the phone before it is done. */
    fun confirmed(kind: String): Boolean = kind != DIRECTIONS

    /** "Calls are off on this phone". */
    fun off(kind: String): String = "${plural(kind).replaceFirstChar { it.titlecase() }} are off on this phone"

    private fun plural(kind: String) = when (kind) {
        CALL -> "calls"
        TEXT -> "texts"
        EVENT -> "calendar events"
        DIRECTIONS -> "directions"
        else -> "these actions"
    }
}

/**
 * One `phone_action.request`, checked on the phone: a bad number, time or
 * text makes it unusable ([of] returns null) rather than trusted.
 */
data class PhoneAction(
    val requestId: String,
    val kind: String,
    val number: String? = null,
    val name: String? = null,
    val message: String? = null,
    val title: String? = null,
    /** `YYYY-MM-DDTHH:MM` or, for all day, `YYYY-MM-DD`, in the phone's time. */
    val start: String? = null,
    val end: String? = null,
    val allDay: Boolean = false,
    val location: String? = null,
    val destination: String? = null,
    /** `driving`, `walking`, `transit` or `bicycling`. */
    val mode: String = "driving",
) {
    /** Who a call or text goes to, as the user sees it: "Sarah Chen (+1 256 555 0100)". */
    fun who(): String = if (name != null) "$name ($number)" else number.orEmpty()

    /** The question asked before a confirmed action; also what is spoken. */
    fun question(): String = when (kind) {
        PhoneActions.CALL -> "Call ${who()}?"
        PhoneActions.TEXT -> "Text ${who()}: \u201c$message\u201d?"
        PhoneActions.EVENT -> buildString {
            append("Add \u201c").append(title).append("\u201d to your calendar, ").append(whenText())
            location?.let { append(", at ").append(it) }
            append('?')
        }
        else -> "Directions to $destination?"
    }

    /** The short line on the approval card ("Call Sarah Chen"). */
    fun headline(): String = when (kind) {
        PhoneActions.CALL -> "Call ${name ?: number}"
        PhoneActions.TEXT -> "Text ${name ?: number}"
        PhoneActions.EVENT -> "Add to calendar: $title"
        else -> "Directions to $destination"
    }

    /** "Friday 26 December, 12:00 to 13:00", "26 to 28 December (all day)". */
    fun whenText(): String {
        val s = start ?: return ""
        return if (allDay) {
            val first = LocalDate.parse(s)
            val last = end?.let(LocalDate::parse)
            if (last == null || last == first) "${DAY.format(first)} (all day)" else "${DAY.format(first)} to ${DAY.format(last)} (all day)"
        } else {
            val from = LocalDateTime.parse(s)
            val to = end?.let(LocalDateTime::parse)
            when {
                to == null -> "${DAY.format(from)}, ${TIME.format(from)}"
                to.toLocalDate() == from.toLocalDate() -> "${DAY.format(from)}, ${TIME.format(from)} to ${TIME.format(to)}"
                else -> "${DAY.format(from)}, ${TIME.format(from)} to ${DAY.format(to)}, ${TIME.format(to)}"
            }
        }
    }

    /**
     * The event's times as Android's calendar stores them, epoch milliseconds
     * `[begin, end)`: local times in [zone]; all-day events at UTC midnight with
     * an exclusive end. Without an end: one hour, or one day.
     */
    fun eventMillis(zone: ZoneId): Pair<Long, Long> {
        val s = start ?: error("no start")
        return if (allDay) {
            val first = LocalDate.parse(s)
            val last = end?.let(LocalDate::parse) ?: first
            first.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() to
                last.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        } else {
            val from = LocalDateTime.parse(s).atZone(zone)
            val to = end?.let { LocalDateTime.parse(it).atZone(zone) } ?: from.plusHours(1)
            from.toInstant().toEpochMilli() to to.toInstant().toEpochMilli()
        }
    }

    /** `tel:` / `smsto:` address: the number with only `+`, digits, `*` and `#` (the last two encoded). */
    fun dialString(): String = number.orEmpty().filter { it.isDigit() || it == '+' || it == '*' || it == '#' }

    companion object {
        private val DAY = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)
        private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
        private val NUMBER_CHARS = Regex("[0-9 +\\-().*#]+")
        private val MODES = setOf("driving", "walking", "transit", "bicycling")
        const val MAX_MESSAGE = 1000
        const val MAX_FIELD = 200

        /** A phone number as people write it, 3 to 20 digits; null otherwise. */
        fun number(value: String?): String? {
            val v = value?.trim() ?: return null
            val digits = v.count { it.isDigit() }
            return v.takeIf { it.length <= 32 && NUMBER_CHARS.matches(it) && digits in 3..20 }
        }

        private fun line(value: Any?, max: Int): String? =
            (value as? String)?.trim()?.takeIf { it.isNotEmpty() && it.length <= max && it.none(Char::isISOControl) }

        private fun isDate(s: String) = runCatching { LocalDate.parse(s) }.isSuccess && s.length == 10
        private fun isMinute(s: String) = s.length == 16 && runCatching { LocalDateTime.parse(s) }.isSuccess

        /** From the event's fields; null when it is not a usable action of a known kind. */
        fun of(requestId: String, kind: String, action: Any?): PhoneAction? {
            val a = action as? Map<*, *> ?: return null
            val name = line(a["name"], 80)
            return when (kind) {
                PhoneActions.CALL, PhoneActions.TEXT -> {
                    val number = number(a["number"] as? String) ?: return null
                    val message = if (kind == PhoneActions.TEXT) {
                        (a["message"] as? String)?.trim()
                            ?.takeIf { it.isNotEmpty() && it.length <= MAX_MESSAGE && it.none { c -> c.isISOControl() && c != '\n' } }
                            ?: return null
                    } else {
                        null
                    }
                    PhoneAction(requestId, kind, number = number, name = name, message = message)
                }
                PhoneActions.EVENT -> {
                    val title = line(a["title"], MAX_FIELD) ?: return null
                    val start = (a["start"] as? String)?.trim() ?: return null
                    val allDay = isDate(start)
                    if (!allDay && !isMinute(start)) return null
                    val end = (a["end"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                    if (end != null && (if (allDay) !isDate(end) else !isMinute(end))) return null
                    if (end != null && end < start) return null
                    PhoneAction(requestId, kind, title = title, start = start, end = end, allDay = allDay, location = line(a["location"], MAX_FIELD))
                }
                PhoneActions.DIRECTIONS -> {
                    val destination = line(a["destination"], MAX_FIELD) ?: return null
                    val mode = (a["mode"] as? String)?.takeIf { it in MODES } ?: "driving"
                    PhoneAction(requestId, kind, destination = destination, mode = mode)
                }
                else -> null
            }
        }
    }
}

/**
 * Where directions open: the phone's own maps app. Google Maps and Waze get
 * their navigation links so directions start at once; any other maps app gets
 * a `geo:` search for the place, which every maps app understands.
 */
object Directions {
    const val GOOGLE_MAPS = "com.google.android.apps.maps"
    const val WAZE = "com.waze"

    /** One way to open them: a URI, and the app it is for (null: whichever handles it). */
    data class Opener(val uri: String, val app: String?)

    /**
     * The ways to try, best first, for the app that handles `geo:` on this
     * phone ([defaultMaps], null when none or unknown). The last is always a
     * plain `geo:` search.
     */
    fun openers(destination: String, mode: String, defaultMaps: String?): List<Opener> {
        val q = enc(destination)
        val out = mutableListOf<Opener>()
        when (defaultMaps) {
            GOOGLE_MAPS -> out.add(
                if (mode == "transit") {
                    Opener("https://www.google.com/maps/dir/?api=1&destination=$q&travelmode=transit", GOOGLE_MAPS)
                } else {
                    Opener("google.navigation:q=$q&mode=${googleMode(mode)}", GOOGLE_MAPS)
                },
            )
            WAZE -> if (mode == "driving") out.add(Opener("https://waze.com/ul?q=$q&navigate=yes", WAZE))
        }
        out.add(Opener("geo:0,0?q=$q", null))
        return out
    }

    private fun googleMode(mode: String) = when (mode) {
        "walking" -> "w"
        "bicycling" -> "b"
        else -> "d"
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

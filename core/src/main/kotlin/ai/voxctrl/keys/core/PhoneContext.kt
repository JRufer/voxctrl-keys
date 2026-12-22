package ai.voxctrl.keys.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Phone signals a hosted agent may ask for when a question needs them, such as
 * this phone's approximate location for "coffee near me" (docs/protocol.md,
 * "Phone signals"). Each signal has its own switch in Settings → Vox AI Agent →
 * What it can use, off by default. The phone, not the server, enforces the switch:
 * a request for a signal that is off is answered "off", whatever the server asks.
 */
object PhoneContext {
    const val LOCATION = "location"
    const val DEVICE = "device"
    const val CALENDAR = "calendar"
    const val CONTACTS = "contacts"

    /** Every signal this version can give, in the order they are offered. */
    val KINDS = listOf(LOCATION, DEVICE, CALENDAR, CONTACTS)

    /** The most a `tool_result` answer may hold (the service refuses more than 4 KB). */
    const val MAX_ANSWER_BYTES = 4000

    /**
     * The signals to offer on a turn: switched on here and known to the
     * server (`features.phone_context`), in [KINDS] order.
     */
    fun offered(switchedOn: Set<String>, serverKinds: Set<String>): List<String> =
        KINDS.filter { it in switchedOn && it in serverKinds }

    /**
     * Answers a `phone_context.request`. Only an [offered] signal is read;
     * anything else is "off", so a server cannot get what the user did not
     * switch on.
     */
    fun answer(
        kind: String,
        query: PhoneQuery,
        offered: List<String>,
        read: (String, PhoneQuery) -> PhoneAnswer,
    ): PhoneAnswer =
        if (kind !in offered) PhoneAnswer.off(kind) else try {
            read(kind, query)
        } catch (e: Exception) {
            PhoneAnswer(false, "could not read it on this phone")
        }

    /** The line under a reply that used phone signals ("Used your location"); empty when none. */
    fun usedLine(kinds: Collection<String>): String {
        val names = KINDS.filter { it in kinds }.map(::spoken)
        return if (names.isEmpty()) "" else "Used your " + names.joinToString(" and ")
    }

    private fun spoken(kind: String) = when (kind) {
        LOCATION -> "location"
        DEVICE -> "phone's status"
        CALENDAR -> "calendar"
        CONTACTS -> "contacts"
        else -> kind
    }

    /** The phone's language and region as a BCP 47 tag (`en-US`); null when it has none. */
    fun localeTag(locale: Locale = Locale.getDefault()): String? =
        locale.toLanguageTag().takeIf { it.isNotBlank() && it != "und" && it.length <= 35 }
}

/** What the phone answers: [output] is the signal (JSON) when [ok], else a short reason. */
data class PhoneAnswer(val ok: Boolean, val output: String) {
    companion object {
        fun off(kind: String) = PhoneAnswer(false, "${kind.replaceFirstChar { it.titlecase() }} is off on this phone")
    }
}

/**
 * This phone's approximate location, as sent to a hosted agent: coordinates
 * rounded to two decimals (about 1 km) before they leave the phone, and the
 * place's name when the phone's geocoder gives one.
 */
data class PhoneLocation(
    val latitude: Double,
    val longitude: Double,
    val city: String? = null,
    val region: String? = null,
    /** Two-letter country code. */
    val country: String? = null,
) {
    /** `{"lat":34.73,"lon":-86.59,"city":…,"region":…,"country":"US"}`. */
    fun answerJson(): String {
        val out = StringBuilder("{\"lat\":").append(round2(latitude)).append(",\"lon\":").append(round2(longitude))
        clean(city)?.let { out.append(",\"city\":").append(Json.quote(it)) }
        clean(region)?.let { out.append(",\"region\":").append(Json.quote(it)) }
        country?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } }?.let {
            out.append(",\"country\":").append(Json.quote(it))
        }
        return out.append('}').toString()
    }

    companion object {
        /** Two decimals, written with a dot whatever the phone's language. */
        fun round2(value: Double): String = String.format(Locale.ROOT, "%.2f", value)

        private fun clean(name: String?) = name?.trim()?.take(80)?.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }

        /** Usable coordinates only. */
        fun of(latitude: Double, longitude: Double, city: String?, region: String?, country: String?): PhoneLocation? =
            if (latitude.isFinite() && longitude.isFinite() && latitude in -90.0..90.0 && longitude in -180.0..180.0) {
                PhoneLocation(latitude, longitude, city, region, country)
            } else {
                null
            }
    }
}

/**
 * The phone's state for the `device` signal: battery, network, Do Not
 * Disturb. Each part is left out when the phone cannot tell.
 */
data class PhoneDevice(
    /** 0 to 100. */
    val battery: Int? = null,
    val charging: Boolean? = null,
    /** `wifi`, `mobile`, `ethernet` or `offline`. */
    val network: String? = null,
    /** Do Not Disturb is on. */
    val dnd: Boolean? = null,
) {
    /** `{"battery":42,"charging":true,"network":"wifi","dnd":false}`. */
    fun answerJson(): String {
        val parts = mutableListOf<String>()
        battery?.takeIf { it in 0..100 }?.let { parts.add("\"battery\":$it") }
        charging?.let { parts.add("\"charging\":$it") }
        network?.takeIf { it in NETWORKS }?.let { parts.add("\"network\":\"$it\"") }
        dnd?.let { parts.add("\"dnd\":$it") }
        return parts.joinToString(",", "{", "}")
    }

    companion object {
        val NETWORKS = setOf("wifi", "mobile", "ethernet", "offline")
    }
}

/**
 * What a `phone_context.request` asks for beyond its kind: a calendar range
 * ([date], [days]) or a contact [name]. Bad values fall back to safe ones.
 */
data class PhoneQuery(
    /** First day, `YYYY-MM-DD`; null means today on this phone. */
    val date: String? = null,
    /** 1 to [MAX_DAYS]. */
    val days: Int = 1,
    val name: String? = null,
) {
    /** The calendar range as epoch milliseconds, `[start, end)`, from midnight in [zone]. */
    fun range(zone: ZoneId, today: LocalDate = LocalDate.now(zone)): Pair<Long, Long> {
        val first = date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today
        val start = first.atStartOfDay(zone)
        return start.toInstant().toEpochMilli() to start.plusDays(days.coerceIn(1, MAX_DAYS).toLong()).toInstant().toEpochMilli()
    }

    /** The name to look up: trimmed, at most 80 characters; null when there is none. */
    fun lookupName(): String? = name?.trim()?.take(80)?.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }

    companion object {
        const val MAX_DAYS = 7

        /** From the event's `query` object (absent for kinds that take none). */
        fun of(query: Any?): PhoneQuery {
            val q = query as? Map<*, *> ?: return PhoneQuery()
            return PhoneQuery(
                date = (q["date"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
                days = ((q["days"] as? Number)?.toInt() ?: 1).coerceIn(1, MAX_DAYS),
                name = q["name"] as? String,
            )
        }
    }
}

/** One calendar event as the phone stores it ([CalendarContract.Instances]-shaped). */
data class PhoneEvent(
    val title: String?,
    /** Epoch milliseconds. For an all-day event, midnight UTC of its first day. */
    val begin: Long,
    val end: Long,
    val allDay: Boolean,
    val location: String?,
)

/** The `calendar` answer: events in local time, at most [MAX_EVENTS], under [PhoneContext.MAX_ANSWER_BYTES]. */
object PhoneCalendar {
    const val MAX_EVENTS = 30
    private val MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm", Locale.ROOT)
    private val DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

    /**
     * `{"events":[{"title","start","end","all_day"?,"location"?}],"more"?:true}`.
     * Times are local to [zone]; all-day events are dates (stored at UTC
     * midnight, so read in UTC). No attendees or notes are ever included.
     */
    fun answerJson(events: List<PhoneEvent>, zone: ZoneId): String {
        val sorted = events.sortedBy { it.begin }
        val out = mutableListOf<Map<String, Any?>>()
        var more = sorted.size > MAX_EVENTS
        var size = 40
        for (e in sorted.take(MAX_EVENTS)) {
            val one = linkedMapOf<String, Any?>()
            clean(e.title)?.let { one["title"] = it }
            if (e.allDay) {
                one["start"] = DAY.format(Instant.ofEpochMilli(e.begin).atZone(ZoneOffset.UTC))
                // The end is exclusive (next midnight): the last day is the day before.
                val last = Instant.ofEpochMilli(maxOf(e.begin, e.end - 1)).atZone(ZoneOffset.UTC)
                one["end"] = DAY.format(last)
                one["all_day"] = true
            } else {
                one["start"] = MINUTE.format(Instant.ofEpochMilli(e.begin).atZone(zone))
                one["end"] = MINUTE.format(Instant.ofEpochMilli(maxOf(e.begin, e.end)).atZone(zone))
            }
            clean(e.location)?.let { one["location"] = it }
            val bytes = Json.write(one).toByteArray().size + 1
            if (size + bytes > PhoneContext.MAX_ANSWER_BYTES) {
                more = true
                break
            }
            size += bytes
            out.add(one)
        }
        val answer = linkedMapOf<String, Any?>("events" to out)
        if (more) answer["more"] = true
        return Json.write(answer)
    }

    private fun clean(text: String?) = text?.trim()?.take(120)?.takeIf { it.isNotEmpty() }
}

/** One contact's number or address with its label ("mobile", "work"). */
data class Labelled(val label: String?, val value: String)

/** One contact as the `contacts` answer sends it. */
data class PhoneContact(val name: String, val phones: List<Labelled> = emptyList(), val emails: List<Labelled> = emptyList())

/** The `contacts` answer: at most [MAX_CONTACTS] matches, never the address book. */
object PhoneContacts {
    const val MAX_CONTACTS = 5
    const val MAX_EACH = 4

    /** `{"contacts":[{"name","phones":[{"label","value"}],"emails":[…]}]}`. */
    fun answerJson(contacts: List<PhoneContact>): String {
        val out = mutableListOf<Map<String, Any?>>()
        var size = 20
        for (c in contacts) {
            if (out.size >= MAX_CONTACTS) break
            val name = c.name.trim().take(80).takeIf { it.isNotEmpty() } ?: continue
            val one = linkedMapOf<String, Any?>(
                "name" to name,
                "phones" to values(c.phones),
                "emails" to values(c.emails),
            )
            val bytes = Json.write(one).toByteArray().size + 1
            if (size + bytes > PhoneContext.MAX_ANSWER_BYTES) break
            size += bytes
            out.add(one)
        }
        return Json.write(mapOf("contacts" to out))
    }

    private fun values(list: List<Labelled>) = list
        .mapNotNull { v -> v.value.trim().take(120).takeIf { it.isNotEmpty() }?.let { v.label?.trim()?.take(30)?.takeIf(String::isNotEmpty) to it } }
        .distinctBy { it.second }
        .take(MAX_EACH)
        .map { (label, value) -> if (label == null) mapOf("value" to value) else mapOf("label" to label, "value" to value) }
}

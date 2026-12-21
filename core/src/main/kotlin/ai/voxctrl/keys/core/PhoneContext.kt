package ai.voxctrl.keys.core

import java.util.Locale

/**
 * Phone signals a hosted agent may ask for when a question needs them, such as
 * this phone's approximate location for "coffee near me" (docs/protocol.md,
 * "Phone signals"). Each signal has its own switch in Settings → Vox AI Agent →
 * Phone info, off by default. The phone, not the server, enforces the switch:
 * a request for a signal that is off is answered "off", whatever the server asks.
 */
object PhoneContext {
    const val LOCATION = "location"
    const val DEVICE = "device"

    /** Every signal this version can give, in the order they are offered. */
    val KINDS = listOf(LOCATION, DEVICE)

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
    fun answer(kind: String, offered: List<String>, read: (String) -> PhoneAnswer): PhoneAnswer =
        if (kind !in offered) PhoneAnswer.off(kind) else try {
            read(kind)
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

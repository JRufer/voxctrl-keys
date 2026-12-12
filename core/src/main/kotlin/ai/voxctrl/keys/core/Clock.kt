package ai.voxctrl.keys.core

import java.time.Instant
import java.time.ZoneId

/**
 * Where the person is in time: the phone's time zone, sent with every agent
 * turn so the agent can say what time it is and set due times correctly
 * (docs/protocol.md, "The current time"). The same two fields go to a hosted
 * agent's `/v1/runs` and to a VoxCtrl server's `/v1/agent/turns`, which
 * passes them on (VoxCtrl 1.0.25; an older server ignores them).
 */
data class Clock(
    /** IANA name such as `America/Chicago`; null when unknown or odd. */
    val timeZone: String?,
    /** Minutes east of UTC now (Chicago in winter: -360). */
    val utcOffsetMinutes: Int?,
) {
    /** `,"time_zone":…,"utc_offset_minutes":…` to add to a JSON body; empty when unknown. */
    fun jsonFields(): String {
        val out = StringBuilder()
        if (timeZone != null) out.append(",\"time_zone\":").append(Json.quote(timeZone))
        if (utcOffsetMinutes != null) out.append(",\"utc_offset_minutes\":").append(utcOffsetMinutes)
        return out.toString()
    }

    companion object {
        /** The phone's zone at [now]. */
        fun local(zone: ZoneId = ZoneId.systemDefault(), now: Instant = Instant.now()): Clock =
            of(zone.id, zone.rules.getOffset(now).totalSeconds / 60)

        /** Drops an offset beyond ±14 hours and a zone name that is not a plain IANA-style name. */
        fun of(timeZone: String?, utcOffsetMinutes: Int?): Clock {
            val zone = timeZone?.trim()?.takeIf { z ->
                z.isNotEmpty() && z.length <= 64 && z.all { it.isLetterOrDigit() && it.code < 128 || it in "/_+-" }
            }
            return Clock(zone, utcOffsetMinutes?.takeIf { kotlin.math.abs(it) <= 14 * 60 })
        }
    }
}

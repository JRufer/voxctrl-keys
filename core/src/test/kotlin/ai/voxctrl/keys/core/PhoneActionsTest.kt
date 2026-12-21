package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class PhoneActionsTest {
    private fun of(kind: String, vararg fields: Pair<String, Any?>) = PhoneAction.of("pa_1", kind, mapOf(*fields))

    @Test
    fun `only switched-on actions the server knows are offered`() {
        assertEquals(
            listOf("call", "directions"),
            PhoneActions.offered(setOf("directions", "call", "text"), setOf("call", "directions", "event")),
        )
        assertTrue(PhoneActions.confirmed("call") && PhoneActions.confirmed("text") && PhoneActions.confirmed("event"))
        assertEquals(false, PhoneActions.confirmed("directions"))
        assertEquals("Calls are off on this phone", PhoneActions.off("call"))
    }

    @Test
    fun `calls and texts need a real number, and texts a message`() {
        val call = of("call", "number" to " +1 (256) 555-0100 ", "name" to "Sarah Chen")!!
        assertEquals("Call Sarah Chen (+1 (256) 555-0100)?", call.question())
        assertEquals("Call Sarah Chen", call.headline())
        assertEquals("+12565550100", call.dialString())
        assertEquals("*611", of("call", "number" to "*611")!!.dialString())
        assertNull(of("call", "number" to "tel:5550100"))
        assertNull(of("call", "number" to "12"))
        assertNull(of("call", "name" to "Sarah"))
        val text = of("text", "number" to "555 0100", "message" to "On my way")!!
        assertEquals("Text 555 0100: \u201cOn my way\u201d?", text.question())
        assertNull(of("text", "number" to "555 0100"))
        assertNull(of("text", "number" to "555 0100", "message" to "x".repeat(1001)))
        assertNull(of("selfdestruct", "number" to "555 0100"))
    }

    @Test
    fun `events are read in the phone's time, with a default length`() {
        val zone = ZoneId.of("America/Chicago")
        val lunch = of("event", "title" to "Lunch with Sarah", "start" to "2026-12-26T12:00", "location" to "Main St Deli")!!
        assertEquals("Add \u201cLunch with Sarah\u201d to your calendar, Saturday 26 December, 12:00, at Main St Deli?", lunch.question())
        val (begin, end) = lunch.eventMillis(zone)
        assertEquals(Instant.parse("2026-12-26T18:00:00Z").toEpochMilli(), begin)
        assertEquals(begin + 3_600_000, end)

        val trip = of("event", "title" to "Trip", "start" to "2026-12-26", "end" to "2026-12-28")!!
        assertTrue(trip.allDay)
        assertEquals("Saturday 26 December to Monday 28 December (all day)", trip.whenText())
        val (first, after) = trip.eventMillis(zone)
        assertEquals(Instant.parse("2026-12-26T00:00:00Z").toEpochMilli(), first)
        assertEquals(Instant.parse("2026-12-29T00:00:00Z").toEpochMilli(), after)

        assertNull(of("event", "title" to "x", "start" to "Friday"))
        assertNull(of("event", "title" to "x", "start" to "2026-12-26T12:00", "end" to "2026-12-26T11:00"))
        assertNull(of("event", "title" to "x", "start" to "2026-12-26", "end" to "2026-12-26T11:00"))
        assertNull(of("event", "title" to "a\nb", "start" to "2026-12-26"))
        assertNull(of("event", "start" to "2026-12-26"))
    }

    @Test
    fun `directions open in the phone's own maps app`() {
        val d = of("directions", "destination" to "Huntsville Hospital, AL", "mode" to "teleport")!!
        assertEquals("driving", d.mode)
        assertEquals(
            listOf(
                Directions.Opener("google.navigation:q=Huntsville%20Hospital%2C%20AL&mode=d", Directions.GOOGLE_MAPS),
                Directions.Opener("geo:0,0?q=Huntsville%20Hospital%2C%20AL", null),
            ),
            Directions.openers(d.destination!!, d.mode, Directions.GOOGLE_MAPS),
        )
        assertEquals(
            "https://www.google.com/maps/dir/?api=1&destination=Zoo&travelmode=transit",
            Directions.openers("Zoo", "transit", Directions.GOOGLE_MAPS).first().uri,
        )
        assertEquals("https://waze.com/ul?q=Zoo&navigate=yes", Directions.openers("Zoo", "driving", Directions.WAZE).first().uri)
        // Waze has no walking directions, and other maps apps get a plain place search.
        assertEquals(listOf(Directions.Opener("geo:0,0?q=Zoo", null)), Directions.openers("Zoo", "walking", Directions.WAZE))
        assertEquals(listOf(Directions.Opener("geo:0,0?q=Zoo", null)), Directions.openers("Zoo", "driving", "app.organicmaps"))
    }
}

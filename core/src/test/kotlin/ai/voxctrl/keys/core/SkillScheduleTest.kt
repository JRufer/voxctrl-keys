package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** When a skill's schedule falls due, and that each time runs once. */
class SkillScheduleTest {
    private val chicago = ZoneId.of("America/Chicago")

    /** 2026-12-23 is a Wednesday. */
    private fun at(local: String): ZonedDateTime = java.time.LocalDateTime.parse(local).atZone(chicago)
    private fun millis(local: String) = at(local).toInstant().toEpochMilli()
    private fun skill(id: String, cron: String?, enabled: Boolean = true) = SkillInfo(id, id, "", enabled, 1, null, cron)

    @Test
    fun `a weekday morning is due then and for an hour after`() {
        val cron = Cron.parse("0 8 * * 1-5")!!
        assertNull(cron.lastDue(at("2026-12-23T07:59:59")))
        val eight = at("2026-12-23T08:00:00").toInstant()
        assertEquals(eight, cron.lastDue(at("2026-12-23T08:00:00")))
        assertEquals(eight, cron.lastDue(at("2026-12-23T08:59:59")))
        assertNull(cron.lastDue(at("2026-12-23T09:00:00")))
        assertNull("a Saturday", cron.lastDue(at("2026-12-26T08:00:00")))
    }

    @Test
    fun `the next time skips the weekend and one already here`() {
        val cron = Cron.parse("0 8 * * 1-5")!!
        fun next(local: String) = cron.next(at(local))?.atZone(chicago)?.toLocalDateTime().toString()
        assertEquals("2026-12-23T08:00", next("2026-12-23T07:59:59"))
        assertEquals("2026-12-24T08:00", next("2026-12-23T08:00:00"))
        assertEquals("2026-12-28T08:00", next("2026-12-25T08:00:01"))
        assertNull(Cron.parse("0 8 30 2 *")!!.next(at("2026-12-23T08:00:00")))
        // The clocks skip 2:30 on 14 March 2027.
        assertEquals("2027-03-15T02:30", Cron.parse("30 2 * * *")!!.next(at("2027-03-13T03:00:00"))!!.atZone(chicago).toLocalDateTime().toString())
        // Still 8 in the morning once they have changed.
        assertEquals("2027-03-15T08:00", next("2027-03-13T03:00:00"))
    }

    @Test
    fun `cron lines are read as cron reads them`() {
        fun falls(line: String, local: String) = Cron.parse(line)!!.lastDue(at(local)) == at(local).toInstant()
        assertTrue(falls("*/15 9-17 * * *", "2026-12-23T09:45:00"))
        assertFalse(falls("*/15 9-17 * * *", "2026-12-23T09:50:00"))
        assertTrue("7 is Sunday too", falls("0 9 * * 7", "2026-12-27T09:00:00"))
        assertTrue("either day", falls("0 9 1 * 1", "2026-12-01T09:00:00"))
        assertTrue("either day", falls("0 9 1 * 1", "2026-12-07T09:00:00"))
        assertFalse(falls("0 9 1 * 1", "2026-12-08T09:00:00"))
        for (bad in listOf("", "0 8 * *", "60 8 * * *", "0 24 * * *", "0 8 0 * *", "0 8 * * MON", "*/0 * * * *", "5-1 * * * *", "-1 8 * * *", "0 8 * * 1,", "0 8 * * * *")) {
            assertNull(bad, Cron.parse(bad))
        }
    }

    @Test
    fun `days and a time go to a cron line and back`() {
        assertEquals("0 8 * * 1-5", SkillSchedule.DEFAULT.toCron())
        for (cron in listOf("0 8 * * 1-5", "30 17 * * *", "5 0 * * 0,3,6")) assertEquals(cron, SkillSchedule.fromCron(cron)!!.toCron())
        assertEquals(setOf(0, 1), SkillSchedule.fromCron(" 0  8 * * 7,1 ")!!.days)
        for (other in listOf("*/15 9 * * *", "0 8 1 * *", "0 8,12 * * *", "0 8 * * */2", "0 8 * 1 *", "0 99 * * *")) assertNull(other, SkillSchedule.fromCron(other))
    }

    @Test
    fun `a skill's text gets, changes and loses its schedule`() {
        val md = "---\nname: brief\ndescription: Use it.\n---\nschedule: stays, it is an instruction.\n"
        val eight = SkillSchedule.inSkill(md, "0  8 * * 1-5")
        assertEquals("---\nname: brief\ndescription: Use it.\nschedule: \"0 8 * * 1-5\"\n---\nschedule: stays, it is an instruction.\n", eight)
        assertEquals(eight.replace("0 8", "0 9"), SkillSchedule.inSkill(eight, "0 9 * * 1-5"))
        assertEquals(md, SkillSchedule.inSkill(eight, null))
        for (bad in listOf("no frontmatter", "---\nname: x\n", "")) {
            try {
                SkillSchedule.inSkill(bad, "0 8 * * *")
                fail(bad)
            } catch (_: ServerException) {
            }
        }
    }

    @Test
    fun `a time runs once and the plan survives being stored`() {
        var plan = SchedulePlan().with(listOf(skill("brief", "0 8 * * 1-5"), skill("off", "0 8 * * *", enabled = false), skill("plain", null)), at("2026-12-23T07:00:00").toInstant())
        assertEquals(listOf("brief"), plan.entries.map { it.id })
        assertEquals(millis("2026-12-23T08:00:00"), plan.nextLook(at("2026-12-23T07:00:00")))
        val (entry, due) = plan.due(at("2026-12-23T08:00:02")).single()
        assertEquals(millis("2026-12-23T08:00:00"), due)
        plan = SchedulePlan.parse(plan.started(entry.id, due).toJson())
        assertEquals(emptyList<Any>(), plan.due(at("2026-12-23T08:00:03")))
        // The same skills fetched again keep what has run.
        plan = plan.with(listOf(skill("brief", "0 8 * * 1-5")), at("2026-12-23T08:15:00").toInstant())
        assertEquals(emptyList<Any>(), plan.due(at("2026-12-23T08:15:00")))
        assertEquals(millis("2026-12-24T08:00:00"), plan.nextLook(at("2026-12-23T08:15:00")))
        assertNotNull(plan.due(at("2026-12-24T08:59:00")).singleOrNull())
        assertEquals("more than an hour late is left out", emptyList<Any>(), plan.due(at("2026-12-24T09:00:00")))
    }

    @Test
    fun `a schedule set after its time waits for the next one`() {
        val now = at("2026-12-23T08:10:00")
        var plan = SchedulePlan().with(listOf(skill("brief", "0 8 * * *")), now.toInstant())
        assertEquals(emptyList<Any>(), plan.due(now))
        plan = plan.started("brief", millis("2026-12-23T08:00:00"))
        // Moved to later the same hour: that is a new time.
        plan = plan.with(listOf(skill("brief", "30 8 * * *")), at("2026-12-23T08:20:00").toInstant())
        assertEquals(1, plan.due(at("2026-12-23T08:30:00")).size)
        assertEquals(SchedulePlan(), plan.with(emptyList(), now.toInstant()))
        assertNull(SchedulePlan().nextLook(now))
    }

    @Test
    fun `a run that could not start is tried again until the hour is up`() {
        val eight = millis("2026-12-23T08:00:00")
        var plan = SchedulePlan().with(listOf(skill("brief", "0 8 * * *")), at("2026-12-22T12:00:00").toInstant())
        val now = at("2026-12-23T08:00:10")
        plan = plan.refused("brief", now.toInstant())
        assertEquals(emptyList<Any>(), plan.due(at("2026-12-23T08:04:00")))
        assertEquals(millis("2026-12-23T08:05:10"), plan.nextLook(at("2026-12-23T08:04:00")))
        assertEquals(1, plan.due(at("2026-12-23T08:05:10")).size)
        assertFalse(SchedulePlan.tooLate(eight, now.toInstant()))
        assertTrue(SchedulePlan.tooLate(eight, at("2026-12-23T08:55:00").toInstant()))
    }

    @Test
    fun `a skill never runs more than once an hour`() {
        var plan = SchedulePlan().with(listOf(skill("often", "*/5 * * * *")), at("2026-12-23T07:58:00").toInstant())
        plan = plan.started("often", plan.due(at("2026-12-23T08:00:00")).single().second)
        assertEquals(emptyList<Any>(), plan.due(at("2026-12-23T08:55:00")))
        assertEquals(1, plan.due(at("2026-12-23T09:00:00")).size)
    }

    @Test
    fun `a broken store is an empty plan`() {
        for (text in listOf(null, "", "{", "{}", "[1,{\"id\":\"x\"}]")) assertEquals(SchedulePlan(), SchedulePlan.parse(text))
    }
}

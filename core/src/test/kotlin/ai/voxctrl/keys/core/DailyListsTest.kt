package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/** To-dos, past conversations and how long they are kept, as the agent sends them. */
class DailyListsTest {
    private val now = Instant.parse("2026-12-23T18:00:00Z").atZone(ZoneId.of("America/Chicago"))

    @Test
    fun `to-dos are listed by when they are due`() {
        val todos = Todo.parseList(
            """{"tasks":[{"id":"t1","title":"No date","status":"open"},
               {"id":"t2","title":"Tomorrow","due_at":"2026-12-24T07:00:00Z","repeat":"weekdays","notes":"Bring it"},
               {"id":"t3","title":"Tonight","due_at":"2026-12-24T05:00:00+00:00"},
               {"id":"t4","title":"Late","due_at":"2026-12-23T17:00:00Z","repeat":"yearly"},
               {"id":"t5","title":"Timer","due_at":"2026-12-23T19:00:00Z","created_from":"timer"},
               {"id":"t6","title":"Done","status":"done"},{"id":"../me","title":"x"},{"id":"t7"}]}""",
        )!!
        assertEquals(listOf("Late", "Tonight", "Tomorrow", "No date"), todos.map { it.title })
        assertEquals(listOf(Todo.Group.OVERDUE, Todo.Group.TODAY, Todo.Group.LATER, Todo.Group.NO_DATE), todos.map { it.group(now) })
        assertEquals(listOf(null, null, Repeat.WEEKDAYS, null), todos.map { it.repeat })
        assertEquals("Bring it", todos[2].notes)
        assertNull(Todo.parseList("{}"))
    }

    @Test
    fun `a to-do is sent with what it needs`() {
        val due = Instant.parse("2026-12-24T14:00:00Z")
        fun body(repeat: Repeat?, editing: Boolean, at: Instant? = due, repeats: Boolean = true, title: String = " Water plants ") =
            Json.parseObject(Todo.body(title, "", at, repeat, editing, repeats, "America/Chicago"))!!
        assertEquals(
            mapOf("title" to "Water plants", "notes" to "", "due_at" to "2026-12-24T14:00:00Z", "repeat" to "weekly", "time_zone" to "America/Chicago"),
            body(Repeat.WEEKLY, editing = false),
        )
        assertFalse("a new one says nothing of repeating", "repeat" in body(null, editing = false))
        assertTrue("null stops a repeat", body(null, editing = true).let { "repeat" in it && it["repeat"] == null })
        assertFalse("an older agent refuses words it does not know", "repeat" in body(null, editing = true, repeats = false))
        assertFalse("due_at" in body(null, editing = true, at = null))
        for (bad in listOf({ body(Repeat.DAILY, false, at = null) }, { body(null, false, title = "  ") })) {
            try {
                bad()
                fail()
            } catch (_: ServerException) {
            }
        }
    }

    @Test
    fun `conversations and their messages are read`() {
        val list = PastConversation.parseList(
            """{"conversations":[{"session_id":"voxctrl-1","messages":2,"preview":"Scheduled: morning-briefing","last_used_at":"2026-12-23T14:00:00Z"},
               {"session_id":"voxctrl-2","preview":null},{"session_id":"a/b"}]}""",
        )!!
        assertEquals(listOf("voxctrl-1", "voxctrl-2"), list.map { it.id })
        assertEquals("Morning briefing", list[0].scheduledSkill)
        assertNull(list[1].scheduledSkill)
        val page = PastMessages.parse("""{"messages":[{"seq":3,"role":"user","content":"Hi"},{"seq":4,"role":"assistant","content":"Hello."}],"before":3}""")!!
        assertEquals(listOf(true to "Hi", false to "Hello."), page.messages.map { it.fromUser to it.text })
        assertEquals(3L, page.before)
        assertNull(PastMessages.parse("""{"messages":[],"before":null}""")!!.before)
        assertNull(PastMessages.parse("{}"))
    }

    @Test
    fun `the choices of how long never pass the plan's longest`() {
        assertEquals(listOf(1, 7, 30, 90), Retention.parse("""{"message_retention_days":90,"max_message_retention_days":90}""")!!.choices)
        assertEquals(listOf(1, 7, 14), Retention(7, 14).choices)
        assertNull(Retention.parse("{}"))
    }

    @Test
    fun `an id cannot change the path`() {
        for (bad in listOf("", ".", "..", "a/b", "a?b", "a%2e", "x".repeat(129), "é")) assertFalse(bad, plainId(bad))
        assertTrue(plainId("voxctrl-0aF.1:2_3"))
    }
}

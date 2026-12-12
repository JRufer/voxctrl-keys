package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ReminderTest {
    private val now = Instant.parse("2026-12-12T14:00:00Z").toEpochMilli()

    @Test
    fun openTasksWithADueTimeAreReminders() {
        val body = """{"tasks":[
            {"id":"a","title":"Call mum","status":"open","due_at":"2026-12-12T09:00:00-06:00","created_from":"chat"},
            {"id":"b","title":"Timer: pasta (10 minutes)","status":"open","due_at":"2026-12-12T15:10:00Z","created_from":"timer"},
            {"id":"c","title":"No time","status":"open","created_from":"chat"},
            {"id":"d","title":"Done","status":"done","due_at":"2026-12-12T16:00:00Z"},
            {"id":"e","title":"Long gone","status":"open","due_at":"2026-12-11T09:00:00Z"},
            {"id":"f","title":"Bad","status":"open","due_at":"tomorrow"},
            {"id":"g","title":"Just missed","status":"open","due_at":"2026-12-12T13:50:00Z"}]}"""
        val list = Reminder.fromTasks(body, now)
        // Soonest first; ten minutes late is still shown, a day late is not.
        assertEquals(listOf("g", "a", "b"), list.map { it.id })
        assertEquals(Instant.parse("2026-12-12T15:00:00Z").toEpochMilli(), list[1].dueAtMillis)
        assertEquals("Reminder" to "Call mum · Vox", list[1].notification("Vox"))
        assertEquals("Timer done" to "pasta (10 minutes) · Vox", list[2].notification("Vox"))
        assertTrue(Reminder.fromTasks("""{"error":"x"}""", now).isEmpty())
        assertTrue(Reminder.fromTasks("not json", now).isEmpty())
    }

    @Test
    fun aServersListIsReadTheSameWay() {
        val body = """{"name":"Vox","reminders":[{"id":"t","title":"Ring\u0007 Sam","due_at":"2026-12-12T15:00:00Z","timer":false}]}"""
        assertEquals(
            listOf(Reminder("t", "Ring Sam", Instant.parse("2026-12-12T15:00:00Z").toEpochMilli(), false)),
            Reminder.fromServer(body, now),
        )
    }
}

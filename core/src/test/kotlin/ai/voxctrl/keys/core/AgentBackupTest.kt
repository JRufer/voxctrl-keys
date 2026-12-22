package ai.voxctrl.keys.core

import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AgentBackupTest {
    private fun refusal(block: () -> Unit): String = try {
        block()
        fail("expected a refusal")
        ""
    } catch (e: ServerException) {
        e.message!!
    }

    @Test
    fun `an import body is the export without its conversations`() {
        val file = """{"format":"voxagent-export-v2","soul":"Be brief.\n\"Kind\".","settings":{"message_retention_days":30},
            "skills":[{"name":"a","enabled":false,"version":2,"skill_md":"---\nname: a\n---\nGo."}],
            "tasks":[],"memory":null,"conversations":[{"session_id":"s1","messages":[{"seq":1}]}]}"""
        val body = AgentBackup.importBody(file)
        assertFalse(body.contains("conversations"))
        assertTrue(body.contains("\"version\":2,"))
        assertTrue(body.contains("\"message_retention_days\":30}"))
        val back = Json.parseObject(body)!!
        assertEquals("Be brief.\n\"Kind\".", back["soul"])
        assertEquals(null, back["memory"])
        assertTrue(back.containsKey("memory"))
        assertEquals(false, ((back["skills"] as List<*>)[0] as Map<*, *>)["enabled"])
    }

    @Test
    fun `only an export is sent, and not one too large`() {
        assertTrue(refusal { AgentBackup.importBody("hello") }.contains("not an agent export"))
        assertTrue(refusal { AgentBackup.importBody("""{"format":"something-else"}""") }.contains("not an agent export"))
        val big = """{"format":"voxagent-export-v2","soul":"${"x".repeat(AgentBackup.MAX_IMPORT_BYTES)}"}"""
        assertTrue(refusal { AgentBackup.importBody(big) }.contains("at most 1024 KB"))
        // Conversations alone never make it too large.
        val chatty = """{"format":"voxagent-export-v1","conversations":[{"m":"${"y".repeat(2 * AgentBackup.MAX_IMPORT_BYTES)}"}]}"""
        assertEquals("""{"format":"voxagent-export-v1"}""", AgentBackup.importBody(chatty))
    }

    @Test
    fun `the report reads and says what came back`() {
        val r = AgentBackup.parseReport(
            """{"imported":{"soul":true,"memories":2,"tasks":3,"skills_added":1,"skills_updated":0,"settings":false},"skipped":["Skill x: bad."]}""",
        )!!
        assertEquals(listOf("Skill x: bad."), r.skipped)
        assertEquals("Imported personality, 2 memories, 1 new skill and 3 to-dos.", AgentBackup.summary(r))
        assertEquals("Imported memory.", AgentBackup.summary(r.copy(soul = false, memories = 0, tasks = 0, skillsAdded = 0, memory = true)))
        val nothing = ImportReport(false, false, false, 0, 0, 0, 0, emptyList())
        assertTrue(AgentBackup.summary(nothing).startsWith("Nothing new to import"))
        assertNull(AgentBackup.parseReport("""{"error":{"message":"x"}}"""))
    }

    @Test
    fun `the file is named after the agent and the day`() {
        val day = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 17) }
        assertEquals("ada-lovelace-export-2026-12-17.json", AgentBackup.fileName("Ada Lovelace", day))
        assertEquals("agent-export-2026-12-17.json", AgentBackup.fileName("  ", day))
    }

    @Test
    fun `json is written back as it was read`() {
        val text = """{"a":[1,2.5,true,null,"q\"\\\n"],"b":{"c":-3}}"""
        assertEquals(text, Json.write(Json.parse(text)))
    }
}

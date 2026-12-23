package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WordSyncTest {
    /** The service's list, which another device may change just before a save. */
    private class Service(var list: SyncedList = SyncedList()) {
        var race: List<String>? = null
        var saves = 0

        fun sync(words: List<String>, base: SyncedList = SyncedList()) = WordSync.sync(words, base, { list }) { new, version ->
            race?.let { list = SyncedList(it, list.version + 1) }
            race = null
            if (version != list.version) return@sync null
            saves++
            list = SyncedList(new, version + 1)
            list
        }
    }

    @Test
    fun `merges as the desktop app does`() {
        val file = javaClass.getResource("/word-merge.json")!!.readText()
        val cases = Json.parseObject("""{"cases":$file}""")!!["cases"] as List<*>
        assertTrue(cases.size > 10)
        for (case in cases.map { it as Map<*, *> }) {
            @Suppress("UNCHECKED_CAST")
            fun list(key: String) = case[key] as List<String>
            assertEquals(case["name"] as String, list("merged"), WordSync.merge(list("base"), list("local"), list("remote")))
        }
    }

    @Test
    fun `a word added or removed on one device changes the other`() {
        val service = Service()
        var desktop = service.sync(listOf("Waylin", "Kenz"))
        var phone = service.sync(listOf("Hermes"))
        assertEquals(listOf("Waylin", "Kenz", "Hermes"), phone.words)
        phone = service.sync(listOf("Kenz", "Hermes"), phone.base)
        desktop = service.sync(desktop.words, desktop.base)
        assertEquals(listOf("Kenz", "Hermes"), desktop.words)
        assertEquals(phone.base, desktop.base)

        val saves = service.saves
        service.sync(desktop.words, desktop.base)
        assertEquals("nothing changed, nothing saved", saves, service.saves)
    }

    @Test
    fun `another device saving first loses nothing`() {
        val service = Service(SyncedList(listOf("Kenz"), 3))
        service.race = listOf("Kenz", "Enola")
        val done = service.sync(listOf("Kenz", "Waylin"), SyncedList(listOf("Kenz"), 3))
        assertEquals(listOf("Kenz", "Enola", "Waylin"), done.words)
        assertEquals(5, done.base.version)
        assertThrows(WordsBusyException::class.java) {
            WordSync.sync(listOf("Kenz"), SyncedList(), { SyncedList() }) { _, _ -> null }
        }
    }

    @Test
    fun `an emptied account does not empty the phone`() {
        assertEquals(listOf("Kenz"), Service().sync(listOf("Kenz"), SyncedList(listOf("Kenz"), 7)).words)
    }

    @Test
    fun `what the service cannot take stays here`() {
        val service = Service()
        val long = "x".repeat(WordSync.MAX_WORD_CHARS + 1)
        val done = service.sync(listOf(long, "Kenz"))
        assertEquals(listOf("Kenz", long), done.words)
        assertEquals(listOf("Kenz"), service.list.words)

        val many = assertThrows(TooManyWordsException::class.java) { service.sync(List(501) { "word$it" }, done.base) }
        assertEquals(501, many.count)
        assertEquals(listOf("Kenz"), service.list.words)
    }

    @Test
    fun `a list is kept and read back`() {
        val list = SyncedList(listOf("Waylin", "say \"hi\""), 4)
        assertEquals(list, SyncedList.parse(list.toJson()))
        assertNull(SyncedList.parse("broken"))
        assertNull(SyncedList.parse(null))
        assertEquals(listOf("New York", "Kenz"), WordSync.words(" New   York,, Kenz\nkenz "))
    }
}

package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

class RecordedNoteTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val rate = Wav.SAMPLE_RATE

    private fun voice(seconds: Double) = ShortArray((seconds * rate).toInt()) { (6000 * sin(2 * PI * 220 * it / rate)).toInt().toShort() }

    private fun room(seconds: Double) = ShortArray((seconds * rate).toInt()) { if (it % 2 == 0) 10 else -10 }

    /** Feeds [audio] a tenth of a second at a time, as the recorder does. */
    private fun cuts(vararg audio: ShortArray): List<Int> {
        val cutter = NoteCutter()
        val all = audio.fold(ShortArray(0)) { a, b -> a + b }
        return all.toList().chunked(rate / 10).mapNotNull { cutter.push(it.toShortArray()) }
    }

    @Test
    fun `a part ends in the first pause once it is long enough`() {
        // The pause at 5 s is too early; the one at 15 s is it.
        val cut = cuts(voice(5.0), room(1.0), voice(9.0), room(1.0), voice(5.0)).single()
        assertTrue("$cut", cut in 15 * rate..16 * rate)
    }

    @Test
    fun `talking without a pause is cut at the quietest moment in time`() {
        // 0.1 s between two words at 22 s: too short for a pause, but the best place there is.
        val cut = cuts(voice(22.0), room(0.1), voice(7.0)).single()
        assertTrue("$cut", cut in 22 * rate..(22.1 * rate).toInt())
        // Not even that: still cut in time.
        val hard = cuts(voice(60.0))
        assertEquals(2, hard.size)
        assertTrue(hard[0] <= NoteCutter.MAX_SAMPLES)
        assertTrue(hard[1] - hard[0] <= NoteCutter.MAX_SAMPLES)
    }

    @Test
    fun `silence is cut into parts too, and positions keep counting`() {
        val cuts = cuts(room(40.0))
        assertEquals(3, cuts.size)
        assertEquals(cuts.sorted(), cuts)
    }

    @Test
    fun `a transcript is split evenly at sentences`() {
        assertEquals(emptyList<String>(), NoteWriter.split("  "))
        assertEquals(listOf("Short."), NoteWriter.split(" Short. "))
        val sentence = "This is a sentence about nothing much. "
        val long = sentence.repeat(410).trim() // 15,989 characters: one over a full piece would leave a stub
        val pieces = NoteWriter.split(long)
        assertEquals(2, pieces.size)
        assertEquals(long, pieces.joinToString(" "))
        assertTrue(pieces.all { it.endsWith(".") && it.length > 7000 })
        // Without sentences, at a space; without spaces, anywhere.
        val words = "word ".repeat(7000).trim()
        assertEquals(words, NoteWriter.split(words).joinToString(" "))
        val solid = "x".repeat(40_000)
        assertEquals(solid, NoteWriter.split(solid).joinToString(""))
        assertTrue((NoteWriter.split(words) + NoteWriter.split(solid)).all { it.length <= NoteWriter.MAX_PIECE })
    }

    private fun note(title: String) = NoteSummary(title, "Summary of $title", emptyList(), emptyList())

    @Test
    fun `one piece takes one call, and more are combined`() {
        val once = NoteWriter({ note("only") }, { error("nothing to combine") }).write("Hello.", emptyList()) {}
        assertEquals("only", once.title)

        var saved = emptyList<NoteSummary>()
        val asked = mutableListOf<String>()
        val transcript = "A few words here. ".repeat(2000) // 36,000 characters, three pieces
        val failing = NoteWriter({ if (asked.size == 2) throw ServerException(Failure.TIMEOUT, "slow") else note("${asked.size}").also { _ -> asked += it } }, { note("all") })
        try {
            failing.write(transcript, emptyList()) { saved = it }
            fail("expected the third piece to fail")
        } catch (e: ServerException) {
            assertEquals(Failure.TIMEOUT, e.failure)
        }
        assertEquals(listOf("0", "1"), saved.map { it.title })

        // Trying again asks only for what is missing.
        val again = mutableListOf<String>()
        var combined = 0
        val all = NoteWriter({ again += it; note("last") }, { combined = it.size; note("all") }).write(transcript, saved) { saved = it }
        assertEquals("all", all.title)
        assertEquals(1, again.size)
        assertEquals(3, combined)
    }

    private val full = RecordedNote(
        startedAt = 1_798_000_000_000,
        seconds = 3700,
        transcript = "So \"we\" ship.\nFriday.",
        complete = true,
        missed = 1,
        pieces = listOf(note("a")),
        notes = NoteSummary("Launch", "They set a date.", listOf("Ship Friday"), listOf("Ana books the room", "Bo writes")),
        added = setOf(1),
    )

    @Test
    fun `the store keeps notes, newest first, and leaves nothing behind`() {
        val folder = File(temp.root, "notes")
        val store = NoteStore(folder)
        assertEquals(emptyList<RecordedNote>(), store.list())
        store.save(full)
        val newer = RecordedNote(startedAt = full.startedAt + 1, problem = "No turns left.")
        store.save(newer)
        assertEquals(listOf(newer, full), store.list())
        assertEquals(full, store.find(full.id))
        assertEquals("So one", store.update(newer.id) { it.withPart(" So ").withPart("").withPart("one") }!!.transcript)

        // A file that can't be read does not hide the others.
        File(folder, "12.json").writeText("not json")
        assertEquals(2, store.list().size)

        store.delete(newer.id)
        assertNull(store.find(newer.id))
        // Deleted while a part was being transcribed: it stays deleted.
        assertNull(store.update(newer.id) { it.withPart("late") })
        assertEquals(listOf("${full.id}.json", "12.json").sorted(), folder.list()!!.sorted())
        try {
            store.find("../prefs")
            fail("expected a refusal")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun `a note is shared as markdown`() {
        val headings = RecordedNote.Headings("Decisions", "To-dos", "Transcript")
        assertEquals(
            "# Launch\n\nThey set a date.\n\n## Decisions\n\n- Ship Friday\n\n## To-dos\n\n- [ ] Ana books the room\n" +
                "- [ ] Bo writes\n\n## Transcript\n\nSo \"we\" ship.\nFriday.\n",
            full.markdown("Recording", headings),
        )
        val bare = RecordedNote(1, transcript = "Hi.").markdown("Recording, 3 May", headings)
        assertEquals("# Recording, 3 May\n\n## Transcript\n\nHi.\n", bare)
        assertFalse(full.copy(notes = note("x")).markdown("", headings).contains("To-dos"))
    }
}

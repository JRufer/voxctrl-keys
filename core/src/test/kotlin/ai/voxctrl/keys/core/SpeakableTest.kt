package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same cases as `speech.rs` in the VoxCtrl repository's `voxctrl-agent` crate. */
class SpeakableTest {
    @Test
    fun anAttachmentLineIsNotReadOut() {
        assertEquals("Here you go. Done.", Speakable.of("Here you go.\nMEDIA:/root/voice-memos/hello.ogg\nDone."))
    }

    @Test
    fun markdownIsLeftOnTheScreen() {
        assertEquals("Done. The backup ran at 2 a.m.", Speakable.of("**Done.** The `backup` ran at *2 a.m.*"))
        assertEquals("Result one two", Speakable.of("## Result\n- one\n- two"))
        assertEquals("See the report for more.", Speakable.of("See [the report](https://example.com/r?id=1) for more."))
        assertEquals("It is at a link.", Speakable.of("It is at https://example.com/a/b."))
        assertEquals("The file my_notes.txt is saved.", Speakable.of("The file my_notes.txt is saved."))
        assertEquals(
            "Run this: There is code on screen. Then restart.",
            Speakable.of("Run this:\n```bash\nrm -rf /tmp/x\n```\nThen restart."),
        )
        assertEquals("Two rows.", Speakable.of("| a | b |\n|---|---|\n| 1 | 2 |\nTwo rows."))
    }

    @Test
    fun sentencesAreHandedOverAsTheyComplete() {
        val buffer = Speakable.Sentences()
        assertTrue(buffer.push("The backup finished at ").isEmpty())
        assertTrue(buffer.push("2:14 a.m. with no err").isEmpty())
        assertEquals(listOf("The backup finished at 2:14 a.m. with no errors."), buffer.push("ors. It was 4 "))
        assertTrue(buffer.push("gigabytes").isEmpty())
        assertEquals("It was 4 gigabytes", buffer.finish())
        assertNull(buffer.finish())
    }

    @Test
    fun aCodeBlockSplitAcrossPiecesIsNeverSpoken() {
        val buffer = Speakable.Sentences()
        val spoken = ArrayList<String>()
        for (piece in listOf(
            "Here is the script you asked for.\n```py",
            "thon\nprint('secret. words here')\n",
            "```\nRun it when you are ready. ",
        )) {
            spoken.addAll(buffer.push(piece))
        }
        buffer.finish()?.let { spoken.add(it) }
        val all = spoken.joinToString(" ")
        assertFalse(all, all.contains("print") || all.contains("secret"))
        assertTrue(all, all.startsWith("Here is the script you asked for."))
        assertTrue(all, all.contains("Run it when you are ready."))
        assertEquals(all, 1, Regex("code on screen").findAll(all).count())
    }
}

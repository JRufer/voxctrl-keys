package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScratchThatTest {
    /** A field with the cursor at its end. */
    private var field = ""
    private val scratch = ScratchThat()

    private fun dictate(text: String) {
        val joined = TextJoiner.join(field, text)
        field += joined
        scratch.typed(joined)
    }

    private fun scratch(): Boolean {
        val last = scratch.take { field.takeLast(it) } ?: return false
        field = field.dropLast(last.text.length) + last.replaced
        return true
    }

    @Test
    fun `only the words on their own are the command`() {
        for (said in listOf("Scratch that.", "scratch that", " Scratch, that! ")) assertTrue(said, ScratchThat.said(said))
        for (text in listOf("I had to scratch that itch", "Meet at noon. Scratch that.", "scratch", "scratch that one", "")) {
            assertFalse(text, ScratchThat.said(text))
        }
    }

    @Test
    fun `takes back one dictation at a time with its space`() {
        field = "Hi Sam,"
        dictate("see you at noon.")
        dictate("Bring the keys.")
        assertTrue(scratch())
        assertEquals("Hi Sam, see you at noon.", field)
        assertTrue(scratch())
        assertEquals("Hi Sam,", field)
        assertFalse(scratch())
        assertEquals("Hi Sam,", field)
    }

    @Test
    fun `an edit of the selection gives the old text back`() {
        field = "Hi Sam, see you."
        field = field.removeSuffix("see you.") + "bye."
        scratch.typed("bye.", replaced = "see you.")
        assertTrue(scratch())
        assertEquals("Hi Sam, see you.", field)
        assertFalse(scratch())
    }

    @Test
    fun `text changed since is never deleted`() {
        dictate("See you at noon.")
        field += " OK"
        assertFalse(scratch())
        field = field.removeSuffix(" OK")
        assertTrue(scratch())
        assertEquals("", field)
    }

    @Test
    fun `a field that does not say what it holds is left alone`() {
        dictate("hello")
        assertNull(scratch.take { null })
    }

    @Test
    fun `another field starts afresh`() {
        dictate("hello")
        scratch.forget()
        assertFalse(scratch())
    }

    @Test
    fun `said between two sends in hands-free`() {
        val end = HandsFree.start(180, listOf("send"))!!.use { it.end("", "Scratch that. Send.") }
        assertEquals(HandsFree.PartEnd.Send("Scratch that."), end)
        assertTrue(HandsFree.endPart("", "I will scratch that send") is HandsFree.PartEnd.Carry)
        assertTrue(HandsFree.endPart("Meet at noon", "Scratch that. Send.") is HandsFree.PartEnd.Carry)
    }
}

package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortcutsTest {
    private val saved = listOf(
        Shortcut("my address", "12 Main St, Springfield"),
        Shortcut("my address at work", "1 Office Park"),
        Shortcut("sign off", "Kind regards,\nSam."),
        Shortcut("Mum's number", "555 0100"),
        Shortcut("price", "\$1 \\ each"),
    )

    private fun expand(text: String) = Shortcuts.expand(text, saved)

    @Test
    fun `the name alone is ordinary words`() {
        for (text in listOf("Send it to my address.", "My address", "That is the price.", "Insert the key.", "reinsert my address")) {
            assertEquals(text, expand(text))
        }
    }

    @Test
    fun `insert and the name types the text`() {
        assertEquals("Send it to 12 Main St, Springfield, please.", expand("Send it to insert my address, please."))
        assertEquals("Send it to 12 Main St, Springfield", expand("Send it to insert, My Address"))
        assertEquals("Send it to 1 Office Park.", expand("Send it to insert my address at work."))
        assertEquals("Call 555 0100 or 555 0100", expand("Call insert Mum’s number or insert mums number"))
        assertEquals("It is \$1 \\ each now", expand("It is insert price now"))
    }

    @Test
    fun `said on its own it types exactly the text`() {
        assertEquals("12 Main St, Springfield", expand("Insert my address."))
        assertEquals("12 Main St, Springfield", expand("Insert my address? "))
    }

    @Test
    fun `a line break stays a line break`() {
        assertEquals("12 Main St, Springfield\n", expand("Insert my address.\n"))
        assertEquals("What to insert\nMy address", expand("What to insert\nMy address"))
    }

    @Test
    fun `no second full stop`() {
        assertEquals("Thanks. Kind regards,\nSam.", expand("Thanks. Insert sign off."))
    }

    @Test
    fun `the end of a sentence comes between`() {
        assertEquals("Choose insert. My address is below.", expand("Choose insert. My address is below."))
    }

    @Test
    fun `names are tidied and compared as said`() {
        assertEquals("my address", Shortcuts.tidyName("  Insert  my   address "))
        assertEquals("insert", Shortcuts.tidyName("insert"))
        assertTrue(Shortcuts.same("My Address", "my, address"))
        assertFalse(Shortcuts.sayable(" !? "))
    }

    @Test
    fun `kept as json`() {
        assertEquals(saved, Shortcuts.parse(Shortcuts.toJson(saved)))
        assertEquals(emptyList<Shortcut>(), Shortcuts.parse(null))
        assertEquals(emptyList<Shortcut>(), Shortcuts.parse("nonsense"))
    }
}

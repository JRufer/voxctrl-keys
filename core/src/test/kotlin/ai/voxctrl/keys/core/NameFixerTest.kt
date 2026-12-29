package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class NameFixerTest {
    /** The ordinary words the keyboard uses: the real list, cut where PhoneNames cuts it. */
    private val ordinary = File(System.getProperty("voxkeys.wordlist")).bufferedReader().use { NameWords.read(it) }

    private fun fix(text: String, vararg names: String) = NameFixer.fix(text, names.toList()) { it in ordinary }

    @Test
    fun `a misheard name is put right`() {
        assertEquals("Ask Phala about it.", fix("Ask Fala about it.", "Phala"))
        assertEquals("I use VoxCtrl daily", fix("I use Voxctl daily", "VoxCtrl"))
        assertEquals("the Kubernetes cluster", fix("the kubernetis cluster", "Kubernetes"))
    }

    @Test
    fun `capitals and split words are put right`() {
        assertEquals("Turn on Tailscale, please.", fix("Turn on tail scale, please.", "Tailscale"))
        assertEquals("Turn on Tailscale.", fix("Turn on tail-scale.", "Tailscale"))
        assertEquals("Turn on Tailscale.", fix("Turn on TAILSCALE.", "Tailscale"))
        assertEquals("open VS Code", fix("open vscode", "VS Code"))
    }

    @Test
    fun `ordinary words are left alone`() {
        for (text in listOf("The reason is simple.", "There is a season for it", "Will you send the basin back?")) {
            assertEquals(text, fix(text, "Jason", "Bend", "Will", "Theo", "Mason"))
        }
    }

    @Test
    fun `words in different sentences are not joined`() {
        assertEquals("Wag the tail. Scale it up.", fix("Wag the tail. Scale it up.", "Tailscale"))
        assertEquals("on the tail\nscale it up", fix("on the tail\nscale it up", "Tailscale"))
    }

    @Test
    fun `a possessive keeps its ending`() {
        assertEquals("Phala's price", fix("Fala's price", "Phala"))
        assertEquals("Tailscale’s app", fix("tailscale’s app", "Tailscale"))
    }

    @Test
    fun `names of several words`() {
        assertEquals("Call Siobhan Kowalczyk now", fix("Call Siobhan Kovalczyk now", "Siobhan Kowalczyk"))
        // "New" and "worker" are both ordinary.
        assertEquals("the new worker started", fix("the new worker started", "New Yorker"))
    }

    @Test
    fun `short names need every letter`() {
        assertEquals("the Kia and the kea", fix("the kia and the kea", "Kia"))
        assertEquals("plan c is ready", fix("plan c is ready", "C++"))
    }

    @Test
    fun `another language only gets sure matches`() {
        val text = "quiero comprar unas casitas bonitas cerca del mercado con falla"
        assertEquals(text, fix(text, "Phala"))
    }

    @Test
    fun `nothing to do returns the text as it was`() {
        assertEquals("Hello,  there.\nBye", fix("Hello,  there.\nBye", "Phala"))
        assertEquals("Hello", fix("Hello"))
        assertEquals("", fix("", "Phala"))
        assertEquals("Smith Co. is here", fix("Smith Co. is here", "Smith Co."))
        assertEquals("text", fix("text", "!!!", " "))
    }

    @Test
    fun `everyday sentences survive a long list`() {
        val names = listOf(
            "VoxCtrl", "Tailscale", "Hermes", "Phala", "Josh", "Jason", "Karen", "Megan", "Theo", "Kayla", "Rufer",
            "Moonshine", "Cohere", "Chutes", "Parakeet", "Wayland", "Tauri", "Svelte", "Huntsville", "Gradle",
        )
        for (text in listOf(
            "We were there before the others and then we heard them coming.",
            "Can you share the latest numbers with the whole team before lunch?",
            "The water in the garden was colder than either of us expected.",
        )) assertEquals(text, fix(text, *names.toTypedArray()))
    }
}

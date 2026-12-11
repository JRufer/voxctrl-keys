package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URL

class LocalModelsTest {
    @Test
    fun theThreeModelsJoshPickedSmallestFirst() {
        assertEquals(
            listOf("moonshine-streaming-small", "moonshine-streaming-medium", "cohere-transcribe-2.0-nano"),
            LocalModels.ALL.map { it.id },
        )
        assertEquals(LocalModels.ALL, LocalModels.ALL.sortedBy { it.bytes })
        assertNull(LocalModels.find("whisper-tiny"))
        assertNull(LocalModels.find(null))
    }

    @Test
    fun urlsAreHuggingFaceResolveLinksToTheCatalogFiles() {
        assertEquals(
            "https://huggingface.co/handy-computer/cohere-transcribe-2.0-nano-gguf/resolve/main/cohere-transcribe-2.0-nano-Q5_K_M.gguf",
            LocalModels.COHERE_NANO.url,
        )
        LocalModels.ALL.forEach {
            assertTrue(it.file.endsWith(".gguf"))
            assertEquals(64, it.sha256!!.length)
            assertTrue(ModelDownload.allowedHost(URL(it.url)))
        }
        assertEquals("199 MB", LocalModels.MOONSHINE_SMALL.sizeLabel)
    }

    @Test
    fun languagesAreReadAsTheDesktopSidecarReadsThem() {
        // language_option's tests in crates/voxctrl-cohere-sidecar/src/main.rs
        val nano = LocalModels.COHERE_NANO
        assertEquals("en", nano.languageFor("en"))
        assertEquals("en", nano.languageFor("en-US"))
        assertEquals("pt", nano.languageFor("PT_br"))
        assertNull(nano.languageFor("auto"))
        assertNull(nano.languageFor("sv"))
        assertNull(nano.languageFor(""))
        assertNull(nano.languageFor(null))
        // English-only models are never given a language.
        assertNull(LocalModels.MOONSHINE_SMALL.languageFor("en"))
    }

    @Test
    fun onlyHuggingFaceOverHttpsIsAllowed() {
        assertTrue(ModelDownload.allowedHost(URL("https://cas-bridge.xethub.hf.co/x")))
        assertTrue(ModelDownload.allowedHost(URL("https://cdn-lfs-us-1.huggingface.co/x")))
        assertFalse(ModelDownload.allowedHost(URL("http://huggingface.co/x")))
        assertFalse(ModelDownload.allowedHost(URL("https://huggingface.co.evil.example/x")))
        assertFalse(ModelDownload.allowedHost(URL("https://nothf.co/x")))
    }
}

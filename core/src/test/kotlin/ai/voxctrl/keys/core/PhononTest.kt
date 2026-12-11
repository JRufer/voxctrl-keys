package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URL
import java.nio.file.Files

class PhononTest {
    @Test
    fun theModelIsItsFourFilesAtThePinnedCommit() {
        assertEquals(
            listOf("config.json", "tokenizer.json", "model.q8.gguf", "default-voice.safetensors"),
            Phonon.MODEL.files.map { it.path.removePrefix("phonon-31m-en/") },
        )
        assertEquals(
            "https://huggingface.co/gradium/phonon-31m-en/resolve/92741c5b07d085ff840e26fea8ce43110b87852f/model.q8.gguf",
            Phonon.MODEL.files[2].url,
        )
        assertEquals(65_051_089L, Phonon.MODEL.totalBytes)
        assertEquals("65 MB", Phonon.sizeLabel)
        Phonon.MODEL.files.forEach {
            assertEquals(64, it.sha256!!.length)
            assertTrue(ModelDownload.allowedHost(URL(it.url)))
        }
    }

    @Test
    fun theVoicesAreTheDesktopListEachPinned() {
        assertEquals(24, Phonon.VOICES.size)
        assertEquals(12, Phonon.VOICES.count { it.accent == Phonon.Accent.UK })
        assertEquals(Phonon.VOICES.size, Phonon.VOICES.map { it.file.sha256 }.toSet().size)
        val maeve = Phonon.voice("maeve")!!
        assertEquals(
            "https://huggingface.co/gradium/phonon-voices/resolve/a0637bef1714e5a42545a52932fedd71ed9ed522/voices/6PWnV0Nq4wu7RVBT.safetensors",
            maeve.file.url,
        )
        assertEquals("phonon-31m-en/voices/6PWnV0Nq4wu7RVBT.safetensors", maeve.file.path)
        assertEquals(listOf(maeve.file), maeve.files)
    }

    @Test
    fun anUnknownOrDefaultSettingIsTheModelsOwnVoice() {
        assertNull(Phonon.chosen(null))
        assertNull(Phonon.chosen(""))
        assertNull(Phonon.chosen("default"))
        assertNull(Phonon.chosen("Hermes"))
        assertEquals("Elodie-Rose", Phonon.chosen(" elodie-rose ")!!.name)
    }

    @Test
    fun twoThreadsOnAnyPhoneWithFourCores() {
        assertEquals(1, Phonon.threads(2))
        assertEquals(2, Phonon.threads(4))
        assertEquals(2, Phonon.threads(8))
    }

    @Test
    fun filesAreCheckedForWhatTheirNameSays() {
        val dir = Files.createTempDirectory("looks").toFile()
        try {
            fun write(bytes: ByteArray) = File(dir, "f").apply { writeBytes(bytes) }
            assertTrue(ModelDownload.looksRight(write("GGUF....".toByteArray()), "a.gguf"))
            assertFalse(ModelDownload.looksRight(write("<html>".toByteArray()), "a.gguf"))
            assertTrue(ModelDownload.looksRight(write(" \n{\"a\":1}".toByteArray()), "config.json"))
            assertFalse(ModelDownload.looksRight(write("<html>".toByteArray()), "config.json"))
            val header = "{\"a\":{}}".toByteArray()
            val safetensors = ByteArray(8) { i -> ((header.size.toLong() shr (8 * i)) and 0xff).toByte() } + header + ByteArray(16)
            assertTrue(ModelDownload.looksRight(write(safetensors), "v.safetensors"))
            // A header length past the end of the file.
            assertFalse(ModelDownload.looksRight(write(ByteArray(8) { 0x7f } + header), "v.safetensors"))
            assertFalse(ModelDownload.looksRight(write("<html>xxxxxx".toByteArray()), "v.safetensors"))
            assertFalse(ModelDownload.looksRight(write("GGUF".toByteArray()), "a.bin"))
        } finally {
            dir.deleteRecursively()
        }
    }
}

class PhononChoiceTest {
    @Test
    fun settingsMeanTheModelsOwnACatalogVoiceOrAnOwnVoice() {
        assertEquals(Phonon.Choice.Default, Phonon.choice(""))
        assertEquals(Phonon.Choice.Default, Phonon.choice("default"))
        assertEquals(Phonon.Choice.Catalog(Phonon.voice("Maeve")!!), Phonon.choice("maeve"))
        assertEquals(Phonon.Choice.Own("Gv0ice_1"), Phonon.choice("custom:Gv0ice_1"))
        assertEquals(Phonon.Choice.Default, Phonon.choice("custom:../x"))
        assertNull(Phonon.chosen("custom:abc"))
        assertEquals("phonon-31m-en/voices/custom/abc.safetensors", Phonon.ownVoicePath("abc"))
    }

    @Test
    fun repliesAreSpokenOnThePhoneWhenSignedInOrSwitchedOn() {
        assertTrue(Phonon.speaksOnPhone(signedIn = true, switchedOn = false, supported = true, modelReady = true))
        assertTrue(Phonon.speaksOnPhone(signedIn = false, switchedOn = true, supported = true, modelReady = true))
        assertFalse(Phonon.speaksOnPhone(signedIn = false, switchedOn = false, supported = true, modelReady = true))
        // Until the model is here, or on a phone that can't run it, the server speaks.
        assertFalse(Phonon.speaksOnPhone(signedIn = true, switchedOn = true, supported = true, modelReady = false))
        assertFalse(Phonon.speaksOnPhone(signedIn = true, switchedOn = true, supported = false, modelReady = true))
    }
}

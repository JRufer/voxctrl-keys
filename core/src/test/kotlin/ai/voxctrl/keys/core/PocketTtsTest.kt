package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URL

class PocketTtsTest {
    @Test
    fun theModelIsTheTokenizerAndTheWeightsAtPinnedCommits() {
        assertEquals(listOf("tokenizer.json", "model.safetensors"), PocketTts.MODEL.files.map { it.path.removePrefix("pocket-tts-en/") })
        assertEquals(
            "https://huggingface.co/lunahr/pocket-tts-ungated/resolve/d03cd73415a8d46d8eb115c7b524aebb0a729f4a/tts_b6369a24.safetensors",
            PocketTts.MODEL.files[1].url,
        )
        assertEquals("236 MB", PocketTts.sizeLabel)
        (PocketTts.MODEL.files + PocketTts.VOICES.map { it.file }).forEach {
            assertEquals(64, it.sha256!!.length)
            assertTrue(ModelDownload.allowedHost(URL(it.url)))
        }
    }

    @Test
    fun catalogVoicesComeFromKyutaisOwnRepoIntoTheVoicesFolder() {
        assertEquals(8, PocketTts.VOICES.size)
        val alba = PocketTts.voice("alba")!!
        assertEquals("pocket-tts-en/voices/alba.safetensors", alba.file.path)
        assertTrue(alba.file.url.startsWith("https://huggingface.co/kyutai/pocket-tts-without-voice-cloning/resolve/"))
        assertNull(PocketTts.voice("Zoey"))
    }

    @Test
    fun theConfigIsJsonWithTheSampleLimits() {
        val config = PocketTts.CONFIG_JSON
        assertTrue(config.trimStart().startsWith("{") && config.trimEnd().endsWith("}"))
        assertTrue(config.contains("\"audio_prompt_min_duration\": 5.0"))
        assertTrue(config.contains("\"audio_prompt_max_duration\": 10.0"))
        assertEquals(config.count { it == '{' }, config.count { it == '}' })
    }

    @Test
    fun settingsMeanACatalogVoiceOrOneMadeOnThePhone() {
        assertEquals(PocketTts.Choice.Catalog(PocketTts.DEFAULT_VOICE), PocketTts.choice(""))
        assertEquals(PocketTts.Choice.Catalog(PocketTts.DEFAULT_VOICE), PocketTts.choice("Maeve"))
        assertEquals(PocketTts.Choice.Catalog(PocketTts.voice("Jean")!!), PocketTts.choice(" jean "))
        assertEquals(PocketTts.Choice.Own("v123"), PocketTts.choice(PocketTts.ownSetting("v123")))
        assertNull(PocketTts.ownVoiceId("mine:../etc"))
        assertNull(PocketTts.ownVoiceId("mine:"))
        assertNull(PocketTts.ownVoiceId("custom:abc"))
        assertEquals("pocket-tts-en/own/v123.wav", PocketTts.ownSamplePath("v123"))
        assertTrue(PocketTts.isId(PocketTts.newId(1_765_000_000_000)))
    }

    @Test
    fun samplesNeedFiveSeconds() {
        assertFalse(PocketTts.longEnough(5 * 24_000 - 1))
        assertTrue(PocketTts.longEnough(5 * 24_000))
    }

    @Test
    fun theEngineSettingDefaultsToPhonon() {
        assertEquals(PhoneEngine.PHONON, PhoneEngine.of(null))
        assertEquals(PhoneEngine.PHONON, PhoneEngine.of("something"))
        assertEquals(PhoneEngine.POCKET, PhoneEngine.of("pocket"))
    }
}

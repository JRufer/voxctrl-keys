package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URL

class NeuTtsTest {
    @Test
    fun theFilesArePinnedAndComeFromThisProjectsCopy() {
        val files = NeuTts.MODEL.files
        assertEquals(3, files.size)
        files.forEach {
            assertEquals(64, it.sha256!!.length)
            assertTrue(it.url.startsWith("https://huggingface.co/JRufer/neutts-mini-1/resolve/main/neutts-"))
            assertTrue(ModelDownload.allowedHost(URL(it.url)))
        }
        assertEquals("128 MB", NeuTts.sizeLabel)
    }

    @Test
    fun everyVoiceSpeaksABuiltInLanguageAndEveryLanguageHasAVoice() {
        assertEquals(NeuTts.LANGUAGES.keys, NeuTts.VOICES.map { it.language }.toSet())
        assertEquals(NeuTts.VOICES.size, NeuTts.VOICES.map { it.fileName }.toSet().size)
        assertTrue(NeuTts.VOICES.all { it.transcript.isNotBlank() })
    }

    @Test
    fun settingsMeanAVoiceOrTheDefault() {
        assertEquals("Oscar", NeuTts.voice(" oscar ").name)
        assertEquals("Amelia", NeuTts.voice("").name)
        assertEquals("Amelia", NeuTts.voice("Zoey").name)
        assertEquals(PhoneEngine.NEUTTS, PhoneEngine.of("neutts"))
    }

    @Test
    fun theDictationLanguageIsReadAsOneTheModelSpeaks() {
        assertEquals("de", NeuTts.language("de-DE"))
        assertEquals("pt", NeuTts.language("PT_br"))
        assertEquals("en", NeuTts.language(""))
        assertEquals("en", NeuTts.language("ja"))
        assertEquals("en", NeuTts.language(null))
    }

    @Test
    fun anOwnVoicesWordsAreKeptOnOneLine() {
        val info = NeuTts.OwnInfo("Me", "de", " Guten\nTag,  Welt. ")
        assertEquals(NeuTts.OwnInfo("Me", "de", "Guten Tag, Welt."), NeuTts.OwnInfo.decode(info.encode()))
        val fromPocket = info.copy(transcript = "Hallo", madeFrom = "v1766")
        assertEquals(fromPocket, NeuTts.OwnInfo.decode(fromPocket.encode()))
        // Kept by 0.50.0, before voices were made from Pocket TTS recordings.
        assertEquals("", NeuTts.OwnInfo.decode("Me\nen\nHello")!!.madeFrom)
        assertNull(NeuTts.OwnInfo.decode("Me\nxx\nHello"))
        assertNull(NeuTts.OwnInfo.decode("Me\nen\n"))
        assertNull(NeuTts.OwnInfo.decode("Me"))
    }

    @Test
    fun aLongSampleIsCutInAPause() {
        val rate = 1000
        val speech = FloatArray(15 * rate) { if (it in 7_000 until 7_400) 0f else 0.5f }
        val cut = NeuTts.sample(speech, rate)
        assertTrue("cut at ${cut.size}", cut.size in 7_000..7_400)
        // Of two pauses, the later, though the first is a little quieter.
        val two = FloatArray(15 * rate) { if (it in 5_200 until 5_600) 0.01f else if (it in 8_000 until 8_400) 0.015f else 0.5f }
        assertTrue(NeuTts.sample(two, rate).size in 8_000..8_400)
        val short = FloatArray(8 * rate) { 0.5f }
        assertTrue(short === NeuTts.sample(short, rate))
        // Exactly as long as it may be: stopped there, probably inside a word.
        assertTrue(NeuTts.sample(speech.copyOf(NeuTts.MAX_SECONDS * rate), rate).size in 7_000..7_400)
        // No pause at all: still no longer than the model takes.
        assertTrue(NeuTts.sample(FloatArray(15 * rate) { 0.5f }, rate).size <= NeuTts.MAX_SECONDS * rate)
        assertFalse(NeuTts.longEnough(3 * 24_000 - 1))
        assertTrue(NeuTts.longEnough(3 * 24_000))
    }

    @Test
    fun aVeryLongSentenceIsSpokenInPieces() {
        assertEquals(listOf("Hello there."), NeuTts.pieces(" Hello there. "))
        assertEquals(emptyList<String>(), NeuTts.pieces("  "))
        assertEquals(listOf("one two three,", "four five"), NeuTts.pieces("one two three, four five", 18))
        val text = (1..200).joinToString(" ") { "word$it" }
        val pieces = NeuTts.pieces(text)
        assertTrue(pieces.all { it.length <= NeuTts.MAX_CHARS })
        assertEquals(text, pieces.joinToString(" "))
        // Nothing to split at: cut, but never through an emoji.
        val emoji = "\uD83D\uDE00".repeat(10)
        assertEquals(emoji, NeuTts.pieces(emoji, 5).onEach { assertFalse(Character.isHighSurrogate(it.last())) }.joinToString(""))
    }
}

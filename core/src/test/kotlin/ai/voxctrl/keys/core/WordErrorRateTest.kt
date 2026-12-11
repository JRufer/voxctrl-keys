package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Test

class WordErrorRateTest {
    @Test
    fun aPerfectTranscriptHasNoErrorsWhateverItsPunctuationAndCase() {
        val wer = WordErrorRate.of(ModelTest.SAMPLE_TEXT, "and so my fellow americans ask not what your country can do for you. Ask what you can do for your country!")
        assertEquals(0, wer.errors)
        assertEquals(22, wer.referenceWords)
        assertEquals(0.0, wer.percent, 0.0)
    }

    @Test
    fun substitutionsDeletionsAndInsertionsAreCountedAndNamed() {
        val wer = WordErrorRate.of("ask not what your country can do", "ask what my county can do for")
        assertEquals(1, wer.deletions) // not
        assertEquals(2, wer.substitutions) // your→my, country→county
        assertEquals(1, wer.insertions) // for
        assertEquals(listOf("-not", "your→my", "country→county", "+for"), wer.mistakes)
        assertEquals(4 * 100.0 / 7, wer.percent, 1e-9)
    }

    @Test
    fun apostrophesInsideWordsAreKept() {
        assertEquals(listOf("let's", "go", "it's", "joe's"), WordErrorRate.normalise("Let’s go — it's 'Joe's'"))
        assertEquals(1, WordErrorRate.of("let's go", "lets go").errors)
    }

    @Test
    fun emptySides() {
        assertEquals(0.0, WordErrorRate.of("", "").percent, 0.0)
        assertEquals(100.0, WordErrorRate.of("hello world", "").percent, 0.0)
        assertEquals(100.0, WordErrorRate.of("", "hello").percent, 0.0)
        assertEquals(300.0, WordErrorRate.of("hi", "oh hi there you").percent, 0.0)
    }
}

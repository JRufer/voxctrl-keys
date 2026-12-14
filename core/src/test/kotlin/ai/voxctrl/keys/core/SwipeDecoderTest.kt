package ai.voxctrl.keys.core

import ai.voxctrl.keys.core.KeyboardLayout.Page
import ai.voxctrl.keys.core.SwipeDecoder.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader
import kotlin.random.Random

class WordListTest {
    private val small = WordList.read(BufferedReader(StringReader("the\t77\nhello\t47\nhelp\t58\nI'm\t62\nits\t50\nit's\t60\nbad line\n")))

    @Test
    fun readsWordsAndFrequencies() {
        assertEquals(6, small.size)
        assertEquals("the", small.entries.first().word)
        assertEquals(4.7f, small.find("hello")!!.zipf, 0.001f)
    }

    @Test
    fun lettersIgnoreCaseAndApostrophes() {
        assertEquals("im", small.find("im")!!.letters)
        assertEquals("I'm", small.find("IM")!!.word)
        // Where two words share their letters, the more common one is found.
        assertEquals("it's", small.find("its")!!.word)
    }

    @Test
    fun completionsAreTheMostCommonLongerWords() {
        assertEquals(listOf("help", "hello"), small.completions("hel", 3).map { it.word })
        assertEquals(listOf("hello"), small.completions("hell", 3).map { it.word })
        assertTrue(small.completions("", 3).isEmpty())
    }

    @Test
    fun theBundledListIsWhole() {
        val words = SwipeTesting.words
        assertEquals(50_000, words.size)
        for (word in listOf("the", "I", "I'm", "don't", "hello", "Monday", "keyboard", "voice")) {
            assertNotNull(word, words.find(word))
        }
        assertEquals("I", words.find("i")!!.word)
    }
}

class SwipeDecoderTest {
    private val keys = KeyboardLayout.keys(Page.LETTERS, 412f)
    // As the keyboard decodes: with the bundled misspellings and one-slip variants.
    private val decoder = SwipeDecoder(SwipeTesting.words, misspellings = SwipeTesting.misspellings)

    private fun best(path: List<Point>, on: KeyboardLayout.Keys = keys) = decoder.decode(path, on).map { it.entry.word }

    private fun through(word: String, on: KeyboardLayout.Keys = keys): List<Point> =
        word.map { c -> on.keyFor(c)!!.let { Point(it.centreX, it.centreY) } }

    @Test
    fun aCleanSwipeThroughTheLettersIsTheWord() {
        for (word in listOf("hello", "the", "keyboard", "voice", "swipe", "typing", "quick", "brown", "fox", "jumps")) {
            assertEquals(word, best(through(word)).first())
        }
    }

    @Test
    fun aDoubledLetterIsOneKey() {
        assertEquals("hello", best(through("helo")).first())
        assertEquals("letter", best(through("leter")).first())
    }

    @Test
    fun contractionsAndCapitalsComeOutAsTheyAreWritten() {
        assertTrue(best(through("dont")).contains("don't"))
        assertTrue(best(through("im")).contains("I'm"))
    }

    @Test
    fun theSameSwipeDecodesTheSameOnANarrowOrAWideKeyboard() {
        val wide = KeyboardLayout.keys(Page.LETTERS, 440f, KeyboardLayout.ROW_SHORT_DP)
        assertEquals("keyboard", best(through("keyboard", wide), wide).first())
    }

    /**
     * Simulated sloppy swipes over the 1,500 most common words. A real
     * finger is not simulated by this, so it guards against regressions in
     * the decoder rather than promising an accuracy on a phone.
     */
    @Test
    fun commonWordsSurviveASloppyFinger() {
        val sample = SwipeTesting.words.entries.filter { it.letters.length >= 2 }.take(1500).filterIndexed { i, _ -> i % 3 == 0 }
        val random = Random(7)
        var first = 0
        var inStrip = 0
        for (entry in sample) {
            val found = best(SwipeTesting.swipe(entry.word, keys, random, wobble = 0.3f))
            if (found.firstOrNull() == entry.word) first++
            if (entry.word in found) inStrip++
        }
        assertTrue("first choice $first of ${sample.size}", first >= sample.size * 0.93)
        assertTrue("in the strip $inStrip of ${sample.size}", inStrip >= sample.size * 0.98)
    }

    /**
     * The same words drawn the way a quick finger draws them: rounding every
     * corner off by most of a key and missing each key's centre by nearly
     * half a key. The old decoder (before word pairs, path lengths and
     * elastic matching) put the intended word first in about 86% of these.
     */
    @Test
    fun commonWordsSurviveAQuickFinger() {
        val sample = SwipeTesting.words.entries.filter { it.letters.length >= 2 }.take(1500).filterIndexed { i, _ -> i % 3 == 1 }
        val random = Random(7)
        var first = 0
        var inStrip = 0
        for (entry in sample) {
            val found = best(SwipeTesting.fingerSwipe(entry.word, keys, random, wobble = 0.45f, cut = 0.8f))
            if (found.firstOrNull() == entry.word) first++
            if (entry.word in found) inStrip++
        }
        assertTrue("first choice $first of ${sample.size}", first >= sample.size * 0.90)
        assertTrue("in the strip $inStrip of ${sample.size}", inStrip >= sample.size * 0.97)
    }

    /** Everyday messages, swiped word by word by a quick finger, with and without the word before as context. */
    @Test
    fun theWordBeforeMakesSentencesMoreAccurate() {
        val pairs = SwipeTesting.pairs
        val withContext = SwipeDecoder(SwipeTesting.words, pairs, misspellings = SwipeTesting.misspellings)
        var plain = 0
        var context = 0
        var total = 0
        val random = Random(11)
        repeat(3) {
            for (sentence in MESSAGES) {
                val words = sentence.split(' ')
                for (i in words.indices) {
                    val entry = SwipeTesting.words.find(words[i]) ?: continue
                    if (entry.letters.length < 2) continue
                    val path = SwipeTesting.fingerSwipe(entry.word, keys, random, wobble = 0.45f, cut = 0.8f)
                    val previous = words.getOrNull(i - 1)?.let { pairs.entry(it) }
                    total++
                    if (decoder.decode(path, keys).firstOrNull()?.entry == entry) plain++
                    if (withContext.decode(path, keys, previous = previous).firstOrNull()?.entry == entry) context++
                }
            }
        }
        assertTrue("with context $context, without $plain, of $total", context >= plain)
        assertTrue("with context $context of $total", context >= total * 0.95)
    }

    @Test
    fun aSwipeDrawnOffItsKeysIsStillTheWord() {
        // The right shape, drawn half a key low and a little to the right: most letters are missed.
        for (word in listOf("hello", "keyboard", "voice", "typing", "people")) {
            val path = through(word).map { Point(it.x + 0.3f * keys.unitDp, it.y + 0.5f * keys.rowHeightDp) }
            assertEquals(word, best(path).first())
        }
    }

    /**
     * The quick finger again, with the whole swipe drawn up to half a key
     * off its keys in some direction. Before the decoder compared shapes
     * with the shift taken out, about 61% of these came out first.
     */
    @Test
    fun commonWordsSurviveASwipeDrawnOffTheKeys() {
        val sample = SwipeTesting.words.entries.filter { it.letters.length >= 2 }.take(1500).filterIndexed { i, _ -> i % 3 == 2 }
        val random = Random(3)
        var first = 0
        for (entry in sample) {
            val path = SwipeTesting.offset(SwipeTesting.fingerSwipe(entry.word, keys, random, wobble = 0.45f, cut = 0.8f), keys, random, 0.5f)
            if (best(path).firstOrNull() == entry.word) first++
        }
        assertTrue("first choice $first of ${sample.size}", first >= sample.size * 0.76)
    }

    /**
     * Everyday messages swiped up to 0.4 of a key off the keys: the word
     * before matters most when the shape alone is unsure. Before, about 84%
     * came out first with context and 80% without.
     */
    @Test
    fun theWordBeforeHelpsMostWhenTheSwipeIsOff() {
        val pairs = SwipeTesting.pairs
        val withContext = SwipeDecoder(SwipeTesting.words, pairs, misspellings = SwipeTesting.misspellings)
        var plain = 0
        var context = 0
        var total = 0
        val random = Random(5)
        repeat(4) {
            for (sentence in MESSAGES) {
                val words = sentence.split(' ')
                for (i in words.indices) {
                    val entry = SwipeTesting.words.find(words[i]) ?: continue
                    if (entry.letters.length < 2) continue
                    val path = SwipeTesting.offset(SwipeTesting.fingerSwipe(entry.word, keys, random, wobble = 0.45f, cut = 0.8f), keys, random, 0.4f)
                    val previous = words.getOrNull(i - 1)?.let { pairs.entry(it) }
                    total++
                    if (decoder.decode(path, keys).firstOrNull()?.entry == entry) plain++
                    if (withContext.decode(path, keys, previous = previous).firstOrNull()?.entry == entry) context++
                }
            }
        }
        assertTrue("with context $context, without $plain, of $total", context > plain)
        assertTrue("with context $context of $total", context >= total * 0.89)
    }

    @Test
    fun theWordBeforeChoosesBetweenEquallyGoodFits() {
        // A swipe that starts between g and f, equally "good" and "food".
        val words = WordList.read(BufferedReader(StringReader("good\t50\nfood\t50\nvery\t50\nfast\t50\n")))
        val pairs = WordPairs.read(BufferedReader(StringReader("very\tgood\t15\nfast\tfood\t10\n")), words)
        val small = SwipeDecoder(words, pairs)
        val g = keys.keyFor('g')!!
        val f = keys.keyFor('f')!!
        val path = listOf(Point((g.centreX + f.centreX) / 2, g.centreY)) + through("ood")
        fun after(word: String) = small.decode(path, keys, previous = pairs.entry(word)).first().entry.word
        assertEquals("good", after("very"))
        assertEquals("food", after("fast"))
    }

    @Test
    fun nothingPlausibleGivesNothing() {
        assertTrue(decoder.decode(listOf(Point(10f, 10f)), keys).isEmpty())
        // From q straight down off the keyboard: no word starts at q and ends at the space bar.
        assertTrue(decoder.decode(listOf(Point(20f, 26f), Point(20f, 400f)), keys).isEmpty())
    }

    @Test
    fun resamplingSpacesPointsEvenly() {
        val points = SwipeDecoder.resample(listOf(Point(0f, 0f), Point(10f, 0f), Point(10f, 10f)), 5)
        assertEquals(5, points.size)
        assertEquals(Point(0f, 0f), points.first())
        assertEquals(Point(10f, 10f), points.last())
        assertEquals(5f, points[1].x, 0.001f)
        assertEquals(0f, points[2].y, 0.001f)
    }
}

/** Everyday messages for [SwipeDecoderTest.theWordBeforeMakesSentencesMoreAccurate]; not used to tune the decoder. */
private val MESSAGES = listOf(
    "can you send me the address",
    "i will be home in an hour",
    "do you want to grab lunch tomorrow",
    "the train is running late again",
    "thanks for letting me know",
    "i am looking forward to the weekend",
    "we need to talk about the budget",
    "what time should we leave",
    "i left my jacket at your place",
    "she is going to love it",
    "are we still on for tonight",
    "my mom says hello",
    "it was a long day at work",
    "please call me when you land",
    "i have no idea what happened",
    "the dog needs to go out",
    "let us know if you can make it",
    "how did the test go",
    "i will pick up some bread on the way",
    "sorry i missed your call",
    "we should do this again soon",
    "the store closes at nine",
    "did you see the game last night",
    "i think i lost my wallet",
    "you are the best",
)

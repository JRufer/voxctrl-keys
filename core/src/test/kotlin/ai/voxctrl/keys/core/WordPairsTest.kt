package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader

class WordPairsTest {
    private val words = WordList.read(BufferedReader(StringReader("the\t70\nI\t65\ncat\t50\ndog\t50\nsat\t45\nI'm\t60\n")))
    private val pairs = WordPairs.read(
        BufferedReader(StringReader("the\tcat\t10\nthe\tdog\t5\nI\tsat\t20\nthe\tunknown\t3\nbad line\nthe\tsat\tx\n")),
        words,
    )

    private fun entry(word: String) = pairs.entry(word)!!

    @Test
    fun readsPairsBetweenKnownWords() {
        // Lines with a word the list does not know, or no cost, are skipped.
        assertEquals(3, pairs.size)
        assertEquals("I", pairs.entry("i")!!.word)
        assertNull(pairs.entry("unknown"))
    }

    @Test
    fun aListedPairHasItsOwnChance() {
        assertEquals(0.1, pairs.chance(entry("the"), entry("cat")), 1e-9)
        assertEquals(10.0.pow(-0.5), pairs.chance(entry("the"), entry("dog")), 1e-9)
    }

    @Test
    fun anUnlistedWordIsLessLikelyAfterAWordWithPairs() {
        val alone = WordPairs.commonness(entry("sat"))
        assertEquals(alone, pairs.chance(null, entry("sat")), 1e-12)
        assertTrue(pairs.chance(entry("the"), entry("sat")) < alone)
        // A word with no pairs says nothing about what follows it.
        assertEquals(alone, pairs.chance(entry("cat"), entry("sat")), 1e-12)
    }

    @Test
    fun followingIsLikeliestFirst() {
        assertEquals(listOf("dog", "cat"), pairs.following(entry("the"), 3).map { it.word })
        assertEquals(listOf("dog"), pairs.following(entry("the"), 1).map { it.word })
        assertTrue(pairs.following(entry("cat"), 3).isEmpty())
    }

    @Test
    fun theWordBeforeTheCursor() {
        assertEquals("there", WordPairs.previousWord("hello there "))
        assertEquals("there", WordPairs.previousWord("hello there"))
        assertEquals("I'm", WordPairs.previousWord("so I'm "))
        assertEquals("don't", WordPairs.previousWord("I don’t "))
        // After punctuation, a digit or a new line the next word starts afresh.
        assertNull(WordPairs.previousWord("Hi. "))
        assertNull(WordPairs.previousWord("well, "))
        assertNull(WordPairs.previousWord("line\n"))
        assertNull(WordPairs.previousWord("at 5 "))
        assertNull(WordPairs.previousWord(""))
        assertNull(WordPairs.previousWord(null))
    }

    @Test
    fun theBundledPairsKnowCommonPhrases() {
        val bundled = SwipeTesting.pairs
        assertTrue(bundled.size > 100_000)
        fun next(word: String) = bundled.following(bundled.entry(word)!!, 3).map { it.word }
        assertEquals("to", next("going").first())
        assertTrue(next("thank").toString(), "you" in next("thank"))
        val going = bundled.entry("going")!!
        assertTrue(bundled.chance(going, bundled.entry("to")!!) > bundled.chance(going, bundled.entry("the")!!))
    }

    private fun Double.pow(x: Double) = Math.pow(this, x)
}

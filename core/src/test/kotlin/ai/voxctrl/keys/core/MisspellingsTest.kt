package ai.voxctrl.keys.core

import ai.voxctrl.keys.core.KeyboardLayout.Page
import ai.voxctrl.keys.core.SwipeDecoder.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader
import kotlin.random.Random

class SpellingVariantsTest {
    @Test
    fun oneSlipKeepsTheFirstAndLastLetters() {
        val variants = SpellingVariants.of("their")
        assertTrue("thier" in variants) // swapped
        assertTrue("ther" in variants) // left out
        assertTrue("thoir" in variants) // wrong vowel
        assertFalse("their" in variants)
        assertTrue(variants.all { it.first() == 't' && it.last() == 'r' })
    }

    @Test
    fun aDoubledLetterIsNotSwappedWithItself() {
        assertFalse(SpellingVariants.of("letter").contains("letter"))
        assertTrue("leter" in SpellingVariants.of("letter"))
    }

    @Test
    fun twoLetterWordsHaveNone() {
        assertTrue(SpellingVariants.of("an").isEmpty())
    }
}

class MisspellingsTest {
    private val words = WordList.read(BufferedReader(StringReader("receive\t48\ntheir\t63\nMonday\t50\n")))

    @Test
    fun readsMisspellingsOfKnownWords() {
        val list = Misspellings.read(
            BufferedReader(StringReader("recieve\treceive\nmonady\tmonday\nzzz\tnotaword\nreceive\treceive\nbad line\n")),
            words,
        )
        assertEquals(2, list.size)
        assertEquals("receive", list.startingAndEnding('r', 'e').single().entry.word)
        // The word comes out as the word list writes it.
        assertEquals("Monday", list.startingAndEnding('m', 'y').single().entry.word)
    }

    @Test
    fun theBundledListIsWhole() {
        val list = SwipeTesting.misspellings
        assertTrue("${list.size}", list.size > 40_000)
        assertEquals("receive", list.startingAndEnding('r', 'e').first { it.letters == "recieve" }.entry.word)
    }
}

/** Swipes drawn through misspellings' letters: the right word should still come out. */
class MisspelledSwipeTest {
    private val keys = KeyboardLayout.keys(Page.LETTERS, 412f)
    private val words = SwipeTesting.words
    private val full = SwipeDecoder(words, misspellings = SwipeTesting.misspellings)
    private val variantsOnly = SwipeDecoder(words)
    private val plain = SwipeDecoder(words, variants = false)

    private fun through(word: String): List<Point> = word.map { c -> keys.keyFor(c)!!.let { Point(it.centreX, it.centreY) } }

    private fun SwipeDecoder.best(path: List<Point>) = decode(path, keys).map { it.entry.word }

    @Test
    fun aListedMisspellingIsItsWord() {
        assertEquals("receive", full.best(through("recieve")).first())
        assertEquals("definitely", full.best(through("definately")).first())
        // Without the list or variants, the shape of "recieve" is closer to another word.
        assertEquals("retrieve", plain.best(through("recieve")).first())
    }

    @Test
    fun aOneSlipMisspellingIsItsWordWithoutTheList() {
        assertEquals("their", variantsOnly.best(through("thier")).first())
        assertEquals("friend", variantsOnly.best(through("freind")).first())
    }

    @Test
    fun aRealWordIsNeverReadAsAMisspellingOfAnother() {
        // "form" is "from" with two letters swapped, but it is a word of its own.
        assertEquals("form", full.best(through("form")).first())
        // "quiet" and "quite", "angel" and "angle": each is the other with two letters swapped.
        for (word in listOf("quiet", "quite", "angel", "angle")) assertEquals(word, full.best(through(word)).first())
    }

    @Test
    fun aWordAppearsOnceHoweverManyOfItsSpellingsFit() {
        val found = full.decode(through("recieve"), keys, limit = 5).map { it.entry }
        assertEquals(found.distinct(), found)
    }

    /**
     * Common misspellings swiped by a quick finger, five times each. These
     * were used to tune the penalties, so they guard against regressions
     * rather than promise an accuracy. Before misspellings and variants the
     * right word came first in about 63% and was in the strip in 74%.
     */
    @Test
    fun commonMisspellingsSwipeToTheRightWord() {
        fun rate(decoder: SwipeDecoder): Pair<Int, Int> {
            val random = Random(7)
            var first = 0
            var inStrip = 0
            for ((typo, right) in COMMON_MISSPELLINGS) {
                val entry = words.find(right)!!
                repeat(5) {
                    val found = decoder.decode(SwipeTesting.fingerSwipe(typo, keys, random), keys).map { it.entry }
                    if (found.firstOrNull() == entry) first++
                    if (entry in found) inStrip++
                }
            }
            return first to inStrip
        }
        val total = COMMON_MISSPELLINGS.size * 5
        val (first, inStrip) = rate(full)
        assertTrue("first choice $first of $total", first >= total * 0.82)
        assertTrue("in the strip $inStrip of $total", inStrip >= total * 0.97)
        val (variantFirst, variantStrip) = rate(variantsOnly)
        assertTrue("variants alone: first choice $variantFirst of $total", variantFirst >= total * 0.74)
        assertTrue("variants alone: in the strip $variantStrip of $total", variantStrip >= total * 0.88)
    }

    /**
     * Less common words (ranked 3,000 to 15,000), swiped correctly by a quick
     * finger: a more common word's misspelling must not take their place.
     */
    @Test
    fun lessCommonWordsAreNotTakenByMisspellingsOfCommonOnes() {
        val sample = words.entries.filter { it.letters.length >= 2 }.subList(3000, 15000).filterIndexed { i, _ -> i % 24 == 0 }
        val random = Random(9)
        var lost = 0
        var gained = 0
        for (entry in sample) {
            val path = SwipeTesting.fingerSwipe(entry.word, keys, random, wobble = 0.45f, cut = 0.8f)
            val before = plain.decode(path, keys).firstOrNull()?.entry == entry
            val now = full.decode(path, keys).firstOrNull()?.entry == entry
            if (before && !now) lost++
            if (!before && now) gained++
        }
        assertTrue("lost $lost, gained $gained of ${sample.size}", lost - gained <= sample.size / 100)
    }
}

/** For [MisspelledSwipeTest.commonMisspellingsSwipeToTheRightWord]. */
private val COMMON_MISSPELLINGS = listOf(
    "definately" to "definitely", "recieve" to "receive", "seperate" to "separate", "wierd" to "weird",
    "untill" to "until", "occured" to "occurred", "tommorow" to "tomorrow", "beleive" to "believe",
    "accomodate" to "accommodate", "goverment" to "government", "becuase" to "because", "freind" to "friend",
    "thier" to "their", "truely" to "truly", "neccessary" to "necessary", "begining" to "beginning",
    "calender" to "calendar", "existance" to "existence", "wich" to "which", "realy" to "really",
    "finaly" to "finally", "arguement" to "argument", "enviroment" to "environment", "probaly" to "probably",
    "restaraunt" to "restaurant", "sucess" to "success", "publically" to "publicly", "acheive" to "achieve",
    "adress" to "address", "beautifull" to "beautiful", "buisness" to "business", "comming" to "coming",
    "completly" to "completely", "concious" to "conscious", "diffrent" to "different", "dissapoint" to "disappoint",
    "excercise" to "exercise", "foriegn" to "foreign", "grammer" to "grammar", "happend" to "happened",
    "immediatly" to "immediately", "independant" to "independent", "knowlege" to "knowledge", "libary" to "library",
    "noticable" to "noticeable", "ocasion" to "occasion", "peice" to "piece", "persue" to "pursue",
    "posession" to "possession", "prefered" to "preferred", "reccomend" to "recommend", "rember" to "remember",
    "rythm" to "rhythm", "shoudl" to "should", "speach" to "speech", "suprise" to "surprise",
    "tounge" to "tongue", "writting" to "writing", "becasue" to "because", "freinds" to "friends",
    "beleived" to "believed", "teh" to "the", "adn" to "and", "waht" to "what", "jsut" to "just", "taht" to "that",
    "wnat" to "want", "thnaks" to "thanks", "peopel" to "people", "somthing" to "something", "tommorrow" to "tomorrow",
    "yesturday" to "yesterday", "resturant" to "restaurant", "defintely" to "definitely", "probly" to "probably",
    "differnt" to "different", "basicly" to "basically", "intresting" to "interesting", "beggining" to "beginning",
)

package ai.voxctrl.keys.core

import ai.voxctrl.keys.core.SwipeDecoder.Point
import java.io.File
import kotlin.random.Random

/** The bundled word list, pairs and misspellings, and a way to fake a finger's swipe, shared by the typing tests. */
object SwipeTesting {
    val words: WordList by lazy {
        val path = System.getProperty("voxkeys.wordlist") ?: "../app/src/main/assets/words_en.txt"
        File(path).bufferedReader().use { WordList.read(it) }
    }

    val pairs: WordPairs by lazy {
        val path = System.getProperty("voxkeys.wordpairs") ?: "../app/src/main/assets/bigrams_en.txt"
        File(path).bufferedReader().use { WordPairs.read(it, words) }
    }

    val misspellings: Misspellings by lazy {
        val path = System.getProperty("voxkeys.misspellings") ?: "../app/src/main/assets/misspellings_en.txt"
        File(path).bufferedReader().use { Misspellings.read(it, words) }
    }

    /**
     * A swipe for [word] as a real finger draws it, sloppier than [swipe]:
     * besides missing each key's centre, it rounds every corner off by about
     * [cut] key widths, as a quick finger does, instead of turning sharply on
     * each letter.
     */
    fun fingerSwipe(word: String, keys: KeyboardLayout.Keys, random: Random, wobble: Float = 0.35f, cut: Float = 0.6f): List<Point> {
        val raw = swipe(word, keys, random, wobble)
        // Dense, evenly spaced points, then a moving average over about cut key widths.
        val step = 2f
        val length = (1 until raw.size).sumOf { SwipeDecoder.dist(raw[it - 1], raw[it]) }
        val dense = SwipeDecoder.resample(raw, maxOf(2, (length / step).toInt() + 1))
        val radius = (cut * keys.unitDp / step).toInt()
        return dense.indices.map { i ->
            val r = minOf(radius, i, dense.size - 1 - i)
            var x = 0f
            var y = 0f
            for (j in i - r..i + r) {
                x += dense[j].x
                y += dense[j].y
            }
            Point(x / (2 * r + 1), y / (2 * r + 1))
        }
    }

    /**
     * [path] moved as a whole about [by] key widths (60–100% of it) in a random
     * direction, as a finger that lands a little off every key draws it.
     */
    fun offset(path: List<Point>, keys: KeyboardLayout.Keys, random: Random, by: Float): List<Point> {
        val angle = random.nextDouble() * 2 * Math.PI
        val size = by * (0.6f + 0.4f * random.nextFloat())
        val dx = (kotlin.math.cos(angle) * size * keys.unitDp).toFloat()
        val dy = (kotlin.math.sin(angle) * size * keys.rowHeightDp).toFloat()
        return path.map { Point(it.x + dx, it.y + dy) }
    }

    /**
     * A swipe for [word] as a finger draws it: through each letter's key,
     * missing the centre by up to [wobble] key widths, sampled every few dp,
     * with a little tremor along the way.
     */
    fun swipe(word: String, keys: KeyboardLayout.Keys, random: Random, wobble: Float = 0.3f): List<Point> {
        val unit = keys.unitDp
        val corners = word.lowercase().filter { it in 'a'..'z' }.map { c ->
            val key = keys.keyFor(c)!!
            Point(
                key.centreX + (random.nextFloat() * 2 - 1) * wobble * unit,
                key.centreY + (random.nextFloat() * 2 - 1) * wobble * keys.rowHeightDp,
            )
        }
        val path = ArrayList<Point>()
        for (i in 0 until corners.size - 1) {
            val a = corners[i]
            val b = corners[i + 1]
            val steps = maxOf(2, (SwipeDecoder.dist(a, b) / 6).toInt())
            for (s in 0 until steps) {
                val t = s.toFloat() / steps
                path += Point(
                    a.x + t * (b.x - a.x) + (random.nextFloat() - 0.5f) * 2,
                    a.y + t * (b.y - a.y) + (random.nextFloat() - 0.5f) * 2,
                )
            }
        }
        path += corners.last()
        return path
    }
}

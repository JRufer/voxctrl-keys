package ai.voxctrl.keys.core

import kotlin.math.hypot
import kotlin.math.ln

/**
 * Turns a swipe across the letter keys into words.
 *
 * The method is the classic one for shape writing: every word has an ideal
 * path, the line through the centres of its letters' keys. The swipe and each
 * candidate's ideal path are both resampled to [SAMPLES] evenly spaced points
 * and lined up with a little give ([BAND]), so a finger that slows down at
 * one letter and hurries past the next, or cuts a corner, still matches its
 * word. The word whose path lies closest to the swipe wins, weighed against:
 *
 * - how far the swipe's length is from the path's, so a long swipe that
 *   happens to pass near "the" does not come out as "the" when it meant
 *   "there";
 * - how close the swipe starts and ends to the first and last letters, the
 *   surest points of a swipe;
 * - how common the word is, and how likely it is after the word before it
 *   ([WordPairs]), so "good" wins after "very" and "food" after "the".
 *
 * Distances are measured in key widths, so the same swipe scores the same on
 * a narrow or a wide keyboard.
 *
 * Only plausible candidates are scored: the word must start at a key near
 * where the finger went down, end at a key near where it lifted, and every
 * one of its letters must lie near the swipe.
 */
class SwipeDecoder(
    private val words: WordList,
    private val pairs: WordPairs? = null,
    /** How much the word before counts; see [CONTEXT_WEIGHT]. */
    private val contextWeight: Double = CONTEXT_WEIGHT,
) {
    data class Point(val x: Float, val y: Float)

    data class Candidate(val entry: WordList.Entry, val score: Double)

    /**
     * The best words for [path] (in the keyboard's dp) over the letter keys
     * [keys], best first, given the word typed just before it, [previous]
     * (null at the start of a sentence or when unknown). Empty when nothing
     * plausible was found.
     */
    fun decode(path: List<Point>, keys: KeyboardLayout.Keys, limit: Int = 3, previous: WordList.Entry? = null): List<Candidate> {
        if (path.size < 2) return emptyList()
        val unit = keys.unitDp
        val gesture = resample(path.map { Point(it.x / unit, it.y / unit) }, SAMPLES)
        val gestureLength = length(gesture)

        // Every letter key's centre, in key widths.
        val centres = HashMap<Char, Point>(32)
        for (c in 'a'..'z') {
            val key = keys.keyFor(c) ?: continue
            centres[c] = Point(key.centreX / unit, key.centreY / unit)
        }
        if (centres.isEmpty()) return emptyList()

        // How close the swipe comes to each key, once, for the pruning below.
        val nearest = HashMap<Char, Double>(32)
        for ((c, centre) in centres) nearest[c] = gesture.minOf { dist(it, centre) }

        val start = gesture.first()
        val end = gesture.last()
        val starts = centres.filter { dist(start, it.value) <= END_RADIUS }.keys
        val ends = centres.filter { dist(end, it.value) <= END_RADIUS }.keys

        val scored = ArrayList<Candidate>()
        for (first in starts) for (last in ends) {
            for (entry in words.startingAndEnding(first, last)) {
                val letters = entry.letters
                if (letters.length < 2) continue
                if (letters.any { (nearest[it] ?: Double.MAX_VALUE) > PASS_RADIUS }) continue
                val corners = cornersFor(letters, centres) ?: continue
                val template = if (corners.size < 2) List(SAMPLES) { corners.first() } else resample(corners, SAMPLES)
                val distance = warpedDistance(gesture, template, BAND)
                if (distance > MAX_MEAN_DISTANCE) continue
                // How far the swipe missed the letters it should pass through.
                val missed = letters.sumOf { nearest[it] ?: 0.0 } / letters.length
                // Where the finger went down and lifted are the surest points of a swipe.
                val ends = dist(start, template.first()) + dist(end, template.last())
                // A finger cuts corners, so a swipe runs a little short of its word's path.
                val stretch = ln(gestureLength / maxOf(length(corners), MIN_LENGTH)) + LENGTH_SLACK
                val score = -(distance * distance) / (2 * SIGMA * SIGMA) - MISS_WEIGHT * missed - END_WEIGHT * ends -
                    LENGTH_WEIGHT * stretch * stretch +
                    FREQUENCY_WEIGHT * entry.zipf * ln(10.0) + contextWeight * context(previous, entry)
                scored += Candidate(entry, score)
            }
        }
        return scored.sortedByDescending { it.score }.take(limit)
    }

    /** How much likelier [entry] is after [previous] than in general, as a log: 0 without context. */
    private fun context(previous: WordList.Entry?, entry: WordList.Entry): Double {
        if (previous == null || pairs == null) return 0.0
        return ln(pairs.chance(previous, entry) / WordPairs.commonness(entry))
    }

    /** The centres of [letters]' keys, a doubled letter ("ll" in "hello") once. */
    private fun cornersFor(letters: String, centres: Map<Char, Point>): List<Point>? {
        val points = ArrayList<Point>(letters.length)
        var previous: Char? = null
        for (c in letters) {
            if (c == previous) continue
            points += centres[c] ?: return null
            previous = c
        }
        return points
    }

    companion object {
        const val SAMPLES = 48

        /** How many samples either way the swipe may run ahead of or behind its word's path. */
        const val BAND = 4

        /** The finger must go down and lift within this many key widths of the first and last letters. */
        const val END_RADIUS = 1.25

        /** Every letter must lie within this many key widths of the swipe. */
        const val PASS_RADIUS = 1.0

        /** Candidates further than this from the swipe, on average, are dropped. */
        const val MAX_MEAN_DISTANCE = 1.6

        const val SIGMA = 0.35
        const val MISS_WEIGHT = 3.0
        const val END_WEIGHT = 3.0

        /** How much a swipe longer or shorter than its word's path counts against it, per log of the ratio, squared. */
        const val LENGTH_WEIGHT = 10.0

        /** How much shorter than its word's path a swipe usually is, as a log (about 10%). */
        const val LENGTH_SLACK = 0.1

        /** Words on one or two neighbouring keys are measured as if this long, so the ratio stays sensible. */
        const val MIN_LENGTH = 0.5

        /** How much a word's commonness counts against its fit: one Zipf step is a factor of ten. */
        const val FREQUENCY_WEIGHT = 0.40

        /** How much the word before counts: see [WordPairs.chance]. */
        const val CONTEXT_WEIGHT = 0.40

        fun dist(a: Point, b: Point) = hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble())

        fun length(points: List<Point>): Double = (1 until points.size).sumOf { dist(points[it - 1], points[it]) }

        fun meanDistance(a: List<Point>, b: List<Point>): Double {
            var sum = 0.0
            for (i in a.indices) sum += dist(a[i], b[i])
            return sum / a.size
        }

        /**
         * The mean distance between [a] and [b] (the same number of points)
         * when each point may be matched up to [band] points ahead or behind
         * its partner, in order (dynamic time warping within a band). With a
         * band of 0 it is [meanDistance].
         */
        fun warpedDistance(a: List<Point>, b: List<Point>, band: Int): Double {
            val n = a.size
            val far = Double.MAX_VALUE / 4
            // Cost and number of matched pairs of the best alignment so far, one row at a time.
            var previousCost = DoubleArray(n + 1) { far }
            var cost = DoubleArray(n + 1) { far }
            var previousSteps = IntArray(n + 1)
            var steps = IntArray(n + 1)
            previousCost[0] = 0.0
            for (i in 1..n) {
                cost.fill(far)
                for (j in maxOf(1, i - band)..minOf(n, i + band)) {
                    var best = previousCost[j - 1]
                    var count = previousSteps[j - 1]
                    if (previousCost[j] < best) {
                        best = previousCost[j]
                        count = previousSteps[j]
                    }
                    if (cost[j - 1] < best) {
                        best = cost[j - 1]
                        count = steps[j - 1]
                    }
                    cost[j] = best + dist(a[i - 1], b[j - 1])
                    steps[j] = count + 1
                }
                previousCost = cost.also { cost = previousCost }
                previousSteps = steps.also { steps = previousSteps }
            }
            return previousCost[n] / previousSteps[n]
        }

        /** [n] points spaced evenly along the polyline [points]. */
        fun resample(points: List<Point>, n: Int): List<Point> {
            val length = length(points)
            if (length == 0.0) return List(n) { points.first() }
            val step = length / (n - 1)
            val out = ArrayList<Point>(n)
            out += points.first()
            var carried = 0.0
            var i = 1
            var from = points.first()
            while (i < points.size && out.size < n) {
                val to = points[i]
                val segment = dist(from, to)
                if (carried + segment >= step && segment > 0) {
                    val t = (step - carried) / segment
                    val p = Point((from.x + t * (to.x - from.x)).toFloat(), (from.y + t * (to.y - from.y)).toFloat())
                    out += p
                    from = p
                    carried = 0.0
                } else {
                    carried += segment
                    from = to
                    i++
                }
            }
            while (out.size < n) out += points.last()
            return out
        }
    }
}

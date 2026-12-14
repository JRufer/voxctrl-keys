package ai.voxctrl.keys.core

import kotlin.math.ln
import kotlin.math.sqrt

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
 * - how near the swipe comes to each of the word's letters: a letter it
 *   misses costs points, but only a letter missed by more than
 *   [PRUNE_RADIUS] rules the word out;
 * - how far the swipe's length is from the path's, so a long swipe that
 *   happens to pass near "the" does not come out as "the" when it meant
 *   "there";
 * - how close the swipe starts and ends to the first and last letters, the
 *   surest points of a swipe;
 * - how common the word is, and how likely it is after the word before it
 *   ([WordPairs]), so "good" wins after "very" and "food" after "the".
 *
 * A finger often lands a little off every key, drawing the right shape in
 * the wrong place. So each word is also matched with the swipe's shift off
 * its keys taken out (the difference of their centres), the shift costing
 * more the larger it is ([SHIFT_SIGMA], [SHIFT_COST]), and the better of the
 * two readings counts. The word's commonness and the word before then decide
 * between shapes that fit about as well. This is the "shape and location"
 * pair of SHARK2 (Kristensson and Zhai, UIST 2004), whose line of work
 * Gboard's gesture typing descends from, scored as one sum of logs of a
 * spatial and a language model as Gboard's decoder does.
 *
 * Distances are measured in key widths, so the same swipe scores the same on
 * a narrow or a wide keyboard.
 *
 * A swipe drawn through a misspelling's letters still comes out as the word
 * it was meant to be: each word may also be matched by the shapes of
 * its common misspellings ([Misspellings], "recieve" for "receive") and of
 * its one-slip variants ([SpellingVariants], "thier" for "their"), each
 * scored a little lower than the word's own spelling, so a swipe that fits
 * a real word as well as a misspelling of another is the real word.
 *
 * Only plausible candidates are scored: the word must start at a key near
 * where the finger went down, end at a key near where it lifted, and none of
 * its letters may lie far from the swipe ([PRUNE_RADIUS]).
 */
class SwipeDecoder(
    private val words: WordList,
    private val pairs: WordPairs? = null,
    /** How much the word before counts; see [CONTEXT_WEIGHT]. */
    private val contextWeight: Double = CONTEXT_WEIGHT,
    /** Common misspellings whose shapes also count for their words; see [LISTED_PENALTY]. */
    private val misspellings: Misspellings? = null,
    /** Whether one-slip misspellings of common words count too ([SpellingVariants]); see [VARIANT_PENALTY]. */
    private val variants: Boolean = true,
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
        if (path.size < 2 || limit < 1) return emptyList()
        val unit = keys.unitDp
        val gesture = resample(path.map { Point(it.x / unit, it.y / unit) }, SAMPLES)
        val gestureLength = length(gesture)
        val gestureCentre = centroid(gesture)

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
        // Nearest first, so the likeliest words are scored early and raise the floor below.
        val starts = centres.filter { dist(start, it.value) <= END_RADIUS }.keys.sortedBy { dist(start, centres.getValue(it)) }
        val ends = centres.filter { dist(end, it.value) <= END_RADIUS }.keys.sortedBy { dist(end, centres.getValue(it)) }

        // The best score of each word, whichever of its spellings it came by.
        val best = HashMap<WordList.Entry, Double>()
        // The first score of each word in the top [limit] so far, best first: its last is a floor
        // that a candidate must be able to reach to matter. A word's first score is never above its
        // best, so the floor is never above the true [limit]th best score, and skipping below it loses nothing.
        val top = DoubleArray(limit) { Double.NEGATIVE_INFINITY }

        /** Scores [entry] as if spelled [letters], less [penalty] for a misspelling. */
        fun consider(letters: String, entry: WordList.Entry, penalty: Double) {
            if (letters.length < 2) return
            if (letters.any { (nearest[it] ?: Double.MAX_VALUE) > PRUNE_RADIUS }) return
            val corners = cornersFor(letters, centres) ?: return
            // Everything about the word but how the swipe lies over its keys.
            val prior = FREQUENCY_WEIGHT * entry.zipf * ln(10.0) + contextWeight * context(previous, entry) - penalty
            // A finger cuts corners, so a swipe runs a little short of its word's path.
            val stretch = ln(gestureLength / maxOf(length(corners), MIN_LENGTH)) + LENGTH_SLACK
            val fixed = prior - LENGTH_WEIGHT * stretch * stretch
            if (fixed <= top.last()) return
            val template by lazy { if (corners.size < 2) List(SAMPLES) { corners.first() } else resample(corners, SAMPLES) }

            /**
             * The fit of the swipe to the word's path moved by ([dx], [dy]) key widths, or null
             * when it cannot beat the floor: where the swipe goes down and lifts, how near it
             * comes to each letter, and how closely the shapes match.
             */
            fun fit(dx: Double, dy: Double, cost: Double): Double? {
                fun moved(p: Point) = Point((p.x + dx).toFloat(), (p.y + dy).toFloat())
                // Where the finger went down and lifted are the surest points of a swipe.
                val endsOff = dist(start, moved(corners.first())) + dist(end, moved(corners.last()))
                val ends = fixed - cost - END_WEIGHT * endsOff
                if (ends <= top.last()) return null
                // How far the swipe missed the letters it should pass through: costs points, but no longer rules the word out.
                var missedSum = 0.0
                for (c in letters) {
                    missedSum += if (dx == 0.0 && dy == 0.0) nearest.getValue(c) else moved(centres.getValue(c)).let { key -> gesture.minOf { dist(it, key) } }
                }
                // Everything but the fit of the shapes, which can only lower it.
                val most = ends - MISS_WEIGHT * missedSum / letters.length
                if (most <= top.last()) return null
                val distance = warpedDistance(gesture, if (dx == 0.0 && dy == 0.0) template else template.map(::moved), BAND)
                if (distance > MAX_MEAN_DISTANCE) return null
                return most - (distance * distance) / (2 * SIGMA * SIGMA)
            }

            // The swipe where it was drawn, and the swipe's shape with any shift off the word's keys
            // taken out: a finger that lands a little off every key still draws the word's shape,
            // shifted. The shift costs more the larger it is, and the better of the two counts.
            val centre = pathCentre(corners)
            val dx = (gestureCentre.x - centre.x).toDouble()
            val dy = (gestureCentre.y - centre.y).toDouble()
            val shiftCost = (dx * dx + dy * dy) / (2 * SHIFT_SIGMA * SHIFT_SIGMA) + SHIFT_COST
            val placed = fit(0.0, 0.0, 0.0)
            // A shift too small to matter is the swipe where it was drawn.
            val moved = if (dx * dx + dy * dy < MIN_SHIFT * MIN_SHIFT) null else fit(dx, dy, shiftCost)
            val score = maxOf(placed ?: Double.NEGATIVE_INFINITY, moved ?: Double.NEGATIVE_INFINITY)
            if (score == Double.NEGATIVE_INFINITY) return
            val before = best[entry]
            if (before == null) {
                best[entry] = score
                var i = top.size - 1
                if (score > top[i]) {
                    while (i > 0 && top[i - 1] < score) {
                        top[i] = top[i - 1]
                        i--
                    }
                    top[i] = score
                }
            } else if (score > before) {
                best[entry] = score
            }
        }

        for (first in starts) for (last in ends) {
            for (entry in words.startingAndEnding(first, last)) {
                consider(entry.letters, entry, 0.0)
                if (variants && entry.zipf >= VARIANT_MIN_ZIPF && entry.letters.length >= VARIANT_MIN_LENGTH) {
                    // One slip changes at most one letter, so a word with two letters far off the swipe has no variant near it.
                    if (entry.letters.count { (nearest[it] ?: Double.MAX_VALUE) > PRUNE_RADIUS } > 1) continue
                    for (variant in SpellingVariants.of(entry.letters)) {
                        // A variant that is a word is that word, never a misspelling of this one.
                        if (words.find(variant) == null) consider(variant, entry, VARIANT_PENALTY)
                    }
                }
            }
            misspellings?.startingAndEnding(first, last)?.forEach { consider(it.letters, it.entry, LISTED_PENALTY) }
        }
        return best.entries.sortedByDescending { it.value }.take(limit).map { Candidate(it.key, it.value) }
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

        /**
         * Words with a letter further than this many key widths from the swipe are not
         * considered at all. Nearer misses only cost points ([MISS_WEIGHT]).
         */
        const val PRUNE_RADIUS = 1.6

        /** How far, in key widths, a whole swipe typically sits off its word's keys. */
        const val SHIFT_SIGMA = 0.45

        /** What reading a swipe as shifted off its word's keys costs at the least, so a swipe that fits where it was drawn keeps it. */
        const val SHIFT_COST = 1.5

        /** Shifts smaller than this many key widths are not tried. */
        const val MIN_SHIFT = 0.15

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

        /** How much less a swipe matching a listed misspelling ([Misspellings]) counts than one matching the word. */
        const val LISTED_PENALTY = 1.5

        /** How much less a swipe matching a generated one-slip variant ([SpellingVariants]) counts than one matching the word. */
        const val VARIANT_PENALTY = 2.0

        /** Only words at least this common (Zipf) get generated variants: rarer words' misspellings would mostly mislead. */
        const val VARIANT_MIN_ZIPF = 3.5f

        /** Only words at least this long get generated variants: a short word's one-slip variants are mostly other words' shapes. */
        const val VARIANT_MIN_LENGTH = 4

        /** How much the word before counts: see [WordPairs.chance]. */
        const val CONTEXT_WEIGHT = 0.40

        fun dist(a: Point, b: Point): Double {
            // Not hypot, which guards against overflow no keyboard needs and is several times slower.
            val dx = (a.x - b.x).toDouble()
            val dy = (a.y - b.y).toDouble()
            return sqrt(dx * dx + dy * dy)
        }

        /** The centre of the line through [corners], each stretch counting by its length, as [centroid] of it resampled. */
        fun pathCentre(corners: List<Point>): Point {
            var x = 0.0
            var y = 0.0
            var total = 0.0
            for (i in 1 until corners.size) {
                val a = corners[i - 1]
                val b = corners[i]
                val l = dist(a, b)
                x += l * (a.x + b.x) / 2
                y += l * (a.y + b.y) / 2
                total += l
            }
            return if (total == 0.0) corners.first() else Point((x / total).toFloat(), (y / total).toFloat())
        }

        fun centroid(points: List<Point>): Point =
            Point(points.sumOf { it.x.toDouble() }.toFloat() / points.size, points.sumOf { it.y.toDouble() }.toFloat() / points.size)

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

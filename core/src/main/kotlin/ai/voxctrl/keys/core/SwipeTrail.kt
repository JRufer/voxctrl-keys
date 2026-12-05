package ai.voxctrl.keys.core

import kotlin.math.abs
import kotlin.math.hypot

/**
 * The swipe trail as it is drawn: a comet that follows the finger, bright and
 * wide at the finger and fading away behind it. Drawing only: the decoder
 * reads the raw touch points, never these.
 *
 * Units are the caller's (the keyboard uses pixels); times are milliseconds
 * on one clock.
 *
 * - **Even spacing.** The finger's points are resampled to one every [step],
 *   however fast or slowly the screen reports them, so jitter smaller than a
 *   step is dropped.
 * - **Smooth angles.** Each point is averaged with two neighbours on each side
 *   (weights 1-2-3-2-1), then a Catmull-Rom spline is run through them with
 *   [SUBDIVISIONS] samples per step, so corners are curves, not kinks.
 * - **Fade.** A point fades out over [fadeMs] after the finger passed it, so
 *   only the last moments of the swipe are drawn. After the finger lifts, the
 *   whole trail fades out over [LIFT_FADE_MS].
 * - **Responsive.** The trail always ends exactly at the finger's latest
 *   point, not at the last smoothed one.
 */
class SwipeTrail(private val step: Float, private val fadeMs: Long = FADE_MS) {
    /** What to draw, from the tail (index 0) to the finger (index `count - 1`). Reused between frames. */
    class Samples {
        var count = 0
            internal set
        var x = FloatArray(64)
            private set
        var y = FloatArray(64)
            private set

        /** 0 at the tail, 1 at the finger, by length along the trail: for width and colour. */
        var position = FloatArray(64)
            private set

        /** 0 (gone) to 1 (fully drawn). */
        var alpha = FloatArray(64)
            private set

        internal fun clear() {
            count = 0
        }

        internal fun add(px: Float, py: Float, a: Float) {
            if (count == x.size) {
                val size = count * 2
                x = x.copyOf(size)
                y = y.copyOf(size)
                position = position.copyOf(size)
                alpha = alpha.copyOf(size)
            }
            x[count] = px
            y[count] = py
            alpha[count] = a
            count++
        }
    }

    private class Point(val x: Float, val y: Float, val time: Long)

    private val points = ArrayList<Point>()
    private var head: Point? = null
    private var liftTime = -1L

    /** True after [lift], while the trail fades out. */
    val lifted: Boolean get() = liftTime >= 0

    // Scratch for render, kept to avoid allocating every frame.
    private val rawX = ArrayList<Float>()
    private val rawY = ArrayList<Float>()
    private val rawT = ArrayList<Long>()
    private val smoothX = ArrayList<Float>()
    private val smoothY = ArrayList<Float>()
    val samples = Samples()

    /** A finger went down: a new trail. */
    fun start(x: Float, y: Float, time: Long) {
        points.clear()
        val point = Point(x, y, time)
        points += point
        head = point
        liftTime = -1
    }

    /** The finger moved to ([x], [y]) at [time]. */
    fun add(x: Float, y: Float, time: Long) {
        if (points.isEmpty()) return start(x, y, time)
        head = Point(x, y, time)
        var last = points.last()
        var gap = hypot(x - last.x, y - last.y)
        while (gap >= step) {
            val t = step / gap
            last = Point(last.x + (x - last.x) * t, last.y + (y - last.y) * t, last.time + ((time - last.time) * t).toLong())
            points += last
            gap = hypot(x - last.x, y - last.y)
        }
    }

    /** The finger lifted at [time]: the trail fades out from here. */
    fun lift(time: Long) {
        if (!lifted) liftTime = time
    }

    fun clear() {
        points.clear()
        head = null
        liftTime = -1
        samples.clear()
    }

    /** True while there is anything to draw at [now]. */
    fun visible(now: Long): Boolean = head != null && (!lifted || now - liftTime < LIFT_FADE_MS)

    /** Fills [samples] for the frame drawn at [now] and returns them. */
    fun render(now: Long): Samples {
        samples.clear()
        val head = head ?: return samples
        if (!visible(now)) return samples

        // Points that have fully faded are dropped, keeping one so the tail fades to nothing smoothly.
        var firstLive = 0
        while (firstLive < points.size - 1 && now - points[firstLive + 1].time >= fadeMs) firstLive++
        if (firstLive > 0) points.subList(0, firstLive).clear()

        rawX.clear(); rawY.clear(); rawT.clear()
        for (p in points) {
            rawX += p.x; rawY += p.y; rawT += p.time
        }
        val last = points.last()
        if (hypot(head.x - last.x, head.y - last.y) > step * 0.05f) {
            rawX += head.x; rawY += head.y; rawT += head.time
        }
        val n = rawX.size
        if (n == 1) {
            samples.add(head.x, head.y, liftFade(now))
            samples.position[0] = 1f
            return samples
        }

        // Average each point with its neighbours; the ends stay put, so the trail ends under the finger.
        smoothX.clear(); smoothY.clear()
        for (i in 0 until n) {
            if (i == 0 || i == n - 1) {
                smoothX += rawX[i]; smoothY += rawY[i]
                continue
            }
            var sx = 0f
            var sy = 0f
            var weight = 0f
            for (k in -2..2) {
                val j = i + k
                if (j < 0 || j >= n) continue
                val w = (3 - abs(k)).toFloat()
                sx += rawX[j] * w
                sy += rawY[j] * w
                weight += w
            }
            smoothX += sx / weight; smoothY += sy / weight
        }

        // A Catmull-Rom spline through the smoothed points.
        val lift = liftFade(now)
        for (i in 0 until n - 1) {
            val i0 = maxOf(i - 1, 0)
            val i3 = minOf(i + 2, n - 1)
            for (s in 0 until SUBDIVISIONS) {
                val t = s.toFloat() / SUBDIVISIONS
                val x = catmullRom(smoothX[i0], smoothX[i], smoothX[i + 1], smoothX[i3], t)
                val y = catmullRom(smoothY[i0], smoothY[i], smoothY[i + 1], smoothY[i3], t)
                val time = rawT[i] + (rawT[i + 1] - rawT[i]) * t
                samples.add(x, y, ageFade(now, time) * lift)
            }
        }
        samples.add(smoothX[n - 1], smoothY[n - 1], lift)

        // Position along the trail, by length.
        var total = 0f
        samples.position[0] = 0f
        for (i in 1 until samples.count) {
            total += hypot(samples.x[i] - samples.x[i - 1], samples.y[i] - samples.y[i - 1])
            samples.position[i] = total
        }
        for (i in 0 until samples.count) samples.position[i] = if (total > 0f) samples.position[i] / total else 1f
        return samples
    }

    /** 1 just after the finger passed, easing to 0 at [fadeMs]. The finger's own point never fades while it is down. */
    private fun ageFade(now: Long, time: Float): Float {
        val a = (1f - (now - time) / fadeMs).coerceIn(0f, 1f)
        return a * a * (3f - 2f * a)
    }

    private fun liftFade(now: Long): Float =
        if (!lifted) 1f else (1f - (now - liftTime).toFloat() / LIFT_FADE_MS).coerceIn(0f, 1f)

    private fun catmullRom(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        val t2 = t * t
        val t3 = t2 * t
        return 0.5f * (2f * p1 + (p2 - p0) * t + (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2 + (3f * p1 - p0 - 3f * p2 + p3) * t3)
    }

    companion object {
        /** How long a point of the trail stays visible after the finger passed it. */
        const val FADE_MS = 280L

        /** How long the trail takes to vanish after the finger lifts. */
        const val LIFT_FADE_MS = 160L

        /** Spline samples between two resampled points. */
        const val SUBDIVISIONS = 4
    }
}

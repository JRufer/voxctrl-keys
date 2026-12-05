package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class SwipeTrailTest {
    @Test
    fun endsExactlyUnderTheFinger() {
        val trail = SwipeTrail(step = 10f)
        trail.start(0f, 0f, 0)
        trail.add(37f, 4f, 10)
        trail.add(83f, 21f, 20)
        val s = trail.render(20)
        assertEquals(83f, s.x[s.count - 1], 0.001f)
        assertEquals(21f, s.y[s.count - 1], 0.001f)
        assertEquals(1f, s.alpha[s.count - 1], 0.001f)
        assertEquals(1f, s.position[s.count - 1], 0.001f)
        assertEquals(0f, s.position[0], 0.001f)
    }

    @Test
    fun positionRisesFromTailToFinger() {
        val trail = SwipeTrail(step = 10f)
        trail.start(0f, 0f, 0)
        for (i in 1..20) trail.add(i * 7f, (i % 3) * 5f, i.toLong())
        val s = trail.render(20)
        for (i in 1 until s.count) assertTrue(s.position[i] >= s.position[i - 1])
    }

    @Test
    fun smoothsOutJitter() {
        // A straight swipe along y = 0, reported every 2 px with up to 3 px of jitter.
        val random = java.util.Random(7)
        val trail = SwipeTrail(step = 8f)
        trail.start(0f, 0f, 0)
        var rawSum = 0f
        val raw = 399
        for (i in 1..raw) {
            val y = random.nextFloat() * 6f - 3f
            if (i in raw / 5 until raw * 4 / 5) rawSum += abs(y)
            trail.add(i * 2f, y, i.toLong())
        }
        val s = trail.render(raw.toLong())
        // Away from the two ends, which stay where the finger really was.
        var drawnSum = 0f
        val middle = s.count / 5 until s.count * 4 / 5
        for (i in middle) drawnSum += abs(s.y[i])
        val rawMean = rawSum / (raw * 3 / 5)
        val drawnMean = drawnSum / (middle.last - middle.first + 1)
        assertTrue("drawn $drawnMean vs raw $rawMean", drawnMean < rawMean * 0.7f)
    }

    @Test
    fun cornersBecomeCurves() {
        // A sharp right angle: no drawn step turns by anything near 90 degrees.
        val trail = SwipeTrail(step = 5f)
        trail.start(0f, 0f, 0)
        for (i in 1..20) trail.add(i * 5f, 0f, i.toLong())
        for (i in 1..20) trail.add(100f, i * 5f, 20L + i)
        val s = trail.render(40)
        var largest = 0.0
        for (i in 2 until s.count - 1) {
            val a = Math.atan2((s.y[i - 1] - s.y[i - 2]).toDouble(), (s.x[i - 1] - s.x[i - 2]).toDouble())
            val b = Math.atan2((s.y[i] - s.y[i - 1]).toDouble(), (s.x[i] - s.x[i - 1]).toDouble())
            var turn = abs(b - a)
            if (turn > Math.PI) turn = 2 * Math.PI - turn
            largest = maxOf(largest, Math.toDegrees(turn))
        }
        assertTrue("largest turn $largest", largest < 30.0)
    }

    @Test
    fun oldPartsFadeAway() {
        val trail = SwipeTrail(step = 10f, fadeMs = 100)
        trail.start(0f, 0f, 0)
        for (i in 1..30) trail.add(i * 10f, 0f, i * 10L)
        val s = trail.render(300)
        // Nothing older than 100 ms is left but the one point the tail fades from.
        assertTrue(s.x[0] >= 190f)
        assertEquals(0f, s.alpha[0], 0.001f)
        for (i in 1 until s.count) assertTrue(s.alpha[i] >= s.alpha[i - 1] - 0.001f)
    }

    @Test
    fun aStillFingerKeepsItsPoint() {
        val trail = SwipeTrail(step = 10f, fadeMs = 100)
        trail.start(0f, 0f, 0)
        trail.add(50f, 0f, 10)
        val s = trail.render(5_000)
        assertEquals(1f, s.alpha[s.count - 1], 0.001f)
        assertTrue(trail.visible(5_000))
    }

    @Test
    fun liftingFadesEverythingOut() {
        val trail = SwipeTrail(step = 10f)
        trail.start(0f, 0f, 0)
        trail.add(80f, 0f, 20)
        trail.lift(20)
        assertTrue(trail.visible(20 + SwipeTrail.LIFT_FADE_MS / 2))
        val half = trail.render(20 + SwipeTrail.LIFT_FADE_MS / 2)
        assertTrue(half.alpha[half.count - 1] in 0.3f..0.7f)
        assertFalse(trail.visible(20 + SwipeTrail.LIFT_FADE_MS))
        assertEquals(0, trail.render(20 + SwipeTrail.LIFT_FADE_MS).count)
    }

    @Test
    fun samplesAreDenseEnoughToDrawAsShortSegments() {
        val trail = SwipeTrail(step = 12f)
        trail.start(0f, 0f, 0)
        for (i in 1..50) trail.add(i * 9f, i * 4f, i.toLong())
        val s = trail.render(50)
        for (i in 1 until s.count) {
            assertTrue(hypot(s.x[i] - s.x[i - 1], s.y[i] - s.y[i - 1]) <= 12f / SwipeTrail.SUBDIVISIONS + 2f)
        }
    }
}

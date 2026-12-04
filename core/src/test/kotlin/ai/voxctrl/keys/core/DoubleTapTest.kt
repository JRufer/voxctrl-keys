package ai.voxctrl.keys.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DoubleTapTest {
    @Test
    fun twoQuickTapsAreADoubleTap() {
        val taps = DoubleTap()
        assertFalse(taps.tap(1_000))
        assertTrue(taps.tap(1_200))
    }

    @Test
    fun twoSlowTapsAreTwoSingles() {
        val taps = DoubleTap()
        assertFalse(taps.tap(1_000))
        assertFalse(taps.tap(1_000 + DoubleTap.WINDOW_MS + 1))
        // The second of those can still begin a double tap of its own.
        assertTrue(taps.tap(1_000 + DoubleTap.WINDOW_MS + 200))
    }

    @Test
    fun aThirdQuickTapStartsOver() {
        val taps = DoubleTap()
        assertFalse(taps.tap(0))
        assertTrue(taps.tap(100))
        assertFalse(taps.tap(200))
        assertTrue(taps.tap(300))
    }

    @Test
    fun aForgottenTapDoesNotCount() {
        val taps = DoubleTap()
        assertFalse(taps.tap(0))
        taps.reset()
        assertFalse(taps.tap(100))
    }

    @Test
    fun aClockThatWentBackwardsIsNotADoubleTap() {
        val taps = DoubleTap()
        assertFalse(taps.tap(5_000))
        assertFalse(taps.tap(4_000))
    }
}

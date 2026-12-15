package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PillPressTest {
    @Test
    fun aQuickPressIsATap() {
        val press = PillPress()
        press.down(1_000, ready = true)
        assertFalse(press.holdDue(1_000 + PillPress.HOLD_MS - 1))
        assertEquals(PillPress.Lift.TAP, press.up())
    }

    @Test
    fun aLongPressBecomesAHoldAndItsLiftSends() {
        val press = PillPress()
        press.down(1_000, ready = true)
        assertTrue(press.holdDue(1_000 + PillPress.HOLD_MS))
        press.held()
        assertFalse(press.holdDue(5_000))
        assertEquals(PillPress.Lift.RELEASE, press.up())
    }

    @Test
    fun aRefusedHoldOnAReadyPillStaysATap() {
        // No agent set up: holding is just a slow tap.
        val press = PillPress()
        press.down(1_000, ready = true)
        assertTrue(press.holdDue(2_000))
        assertFalse(press.retryHold())
        assertEquals(PillPress.Lift.TAP, press.up())
    }

    @Test
    fun aPressBegunWhileGreyIsNeverATap() {
        // "Didn't catch that" on show as the finger went down; it is gone before the lift.
        val press = PillPress()
        press.down(1_000, ready = false)
        assertEquals(PillPress.Lift.NOTHING, press.up())
    }

    @Test
    fun aPressBegunWhileGreyBecomesAHoldWhenThePillIsReady() {
        val press = PillPress()
        press.down(1_000, ready = false)
        assertTrue(press.holdDue(1_000 + PillPress.HOLD_MS))
        // Still grey: the hold is refused and asked for again.
        assertTrue(press.retryHold())
        assertTrue(press.holdDue(1_600))
        press.held()
        assertEquals(PillPress.Lift.RELEASE, press.up())
    }

    @Test
    fun aLiftWithoutADownDoesNothing() {
        val press = PillPress()
        assertEquals(PillPress.Lift.NOTHING, press.up())
        assertFalse(press.holdDue(10_000))
        assertFalse(press.retryHold())
    }

    @Test
    fun aCancelEndsAHoldButNeverTaps() {
        val press = PillPress()
        press.down(1_000, ready = true)
        assertEquals(PillPress.Lift.NOTHING, press.cancel())
        press.down(2_000, ready = true)
        press.held()
        assertEquals(PillPress.Lift.RELEASE, press.cancel())
    }

    @Test
    fun anIgnoredHoldDoesNothingWhenLifted() {
        val press = PillPress()
        press.down(1_000, ready = true)
        assertTrue(press.holdDue(1_400))
        press.ignore()
        assertFalse(press.retryHold())
        assertFalse(press.holdDue(2_000))
        assertEquals(PillPress.Lift.NOTHING, press.up())
        press.down(3_000, ready = false)
        press.ignore()
        assertFalse(press.retryHold())
        assertEquals(PillPress.Lift.NOTHING, press.cancel())
    }

    @Test
    fun eachPressStartsAfresh() {
        val press = PillPress()
        press.down(1_000, ready = false)
        press.up()
        press.down(2_000, ready = true)
        assertEquals(PillPress.Lift.TAP, press.up())
    }
}

package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A hands-free dictation with pauses in it must keep its earlier words on
 * screen: each pause cuts a part, and the next part's live text used to
 * replace them.
 */
class PartsOnScreenTest {
    @Test
    fun beforeAnyCutOnlyTheLiveTextShows() {
        assertEquals("Running late", PartsOnScreen().shown("", "Running late"))
    }

    @Test
    fun aCutPartStaysInFrontOfTheNextOnesLiveText() {
        val parts = PartsOnScreen()
        // "Running late." then a pause: part 0 is cut and goes to be transcribed.
        parts.cut(0, "Running late.")
        // The next part's live text starts from nothing.
        assertEquals("Running late.", parts.shown("", ""))
        assertEquals("Running late. Be there", parts.shown("", "Be there"))
    }

    @Test
    fun aCarriedPartShowsByItsTranscript() {
        val parts = PartsOnScreen()
        parts.cut(0, "Running lake")
        // Part 0's transcript came back and was carried (no "send"): the
        // carried text replaces its live text.
        parts.handled(0)
        assertEquals("Running late. Be there at six", parts.shown("Running late.", "Be there at six"))
    }

    @Test
    fun severalPausesKeepEveryPartInOrder() {
        val parts = PartsOnScreen()
        parts.cut(0, "One.")
        parts.cut(1, "Two.")
        assertEquals("One. Two. Three", parts.shown("", "Three"))
        parts.handled(0)
        assertEquals("One. Two. Three", parts.shown("One.", "Three"))
        parts.cut(2, "Three.")
        parts.handled(1)
        assertEquals("One. Two. Three. Four", parts.shown("One. Two.", "Four"))
    }

    @Test
    fun aDeliveredPartLeavesTheScreen() {
        val parts = PartsOnScreen()
        parts.cut(0, "On my way. Send.")
        parts.cut(1, "Also")
        // Part 0 ended with "send" and was typed: nothing is carried.
        parts.handled(0)
        assertEquals("Also bring milk", parts.shown("", "bring milk"))
    }

    @Test
    fun clearForgetsTheParts() {
        val parts = PartsOnScreen()
        parts.cut(0, "Old words")
        parts.clear()
        assertEquals("New", parts.shown("", "New"))
    }
}

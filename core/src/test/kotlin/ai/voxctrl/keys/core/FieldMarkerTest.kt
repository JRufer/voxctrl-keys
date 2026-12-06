package ai.voxctrl.keys.core

import ai.voxctrl.keys.core.FieldMarker.Marked
import ai.voxctrl.keys.core.FieldMarker.State
import org.junit.Assert.assertEquals
import org.junit.Test

/** The same cases as `markers_are_read_only_at_the_start_of_a_reply` in VoxCtrl's `voxctrl-agent`. */
class FieldMarkerTest {
    @Test
    fun markersAreReadOnlyAtTheStartOfAReply() {
        assertEquals(Marked.Type("Running ten minutes late, sorry!"), FieldMarker.marked("[[type]] Running ten minutes late, sorry!"))
        assertEquals(Marked.Type("Hi Sam"), FieldMarker.marked("  [[TYPE]]\nHi Sam"))
        assertEquals(Marked.Rewrite(last = false), FieldMarker.marked("[[rewrite]]"))
        assertEquals(Marked.Rewrite(last = true), FieldMarker.marked("[[rewrite last]]"))
        assertEquals(Marked.Plain, FieldMarker.marked("Sure, I wrote [[type]] below"))
        assertEquals(Marked.Plain, FieldMarker.marked("It is 8 p.m."))

        assertEquals(State.UNDECIDED, FieldMarker.state(""))
        assertEquals(State.UNDECIDED, FieldMarker.state(" ["))
        assertEquals(State.UNDECIDED, FieldMarker.state("[[ty"))
        assertEquals(State.UNDECIDED, FieldMarker.state("[[rewrite"))
        assertEquals(State.MARKED, FieldMarker.state("[[type]] Hi"))
        assertEquals(State.MARKED, FieldMarker.state("[[rewrite]]"))
        assertEquals(State.PLAIN, FieldMarker.state("It"))
        assertEquals(State.PLAIN, FieldMarker.state("[note]"))
    }
}

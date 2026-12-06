package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FieldTextTest {
    @Test
    fun wrappingQuotesGoButQuotesInsideStay() {
        assertEquals("Short version.", FieldText.typeable("  \"Short version.\"\n"))
        assertEquals("Hi", FieldText.typeable("“Hi”"))
        assertEquals("He said \"hi\" twice", FieldText.typeable("He said \"hi\" twice"))
        assertEquals("\"a\" and \"b\"", FieldText.typeable("\"a\" and \"b\""))
        assertEquals("", FieldText.typeable("  "))
    }

    @Test
    fun theLastCopyOfWhatWasTypedIsReplaced() {
        val field = "Engines: whisper.cpp. Also whisper.cpp"
        assertEquals(field.length - 11 to field.length, FieldText.rangeOf(field, "whisper.cpp"))
        assertEquals(0 to field.length, FieldText.rangeOf(field, null))
        assertNull(FieldText.rangeOf(field, "Moonshine"))
        assertNull(FieldText.rangeOf(field, ""))
    }

    @Test
    fun aRewriteWorksOnWhatWasTypedWhileItIsStillThere() {
        val field = "Dear Sam, the backup ran at 2 a.m."
        assertEquals("the backup ran at 2 a.m.", FieldText.rewriteTarget(field, "the backup ran at 2 a.m.", whole = false))
        assertNull(FieldText.rewriteTarget(field, "the backup ran at 2 a.m.", whole = true))
        assertNull(FieldText.rewriteTarget(field, "something since deleted", whole = false))
        assertNull(FieldText.rewriteTarget(field, null, whole = false))
    }
}

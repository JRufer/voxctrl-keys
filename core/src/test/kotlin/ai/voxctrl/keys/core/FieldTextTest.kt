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
    fun anEditKeepsTheSpaceSelectedAroundTheText() {
        assertEquals(" Short. ", FieldText.inPlaceOf(" a long sentence. ", "\"Short.\"\n"))
        assertEquals("1\n2\n", FieldText.inPlaceOf("one\ntwo\n", "1\n2"))
        assertEquals("other", FieldText.inPlaceOf("word", "other"))
    }

    @Test
    fun theSelectedTextIsFoundOnlyWhenItIsSureWhichItWas() {
        val field = "one two one"
        assertEquals(8 to 11, FieldText.rangeOfSelected(field, "one", 8))
        assertEquals(4 to 7, FieldText.rangeOfSelected(field, "two", 0))
        assertEquals(4 to 7, FieldText.rangeOfSelected(field, "two", null))
        assertNull(FieldText.rangeOfSelected(field, "one", 5))
        assertNull(FieldText.rangeOfSelected(field, "three", 0))
        assertNull(FieldText.rangeOfSelected(field, "one", 99))
        assertNull(FieldText.rangeOfSelected(field, "", 0))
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

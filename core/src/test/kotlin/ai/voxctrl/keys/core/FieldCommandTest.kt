package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The same cases as `field.rs` in VoxCtrl's `voxctrl-commands` crate, which
 * the keyboard runs through JNI ([VoxCommands]).
 */
class FieldCommandTest {
    private fun parse(text: String, hasTyped: Boolean = false, canRewrite: Boolean = true) =
        FieldCommand.parse(text, "Hermes", hasTyped, canRewrite)

    @Test
    fun typeThatTypesTheLastReplyAsItIs() {
        for (said in listOf(
            "Type that.", "type it", "Paste that in.", "Type that out for me, please.", "Okay, type that into the field",
            "Hermes, type your answer", "paste the answer here", "Write that down.", "Put that in the text box",
            "Can you type what you said?", "type Hermes's answer", "Type what Hermes said.", "insert that",
        )) {
            assertEquals(said, FieldCommand.TypeLast, parse(said))
        }
    }

    @Test
    fun typeWithMoreAsksTheAgentForTheText() {
        for (said in listOf(
            "Type a shorter version.", "type just the engine names", "Paste a summary of that in here",
            "Hermes, type it as a bulleted list", "could you type that in Spanish", "to type a shorter version",
            "Put a one-line version in the field",
        )) {
            assertEquals(said, FieldCommand.Type(said.trim()), parse(said))
        }
    }

    @Test
    fun ordinaryMessagesAreNotFieldCommands() {
        for (said in listOf(
            "What time is it?", "How far is Dallas from Huntsville?", "Typescript or JavaScript for this?",
            "Change the thermostat to seventy", "make a reminder for Tuesday", "type",
            "put the kettle on",
        )) {
            assertNull(said, parse(said, hasTyped = true))
        }
    }

    @Test
    fun plainEditsOfTheSelectionAreRecognised() {
        for (said in listOf("Make this shorter.", "Hermes, fix the grammar", "Translate this to Spanish",
            "Make sure this email is polite")) {
            assertTrue(said, FieldCommand.editsSelection(said, "Hermes"))
        }
        for (said in listOf("What does this mean?", "Add this to my shopping list", "Turn this into a reminder", "",
            "Clean up my desk", "Make a summary of this email",
            "Make sure this email is sent today", "Make sure you reply to this email")) {
            assertFalse(said, FieldCommand.editsSelection(said, "Hermes"))
        }
    }

    @Test
    fun rewritesNeedSomethingToRewrite() {
        // Before the agent has typed anything, only a request that names the text counts.
        assertNull(parse("Make it shorter"))
        assertNull(parse("shorten it"))
        assertEquals(FieldCommand.Rewrite("Rewrite my text to sound more formal", whole = true),
            parse("Rewrite my text to sound more formal"))
        assertEquals(FieldCommand.Rewrite("fix the spelling", whole = true), parse("fix the spelling"))

        // After it has, "it" and "that" are what it typed.
        assertEquals(FieldCommand.Rewrite("Make it shorter", whole = false), parse("Make it shorter", hasTyped = true))
        assertEquals(FieldCommand.Rewrite("shorten that", whole = false), parse("shorten that", hasTyped = true))
        assertEquals(FieldCommand.Rewrite("Rephrase", whole = false), parse("Rephrase", hasTyped = true))
        assertEquals(FieldCommand.Rewrite("change Tuesday to Wednesday in it", whole = false),
            parse("change Tuesday to Wednesday in it", hasTyped = true))
        assertEquals(FieldCommand.Rewrite("Rewrite the whole thing as a question", whole = true),
            parse("Rewrite the whole thing as a question", hasTyped = true))
        assertEquals(FieldCommand.Rewrite("Hermes, clean up everything I wrote", whole = true),
            parse("Hermes, clean up everything I wrote", hasTyped = true))
    }

    @Test
    fun withoutAccessToTheFieldNothingIsARewrite() {
        assertNull(parse("Rewrite my text to sound more formal", canRewrite = false))
        assertNull(parse("Make it shorter", hasTyped = true, canRewrite = false))
        assertEquals(FieldCommand.TypeLast, parse("type that", canRewrite = false))
    }

    @Test
    fun afterTheWakePhraseOnlyTypeThatCounts() {
        assertEquals(FieldCommand.TypeLast, FieldCommand.parseAfterWakeWord("Hey Hermes, type that.", "Hermes"))
        assertEquals(FieldCommand.TypeLast, FieldCommand.parseAfterWakeWord("Vox Control, paste Hermes's answer", "Hermes"))
        assertEquals(FieldCommand.TypeLast, FieldCommand.parseAfterWakeWord("Hey Karl, type that", "Carl", listOf("Karl")))
        assertEquals(FieldCommand.TypeLast, FieldCommand.parseAfterWakeWord("Hey Vox, type that", ""))
        assertNull(FieldCommand.parseAfterWakeWord("Hey Vox, type that", "Hermes"))
        assertNull(FieldCommand.parseAfterWakeWord("Hey Hermes, type a shorter version", "Hermes"))
        assertNull(FieldCommand.parseAfterWakeWord("type that", "Hermes"))
        assertNull(FieldCommand.parseAfterWakeWord("Vox Control, notes buy milk", "Hermes"))
        assertEquals(FieldCommand.Write("Lunch is at noon."),
            FieldCommand.parseAfterWakeWord("Hey Hermes, write lunch is at noon.", "Hermes"))
        assertNull(FieldCommand.parseAfterWakeWord("write lunch is at noon", "Hermes"))
    }

    @Test
    fun writeTypesTheRestExactly() {
        assertEquals(FieldCommand.Write("I'll be there at five."), parse("Write I'll be there at five."))
        assertEquals(FieldCommand.Write("See you soon"), parse("write: see you soon"))
        assertEquals(FieldCommand.Write("A poem about cats"), parse("Can you write a poem about cats"))
        assertEquals(FieldCommand.TypeLast, parse("Write that down."))
        assertNull(parse("Write."))
        assertNull(parse("How do I write a cover letter?"))
    }
}

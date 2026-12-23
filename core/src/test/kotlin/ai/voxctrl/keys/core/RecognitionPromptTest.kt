package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognitionPromptTest {
    @Test
    fun withoutAnAgentItIsTheSettingAsTyped() {
        assertNull(RecognitionPrompt.build("", null))
        assertNull(RecognitionPrompt.build("   ", ""))
        assertEquals("Tauri, Svelte", RecognitionPrompt.build(" Tauri, Svelte ", null))
        assertEquals("Tauri, Svelte", RecognitionPrompt.build("Tauri, Svelte", "  "))
    }

    @Test
    fun withAnAgentItNamesTheWakePhrasesAndTheAgent() {
        val prompt = RecognitionPrompt.build("", "Carl")!!
        assertTrue(prompt.contains("Hey Carl"))
        assertTrue(prompt.contains("VoxCtrl"))
        assertTrue(prompt.contains("Vox Control"))
        assertTrue(!prompt.contains("Hey Vox"))
        // An agent with no name of its own is Vox: the sentence VoxCtrl has always sent.
        assertEquals(RecognitionPrompt.WAKE_PHRASES, RecognitionPrompt.build("", "Vox"))
    }

    @Test
    fun theUsersWordsFollowTheWakePhrases() {
        assertEquals(
            "${RecognitionPrompt.WAKE_PHRASES} Vocabulary: Tauri, Svelte.",
            RecognitionPrompt.build("Tauri, , Svelte,\nsvelte.", "Vox"),
        )
    }

    @Test
    fun aLongListCannotPushTheWakePhrasesOut() {
        val long = (1..400).joinToString(", ") { "word$it" }
        val prompt = RecognitionPrompt.build(long, "Carl")!!
        assertTrue(prompt.startsWith(VoxCommands.recognitionOpening("Carl")!!))
        val vocabulary = prompt.substringAfter("Vocabulary: ")
        assertTrue(vocabulary.length <= RecognitionPrompt.VOCABULARY_BUDGET + 1)
        assertTrue(vocabulary.startsWith("word1, word2"))
        assertEquals(vocabulary.split(", ").size, RecognitionPrompt.sentOf(long))
        assertEquals(null, RecognitionPrompt.sentOf("Tauri, Svelte"))
    }
}

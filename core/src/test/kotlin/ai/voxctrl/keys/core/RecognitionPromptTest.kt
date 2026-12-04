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
        val prompt = RecognitionPrompt.build("", "Hermes")!!
        assertTrue(prompt.contains("Hey Vox"))
        assertTrue(prompt.contains("VoxCtrl"))
        assertTrue(prompt.contains("Vox Control"))
        assertTrue(prompt.endsWith("Hey Vox, send this to Hermes."))
    }

    @Test
    fun theUsersWordsFollowTheWakePhrases() {
        assertEquals(
            "${RecognitionPrompt.WAKE_PHRASES} Hey Vox, send this to Hermes. Vocabulary: Tauri, Svelte.",
            RecognitionPrompt.build("Tauri, , Svelte,\nsvelte.", "Hermes"),
        )
    }

    @Test
    fun aLongListCannotPushTheWakePhrasesOut() {
        val long = (1..400).joinToString(", ") { "word$it" }
        val prompt = RecognitionPrompt.build(long, "Hermes")!!
        assertTrue(prompt.startsWith(RecognitionPrompt.WAKE_PHRASES))
        val vocabulary = prompt.substringAfter("Vocabulary: ")
        assertTrue(vocabulary.length <= RecognitionPrompt.VOCABULARY_BUDGET + 1)
        assertTrue(vocabulary.startsWith("word1, word2"))
    }
}

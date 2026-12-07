package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SoundTagsTest {
    @Test
    fun silenceTranscribesToNothing() {
        for (silent in listOf(
            "[BLANK_AUDIO]", " [BLANK_AUDIO] ", "[ Silence ]", "(silence)", "[MUSIC]", "[NOISE]",
            "(music playing)", "*coughs*", "♪♪", "[BLANK_AUDIO] [BLANK_AUDIO]", "[BLANK_AUDIO].",
            "(wind blowing) [inaudible]", "",
        )) {
            assertEquals("for \"$silent\"", "", SoundTags.strip(silent))
        }
    }

    @Test
    fun keepsTheWordsAroundATag() {
        assertEquals("Call home now.", SoundTags.strip("[BLANK_AUDIO] Call home now."))
        assertEquals("Call home now.", SoundTags.strip("Call home [MUSIC] now."))
        assertEquals("Call home.", SoundTags.strip("Call home (coughs)."))
    }

    @Test
    fun keepsBracketsTheUserSaid() {
        assertEquals("Call me (after six).", SoundTags.strip("Call me (after six)."))
        assertEquals("That is *really* good.", SoundTags.strip("That is *really* good."))
        assertEquals("Thank you.", SoundTags.strip("Thank you."))
    }
}

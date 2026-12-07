package ai.voxctrl.keys.core

/**
 * Takes out of a transcript the tags speech engines write for what is not
 * speech, such as whisper.cpp's `[BLANK_AUDIO]` for a silent recording, or
 * `[MUSIC]`, `(silence)` and `*coughs*`. None of them is something the user
 * said, so none is typed: a recording with nothing but silence transcribes to
 * nothing, and the keyboard says it didn't catch anything.
 *
 * Anything in square brackets is a tag: dictation does not produce square
 * brackets. Round brackets and asterisks also hold words people say ("call
 * me (after six)"), so those are tags only when they describe a sound.
 */
object SoundTags {
    private val SQUARE = Regex("""\[[^\[\]]{0,60}]""")
    private val ROUND_OR_STARS = Regex("""\(([^()]{1,60})\)|\*([^*]{1,60})\*""")
    private val MUSIC = Regex("""[♪♫]+""")

    /** Words that make a short bracketed phrase a description of a sound. */
    private val SOUND_WORDS = setOf(
        "silence", "silent", "blank", "audio", "music", "musical", "noise", "noises", "static",
        "inaudible", "unintelligible", "indistinct", "muffled", "mumbling", "mumbles",
        "applause", "clapping", "laughter", "laughing", "laughs", "chuckles", "chuckling",
        "cough", "coughs", "coughing", "sneezes", "sneezing", "sniffs", "sniffing",
        "breathing", "breath", "breathes", "exhales", "inhales", "sigh", "sighs", "sighing",
        "gasps", "groans", "humming", "hums", "whistling", "beep", "beeps", "beeping",
        "speech", "speaking", "foreign", "playing", "background", "crowd", "wind", "blowing",
    )

    /** [transcript] without sound tags, trimmed; empty when nothing said is left. */
    fun strip(transcript: String): String {
        var text = transcript.replace(SQUARE, " ").replace(MUSIC, " ")
        text = ROUND_OR_STARS.replace(text) { match ->
            val inside = match.groupValues[1].ifEmpty { match.groupValues[2] }
            if (isSound(inside)) " " else match.value
        }
        text = text
            .replace(Regex("""[ \t]{2,}"""), " ")
            .replace(Regex(""" +([.,;:!?])"""), "$1")
            .trim()
        return if (text.any { it.isLetterOrDigit() }) text else ""
    }

    private fun isSound(phrase: String): Boolean {
        val words = phrase.lowercase().split(Regex("""[^\p{L}]+""")).filter { it.isNotEmpty() }
        return words.size in 1..4 && words.any { it in SOUND_WORDS }
    }
}

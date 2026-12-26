package ai.voxctrl.keys.core

/**
 * The experimental third on-phone reply voice: Neuphonic's NeuTTS Mini 1
 * (37M parameters, seven of its nine languages here), run by its own
 * library (native/voxneutts). It makes a voice of the user's own on the
 * phone from a few seconds of speech and the words said in it. See
 * docs/on-device.md, "NeuTTS (experimental)".
 *
 * Neuphonic's own repository asks each user for a Hugging Face account and
 * their agreement before a download, which an app can't answer for them. The
 * NeuTTS Open License lets anyone pass the files on with the licence, so
 * they come from this project's copy ([MODEL_REPO], made by
 * scripts/mirror-neutts.sh), and the app shows the licence and asks for
 * agreement itself before the first download ([TERMS]).
 */
object NeuTts {
    const val MODEL_REPO = "JRufer/neutts-mini-1"

    /** The folder, under the models folder; own voices go in its `own/`. */
    const val DIR = "neutts-mini-1"
    const val SAMPLE_RATE = 24_000
    const val LICENSE = "NeuTTS Open License 1.1"

    /** The licence version the user agreed to is saved; a new one here asks again. */
    const val TERMS = "1.1"

    /** Fetched from `main`; the SHA-256, from Neuphonic's SHA256SUMS, holds the copy to their files. */
    data class File(val name: String, override val bytes: Long, override val sha256: String) : ModelFile {
        override val path: String get() = "$DIR/$name"
        override val url: String get() = "https://${LocalModels.HOST}/$MODEL_REPO/resolve/main/$name"
    }

    val BACKBONE = File("neutts-backbone-q8_0.gguf", 54_083_840, "03385d49ed39ff33cb560cb996b4d687c2bd504d9f9cc4bc1e829ee6deb7c119")
    val DECODER = File("neutts-decoder-q8_0.gguf", 24_452_704, "3d08dd4dc9ba827b15aa14dc6e3f84bf5fee78d72f4e70ceb204090025bdc72d")
    val ENCODER = File("neutts-voice-encoder-q8_0.gguf", 49_207_712, "716fae94ff76eabd4dca162e6b07f37f4c8b020478bf67ee84dc0b7f9a7a4f08")

    /** What speaking needs: 79 MB. */
    val MODEL: ModelPack = object : ModelPack {
        override val id = DIR
        override val files: List<ModelFile> = listOf(BACKBONE, DECODER)
    }

    /** What making a voice needs as well: 49 MB, fetched the first time one is made. */
    val ENCODER_PACK: ModelPack = object : ModelPack {
        override val id = "$DIR-encoder"
        override val files: List<ModelFile> = listOf(ENCODER)
    }

    /** Languages built into the library, by code, as the settings name them. */
    val LANGUAGES: Map<String, String> = linkedMapOf(
        "en" to "English",
        "fr" to "French",
        "de" to "German",
        "es" to "Spanish",
        "pt" to "Portuguese",
        "it" to "Italian",
        "ko" to "Korean",
    )

    /** [setting] (`de`, `de-DE`, blank) as one of [LANGUAGES], English when it is none of them. */
    fun language(setting: String?): String =
        setting?.trim()?.lowercase()?.substringBefore('-')?.substringBefore('_')?.takeIf { it in LANGUAGES } ?: "en"

    /** A built-in voice, in the APK (`assets/neutts/voices`); [transcript] is what its recording says. */
    data class Voice(val name: String, val gender: String, val language: String, val transcript: String) {
        val fileName: String get() = "${name.lowercase()}.mtv"
    }

    /** From the runtime's `neutts/voices/voices.json` and VOICES.md, without Chinese and Japanese. */
    val VOICES: List<Voice> = listOf(
        Voice("Amelia", "female", "en", "It is part of the National Underground Railroad Network"),
        Voice("Oscar", "male", "en", "Bitcoin mining can be done with graphics cards"),
        Voice("Camille", "female", "fr", "Il peut être tiré en fil fin, qui peut être tordu"),
        Voice("Chloe", "female", "fr", "Il peut être tiré en fil fin, qui peut être tordu et tressé."),
        Voice("Louis", "male", "fr", "très vivante des penchants spirituels de Muhammad."),
        Voice("Lena", "female", "de", "Partikeln – Neutronen und Protonen."),
        Voice("Jonas", "male", "de", "jeden, vom König bis zum einfachen Bürger."),
        Voice("Felix", "male", "de", "Man darf gespannt sein, was aus der Tastatur werden wird, wenn etwas"),
        Voice("Lucia", "female", "es", "en las aves que todavía las asemejan a los dinosaurios."),
        Voice("Carmen", "female", "es", "Un ejemplo es visitar, tomar fotografías"),
        Voice("Diego", "male", "es", "Sus adeptos se proponen adoptar ciertas formas de vida"),
        Voice("Beatriz", "female", "pt", "pode decidir que criar um bebê não é do interesse deles,"),
        Voice("Rafael", "male", "pt", "quilômetros de espessura no lado visível"),
        Voice("Giulia", "female", "it", "Il termine acaro è usato formalmente dagli entomologi"),
        Voice("Marco", "male", "it", "gli studenti possono accedere alle informazioni in qualsiasi momento."),
        Voice("Minji", "female", "ko", "잠수함은 물밑에서 움직이도록 설계된 배이며,"),
        Voice("Junho", "male", "ko", "이십 세기의 연구에 따르면 숨겨지거나 나타나는 두 가지 유전적"),
    )

    val DEFAULT_VOICE: Voice get() = VOICES.first()

    /** The built-in voice called [name], or the default for a blank or unknown one. */
    fun voice(name: String?): Voice = VOICES.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: DEFAULT_VOICE

    // Own voices are saved as `mine:<id>`, with the ids Pocket TTS uses ([PocketTts.ownVoiceId]).
    fun ownVoicePath(id: String) = "$DIR/own/$id.mtv"
    fun ownInfoPath(id: String) = "$DIR/own/$id.txt"

    /** What has to be kept beside an own voice's file: opening it needs the words and their language. */
    data class OwnInfo(val name: String, val language: String, val transcript: String) {
        /** Three lines: name, language, transcript. */
        fun encode(): String = listOf(name, language, transcript).joinToString("\n") { cleanLine(it) }

        companion object {
            fun decode(text: String): OwnInfo? {
                val lines = text.split("\n")
                if (lines.size < 3 || lines[1] !in LANGUAGES || lines[2].isBlank()) return null
                return OwnInfo(lines[0], lines[1], lines[2])
            }
        }
    }

    /** [text] on one line, spaces tidied: a transcript as the model takes it. */
    fun cleanLine(text: String): String = text.trim().replace(Regex("\\s+"), " ")

    /** A voice sample shorter than this is refused. 5 to 8 seconds sound most like the speaker. */
    const val MIN_SECONDS = 3
    const val MAX_SECONDS = 10

    /**
     * [pcm] at [rate] Hz as a voice sample: when longer than [MAX_SECONDS],
     * cut at the quietest moment between 5 seconds and there, so that no
     * word is cut in half and the transcript fits what is left.
     */
    fun sample(pcm: FloatArray, rate: Int = SAMPLE_RATE): FloatArray {
        val max = MAX_SECONDS * rate
        if (pcm.size <= max) return pcm
        val window = rate / 5
        val step = rate / 50
        var best = max - window
        var quietest = Double.MAX_VALUE
        var at = 5 * rate
        while (at + window <= max) {
            var energy = 0.0
            for (i in at until at + window) energy += pcm[i] * pcm[i].toDouble()
            if (energy <= quietest) { // of equals the last, which keeps more speech
                quietest = energy
                best = at
            }
            at += step
        }
        return pcm.copyOf(best + window / 2)
    }

    fun longEnough(samples: Int): Boolean = samples >= MIN_SECONDS * SAMPLE_RATE

    /**
     * [text] in pieces the model can speak: one call makes at most 30 seconds
     * of audio. Replies arrive a sentence at a time, so this only matters for
     * a very long one, which is split after a comma or at a space.
     */
    fun pieces(text: String, max: Int = MAX_CHARS): List<String> {
        val out = mutableListOf<String>()
        var rest = text.trim()
        while (rest.length > max) {
            val head = rest.substring(0, max)
            val comma = head.lastIndexOfAny(charArrayOf(',', ';', ':'))
            val space = head.lastIndexOf(' ')
            val cut = when {
                comma > max / 2 -> comma + 1
                space > 0 -> space
                Character.isHighSurrogate(head.last()) -> max - 1
                else -> max
            }
            out += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }

    /** About 20 seconds of English; Korean says more per letter, still within 30 seconds at half this. */
    const val MAX_CHARS = 280
    fun maxChars(language: String) = if (language == "ko") MAX_CHARS / 2 else MAX_CHARS

    /** "79 MB". */
    val sizeLabel: String get() = "${(MODEL.totalBytes + 500_000) / 1_000_000} MB"
    val encoderSizeLabel: String get() = "${(ENCODER_PACK.totalBytes + 500_000) / 1_000_000} MB"
}

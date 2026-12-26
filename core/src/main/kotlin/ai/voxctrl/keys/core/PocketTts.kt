package ai.voxctrl.keys.core

/**
 * The second on-phone reply voice: Kyutai's Pocket TTS (100M parameters,
 * English), run by the same `ptts` library as Phonon. Its checkpoint carries
 * the speaker encoder Phonon's lacks, so it makes a voice of the user's own
 * from a 5 to 10 second sample on the phone, with nothing uploaded. See
 * docs/on-device.md, "Your own voice with Pocket TTS".
 *
 * The weights and the catalog voices are Kyutai's, under CC BY 4.0: free to
 * use commercially with credit ([CREDIT], shown in Settings and the docs).
 * Kyutai's terms forbid copying a voice without the speaker's consent, which
 * Settings asks for before any voice is made.
 *
 * Files and pins:
 * - `tokenizer.json` and the catalog voices: Kyutai's own ungated repo,
 *   `kyutai/pocket-tts-without-voice-cloning`.
 * - The weights: Kyutai's `kyutai/pocket-tts` is gated behind a consent
 *   form, which an app can't answer, so they come from the public mirror
 *   `lunahr/pocket-tts-ungated`. Kyutai's ungated file is the same file with
 *   only the encoder zeroed (its `remove_voice_cloning_and_push.py`); CI
 *   compared the two tensor by tensor (2026-12-14): every other tensor is
 *   byte-identical and the mirror's encoder is non-zero. The SHA-256 pin
 *   holds the mirror to that file.
 * - `config.json` is not downloaded: Pocket TTS ships no config in ptts'
 *   format, so [CONFIG_JSON] is written beside the weights before loading.
 */
object PocketTts {
    const val MODEL_REPO = "lunahr/pocket-tts-ungated"
    const val MODEL_REVISION = "d03cd73415a8d46d8eb115c7b524aebb0a729f4a"
    const val KYUTAI_REPO = "kyutai/pocket-tts-without-voice-cloning"
    const val KYUTAI_REVISION = "0fc18535ef60b43603130f82832a2b6dbbe6b04b"

    /** The folder, under the models folder; catalog voices go in its `voices/`, own voices in `own/`. */
    const val DIR = "pocket-tts-en"

    /** What it makes, and the rate a voice sample is handed over at: 24 kHz mono. */
    const val SAMPLE_RATE = 24_000

    /** A voice sample shorter than this is refused; longer ones are cut to [MAX_SECONDS]. */
    const val MIN_SECONDS = 5
    const val MAX_SECONDS = 10

    const val LICENSE = "CC-BY-4.0"
    const val CREDIT = "Pocket TTS by Kyutai (kyutai.org), CC BY 4.0"

    /** A file of the model at its pinned commit. */
    data class File(
        val repo: String,
        val revision: String,
        val name: String,
        override val path: String,
        override val bytes: Long,
        override val sha256: String,
    ) : ModelFile {
        override val url: String get() = "https://${LocalModels.HOST}/$repo/resolve/$revision/$name"
    }

    /** The weights and tokenizer: 236 MB. */
    val MODEL: ModelPack = object : ModelPack {
        override val id = "pocket-tts-en"
        override val files: List<ModelFile> = listOf(
            File(KYUTAI_REPO, KYUTAI_REVISION, "tokenizer.json", "$DIR/tokenizer.json", 245_020, "f498428e1eafee50492f7be13dc9bfafcfc12e508cd0eb1b01c92ecd5d8c6687"),
            File(MODEL_REPO, MODEL_REVISION, "tts_b6369a24.safetensors", "$DIR/model.safetensors", 235_738_732, "a4246e239af0f35a1c495b6d180961a6f10b379dc24dd537f64c695c08e4e216"),
        )
    }

    /**
     * ptts' config for this checkpoint: the original Pocket TTS shape (ptts'
     * own test fixture), with samples of [MIN_SECONDS] to [MAX_SECONDS].
     */
    val CONFIG_JSON: String = """
        {
          "flow_lm": {"d_model": 1024, "num_heads": 16, "num_layers": 6, "dim_feedforward": 4096, "max_period": 10000.0,
                      "n_bins": 4000, "lut_dim": 1024, "flow_dim": 512, "flow_depth": 6, "ldim": 32},
          "mimi": {"channels": 1, "sample_rate": 24000, "frame_rate": 12.5, "dimension": 512, "quantizer_dimension": 32,
                   "quantizer_output_dimension": 512, "n_filters": 64, "n_residual_layers": 1, "ratios": [6, 5, 4],
                   "kernel_size": 7, "last_kernel_size": 3, "residual_kernel_size": 3, "dilation_base": 2, "compress": 2,
                   "transformer_d_model": 512, "transformer_num_heads": 8, "transformer_num_layers": 2,
                   "transformer_layer_scale": 0.01, "transformer_context": 250, "transformer_max_period": 10000.0,
                   "transformer_dim_feedforward": 2048, "downsample_channel_wise": false},
          "lsd_decode_steps": 1,
          "eos_threshold": -4.0,
          "model_id": null,
          "audio_prompt_min_duration": $MIN_SECONDS.0,
          "audio_prompt_max_duration": $MAX_SECONDS.0,
          "cfg_null_audio_empty": false,
          "speaker_mimi": null,
          "conditioners": [],
          "fuser": null,
          "voices": []
        }
    """.trimIndent()

    /** One catalog voice: [name] is what the settings show and save. */
    data class Voice(val name: String, val gender: String, val file: File) : ModelPack {
        override val id: String get() = "pocket-voice-${name.lowercase()}"
        override val files: List<ModelFile> get() = listOf(file)
    }

    private fun voice(name: String, gender: String, bytes: Long, sha256: String): Voice {
        val stem = name.lowercase()
        return Voice(name, gender, File(KYUTAI_REPO, KYUTAI_REVISION, "embeddings/$stem.safetensors", "$DIR/voices/$stem.safetensors", bytes, sha256))
    }

    /** Kyutai's English voices, the same list as its model card. */
    val VOICES: List<Voice> = listOf(
        voice("Alba", "female", 512_088, "ad234695323e4030336b6afc8a050c97e3110603e11ecd8226d9562488300a50"),
        voice("Azelma", "female", 659_544, "ef33fad34437cb187d2702f0a946d8ba7a01efdb8efbc8088c770d49c181ba73"),
        voice("Cosette", "female", 512_088, "ca8926c4f234afa9d722173967e7bebdc6269538ca5910d65f41c3c1317717d3"),
        voice("Eponine", "female", 573_528, "bb31940f62da665391de139da2e57d740757df26b73d7ec24152c78a3b8ac0c5"),
        voice("Fantine", "female", 540_760, "b6918a2ece002d2d9037ff53c4ea38730175e8798786658b0958443edf49d355"),
        voice("Javert", "male", 512_088, "2e857904ee76657e083b0e92664d21bd133e37df320af6eb04f752e679422d91"),
        voice("Jean", "male", 512_088, "329530f87ce503061acefca8669300963420ff97e43647a326aa46bd987b983c"),
        voice("Marius", "male", 512_088, "33f75e45fac0005630671f4b1bb632d51b6a083b18417de94855bbd7596a0630"),
    )

    /** Spoken in when nothing else is picked: Pocket TTS has no voice of its own. */
    val DEFAULT_VOICE: Voice get() = VOICES.first()

    fun voice(name: String?): Voice? = VOICES.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) }

    /** A voice made on this phone is saved as `mine:<id>`. */
    const val OWN_PREFIX = "mine:"

    fun ownSetting(id: String) = OWN_PREFIX + id

    /** The id of an own-voice [setting], if it is one with a usable id. */
    fun ownVoiceId(setting: String?): String? {
        val trimmed = setting?.trim() ?: return null
        if (!trimmed.startsWith(OWN_PREFIX)) return null
        return trimmed.removePrefix(OWN_PREFIX).takeIf(::isId)
    }

    /** Own-voice ids are made by [newId]: 1 to 64 ASCII letters, digits, `-` or `_`, safe as a file name. */
    fun isId(id: String): Boolean =
        id.isNotEmpty() && id.length <= 64 && id.all { (it.isLetterOrDigit() && it.code < 128) || it == '-' || it == '_' }

    /** A fresh id for a voice made now, from the clock: `v<millis>`. */
    fun newId(nowMillis: Long): String = "v$nowMillis"

    /** Where an own voice's sample (24 kHz WAV) and its name are kept, relative to the models folder. */
    fun ownSamplePath(id: String) = "$DIR/own/$id.wav"
    fun ownNamePath(id: String) = "$DIR/own/$id.name"

    /** What a saved voice setting means. */
    sealed interface Choice {
        data class Catalog(val voice: Voice) : Choice
        data class Own(val id: String) : Choice
    }

    /** Blank or unknown settings speak in [DEFAULT_VOICE]. */
    fun choice(setting: String?): Choice =
        ownVoiceId(setting)?.let { Choice.Own(it) } ?: Choice.Catalog(voice(setting) ?: DEFAULT_VOICE)

    /**
     * Whether this phone may make voices of the user's own with Pocket TTS.
     * The single place to change if it becomes a paid feature: today anyone
     * may, signed in or not, since nothing leaves the phone.
     */
    @Suppress("UNUSED_PARAMETER")
    fun cloningAllowed(signedIn: Boolean, subscriber: Boolean): Boolean = true

    /** Whether [samples] at [SAMPLE_RATE] are long enough to make a voice from. */
    fun longEnough(samples: Int): Boolean = samples >= MIN_SECONDS * SAMPLE_RATE

    /** "236 MB": what the download costs, in the units a phone's storage settings use. */
    val sizeLabel: String get() = "${(MODEL.totalBytes + 500_000) / 1_000_000} MB"

    /** Two threads, as Phonon ([Phonon.threads]). */
    fun threads(cores: Int): Int = Phonon.threads(cores)
}

/** Which model speaks replies on the phone. */
enum class PhoneEngine(val setting: String) {
    /** Gradium's Phonon: small and quick, catalog voices and account voices made by Gradium. */
    PHONON("phonon"),

    /** Kyutai's Pocket TTS: larger, and makes voices of the user's own on the phone. */
    POCKET("pocket"),

    /** Neuphonic's NeuTTS Mini 1, experimental: seven languages, and voices of the user's own from a sample and its words. */
    NEUTTS("neutts"),
    ;

    companion object {
        /** Unknown or blank settings mean Phonon, the default. */
        fun of(setting: String?): PhoneEngine = entries.firstOrNull { it.setting == setting?.trim() } ?: PHONON
    }
}

package ai.voxctrl.keys.core

/**
 * The on-phone reply voice: Gradium's Phonon 31m English text-to-speech
 * model and its catalog voices, the same files at the same commits as the
 * VoxCtrl desktop app (crates/voxctrl-tts/src/phonon.rs). See
 * docs/on-device.md, "Reply voice on this phone".
 *
 * The model and every voice are released by Gradium under the Apache 2.0
 * license. Gradium's other Phonon models (other languages) are for
 * non-commercial use only and are not offered.
 *
 * Every file is pinned by commit, size and SHA-256. The checksums were read
 * from the downloaded files by the VoxCtrl repository's Phonon check
 * workflow (2026-12-11).
 */
object Phonon {
    const val MODEL_REPO = "gradium/phonon-31m-en"

    /** The commit `ptts` 0.8.5 pins as its default model. */
    const val MODEL_REVISION = "92741c5b07d085ff840e26fea8ce43110b87852f"
    const val VOICE_REPO = "gradium/phonon-voices"

    /** The catalog commit `ptts` 0.8.5 pins. */
    const val VOICE_REVISION = "a0637bef1714e5a42545a52932fedd71ed9ed522"

    /** The folder, under the models folder, the model's files are saved in; voices go in its `voices/`. */
    const val DIR = "phonon-31m-en"

    /** What it makes: 24 kHz mono, as 32-bit floats. */
    const val SAMPLE_RATE = 24_000

    /** The model's own voice (`default-voice.safetensors`), used when no other is picked. */
    const val DEFAULT_VOICE = "default"

    const val LICENSE = "Apache-2.0"

    /** A file of the model or catalog at its pinned commit. */
    data class File(
        val repo: String,
        val revision: String,
        /** The path in the repository. */
        val name: String,
        override val path: String,
        override val bytes: Long,
        override val sha256: String,
    ) : ModelFile {
        override val url: String get() = "https://${LocalModels.HOST}/$repo/resolve/$revision/$name"
    }

    enum class Accent { US, UK }

    /** One catalog voice: [name] is what the settings show and save. */
    data class Voice(val name: String, override val id: String, val accent: Accent, val gender: String, val file: File) : ModelPack {
        override val files: List<ModelFile> get() = listOf(file)
    }

    private fun file(name: String, bytes: Long, sha256: String) =
        File(MODEL_REPO, MODEL_REVISION, name, "$DIR/$name", bytes, sha256)

    private fun voice(name: String, id: String, accent: Accent, gender: String, sha256: String) =
        Voice(name, id, accent, gender, File(VOICE_REPO, VOICE_REVISION, "voices/$id.safetensors", "$DIR/voices/$id.safetensors", VOICE_BYTES, sha256))

    private const val VOICE_BYTES = 256_136L

    /** The model, with its own voice: 65 MB. */
    val MODEL: ModelPack = object : ModelPack {
        override val id = "phonon-31m-en"
        override val files: List<ModelFile> = listOf(
        file("config.json", 4_634, "b5d0f88353638370d94035b7d73d7d6577c0554d78f8d7ecfd40490aae39ae85"),
        file("tokenizer.json", 277_967, "691a00068fa7b989f2f3e5ae5daa2d1a5bb319f2d5360deafcfb19a8bb6e7936"),
        file("model.q8.gguf", 64_512_352, "a7d9aad2cd6dc66473f24a08bc6d2939030ef4d751ef82349361fbef3272dbae"),
        file("default-voice.safetensors", 256_136, "dc537478eaadc1a5257fcda2e3501ab81e14c111a5d95a5838f350db2afd0f1a"),
        )
    }

    /**
     * The catalog's English voices that are people's voices (the catalog also
     * has characters), in the order of its `voices.jsonl`: the same list
     * VoxCtrl desktop offers.
     */
    val VOICES: List<Voice> = listOf(
        voice("Zoey", "NbpkqMVS3CJeq2j8", Accent.US, "female", "97c7f8c253413574406ab80dd23f49c3ebb2517163b00a9bf86b9c4cf43e7e23"),
        voice("Juniper", "NIWIOv5vTi5eRMj8", Accent.US, "female", "444378eb06b7c492b86e8fc7d13e4db1a3c0cf3e68891a960bf6f0a41a13ef35"),
        voice("Everly", "vjFyp2BcCyTlUmYb", Accent.US, "female", "958ea94da14f46dd48c7f64adac11ed2ad2aa45f7ccd165dfebab5272664402e"),
        voice("Harper", "4SZHfMpw-p46Ywgs", Accent.US, "female", "6b3da6e2d796a20c51af892c482bd6509fb88267a221aff83c870843dee2a123"),
        voice("Hadley", "bXwrkHhURL1VFJdG", Accent.US, "female", "a879938aa9a2df0a8220bdadef88137929f71e887bd91e7db205bd5fa11661d2"),
        voice("Delia", "nGzMHMPAWGaJFHOo", Accent.US, "female", "a0c3dcb91b2247eca56536be9ae8e8becc1c807b1136c5fe101552d6a155b24a"),
        voice("Easton", "LMDIYE0Oa377Qh6Z", Accent.US, "male", "45c582673cb20edb04ddcca2b5a8865ddfb0a82599efadb269021e87d20fbdd4"),
        voice("Micah", "40QrMVgAxFiUnP9f", Accent.US, "male", "0de1098d1051686a138d068e83ff09deb5053328bc74ec9541a1fdb90bfc24da"),
        voice("Trevor", "0zLApsZfVLLNaEGl", Accent.US, "male", "dc1341c8937af5534e6bbcc5c0fc5e7c10312229b59061228074f93683fe2261"),
        voice("Russell", "_6Aslh2DxfmnRLmP", Accent.US, "male", "beae9e4030efce0a935fcb0f807dc0784d598bcaa87ad4aacb047436b1eaa411"),
        voice("Preston", "qIxlZ7Ei8KvWlyQH", Accent.US, "male", "6e04b84d3ae8751b22bca0a4f63936f9cb648f4f2182b2d0788071ea1c0b68a1"),
        voice("Miles", "d9XCyhjo4JhkHF1d", Accent.US, "male", "eab20e4f159b48cfbc01b1885804e24f681f80e7a64f909182763a4e3361bee8"),
        voice("Maeve", "6PWnV0Nq4wu7RVBT", Accent.UK, "female", "56494ee67d533ad227ff0dfd0b1c13ff5aa91f1ad6e596e66c2986ba3005e844"),
        voice("Freya", "GgfEkEJtxZR7gnpy", Accent.UK, "female", "eb3cd47418349e618408c16bea7153988b3ad04b41a6033039dd474a9a4dcd23"),
        voice("Pippa", "uem82D50GRv2Dwma", Accent.UK, "female", "d41a8f01d6e33450f1ce062d332914da10beee99e585dab531750706f187c48a"),
        voice("Elodie-Rose", "y9bQqIDnyxwqK01t", Accent.UK, "female", "21eade9d83b2e66b9364e1b6cd999a3a6704c000a71f27f34e05ace5cdfd58bb"),
        voice("Imogen", "gDT1nz7Ie36ZhL-C", Accent.UK, "female", "1980ab3c35fa98a25b5f3b5e643fd852e14ca8a12a4a26b06aaf1abf2a8c68b1"),
        voice("Lottie", "m9MxpY6IUGXtWp76", Accent.UK, "female", "a906ebf17e43fded12b3d6bd077abb2df33bc86eff51c1beeb82e5d416527db3"),
        voice("Alfie", "X6NceqF285Gr04gb", Accent.UK, "male", "4de75497fff3030168e8aa6dca23ffeb332b1bc8c25d0bf3507ceadac953ae9c"),
        voice("Hugh", "YyKcxPG7iIgS3jsK", Accent.UK, "male", "3169d74b47a54d1eb15e4c243f56393abe9fe90c7e1c308ecf96ee67618b152a"),
        voice("Edwin", "zUCxzrOrugTSis03", Accent.UK, "male", "ff1d0735b8b45710462b1d1f846da040f970c6eb62c7c2f36dbfb8e5bde74f1e"),
        voice("Spencer", "JOW0vchyswkQUMDS", Accent.UK, "male", "cc9ac1107b0ffce282374a19beb7bfa95847724e6b7afbac991b4ae4277d5e6d"),
        voice("Toby", "dME3IWyZBvmh1n1q", Accent.UK, "male", "09ab315c7f4b72b4d71e66cb756184cedfb1f14d222d096e115bf95bfe7b29dc"),
        voice("Teddy", "Zn7g6NxLqXlJb7Qi", Accent.UK, "male", "baea0ea9506f3237a5ebfc61afb7c72dbd189c5603b199ef42fbb00dbda379e0"),
    )

    /** The catalog voice called [name] (any case), or null. */
    fun voice(name: String?): Voice? = VOICES.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) }

    /** A voice of the account's own ([AccountVoices]) is saved as `custom:<id>`. */
    const val OWN_PREFIX = "custom:"

    /** The id of an own-voice [setting], if it is one with a usable id. */
    fun ownVoiceId(setting: String?): String? {
        val trimmed = setting?.trim() ?: return null
        if (!trimmed.startsWith(OWN_PREFIX)) return null
        val id = trimmed.removePrefix(OWN_PREFIX)
        return id.takeIf { it.isNotEmpty() && it.length <= 64 && it.all { c -> c.isLetterOrDigit() && c.code < 128 || c == '-' || c == '_' } }
    }

    /** Where an own voice's file is kept, relative to the models folder. */
    fun ownVoicePath(id: String): String = "$DIR/voices/custom/$id.safetensors"

    /** What a saved voice setting means. */
    sealed interface Choice {
        /** The model's own voice. */
        object Default : Choice

        data class Catalog(val voice: Voice) : Choice

        /** One of the account's own voices, by id. */
        data class Own(val id: String) : Choice
    }

    /**
     * The voice to speak in for the saved [setting]: blank, "default", or a
     * name this version does not know is the model's own.
     */
    fun choice(setting: String?): Choice =
        ownVoiceId(setting)?.let { Choice.Own(it) } ?: voice(setting)?.let { Choice.Catalog(it) } ?: Choice.Default

    /** The catalog voice for the saved [setting], or null for any other. */
    fun chosen(setting: String?): Voice? = (choice(setting) as? Choice.Catalog)?.voice

    /**
     * Whether replies are spoken on the phone: always when signed in to a
     * VoxCtrl account (no reply audio crosses the network), otherwise when the
     * user turned it on; and only on a phone that can run the model. Until
     * the model is downloaded the VoxCtrl server speaks ([modelReady]).
     */
    fun speaksOnPhone(signedIn: Boolean, switchedOn: Boolean, supported: Boolean, modelReady: Boolean): Boolean =
        supported && modelReady && (signedIn || switchedOn)

    /** "65 MB": what the model download costs, in the units a phone's storage settings use. */
    val sizeLabel: String get() = "${(MODEL.totalBytes + 500_000) / 1_000_000} MB"

    /**
     * Threads to run on: two measured quicker than four on a four-core
     * machine (8.5x and 5.5x real time) and leave the rest of the CPU to
     * the keyboard; one on a phone with fewer than four cores.
     */
    fun threads(cores: Int): Int = if (cores >= 4) 2 else 1
}

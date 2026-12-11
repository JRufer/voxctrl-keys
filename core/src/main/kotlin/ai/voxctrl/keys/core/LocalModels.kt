package ai.voxctrl.keys.core

/**
 * A speech model that runs on the phone, through transcribe.cpp (the same
 * library, at the same version, as the VoxCtrl desktop app's Cohere engine).
 *
 * Every model is a single GGUF file, published by transcribe.cpp's authors
 * under `handy-computer` on Hugging Face and fetched only when the user asks
 * for it (see [ModelDownload]).
 */
data class LocalModel(
    /** Stable id, saved in the settings. */
    override val id: String,
    val name: String,
    /** The Hugging Face repository the file is in. */
    val repo: String,
    val file: String,
    /** The file's exact size, from transcribe.cpp's catalog; a download of any other size is refused. */
    override val bytes: Long,
    /** Parameters, in millions, for the settings page. */
    val millionParams: Int,
    /** The languages it was trained on; a language setting outside these is sent as "detect". */
    val languages: List<String>,
    val license: String,
    /** Word error rate its publisher measured on LibriSpeech test-clean, in percent, for this quantisation. */
    val publishedWer: Double,
    /**
     * The file's SHA-256: a download is accepted only if it matches. Read
     * from Hugging Face's `X-Linked-Etag` when the files were first fetched
     * (LocalModelRun on the CI emulator, 2026-12-11) and checked against the
     * downloaded bytes. Null would fall back to the checksum Hugging Face
     * states at download time.
     */
    override val sha256: String? = null,
) : ModelFile, ModelPack {
    override val url: String get() = "https://${LocalModels.HOST}/$repo/resolve/main/$file"
    override val path: String get() = file
    override val files: List<ModelFile> get() = listOf(this)

    /** "199 MB": what the download costs, in the units a phone's storage settings use. */
    val sizeLabel: String get() = "${(bytes + 500_000) / 1_000_000} MB"

    /**
     * The language to pass to the model: a code it knows as given, otherwise
     * null (detect it; for an English-only model, English). "en-US", "PT_br"
     * and "auto" are read as the VoxCtrl desktop app's Cohere sidecar reads
     * them (`language_option` in crates/voxctrl-cohere-sidecar).
     */
    fun languageFor(setting: String?): String? {
        if (languages.size == 1) return null
        val code = setting?.trim()?.lowercase()?.split('-', '_')?.firstOrNull().orEmpty()
        return code.takeIf { it in languages }
    }
}

object LocalModels {
    /** Where models come from. The only host a download starts at; see [ModelDownload.allowedHost]. */
    const val HOST = "huggingface.co"

    /**
     * Moonshine Streaming small: the smallest and quickest. English only.
     * Q8_0, the only quantisation published below F16; within 0.01 points of F32.
     */
    val MOONSHINE_SMALL = LocalModel(
        id = "moonshine-streaming-small",
        name = "Moonshine Streaming small",
        repo = "handy-computer/moonshine-streaming-small-gguf",
        file = "moonshine-streaming-small-Q8_0.gguf",
        bytes = 198_506_848,
        millionParams = 140,
        languages = listOf("en"),
        license = "MIT",
        publishedWer = 2.54,
        sha256 = "d03670f69629b649085d0f44a63d97668b4119117cc9611a4e4ad94341713dfc",
    )

    /** Moonshine Streaming medium: more accurate, about twice the work. English only. Q8_0. */
    val MOONSHINE_MEDIUM = LocalModel(
        id = "moonshine-streaming-medium",
        name = "Moonshine Streaming medium",
        repo = "handy-computer/moonshine-streaming-medium-gguf",
        file = "moonshine-streaming-medium-Q8_0.gguf",
        bytes = 295_793_568,
        millionParams = 266,
        languages = listOf("en"),
        license = "MIT",
        publishedWer = 2.16,
        sha256 = "f7c9564249b508f6012927ec4f9e536087da53a7047f858ca9975bea5f75299e",
    )

    /**
     * Cohere Transcribe 2 Nano: the most accurate of the three, 14 languages,
     * and the largest. Q5_K_M, the desktop app's default for Nano
     * (crates/voxctrl-inference/src/cohere.rs): its publisher measured every
     * quantisation within 0.03 points of BF16.
     */
    val COHERE_NANO = LocalModel(
        id = "cohere-transcribe-2.0-nano",
        name = "Cohere Transcribe 2 Nano",
        repo = "handy-computer/cohere-transcribe-2.0-nano-gguf",
        file = "cohere-transcribe-2.0-nano-Q5_K_M.gguf",
        bytes = 385_788_960,
        millionParams = 456,
        // The desktop app's list, crates/voxctrl-cohere-sidecar/src/main.rs.
        languages = listOf("ar", "de", "el", "en", "es", "fr", "it", "ja", "ko", "nl", "pl", "pt", "vi", "zh"),
        license = "Apache-2.0",
        publishedWer = 1.59,
        sha256 = "b4777c482d026ef4f9b9df26692e41abf0a214cf4324ebbee86756e97c16286f",
    )

    /** In the order the settings list them: smallest first. */
    val ALL = listOf(MOONSHINE_SMALL, MOONSHINE_MEDIUM, COHERE_NANO)

    fun find(id: String?): LocalModel? = ALL.firstOrNull { it.id == id }
}

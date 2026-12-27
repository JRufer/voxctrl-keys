package ai.voxctrl.keys.core

import java.security.MessageDigest

/** One speech engine the server offers (`engines` in `GET /v1/audio/speech`). */
data class SpeechEngine(
    val id: String,
    val name: String,
    /** The engine's own voices that are ready on the server. */
    val voices: List<String>,
    val defaultVoice: String?,
    /** The engine can speak in an uploaded voice (`custom:<name>`). */
    val customVoices: Boolean,
)

/** What a server says about text-to-speech. */
data class SpeechOffer(
    val available: Boolean,
    val engines: List<SpeechEngine>,
    /** The server keeps uploaded voices (`custom_voices`). */
    val customVoices: Boolean,
)

/** A voice this keyboard uploaded (`GET /v1/voices`). */
data class UploadedVoice(val name: String, val fingerprint: String)

/** The voice agent replies are spoken in (`GET /v1/agent/voice`); both null means the server's default. */
data class AgentVoiceSetting(val engine: String?, val voice: String?) {
    val isDefault: Boolean get() = engine == null && voice == null
}

/**
 * The reply voice picker in the settings: which voices can be picked, and
 * what picking one sends. Agent replies are spoken by the VoxCtrl server in
 * the voice set with `PUT /v1/agent/voice`; with a per-user key (a hosted
 * subscriber's) that voice is the key's own, so it reaches every device the
 * account uses. Needs VoxCtrl server 1.0.16 for a per-user key; with the
 * server's own key, any server from 1.0.2. See docs/protocol.md, "Reply voice".
 */
object ReplyVoice {
    /** What `custom:` voices are named with, as the server's `/v1/voices/{name}` takes them. */
    const val CUSTOM_PREFIX = "custom:"

    /** The name a voice recorded on the phone gets unless the user types another. */
    const val DEFAULT_NAME = "My voice"

    /** How long the keyboard records a voice for, in seconds; the server takes up to 30. */
    const val RECORD_SECONDS = 20

    /** Largest WAV file the keyboard sends as a voice, in bytes (30 s of 48 kHz stereo is 5.8 MB). */
    const val MAX_FILE_BYTES = 8 * 1024 * 1024

    /**
     * Largest file a voice is made from on the phone itself, in bytes: it is
     * not sent anywhere, and only its first seconds are used, so a WAV of a
     * few minutes is fine.
     */
    const val MAX_FILE_BYTES_HERE = 32 * 1024 * 1024

    /** One entry of the picker. [engine] and [voice] both null is the server's default voice. */
    data class Choice(val engine: String?, val voice: String?, val label: String, val uploaded: Boolean = false) {
        val setting: AgentVoiceSetting get() = AgentVoiceSetting(engine, voice)
    }

    /**
     * Everything that can be picked: the server's default first, then each
     * uploaded voice with the engine that will speak it, then each engine's
     * own voices. An uploaded voice is offered with every engine that can
     * clone; the first such engine comes first.
     */
    fun choices(offer: SpeechOffer, uploaded: List<UploadedVoice>, defaultLabel: String): List<Choice> {
        val out = mutableListOf(Choice(null, null, defaultLabel))
        for (engine in offer.engines.filter { it.customVoices }) {
            for (voice in uploaded) {
                out.add(Choice(engine.id, CUSTOM_PREFIX + voice.name, "${voice.name} (${engine.name})", uploaded = true))
            }
        }
        for (engine in offer.engines) {
            for (voice in engine.voices) out.add(Choice(engine.id, voice, "${engine.name}: $voice"))
        }
        return out
    }

    /** The index in [choices] of what is set now, or -1 when it is not among them (a voice since removed). */
    fun indexOf(choices: List<Choice>, current: AgentVoiceSetting?): Int {
        val now = current ?: return 0
        if (now.isDefault) return 0
        choices.indexOfFirst { it.engine == now.engine && it.voice == now.voice }.let { if (it >= 0) return it }
        // Set without an engine (the server's default engine speaks it).
        return choices.indexOfFirst { now.engine == null && it.voice == now.voice }
    }

    /**
     * The engine to speak a newly uploaded voice with: the engine set now if
     * it can clone, else the first that can. Null when none can, and an
     * uploaded voice would not be heard.
     */
    fun engineFor(offer: SpeechOffer, current: AgentVoiceSetting?): String? {
        val cloning = offer.engines.filter { it.customVoices }
        return cloning.firstOrNull { it.id == current?.engine }?.id ?: cloning.firstOrNull()?.id
    }

    /**
     * A voice name the server takes (1 to 64 letters, digits, spaces, `-` or
     * `_`), made from what was typed; null when nothing usable is left.
     */
    fun cleanName(typed: String): String? {
        val kept = typed.filter { (it.isLetterOrDigit() && it.code < 128) || it == ' ' || it == '-' || it == '_' }
        val name = kept.trim().replace(Regex(" {2,}"), " ").take(64).trim()
        return name.ifEmpty { null }
    }

    /** What the server keeps to recognise this version of a voice: the first 16 hex digits of its SHA-256. */
    fun fingerprint(wav: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(wav).take(8).joinToString("") { "%02x".format(it) }

    /** True when [bytes] start like a WAV file, which is all the server accepts as a voice. */
    fun isWav(bytes: ByteArray): Boolean =
        bytes.size >= 44 &&
            String(bytes, 0, 4, Charsets.ISO_8859_1) == "RIFF" &&
            String(bytes, 8, 4, Charsets.ISO_8859_1) == "WAVE"
}

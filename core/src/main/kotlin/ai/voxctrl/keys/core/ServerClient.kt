package ai.voxctrl.keys.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.X509TrustManager

/** Where the server is and how to prove who we are to it. */
data class ServerConfig(
    /** The `/v1` address, already tidied by [Endpoint.normalize]. */
    val endpoint: String,
    val apiKey: String?,
    /** The certificate fingerprint from a pairing code, when the server encrypts. */
    val fingerprint: String?,
    /**
     * The id this keyboard goes by on the server, sent as `X-VoxCtrl-Client`
     * so the server isolates the voice this keyboard enrolled. Null while
     * voice isolation is off: then the header is not sent at all.
     */
    val clientId: String? = null,
) {
    val configured: Boolean get() = endpoint.isNotBlank()
}

/** What went wrong, sorted by what the user can do about it. */
enum class Failure {
    /** No address has been entered yet. */
    NOT_CONFIGURED,

    /** The server did not answer: off, asleep, wrong address, or the tailnet is down. */
    UNREACHABLE,

    /**
     * The server took the request and did not answer in time: it is up but
     * slow (a long dictation on a CPU-only server with voice isolation, say).
     * The recording was not lost on the way, so it can be sent again.
     */
    TIMEOUT,

    /** The server answered and refused the API key. */
    UNAUTHORIZED,

    /** An encrypted server showed a certificate other than the paired one. */
    CERTIFICATE_MISMATCH,

    /** The settings would send audio unencrypted to a server paired with encryption on. */
    REFUSED_DOWNGRADE,

    /** The server answered with an error of its own; the message is the server's. */
    SERVER_ERROR,

    /**
     * The server is up but has too much queued (HTTP 503): nothing was run, so
     * the same recording can be sent again in a moment. VoxCtrl 0.9.20 and
     * newer answer a dictation this way when 8 are already waiting.
     */
    BUSY,

    /** The server speaks a newer client contract than this keyboard: update the keyboard. */
    INCOMPATIBLE,

    /** An `http://` address for a server that only answers `https://` (its proxy said 400). */
    WRONG_SCHEME,
}

class ServerException(
    val failure: Failure,
    message: String,
    cause: Throwable? = null,
    /** The HTTP status of a [Failure.SERVER_ERROR], when the server answered. */
    val status: Int? = null,
) : Exception(message, cause)

/** What a reachable server says about itself. */
data class ServerInfo(
    val version: String?,
    val model: String?,
    val cleanup: Boolean,
    val tts: Boolean,
    /**
     * The client contract revision the server speaks (`contract` in
     * `/health`, from VoxCtrl 0.9.19). Null from an older server, which
     * speaks revision 1. See [Compatibility.speaks].
     */
    val contract: Int? = null,
    /** The server has voice isolation turned on (`voice_isolation` in `/health`, VoxCtrl 0.9.25). */
    val voiceIsolation: Boolean = false,
)

/** What a server says about voice isolation for this keyboard. */
data class VoiceSampleStatus(
    /** The server has voice isolation turned on. */
    val available: Boolean,
    /** It holds this keyboard's voice sample. */
    val enrolled: Boolean,
    val seconds: Double,
)

/** Whether the server has an AI agent to talk to, and what it is called. */
data class AgentStatus(
    val available: Boolean,
    val name: String,
    /**
     * What a turn's reply may be for besides being spoken: `type` and
     * `rewrite` from VoxCtrl 1.0.3. Empty for an older server.
     */
    val deliver: Set<String> = emptySet(),
    /** For a hosted agent: what it said about itself. Null for the agent behind a VoxCtrl server. */
    val hosted: HostedCapabilities? = null,
    /** Why the agent cannot be used although it answered (a newer app is needed, say); null otherwise. */
    val problem: String? = null,
)

/** The text already in the field, where the cursor is (characters) and what is selected, sent so the agent can finish or change it. */
data class FieldContext(val text: String, val cursor: Int, val selection: String? = null)

/** What a turn's reply is for. A [Rewrite] carries the field's text. */
/** What [ServerClient.transcribeStreaming] came back with. */
sealed class Streamed {
    /** The transcript, as [ServerClient.transcribe] returns it. */
    data class Text(val text: String) : Streamed()

    /** The server would not take a streamed upload: send the finished recording instead. */
    object Refused : Streamed()
}

sealed class TurnDelivery {
    object Speak : TurnDelivery()

    /** Text to type at the cursor. */
    object Type : TurnDelivery()

    /** A replacement for [target], which sits in [field] (everything in it, possibly the same text). */
    data class Rewrite(val target: String, val field: String) : TurnDelivery()
}

/** One step of a conversation turn with the agent, as the server streams it. */
sealed class AgentEvent {
    /** The agent accepted the turn. */
    /**
     * The agent accepted the turn. [devMode] is a hosted agent saying it is a
     * test service whose messages are not end-to-end encrypted.
     */
    data class Started(val runId: String, val newConversation: Boolean, val devMode: Boolean = false) : AgentEvent()

    /** The agent started using a tool. */
    data class Tool(val tool: String, val preview: String) : AgentEvent()

    /** More of the reply. */
    data class Delta(val text: String) : AgentEvent()

    /** The agent waits for a yes or no; [requestId] and [generation] go back with the answer. */
    data class Approval(
        val requestId: String?,
        val generation: Long?,
        val command: String,
        val description: String,
    ) : AgentEvent()

    /**
     * A hosted agent asks to run [target], one of the local targets this
     * phone declared, with [text]. It shares [requestId] with the
     * [Approval] asked for it: run it only after a yes, then report back.
     */
    data class LocalAction(val requestId: String, val target: String, val text: String) : AgentEvent()

    /**
     * A hosted agent asks this phone for [kind], one of the phone signals
     * offered on the turn (docs/protocol.md, "Phone signals"). [HostedAgent]
     * answers it itself; the keyboard only sees [PhoneUsed].
     */
    data class PhoneRequest(val requestId: String, val kind: String, val query: PhoneQuery = PhoneQuery()) : AgentEvent()

    /**
     * A hosted agent asks this phone to do [kind] (docs/protocol.md, "Phone
     * actions"). [action] is null when its fields were not usable, and
     * [allowed] is false when that action's switch is off: either way it is
     * not done. Calls, texts and events share [requestId] with the
     * [Approval] that follows; [HostedAgent] does directions itself.
     */
    data class PhoneActionRequest(
        val requestId: String,
        val kind: String,
        val action: PhoneAction?,
        val allowed: Boolean = true,
    ) : AgentEvent()

    /** This turn used these phone signals (for "Used your location" under the reply). */
    data class PhoneUsed(val kinds: Set<String>) : AgentEvent()

    /** A hosted agent's allowance is running low, or used up with grace turns left. */
    data class Usage(val update: UsageUpdate) : AgentEvent()

    /** The turn is over. [status] is `completed`, `failed`, `cancelled` or `timeout`. */
    data class Done(val status: String, val text: String, val error: String?) : AgentEvent()

    companion object {
        /** An event from its JSON, or null for one this keyboard does not know. */
        fun parse(json: String): AgentEvent? {
            val fields = Json.parseObject(json) ?: return null
            fun text(key: String) = fields[key] as? String ?: ""
            return when (fields["type"]) {
                "started" -> Started(text("run_id"), fields["new_conversation"] == true)
                "tool" -> Tool(text("tool"), text("preview"))
                "delta" -> Delta(text("text"))
                "approval" -> Approval(
                    (fields["request_id"] as? String)?.takeIf { it.isNotEmpty() },
                    (fields["generation"] as? Double)?.toLong(),
                    text("command"),
                    text("description"),
                )
                "done" -> Done(text("status"), text("text"), fields["error"] as? String)
                else -> null
            }
        }
    }
}

/**
 * The keyboard's side of the VoxCtrl client contract (docs/protocol.md).
 *
 * Each instance talks to exactly one host, the one in [config], and to
 * nothing else: the VoxCtrl server, or a hosted agent ([HostedAgent]). It
 * keeps no audio and no text: each call holds its data for the length of the
 * request. Calls block, so run them off the main thread.
 */
class ServerClient(
    private val config: ServerConfig,
    private val connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = READ_TIMEOUT_MS,
    /**
     * For a hosted agent: its end-to-end encrypted session, kept between
     * clients. When the service offers one, every Runs API call below goes
     * through it (`/v2/sealed`) instead of the plain `/v1` routes.
     */
    private val sealed: SealedSession? = null,
) {
    /**
     * Checks that the server is there and takes our key: `GET /health`, which
     * needs no key, then `GET /v1/models`, which does.
     */
    fun probe(): ServerInfo {
        requireUsable()
        val healthUrl = Endpoint.healthUrl(config.endpoint)
            ?: throw ServerException(Failure.NOT_CONFIGURED, "The server address is not a valid address.")
        val health = get(healthUrl, withKey = false)
        val fields = if (health.status == 200) Json.parseObject(health.body) else null
        val models = get(Endpoint.modelsUrl(config.endpoint), withKey = true)
        if (models.status != 200) throw errorFor(models)
        val model = fields?.get("model") as? String ?: firstModel(models.body)
        return ServerInfo(
            version = fields?.get("version") as? String,
            model = model,
            cleanup = fields?.get("cleanup") == true,
            tts = fields?.get("tts") == true,
            contract = (fields?.get("contract") as? Double)?.toInt(),
            voiceIsolation = fields?.get("voice_isolation") == true,
        )
    }

    /**
     * Whether the server isolates voices and holds this keyboard's sample:
     * `GET /v1/voice-sample`. A server from before voice isolation (404)
     * answers "not available".
     */
    fun voiceSampleStatus(): VoiceSampleStatus {
        requireUsable()
        requireClientId()
        val response = get(Endpoint.voiceSampleUrl(config.endpoint), withKey = true)
        if (response.status == 404) return VoiceSampleStatus(available = false, enrolled = false, seconds = 0.0)
        if (response.status != 200) throw errorFor(response)
        val fields = Json.parseObject(response.body)
            ?: throw ServerException(Failure.SERVER_ERROR, "The server's answer about voice isolation could not be read.")
        return VoiceSampleStatus(
            available = fields["available"] == true,
            enrolled = fields["enrolled"] == true,
            seconds = (fields["seconds"] as? Double) ?: 0.0,
        )
    }

    /**
     * Gives the server this keyboard's voice sample (a WAV, 3 to 30 seconds):
     * `PUT /v1/voice-sample`. From then on the server keeps only that voice
     * in this keyboard's dictation. The server's own message explains a
     * refusal (too short, silent, isolation not turned on).
     */
    fun putVoiceSample(wav: ByteArray) {
        requireUsable()
        requireClientId()
        val boundary = "voxctrlkeys" + java.lang.Long.toHexString(System.nanoTime())
        val body = ByteArrayOutputStream(wav.size + 256)
        body.write(
            ("--$boundary\r\nContent-Disposition: form-data; name=\"audio\"; filename=\"voice-sample.wav\"\r\n" +
                "Content-Type: audio/wav\r\n\r\n").toByteArray(),
        )
        body.write(wav)
        body.write("\r\n--$boundary--\r\n".toByteArray())
        val response = send(
            Endpoint.voiceSampleUrl(config.endpoint),
            method = "PUT",
            withKey = true,
            contentType = "multipart/form-data; boundary=$boundary",
            payload = body.toByteArray(),
        )
        if (response.status != 200) throw errorFor(response)
    }

    /**
     * Removes this keyboard's voice sample from the server, which then stops
     * isolating: `DELETE /v1/voice-sample`. A server without voice isolation
     * has nothing to remove, which is not an error.
     */
    fun deleteVoiceSample() {
        requireUsable()
        requireClientId()
        val response = send(Endpoint.voiceSampleUrl(config.endpoint), "DELETE", true, null, null)
        if (response.status != 200 && response.status != 404 && response.status != 501) throw errorFor(response)
    }

    // ── Reply voice (docs/protocol.md, "Reply voice") ─────────────────────────

    /**
     * What the server offers for speech: `GET /v1/audio/speech`. A server
     * without text-to-speech, or one too old to list engines, offers none.
     */
    fun speechOffer(): SpeechOffer {
        requireUsable()
        val response = get(Endpoint.apiUrl(config.endpoint, "audio/speech"), withKey = true)
        if (response.status == 404) return SpeechOffer(false, emptyList(), false)
        if (response.status != 200) throw errorFor(response)
        val fields = Json.parseObject(response.body)
            ?: throw ServerException(Failure.SERVER_ERROR, "The server's answer about speech could not be read.")
        val engines = (fields["engines"] as? List<*>).orEmpty().mapNotNull { item ->
            val e = item as? Map<*, *> ?: return@mapNotNull null
            val id = e["id"] as? String ?: return@mapNotNull null
            SpeechEngine(
                id = id,
                name = e["name"] as? String ?: id,
                voices = (e["voices"] as? List<*>).orEmpty().filterIsInstance<String>(),
                defaultVoice = e["default_voice"] as? String,
                customVoices = e["custom_voices"] == true,
            )
        }
        return SpeechOffer(fields["available"] == true, engines, fields["custom_voices"] == true)
    }

    /** The voices this keyboard uploaded: `GET /v1/voices`. */
    fun voices(): List<UploadedVoice> {
        requireUsable()
        requireClientId()
        val response = get(Endpoint.apiUrl(config.endpoint, "voices"), withKey = true)
        if (response.status == 404 || response.status == 501) return emptyList()
        if (response.status != 200) throw errorFor(response)
        val list = Json.parseObject(response.body)?.get("voices") as? List<*>
            ?: throw ServerException(Failure.SERVER_ERROR, "The server's list of voices could not be read.")
        return list.mapNotNull { item ->
            val v = item as? Map<*, *> ?: return@mapNotNull null
            UploadedVoice(v["name"] as? String ?: return@mapNotNull null, v["fingerprint"] as? String ?: "")
        }
    }

    /**
     * Uploads a voice clip (a WAV) under [name]: `PUT /v1/voices/{name}`,
     * replacing one of the same name. [transcript] is what is said in it,
     * which some engines need to speak in it.
     */
    fun putVoice(name: String, wav: ByteArray, transcript: String?) {
        requireUsable()
        requireClientId()
        val boundary = "voxctrlkeys" + java.lang.Long.toHexString(System.nanoTime())
        val body = ByteArrayOutputStream(wav.size + 1024)
        fun field(field: String, value: String) {
            body.write("--$boundary\r\nContent-Disposition: form-data; name=\"$field\"\r\n\r\n".toByteArray())
            body.write(value.toByteArray(Charsets.UTF_8))
            body.write("\r\n".toByteArray())
        }
        body.write(
            ("--$boundary\r\nContent-Disposition: form-data; name=\"audio\"; filename=\"voice.wav\"\r\n" +
                "Content-Type: audio/wav\r\n\r\n").toByteArray(),
        )
        body.write(wav)
        body.write("\r\n".toByteArray())
        transcript?.trim()?.takeIf { it.isNotEmpty() }?.let { field("transcript", it.take(2_000)) }
        field("fingerprint", ReplyVoice.fingerprint(wav))
        body.write("--$boundary--\r\n".toByteArray())
        val response = send(
            voiceUrl(name),
            method = "PUT",
            withKey = true,
            contentType = "multipart/form-data; boundary=$boundary",
            payload = body.toByteArray(),
        )
        if (response.status != 200) throw errorFor(response)
    }

    /** Removes an uploaded voice: `DELETE /v1/voices/{name}`. One already gone is not an error. */
    fun deleteVoice(name: String) {
        requireUsable()
        requireClientId()
        val response = send(voiceUrl(name), "DELETE", true, null, null)
        if (response.status != 200 && response.status != 404) throw errorFor(response)
    }

    /**
     * The voice agent replies are spoken in: `GET /v1/agent/voice`. Null from
     * a server that has no text-to-speech or is too old to say.
     */
    fun agentVoice(): AgentVoiceSetting? {
        requireUsable()
        val response = get(Endpoint.apiUrl(config.endpoint, "agent/voice"), withKey = true)
        if (response.status == 404 || response.status == 501) return null
        if (response.status != 200) throw errorFor(response)
        val fields = Json.parseObject(response.body) ?: return null
        if (fields["shared"] != true) return AgentVoiceSetting(null, null)
        return AgentVoiceSetting(fields["engine"] as? String, fields["voice"] as? String)
    }

    /**
     * Sets the voice agent replies are spoken in: `PUT /v1/agent/voice`, or
     * with both null, `DELETE` (the server's default). A `custom:` voice must
     * have been uploaded by this keyboard. A per-user key on a server before
     * VoxCtrl 1.0.16 is refused (403), said here in words that fit.
     */
    fun setAgentVoice(setting: AgentVoiceSetting) {
        requireUsable()
        if (setting.voice?.startsWith(ReplyVoice.CUSTOM_PREFIX) == true) requireClientId()
        val url = Endpoint.apiUrl(config.endpoint, "agent/voice")
        val response = if (setting.isDefault) {
            send(url, "DELETE", true, null, null)
        } else {
            val parts = listOfNotNull(
                setting.engine?.let { "\"engine\":${Json.quote(it)}" },
                setting.voice?.let { "\"voice\":${Json.quote(it)}" },
            )
            send(url, "PUT", true, "application/json", "{${parts.joinToString(",")}}".toByteArray(Charsets.UTF_8))
        }
        if (response.status == 403 || response.status == 404) {
            throw ServerException(Failure.SERVER_ERROR, REPLY_VOICE_UNSUPPORTED)
        }
        if (response.status != 200) throw errorFor(response)
    }

    private fun voiceUrl(name: String): String {
        val clean = ReplyVoice.cleanName(name)
        if (clean == null || clean != name) {
            throw ServerException(Failure.SERVER_ERROR, "A voice name is 1 to 64 letters, digits, spaces, '-' or '_'.")
        }
        return Endpoint.apiUrl(config.endpoint, "voices/" + clean.replace(" ", "%20"))
    }

    private fun requireClientId() {
        if (config.clientId.isNullOrBlank()) {
            throw ServerException(Failure.NOT_CONFIGURED, "This keyboard has no client id to send a voice sample under.")
        }
    }

    /**
     * Transcribes a WAV file (16 kHz mono 16-bit PCM) and returns the text,
     * without the tags engines write for what is not speech ([SoundTags]): a
     * silent recording comes back as an empty string, never `[BLANK_AUDIO]`.
     * [prompt] biases recognition toward the words in it; [language] is a
     * language code, honoured by whisper.cpp models only.
     *
     * [live] marks a live-text clip of a recording still in progress. It is
     * sent as `X-VoxCtrl-Purpose: live`, so a VoxCtrl server (0.9.20 and
     * newer) runs it only when it has nothing else to do and otherwise
     * answers 503 at once: a live clip never makes anyone's dictation wait.
     * Older servers ignore the header.
     */
    fun transcribe(wav: ByteArray, prompt: String? = null, language: String? = null, live: Boolean = false): String {
        requireUsable()
        val boundary = "voxctrlkeys" + java.lang.Long.toHexString(System.nanoTime())
        val body = ByteArrayOutputStream(wav.size + 512)
        fun field(name: String, value: String) {
            body.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
        }
        field("response_format", "json")
        if (!prompt.isNullOrBlank()) field("prompt", prompt)
        if (!language.isNullOrBlank()) field("language", language)
        body.write(
            ("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"dictation.wav\"\r\n" +
                "Content-Type: audio/wav\r\n\r\n").toByteArray(),
        )
        body.write(wav)
        body.write("\r\n--$boundary--\r\n".toByteArray())

        val response = send(
            Endpoint.transcriptionUrl(config.endpoint),
            method = "POST",
            withKey = true,
            contentType = "multipart/form-data; boundary=$boundary",
            payload = body.toByteArray(),
            headers = if (live) mapOf(PURPOSE_HEADER to PURPOSE_LIVE) else emptyMap(),
        )
        if (response.status != 200) throw errorFor(response)
        val text = Json.parseObject(response.body)?.get("text") as? String
            ?: throw ServerException(Failure.SERVER_ERROR, "The server's answer was not a transcript.")
        return SoundTags.strip(text)
    }

    /**
     * Transcribes a recording that is still being made, as [transcribe] does
     * a finished one: the upload starts at once and sends each chunk of
     * [feed] as it is recorded, with chunked transfer, so the server can work
     * on the audio while the user speaks (a VoxCtrl server with voice
     * isolation isolates it as it arrives, VoxCtrl 1.0.43). It returns once
     * [feed] has ended and the server has answered.
     *
     * The WAV header cannot know the recording's length and says so as
     * `0xFFFFFFFF`, as the desktop app's streamed upload does.
     *
     * [Streamed.Refused] means the server would not take a streamed upload
     * (`streamRefused`): send the finished recording with [transcribe]
     * instead. A stream that broke part way, or [AudioFeed.abort], fails as
     * [Failure.UNREACHABLE].
     */
    fun transcribeStreaming(feed: AudioFeed, prompt: String? = null, language: String? = null): Streamed {
        requireUsable()
        val boundary = "voxctrlkeys" + java.lang.Long.toHexString(System.nanoTime())
        val head = ByteArrayOutputStream(1024)
        fun field(name: String, value: String) {
            head.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
        }
        field("response_format", "json")
        if (!prompt.isNullOrBlank()) field("prompt", prompt)
        if (!language.isNullOrBlank()) field("language", language)
        head.write(
            ("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"dictation.wav\"\r\n" +
                "Content-Type: audio/wav\r\n\r\n").toByteArray(),
        )
        head.write(Wav.streamingHeader())
        val tail = "\r\n--$boundary--\r\n".toByteArray()

        val response = exchange(
            Endpoint.transcriptionUrl(config.endpoint),
            method = "POST",
            withKey = true,
            contentType = "multipart/form-data; boundary=$boundary",
            payload = null,
            headers = emptyMap(),
            accept = "application/json",
            streamBody = { out ->
                out.write(head.toByteArray())
                out.flush()
                while (true) {
                    val chunk = feed.next() ?: break
                    out.write(Wav.pcmBytes(chunk))
                    out.flush()
                }
                out.write(tail)
                out.flush()
                feed.markSent()
            },
            onConnection = { connection -> feed.whenAborted { connection.disconnect() } },
        ) { status, body, _ -> Response(status, String(body.readBytes(), Charsets.UTF_8)) }
        if (feed.isAborted) throw ServerException(Failure.UNREACHABLE, "The upload was given up.")
        if (response.status != 200) {
            if (streamRefused(response.status)) return Streamed.Refused
            throw errorFor(response)
        }
        val text = Json.parseObject(response.body)?.get("text") as? String
            ?: throw ServerException(Failure.SERVER_ERROR, "The server's answer was not a transcript.")
        return Streamed.Text(SoundTags.strip(text))
    }

    // ── The AI agent (docs/protocol.md, "Agent conversations") ────────────────

    /**
     * Whether the server has an agent set up: `GET /v1/agent`. A server from
     * before agent conversations (404) answers "not available".
     */
    fun agentStatus(): AgentStatus {
        requireUsable()
        val response = get(Endpoint.apiUrl(config.endpoint, "agent"), withKey = true)
        if (response.status == 404) return AgentStatus(false, "")
        if (response.status != 200) throw errorFor(response)
        val fields = Json.parseObject(response.body) ?: return AgentStatus(false, "")
        val deliver = (fields["deliver"] as? List<*>)?.filterIsInstance<String>()?.toSet() ?: emptySet()
        return AgentStatus(fields["available"] == true, fields["name"] as? String ?: "", deliver)
    }

    /**
     * Runs one turn with the agent: `POST /v1/agent/turns`, whose answer is a
     * stream of events. Each is handed to [onEvent] as it arrives; the last
     * is always a [AgentEvent.Done], which is also returned. [onEvent]
     * answering false stops listening (the turn itself goes on at the server).
     *
     * [source] says where this was said, `keys` or `assistant`, and is shown
     * beside the turn in the desktop app's History. [delivery] asks for a
     * reply to type, or a rewrite of the field's text, instead of one to speak
     * (VoxCtrl 1.0.3; check [AgentStatus.deliver] first).
     */
    fun agentTurn(
        input: String,
        newConversation: Boolean,
        source: String,
        delivery: TurnDelivery = TurnDelivery.Speak,
        /** What this keyboard can do with the field (`type`, `rewrite`): the agent is told, VoxCtrl 1.0.4. */
        fieldAccess: Set<String> = emptySet(),
        /** On a spoken or type turn, the field's text: context for "finish this for me" (VoxCtrl 1.0.4). */
        context: FieldContext? = null,
        /** The phone's time zone: the agent is told the person's time, not the server's (VoxCtrl 1.0.25). */
        clock: Clock = Clock.local(),
        onEvent: (AgentEvent) -> Boolean,
    ): AgentEvent.Done {
        requireUsable()
        val extra = when (delivery) {
            TurnDelivery.Speak -> ""
            TurnDelivery.Type -> ",\"deliver\":\"type\""
            is TurnDelivery.Rewrite ->
                ",\"deliver\":\"rewrite\",\"field\":{\"text\":${Json.quote(delivery.field)},\"target\":${Json.quote(delivery.target)}}"
        }
        val selection = context?.selection?.takeIf { it.isNotBlank() }?.let { ",\"selection\":${Json.quote(it)}" } ?: ""
        val nothing = context == null || (context.text.isBlank() && selection.isEmpty())
        val field = if (context == null || nothing || delivery is TurnDelivery.Rewrite) "" else
            ",\"field\":{\"text\":${Json.quote(context.text)},\"cursor\":${context.cursor.coerceAtLeast(0)}$selection}"
        val access = if (fieldAccess.isEmpty()) "" else
            ",\"field_access\":[" + listOf("type", "rewrite").filter { it in fieldAccess }.joinToString(",") { Json.quote(it) } + "]"
        val body = "{\"input\":${Json.quote(input)},\"new_conversation\":$newConversation,\"source\":${Json.quote(source)}$extra$access$field${clock.jsonFields()}}"
        var done: AgentEvent.Done? = null
        val status = stream(
            Endpoint.apiUrl(config.endpoint, "agent/turns"),
            body.toByteArray(Charsets.UTF_8),
        ) { data ->
            val event = AgentEvent.parse(data) ?: return@stream true
            if (event is AgentEvent.Done) {
                done = event
                onEvent(event)
                false
            } else {
                onEvent(event)
            }
        }
        if (status.status != 200) throw errorFor(status)
        return done ?: AgentEvent.Done(
            "failed",
            "",
            "The connection to the server dropped before the reply finished.",
        ).also { onEvent(it) }
    }

    /** Asks the agent to stop a run: `POST /v1/agent/turns/{run}/stop`. */
    fun agentStop(runId: String) {
        requireUsable()
        val response = postJson(Endpoint.apiUrl(config.endpoint, "agent/turns/${pathPart(runId)}/stop"), "{}")
        if (response.status != 200) throw errorFor(response)
    }

    /**
     * Answers an approval: `POST /v1/agent/turns/{run}/approval`. [approve]
     * runs the action once; otherwise it is denied.
     */
    fun agentApproval(runId: String, requestId: String?, generation: Long?, approve: Boolean) {
        requireUsable()
        val body = StringBuilder("{\"approve\":$approve")
        if (requestId != null) body.append(",\"request_id\":").append(Json.quote(requestId))
        if (generation != null) body.append(",\"generation\":").append(generation)
        body.append('}')
        val response =
            postJson(Endpoint.apiUrl(config.endpoint, "agent/turns/${pathPart(runId)}/approval"), body.toString())
        if (response.status != 200) throw errorFor(response)
    }

    /** Ends the shared conversation: `DELETE /v1/agent/conversation`. */
    fun agentEnd() {
        requireUsable()
        val response = send(Endpoint.apiUrl(config.endpoint, "agent/conversation"), "DELETE", true, null, null)
        if (response.status != 200 && response.status != 404 && response.status != 501) throw errorFor(response)
    }

    // ── A hosted agent's Runs API (docs/protocol.md, "Hosted agents") ─────────

    /**
     * What a hosted agent says about itself: `GET /v1/capabilities`. 401 or
     * 403 means the key was not accepted.
     */
    fun capabilities(): HostedCapabilities {
        requireUsable()
        val session = sealed
        // An encrypted session is tried first, so a service that offers one
        // never sees the key outside it. A service without `/v2` (404) is
        // spoken to over the plain routes.
        if (session != null && session.mode != SealedSession.Mode.PLAIN) {
            try {
                return sealedCapabilities(session).also { session.mode = SealedSession.Mode.SEALED }
            } catch (e: NoSealedSessions) {
                session.mode = SealedSession.Mode.PLAIN
            }
        }
        val response = get(Endpoint.apiUrl(config.endpoint, "capabilities"), withKey = true)
        if (response.status != 200) throw errorFor(response)
        return HostedCapabilities.parse(response.body)
            ?: throw ServerException(Failure.SERVER_ERROR, "The agent's answer about itself could not be read.")
    }

    /** `GET /v1/capabilities` inside the session. */
    private fun sealedCapabilities(session: SealedSession): HostedCapabilities {
        val response = hostedSealed(session, "GET", "capabilities", null, emptyMap())
        if (response.status != 200) throw errorFor(response)
        val caps = HostedCapabilities.parse(response.body)
            ?: throw ServerException(Failure.SERVER_ERROR, "The agent's answer about itself could not be read.")
        // A production service never proves itself with the development quote.
        if (caps.privacyMode != "dev" && session.quoteType == SealedSession.TEST_QUOTE) {
            session.close()
            throw ServerException(
                Failure.SERVER_ERROR,
                "This service says it is a production service but proved itself only with a test attestation, " +
                    "so nothing was sent to it.",
            )
        }
        return caps.copy(sealed = true, attested = session.attested)
    }

    /**
     * Starts a run: `POST /v1/runs` with [body] (built by [HostedAgent]) and
     * an `Idempotency-Key`, so a retry after a dropped connection never runs
     * a turn twice. Returns the run's id.
     */
    fun runCreate(body: String, idempotencyKey: String): String {
        requireUsable()
        val response = hosted("POST", "runs", body, mapOf("Idempotency-Key" to idempotencyKey))
        if (response.status !in 200..299) throw errorFor(response)
        val id = Json.parseObject(response.body)?.get("run_id") as? String
            ?: throw ServerException(Failure.SERVER_ERROR, "The agent accepted the turn but gave no run id.")
        return pathPart(id)
    }

    /**
     * Follows a run's events: `GET /v1/runs/{run}/events`, server-sent events.
     * [afterSeq] resumes after that event (`Last-Event-ID`). Each event's JSON
     * goes to [onData] until it answers false or the stream ends.
     */
    fun runEvents(runId: String, afterSeq: Long?, onData: (String) -> Boolean) {
        requireUsable()
        val headers = if (afterSeq == null) emptyMap() else mapOf("Last-Event-ID" to afterSeq.toString())
        val path = "runs/${pathPart(runId)}/events"
        val session = sealedSession()
        val response = if (session == null) {
            stream(Endpoint.apiUrl(config.endpoint, path), null, headers, onData)
        } else {
            sealedCall { session.events(sealedHttp, "/v1/$path", headers.toList(), onData) }
                ?.let { Response(it.status, it.body) }
                ?: Response(200, "")
        }
        if (response.status != 200) throw errorFor(response)
    }

    /** Where a run is: `GET /v1/runs/{run}`, for when its event stream closed early. */
    fun runStatus(runId: String): RunStatus {
        requireUsable()
        val response = hosted("GET", "runs/${pathPart(runId)}")
        if (response.status != 200) throw errorFor(response)
        return RunStatus.parse(response.body)
            ?: throw ServerException(Failure.SERVER_ERROR, "The agent's answer about the turn could not be read.")
    }

    /** `POST /v1/runs/{run}/stop`. */
    fun runStop(runId: String) {
        requireUsable()
        val response = hosted("POST", "runs/${pathPart(runId)}/stop", "{}")
        if (response.status !in 200..299) throw errorFor(response)
    }

    /**
     * `POST /v1/runs/{run}/approval`: `once` or `deny`, never anything broader.
     */
    fun runApproval(runId: String, requestId: String?, generation: Long?, approve: Boolean) {
        requireUsable()
        val response = hosted("POST", "runs/${pathPart(runId)}/approval", RunsApi.approvalBody(requestId, generation, approve))
        if (response.status !in 200..299) throw errorFor(response)
    }

    /** `POST /v1/runs/{run}/tool_result`: what a local action did on this phone. */
    fun runToolResult(runId: String, requestId: String, ok: Boolean, output: String) {
        requireUsable()
        val response = hosted("POST", "runs/${pathPart(runId)}/tool_result", RunsApi.toolResultBody(requestId, ok, output))
        if (response.status !in 200..299) throw errorFor(response)
    }

    /** The plan's allowance, used and left: `GET /v1/me/usage`. */
    fun usage(): UsageMeter {
        requireUsable()
        val response = hosted("GET", "me/usage")
        if (response.status != 200) throw errorFor(response)
        return UsageMeter.parse(response.body)
            ?: throw ServerException(Failure.SERVER_ERROR, "The agent's answer about usage could not be read.")
    }

    /** A hosted agent's reminders and timers: its open tasks with a due time, `GET /v1/tasks?status=open`. */
    fun reminders(): List<Reminder> {
        requireUsable()
        val response = hosted("GET", "tasks?status=open")
        if (response.status != 200) throw errorFor(response)
        return Reminder.fromTasks(response.body, System.currentTimeMillis())
    }

    /**
     * The reminders and timers of the hosted agent behind this VoxCtrl server:
     * `GET /v1/agent/reminders` (VoxCtrl 1.0.26). The server's own key only.
     */
    fun agentReminders(): List<Reminder> {
        requireUsable()
        val response = get(Endpoint.apiUrl(config.endpoint, "agent/reminders"), withKey = true)
        if (response.status == 404) {
            throw ServerException(Failure.SERVER_ERROR, "The VoxCtrl server is too old to pass on reminders. Update it.")
        }
        if (response.status != 200) throw errorFor(response)
        return Reminder.fromServer(response.body, System.currentTimeMillis())
    }

    /** A hosted agent's soul.md: `GET /v1/me/soul` (its default when the user has written none). */
    fun soul(): AgentSoul {
        requireUsable()
        return soulFrom(hosted("GET", "me/soul"), "The agent")
    }

    /** Replaces it: `PUT /v1/me/soul`. Blank text goes back to the default. The next turn uses it. */
    fun saveSoul(text: String, maxChars: Int): AgentSoul {
        requireUsable()
        return soulFrom(hosted("PUT", "me/soul", AgentSoul.body(text, maxChars)), "The agent")
    }

    /**
     * The soul.md of the hosted agent behind this VoxCtrl server:
     * `GET /v1/agent/soul` (VoxCtrl 1.0.23). The server's own key only; the
     * agent is the server owner's.
     */
    fun agentSoul(): AgentSoul {
        requireUsable()
        return soulFrom(get(Endpoint.apiUrl(config.endpoint, "agent/soul"), withKey = true), "The VoxCtrl server")
    }

    /** Replaces it: `PUT /v1/agent/soul`. The agent checks the length. */
    fun saveAgentSoul(text: String): AgentSoul {
        requireUsable()
        val body = AgentSoul.body(text, Int.MAX_VALUE).toByteArray(Charsets.UTF_8)
        val response = send(Endpoint.apiUrl(config.endpoint, "agent/soul"), "PUT", true, "application/json", body)
        return soulFrom(response, "The VoxCtrl server")
    }

    /** The skills the user taught a hosted agent: `GET /v1/skills`, with the plan's limit. */
    fun skills(): SkillList {
        requireUsable()
        val response = hosted("GET", "skills")
        skillRefusal(response, "The agent", listing = true)
        return AgentSkills.parseList(response.body)
            ?: throw ServerException(Failure.SERVER_ERROR, "The agent's list of skills could not be read.")
    }

    /** One skill with its `SKILL.md` text: `GET /v1/skills/{id}`. */
    fun skill(id: String): SkillText {
        requireUsable()
        checkSkillId(id)
        val response = hosted("GET", "skills/$id")
        skillRefusal(response, "The agent", listing = false)
        return AgentSkills.parseText(response.body)
            ?: throw ServerException(Failure.SERVER_ERROR, "The agent's answer about the skill could not be read.")
    }

    /**
     * Saves a skill: a new one (`POST /v1/skills`) when [id] is null,
     * otherwise its new text (`PUT /v1/skills/{id}`), which the agent refuses
     * when it changed since [expectedVersion]. The next turn can use it.
     */
    fun saveSkill(id: String?, skillMd: String, expectedVersion: Long?): SkillInfo {
        requireUsable()
        id?.let(::checkSkillId)
        val body = AgentSkills.body(skillMd, expectedVersion)
        val response = if (id == null) hosted("POST", "skills", body) else hosted("PUT", "skills/$id", body)
        skillRefusal(response, "The agent", listing = false)
        return AgentSkills.parseSaved(response.body)
            ?: throw ServerException(Failure.SERVER_ERROR, "The agent's answer about the saved skill could not be read.")
    }

    /**
     * Deletes a skill and its history: `DELETE /v1/skills/{id}` (204). A 404
     * is a skill already deleted elsewhere, which is what was wanted.
     */
    fun deleteSkill(id: String) {
        requireUsable()
        checkSkillId(id)
        val response = hosted("DELETE", "skills/$id")
        if (response.status == 404) return
        if (response.status == 405) {
            throw ServerException(Failure.SERVER_ERROR, "The agent is too old to delete skills. Update it.")
        }
        if (response.status !in 200..299) throw errorFor(response)
    }

    /** A hosted agent's ready-made skills: `GET /v1/gallery`. A service without a gallery has none. */
    fun gallery(): List<GallerySkill> {
        requireUsable()
        val response = hosted("GET", "gallery")
        if (response.status == 404 || response.status == 405) return emptyList()
        if (response.status != 200) throw errorFor(response)
        return AgentSkills.parseGallery(response.body)
            ?: throw ServerException(Failure.SERVER_ERROR, "The agent's list of ready-made skills could not be read.")
    }

    /**
     * Copies one into the user's skills: `POST /v1/gallery/{slug}/copy`, which
     * answers the new skill. A name already taken and the plan's limit are
     * refused in the agent's own words.
     */
    fun addGallerySkill(slug: String): SkillInfo {
        requireUsable()
        if (!AgentSkills.validSlug(slug)) {
            throw ServerException(Failure.SERVER_ERROR, "That is not a ready-made skill's name.")
        }
        val response = hosted("POST", "gallery/$slug/copy", "{}")
        if (response.status == 404) {
            throw ServerException(Failure.SERVER_ERROR, "That skill is no longer offered.")
        }
        if (response.status !in 200..299) throw errorFor(response)
        return AgentSkills.parseSaved(response.body)
            ?: throw ServerException(Failure.SERVER_ERROR, "The agent's answer about the added skill could not be read.")
    }

    /**
     * Notes on one piece of a recording's transcript: `POST /v1/notes`, one
     * turn of the plan. The service keeps neither the text nor the notes.
     */
    fun recordingNotes(transcript: String): NoteSummary =
        notesFrom(Json.write(mapOf("transcript" to transcript)))

    /** The notes on each piece of a recording, combined into one: also `POST /v1/notes`, one more turn. */
    fun combineNotes(notes: List<NoteSummary>): NoteSummary =
        notesFrom(Json.write(mapOf("notes" to notes.map { it.toMap() })))

    private fun notesFrom(body: String): NoteSummary {
        requireUsable()
        val response = hosted("POST", "notes", body)
        if (response.status == 404 || response.status == 405) {
            throw ServerException(Failure.SERVER_ERROR, "The agent can't write notes from recordings yet.")
        }
        if (response.status !in 200..299) throw errorFor(response)
        return NoteSummary.from(Json.parseObject(response.body))
            ?: throw ServerException(Failure.SERVER_ERROR, "The agent's notes could not be read.")
    }

    /** Adds a to-do to the hosted agent's list: `POST /v1/tasks`. No turn is used. */
    fun addTask(title: String) {
        daily("POST", "tasks", Json.write(mapOf("title" to title)))
    }

    /** The hosted agent's open to-dos: `GET /v1/tasks?status=open`. */
    fun todos(): List<Todo> =
        Todo.parseList(daily("GET", "tasks?status=open"))
            ?: throw ServerException(Failure.SERVER_ERROR, "The agent's to-dos could not be read.")

    /** Adds a to-do, or changes the one called [id]; [body] is [Todo.body]. */
    fun saveTodo(id: String?, body: String) {
        if (id == null) daily("POST", "tasks", body) else daily("PATCH", "tasks/${plainPart(id)}", body)
    }

    /** Ticks a to-do. One that repeats moves to its next time. */
    fun finishTodo(id: String) {
        daily("PATCH", "tasks/${plainPart(id)}", """{"status":"done"}""")
    }

    fun deleteTodo(id: String) = forget("tasks/${plainPart(id)}")

    /** The past conversations with the hosted agent, newest first: `GET /v1/conversations`. */
    fun conversations(): List<PastConversation> =
        PastConversation.parseList(daily("GET", "conversations"))
            ?: throw ServerException(Failure.SERVER_ERROR, "The agent's list of conversations could not be read.")

    /** The newest messages of a conversation, or the ones [before] a message. */
    fun conversationMessages(id: String, before: Long? = null): PastMessages =
        PastMessages.parse(daily("GET", "conversations/${plainPart(id)}/messages" + (before?.let { "?before=$it" } ?: "")))
            ?: throw ServerException(Failure.SERVER_ERROR, "The agent's conversation could not be read.")

    fun deleteConversation(id: String) = forget("conversations/${plainPart(id)}")

    /** How long the hosted agent keeps messages: `GET /v1/me/settings`. */
    fun retention(): Retention = retentionFrom(daily("GET", "me/settings"))

    /** Keeps them for [days]; the service deletes older ones. */
    fun setRetention(days: Int): Retention =
        retentionFrom(daily("PUT", "me/settings", Json.write(mapOf("message_retention_days" to days))))

    private fun retentionFrom(body: String) = Retention.parse(body)
        ?: throw ServerException(Failure.SERVER_ERROR, "The agent's settings could not be read.")

    /** The word list all the user's devices share: `GET /v1/me/words`. */
    fun words(): SyncedList = wordsFrom(daily("GET", "me/words"))

    /** Replaces it: `PUT /v1/me/words`. Null when another device saved since [version]. */
    fun saveWords(words: List<String>, version: Long): SyncedList? {
        requireUsable()
        val response = hosted("PUT", "me/words", Json.write(mapOf("words" to words, "expected_version" to version)))
        if (response.status == 409) return null
        if (response.status !in 200..299) throw errorFor(response)
        return wordsFrom(response.body)
    }

    private fun wordsFrom(body: String) = SyncedList.parse(body)
        ?: throw ServerException(Failure.SERVER_ERROR, "The agent's word list could not be read.")

    private fun daily(method: String, path: String, body: String? = null): String {
        requireUsable()
        val response = hosted(method, path, body)
        if (response.status !in 200..299) throw errorFor(response)
        return response.body
    }

    /** Deletes something; already gone is what was wanted. */
    private fun forget(path: String) {
        requireUsable()
        val response = hosted("DELETE", path)
        if (response.status !in 200..299 && response.status != 404) throw errorFor(response)
    }

    private fun plainPart(id: String): String =
        id.takeIf(::plainId) ?: throw ServerException(Failure.SERVER_ERROR, "That is not an id.")

    /**
     * The skills of the hosted agent behind this VoxCtrl server:
     * `GET /v1/agent/skills` (VoxCtrl 1.0.28). The server's own key only.
     */
    fun agentSkills(): SkillList {
        requireUsable()
        val response = get(Endpoint.apiUrl(config.endpoint, "agent/skills"), withKey = true)
        skillRefusal(response, "The VoxCtrl server", listing = true)
        return AgentSkills.parseList(response.body)
            ?: throw ServerException(Failure.SERVER_ERROR, "The VoxCtrl server's list of skills could not be read.")
    }

    /** One of them with its text: `GET /v1/agent/skills/{id}`. */
    fun agentSkill(id: String): SkillText {
        requireUsable()
        checkSkillId(id)
        val response = get(Endpoint.apiUrl(config.endpoint, "agent/skills/$id"), withKey = true)
        skillRefusal(response, "The VoxCtrl server", listing = true)
        return AgentSkills.parseText(response.body)
            ?: throw ServerException(Failure.SERVER_ERROR, "The VoxCtrl server's answer about the skill could not be read.")
    }

    /** Saves one: `POST /v1/agent/skills` or `PUT /v1/agent/skills/{id}`. The agent checks it. */
    fun saveAgentSkill(id: String?, skillMd: String, expectedVersion: Long?): SkillInfo {
        requireUsable()
        id?.let(::checkSkillId)
        val body = AgentSkills.body(skillMd, expectedVersion).toByteArray(Charsets.UTF_8)
        val path = if (id == null) "agent/skills" else "agent/skills/$id"
        val response = send(Endpoint.apiUrl(config.endpoint, path), if (id == null) "POST" else "PUT", true, "application/json", body)
        skillRefusal(response, "The VoxCtrl server", listing = true)
        return AgentSkills.parseSaved(response.body)
            ?: throw ServerException(Failure.SERVER_ERROR, "The VoxCtrl server's answer about the saved skill could not be read.")
    }

    /**
     * Deletes one: `DELETE /v1/agent/skills/{id}`. A server without it (404
     * or 405) is told apart from the agent's own refusals, which come as 502.
     */
    fun deleteAgentSkill(id: String) {
        requireUsable()
        checkSkillId(id)
        val response = send(Endpoint.apiUrl(config.endpoint, "agent/skills/$id"), "DELETE", true, null, null)
        if (response.status == 404 || response.status == 405) {
            throw ServerException(Failure.SERVER_ERROR, "The VoxCtrl server can't delete skills yet. Update it.")
        }
        if (response.status !in 200..299) throw errorFor(response)
    }

    /**
     * Everything a hosted agent keeps for the user: `POST /v1/me/export`,
     * the JSON text to save in a file.
     */
    fun exportAll(): String {
        requireUsable()
        return exportFrom(hosted("POST", "me/export"), "The agent")
    }

    /** Restores an export file's text into the hosted agent: `POST /v1/me/import`. Adds, never deletes. */
    fun importAll(fileText: String): ImportReport {
        requireUsable()
        val body = AgentBackup.importBody(fileText)
        return reportFrom(hosted("POST", "me/import", body), "The agent")
    }

    /**
     * The same for the hosted agent behind this VoxCtrl server: `POST
     * /v1/agent/export` (VoxCtrl 1.0.37). The server's own key only.
     */
    fun agentExport(): String {
        requireUsable()
        val response = send(Endpoint.apiUrl(config.endpoint, "agent/export"), "POST", true, null, null)
        return exportFrom(response, "The VoxCtrl server")
    }

    /** `POST /v1/agent/import` (VoxCtrl 1.0.37). */
    fun agentImport(fileText: String): ImportReport {
        requireUsable()
        val body = AgentBackup.importBody(fileText).toByteArray(Charsets.UTF_8)
        val response = send(Endpoint.apiUrl(config.endpoint, "agent/import"), "POST", true, "application/json", body)
        return reportFrom(response, "The VoxCtrl server")
    }

    private fun exportFrom(response: Response, who: String): String {
        if (response.status == 404 || response.status == 405) {
            throw ServerException(Failure.SERVER_ERROR, "$who is too old to export the agent. Update it.")
        }
        if (response.status != 200) throw errorFor(response)
        if (!AgentBackup.isExport(response.body)) {
            throw ServerException(Failure.SERVER_ERROR, "$who's answer was not an export.")
        }
        return response.body
    }

    private fun reportFrom(response: Response, who: String): ImportReport {
        if (response.status == 404 || response.status == 405) {
            throw ServerException(Failure.SERVER_ERROR, "$who is too old to import. Update it first.")
        }
        if (response.status != 200) throw errorFor(response)
        return AgentBackup.parseReport(response.body)
            ?: throw ServerException(Failure.SERVER_ERROR, "$who's answer about the import could not be read.")
    }

    private fun checkSkillId(id: String) {
        if (!AgentSkills.validId(id)) throw ServerException(Failure.SERVER_ERROR, "That is not a skill id.")
    }

    /**
     * Throws for an answer that is not a skill. A 404 on a list (or any 404
     * from a VoxCtrl server, which passes the agent's refusals on as 502) is
     * a service too old to have skills; from the agent, a 404 on one skill
     * means it was deleted elsewhere.
     */
    private fun skillRefusal(response: Response, who: String, listing: Boolean) {
        if (response.status in 200..299) return
        if (listing && (response.status == 404 || response.status == 405)) {
            throw ServerException(Failure.SERVER_ERROR, "$who is too old to keep your skills. Update it.")
        }
        if (response.status == 404) {
            throw ServerException(
                Failure.SERVER_ERROR,
                "That skill is gone: it may have been deleted on another device. Fetch the list again.",
            )
        }
        throw errorFor(response)
    }

    /** A hosted agent's memory file: `GET /v1/me/memory` (empty when nothing is saved). */
    fun memory(): AgentMemory {
        requireUsable()
        return memoryFrom(hosted("GET", "me/memory"), "The agent")
    }

    /** Replaces it: `PUT /v1/me/memory`. Blank text empties it. The next turn uses it. */
    fun saveMemory(text: String, maxChars: Int): AgentMemory {
        requireUsable()
        return memoryFrom(hosted("PUT", "me/memory", AgentMemory.body(text, maxChars)), "The agent")
    }

    /**
     * The memory file of the hosted agent behind this VoxCtrl server:
     * `GET /v1/agent/memory` (VoxCtrl 1.0.38). The server's own key only; the
     * agent is the server owner's.
     */
    fun agentMemory(): AgentMemory {
        requireUsable()
        return memoryFrom(get(Endpoint.apiUrl(config.endpoint, "agent/memory"), withKey = true), "The VoxCtrl server")
    }

    /** Replaces it: `PUT /v1/agent/memory`. The agent checks the length. */
    fun saveAgentMemory(text: String): AgentMemory {
        requireUsable()
        val body = AgentMemory.body(text, Int.MAX_VALUE).toByteArray(Charsets.UTF_8)
        val response = send(Endpoint.apiUrl(config.endpoint, "agent/memory"), "PUT", true, "application/json", body)
        return memoryFrom(response, "The VoxCtrl server")
    }

    private fun memoryFrom(response: Response, who: String): AgentMemory {
        if (response.status == 404 || response.status == 405) {
            throw ServerException(Failure.SERVER_ERROR, "$who is too old to keep a memory file. Update it.")
        }
        if (response.status != 200) throw errorFor(response)
        return AgentMemory.parse(response.body)
            ?: throw ServerException(Failure.SERVER_ERROR, "$who's answer about the memory file could not be read.")
    }

    private fun soulFrom(response: Response, who: String): AgentSoul {
        if (response.status == 404 || response.status == 405) {
            throw ServerException(Failure.SERVER_ERROR, "$who is too old to keep a personality (soul.md). Update it.")
        }
        if (response.status != 200) throw errorFor(response)
        return AgentSoul.parse(response.body)
            ?: throw ServerException(Failure.SERVER_ERROR, "$who's answer about the personality could not be read.")
    }

    /**
     * The server's text-to-speech for [text]: `POST /v1/audio/speech`, a WAV
     * file back. With [agentVoice], in the voice the VoxCtrl desktop app
     * shared for agent replies (`"agent_voice": true`, server 1.0.2); a
     * server without one, or an older server, uses its default voice.
     */
    fun speech(text: String, agentVoice: Boolean = false): ByteArray {
        requireUsable()
        val voice = if (agentVoice) ",\"agent_voice\":true" else ""
        val body = "{\"input\":${Json.quote(text)},\"response_format\":\"wav\"$voice}"
        val response = sendForBytes(
            Endpoint.apiUrl(config.endpoint, "audio/speech"),
            "POST",
            "application/json",
            body.toByteArray(Charsets.UTF_8),
        )
        if (response.status != 200) throw errorFor(Response(response.status, String(response.bytes, Charsets.UTF_8)))
        return response.bytes
    }

    // ── A VoxCtrl account (docs/protocol.md, "Accounts") ────────────────────
    // This client's endpoint is the account server's `…/account`, and its key
    // the session token once signed in: see [forAccount].

    /** `POST /account/v1/login`. The password goes in this request only and is not kept. */
    fun accountLogin(username: String, password: String, device: String): AccountReply {
        val body = "{\"username\":${Json.quote(username.trim())},\"password\":${Json.quote(password)},\"device\":${Json.quote(device)}}"
        val reply = AccountReply.parse(account("POST", "login", body))
        if (reply.sessionToken == null) throw AccountException("The account server sent no session.")
        return reply
    }

    /** `GET /account/v1/me`: who is signed in, with fresh credentials (a new agent token). */
    fun accountMe(): AccountReply = AccountReply.parse(account("GET", "me", null))

    /** `PUT /account/v1/me/agent-name`; answers the name as the account keeps it. */
    fun accountSetAgentName(name: String): String {
        val body = account("PUT", "me/agent-name", "{\"name\":${Json.quote(name)}}")
        return (Json.parseObject(body)?.get("agent_name") as? String)?.trim() ?: name
    }

    /** `POST /account/v1/me/password`. The account's other sessions end. */
    fun accountChangePassword(current: String, new: String) {
        account("POST", "me/password", "{\"current\":${Json.quote(current)},\"new\":${Json.quote(new)}}")
    }

    /** `GET /account/v1/me/voices`: the account's own voices and its reply voice. */
    fun accountVoices(): AccountVoices = AccountVoices.parse(account("GET", "me/voices", null))

    /**
     * `POST /account/v1/me/voices`: has the account make a voice from
     * [recording] (a WAV; the service uses about 10 seconds of speech) and
     * answers its `custom:<id>` setting. The user has confirmed it is their
     * voice or the speaker agreed ([consent]); the request is refused
     * without it. Gradium takes a while: use a client with
     * [VOICE_READ_TIMEOUT_MS].
     */
    fun accountMakeVoice(name: String, recording: ByteArray, consent: Boolean): String {
        if (!consent) throw AccountException("Confirm that this is your voice, or that the speaker agreed to it being copied.")
        val query = "me/voices?name=" + java.net.URLEncoder.encode(name, "UTF-8") + "&consent=true"
        val body = account("POST", query, null, recording, "audio/wav")
        val id = Json.parseObject(body)?.get("id") as? String
        return Phonon.OWN_PREFIX + (id?.takeIf { Phonon.ownVoiceId(Phonon.OWN_PREFIX + it) != null }
            ?: throw AccountException("The account server sent an answer this app can't read."))
    }

    /** `GET /account/v1/me/voices/{id}/file`: the own voice's Phonon voice file. */
    fun accountVoiceFile(id: String): ByteArray {
        require(Phonon.ownVoiceId(Phonon.OWN_PREFIX + id) != null) { "not a voice id" }
        val response = try {
            sendForBytes(Endpoint.apiUrl(config.endpoint, "me/voices/$id/file"), "GET", null, null)
        } catch (e: ServerException) {
            throw AccountException("Couldn't reach the account server. Check the address and your connection.")
        }
        if (response.status == 401) throw AccountException("Signed out. Sign in again.", signedOut = true)
        if (response.status != 200) throw AccountException("The account server answered HTTP ${response.status}.")
        return response.bytes
    }

    /** `DELETE /account/v1/me/voices/{id}`; answers the voices left. */
    fun accountDeleteVoice(id: String): AccountVoices {
        require(Phonon.ownVoiceId(Phonon.OWN_PREFIX + id) != null) { "not a voice id" }
        return AccountVoices.parse(account("DELETE", "me/voices/$id", null))
    }

    /** `PUT /account/v1/me/reply-voice`; answers the setting as the account keeps it ("" = the model's own). */
    fun accountSetReplyVoice(voice: String): String {
        val body = account("PUT", "me/reply-voice", "{\"voice\":${Json.quote(voice)}}")
        return (Json.parseObject(body)?.get("reply_voice") as? String)?.trim().orEmpty()
    }

    /**
     * `GET /account/v1/me/remote/pc`: the account's PC that takes remote agent
     * commands, if one is connected ([RemotePc]).
     */
    fun accountRemotePc(): RemotePc? = RemotePc.parse(account("GET", "me/remote/pc", null))

    /**
     * `POST /account/v1/me/remote/commands`: has the account's PC send [text]
     * to its target [target] (the PC's own name, without [RemotePc.PREFIX]),
     * and waits for how it went (up to 40 s on the server: use a client with
     * [REMOTE_READ_TIMEOUT_MS]). The user has said yes on the phone. A refusal
     * (no PC connected, no answer in time) is an outcome too, so the agent
     * can say what happened.
     */
    fun accountRemoteCommand(target: String, text: String): RemoteOutcome = try {
        RemoteOutcome.parse(
            account("POST", "me/remote/commands", "{\"target\":${Json.quote(target)},\"text\":${Json.quote(text)}}"),
        )
    } catch (e: AccountException) {
        if (e.signedOut) throw e
        RemoteOutcome(false, e.message ?: "The PC could not be reached.")
    }

    /** `POST /account/v1/logout`: ends this session on the server. */
    fun accountLogout() {
        account("POST", "logout", "{}")
    }

    private fun account(
        method: String,
        path: String,
        body: String?,
        raw: ByteArray? = null,
        rawType: String? = null,
    ): String {
        val response = try {
            send(
                Endpoint.apiUrl(config.endpoint, path),
                method,
                true,
                if (raw != null) rawType else if (body == null) null else "application/json",
                raw ?: body?.toByteArray(Charsets.UTF_8),
            )
        } catch (e: ServerException) {
            throw AccountException(
                when (e.failure) {
                    Failure.TIMEOUT -> "The account server didn't answer in time."
                    Failure.NOT_CONFIGURED -> "The account server's address is not a valid address."
                    else -> "Couldn't reach the account server. Check the address and your connection."
                },
            )
        }
        if (response.status in 200..299) return response.body
        val message = ((Json.parseObject(response.body)?.get("error") as? Map<*, *>)?.get("message") as? String)
            ?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (response.status == 404) {
                "This server doesn't offer VoxCtrl accounts. Check the address."
            } else {
                "The account server answered HTTP ${response.status}."
            }
        throw AccountException(message, signedOut = response.status == 401 && !config.apiKey.isNullOrBlank())
    }

    /**
     * A Runs API call: through the sealed session when the service uses one
     * (settled by [capabilities] on first use), else the plain `/v1` route.
     */
    private fun hosted(method: String, path: String, body: String? = null, headers: Map<String, String> = emptyMap()): Response {
        val session = sealedSession()
        if (session != null) return hostedSealed(session, method, path, body, headers)
        val payload = body?.toByteArray(Charsets.UTF_8)
        return send(
            Endpoint.apiUrl(config.endpoint, path),
            method,
            true,
            if (payload == null) null else "application/json",
            payload,
            headers,
        )
    }

    private fun hostedSealed(
        session: SealedSession,
        method: String,
        path: String,
        body: String?,
        headers: Map<String, String>,
    ): Response {
        val inner = headers.toList() + if (body == null) emptyList() else listOf("Content-Type" to "application/json")
        val answer = sealedCall { session.request(sealedHttp, method, "/v1/$path", inner, body ?: "") }
        return Response(answer.status, answer.body)
    }

    /**
     * The sealed session when this service's calls go through it, holding the
     * account's data keys when the app gave it this phone's device key.
     */
    private fun sealedSession(): SealedSession? {
        val session = sealed ?: return null
        if (session.mode == SealedSession.Mode.UNKNOWN) capabilities()
        return session.takeIf { it.mode == SealedSession.Mode.SEALED }?.also { sealedCall { it.ensureKeys(sealedHttp) } }
    }

    /** The sealed session for Settings → Account → Devices; refuses a service without one. */
    private fun devicesSession(): SealedSession {
        val session = sealed ?: throw ServerException(Failure.INCOMPATIBLE, NO_DEVICE_KEYS)
        if (session.mode == SealedSession.Mode.UNKNOWN) capabilities()
        if (session.mode != SealedSession.Mode.SEALED || session.device == null) {
            throw ServerException(Failure.INCOMPATIBLE, NO_DEVICE_KEYS)
        }
        return session
    }

    /** Settings → Account → Devices: the account's data keys as this phone sees them. */
    fun deviceStatus(): DeviceStatus {
        val session = devicesSession()
        return sealedCall {
            session.ensureKeys(sealedHttp)
            AccountKeys.status(session.api(sealedHttp))
        }
    }

    /** Makes a new recovery code (replacing any earlier one), to show once. */
    fun newRecoveryCode(): String {
        val session = devicesSession()
        return sealedCall {
            session.ensureKeys(sealedHttp)
            AccountKeys.newRecoveryCode(session.api(sealedHttp), session.keys, session.account(sealedHttp))
        }
    }

    /** Approves the new device that shows [code]. */
    fun approveDevice(code: String) {
        val session = devicesSession()
        sealedCall {
            session.ensureKeys(sealedHttp)
            AccountKeys.approve(session.api(sealedHttp), session.keys, session.account(sealedHttp), code)
        }
    }

    /** Gives this phone the data key with the recovery code. */
    fun useRecoveryCode(code: String) {
        val session = devicesSession()
        val device = session.device ?: throw ServerException(Failure.INCOMPATIBLE, NO_DEVICE_KEYS)
        sealedCall {
            AccountKeys.useRecoveryCode(session.api(sealedHttp), device, { session.account(sealedHttp) }, code)
            session.forgetKeys()
            session.ensureKeys(sealedHttp)
        }
    }

    private fun <T> sealedCall(block: () -> T): T =
        try {
            block()
        } catch (e: NoSealedSessions) {
            throw e
        } catch (e: DeviceKeysException) {
            throw ServerException(Failure.SERVER_ERROR, e.message ?: "Your agent's data key could not be used.", e)
        } catch (e: SealedException) {
            sealed?.close()
            throw ServerException(Failure.SERVER_ERROR, "The encrypted session with the agent failed: ${e.message}", e)
        }

    /**
     * The service's `/v2` routes, for [SealedSession]: no key on the outside
     * (it travels sealed, inside the session), the same TLS as everything else.
     */
    private val sealedHttp = object : SealedHttp {
        override fun post(path: String, json: String, onData: ((String) -> Boolean)?): SealedHttp.Reply {
            val url = Endpoint.serviceRoot(config.endpoint) + path
            val payload = json.toByteArray(Charsets.UTF_8)
            val accept = if (onData == null) "application/json" else "text/event-stream, application/json"
            val reply = exchange(url, "POST", false, "application/json", payload, emptyMap(), accept) { status, body, type ->
                val reply = SealedHttp.Reply(status, type, "")
                if (onData != null && reply.isStream) {
                    readEvents(body, onData)
                    reply
                } else {
                    SealedHttp.Reply(status, type, String(body.readBytes(), Charsets.UTF_8))
                }
            }
            wrongScheme(reply.status, reply.body)?.let { throw it }
            return reply
        }

        override fun tdxCollateral(quote: ByteArray): Tdx.Collateral = intelCollateral(quote)

        override fun approvedBuilds(): String? = approvedBuildsList()
    }

    /**
     * The signed list of approved server builds ([Approvals.URL], docs/protocol.md
     * "Signed approvals"): a public file on GitHub, asked for without any key
     * or account detail. Null when it can't be had soon; the check goes on
     * with what is known.
     */
    private fun approvedBuildsList(): String? {
        val connection = URI(Approvals.URL).toURL().openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = APPROVALS_TIMEOUT_MS
            connection.readTimeout = APPROVALS_TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", USER_AGENT)
            if (connection.responseCode != 200) return null
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8 * 1024)
            connection.inputStream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > Approvals.MAX_BYTES) return null
                }
            }
            String(out.toByteArray(), Charsets.UTF_8)
        } catch (_: IOException) {
            null
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Intel's collateral for a TDX quote (docs/protocol.md "Hardware
     * attestation"): CRLs, TCB info and QE identity from Intel's PCS, and its
     * root CA's CRL. Public documents, fetched without any key or account
     * detail, and kept in memory until the earliest of them runs out (at most
     * [COLLATERAL_KEEP_MS]).
     */
    private fun intelCollateral(quote: ByteArray): Tdx.Collateral {
        val req = try {
            Tdx.collateralRequest(quote)
        } catch (e: TdxException) {
            throw ServerException(
                Failure.INCOMPATIBLE,
                "This agent's hardware attestation did not check out: ${e.message}. Nothing was sent.",
            )
        }
        val key = req.fmspc + "/" + req.ca
        val now = System.currentTimeMillis()
        synchronized(collateralCache) {
            collateralCache[key]?.takeIf { now < it.first }?.let { return it.second }
        }
        val pcs = Tdx.INTEL_PCS
        val (pckHeaders, pckCrl) = intelGet("$pcs/sgx/certification/v4/pckcrl?ca=${req.ca}&encoding=der")
        val (tcbHeaders, tcbBody) = intelGet("$pcs/tdx/certification/v4/tcb?fmspc=${req.fmspc}&update=standard")
        val (qeHeaders, qeBody) = intelGet("$pcs/tdx/certification/v4/qe/identity?update=standard")
        val (_, rootCrl) = intelGet(Tdx.INTEL_ROOT_CRL)
        fun header(h: Map<String, String>, vararg names: String): String =
            names.firstNotNullOfOrNull { h[it.lowercase()] }?.let(Tdx::percentDecode)
                ?: throw SealedException("Intel's answer was missing ${names[0]}.")
        fun signed(body: ByteArray, field: String): Pair<String, ByteArray> {
            val text = String(body, Charsets.UTF_8)
            val raw = Tdx.rawField(text, field) ?: throw SealedException("Intel's $field could not be read.")
            val sig = (Json.parseObject(text)?.get("signature") as? String)?.let(Tdx::unhex)
                ?: throw SealedException("Intel's signature on $field could not be read.")
            return raw to sig
        }
        val (tcbInfo, tcbSig) = signed(tcbBody, "tcbInfo")
        val (qeIdentity, qeSig) = signed(qeBody, "enclaveIdentity")
        val collateral = Tdx.Collateral(
            pckCrlIssuerChain = header(pckHeaders, "SGX-PCK-CRL-Issuer-Chain"),
            rootCaCrl = rootCrl,
            pckCrl = pckCrl,
            tcbInfoIssuerChain = header(tcbHeaders, "TCB-Info-Issuer-Chain", "SGX-TCB-Info-Issuer-Chain"),
            tcbInfo = tcbInfo,
            tcbInfoSignature = tcbSig,
            qeIdentityIssuerChain = header(qeHeaders, "SGX-Enclave-Identity-Issuer-Chain"),
            qeIdentity = qeIdentity,
            qeIdentitySignature = qeSig,
        )
        val until = minOf(now + COLLATERAL_KEEP_MS, collateral.expiresAt() * 1000)
        synchronized(collateralCache) { collateralCache[key] = until to collateral }
        return collateral
    }

    /** A GET to Intel: no key, no client id, no certificate pin; the body capped at [INTEL_MAX_BYTES]. */
    private fun intelGet(url: String): Pair<Map<String, String>, ByteArray> {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", USER_AGENT)
            val status = connection.responseCode
            if (status != 200) {
                throw ServerException(Failure.UNREACHABLE, "Intel's attestation service answered $status, so the agent could not be checked.")
            }
            val headers = connection.headerFields.entries
                .filter { it.key != null && it.value.isNotEmpty() }
                .associate { it.key.lowercase() to it.value.first() }
            val body = connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > INTEL_MAX_BYTES) throw ServerException(Failure.SERVER_ERROR, "Intel's answer was too large.")
                }
                out.toByteArray()
            }
            return headers to body
        } catch (e: SocketTimeoutException) {
            throw ServerException(Failure.TIMEOUT, "Intel's attestation service took too long to answer.", e)
        } catch (e: IOException) {
            throw ServerException(Failure.UNREACHABLE, "Intel's attestation service could not be reached, so the agent could not be checked.", e)
        } finally {
            connection.disconnect()
        }
    }

    /** Run ids come from the server and go into a path: only plain ones are sent back. */
    private fun pathPart(id: String): String {
        if (id.isEmpty() || id.length > 128 || !id.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
            throw ServerException(Failure.SERVER_ERROR, "The server sent a run id that cannot be used.")
        }
        return id
    }

    private fun postJson(url: String, body: String): Response =
        send(url, "POST", true, "application/json", body.toByteArray(Charsets.UTF_8))

    private fun requireUsable() {
        if (!config.configured) {
            throw ServerException(Failure.NOT_CONFIGURED, "No server address has been entered.")
        }
        // A paired server is never spoken to unencrypted: an http:// address
        // with a fingerprint saved is an error, not a silent downgrade.
        if (!config.fingerprint.isNullOrBlank() && !Endpoint.isHttps(config.endpoint)) {
            throw ServerException(
                Failure.REFUSED_DOWNGRADE,
                "This server was paired with encryption on, so its address must start with https://. " +
                    "Paste the pairing code again, or remove the pairing.",
            )
        }
    }

    private class Response(val status: Int, val body: String)

    private class BytesResponse(val status: Int, val bytes: ByteArray)

    private fun get(url: String, withKey: Boolean): Response = send(url, "GET", withKey, null, null)

    private fun send(
        url: String,
        method: String,
        withKey: Boolean,
        contentType: String?,
        payload: ByteArray?,
        headers: Map<String, String> = emptyMap(),
    ): Response = exchange(url, method, withKey, contentType, payload, headers, "application/json") { status, body, _ ->
        Response(status, String(body.readBytes(), Charsets.UTF_8))
    }

    private fun sendForBytes(url: String, method: String, contentType: String?, payload: ByteArray?): BytesResponse =
        exchange(url, method, true, contentType, payload, emptyMap(), "audio/wav") { status, body, _ ->
            BytesResponse(status, body.readBytes())
        }

    /**
     * Posts [payload] and reads the answer as server-sent events, handing the
     * `data` of each to [onData] until it answers false or the stream ends.
     * An error answer is returned with its body, as [send] would.
     */
    private fun stream(
        url: String,
        payload: ByteArray?,
        headers: Map<String, String> = emptyMap(),
        onData: (String) -> Boolean,
    ): Response =
        exchange(
            url,
            if (payload == null) "GET" else "POST",
            true,
            if (payload == null) null else "application/json",
            payload,
            headers,
            "text/event-stream",
        ) { status, body, _ ->
            if (status != 200) return@exchange Response(status, String(body.readBytes(), Charsets.UTF_8))
            readEvents(body, onData)
            Response(status, "")
        }

    /** Server-sent events: each event's `data` to [onData] until it answers false or the stream ends. */
    private fun readEvents(body: java.io.InputStream, onData: (String) -> Boolean) {
        val data = StringBuilder()
        val reader = body.bufferedReader(Charsets.UTF_8)
        while (true) {
            val line = reader.readLine() ?: break
            when {
                line.isEmpty() -> {
                    if (data.isNotEmpty()) {
                        val more = onData(data.toString())
                        data.setLength(0)
                        if (!more) break
                    }
                }
                line.startsWith("data:") -> {
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(line.substring(5).removePrefix(" "))
                }
                // `event:`, `id:` and `:` comments (keep-alives) are not needed.
            }
        }
    }

    private fun <T> exchange(
        url: String,
        method: String,
        withKey: Boolean,
        contentType: String?,
        payload: ByteArray?,
        headers: Map<String, String>,
        accept: String,
        /** Writes a body of unknown length with chunked transfer, in place of [payload]. */
        streamBody: ((java.io.OutputStream) -> Unit)? = null,
        /** Told the connection before it opens, so another thread can close it. */
        onConnection: ((HttpURLConnection) -> Unit)? = null,
        read: (Int, java.io.InputStream, String?) -> T,
    ): T {
        val connection = try {
            URI(url).toURL().openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw ServerException(Failure.NOT_CONFIGURED, "The server address is not a valid address.", e)
        }
        // Set once the connection is open, so a timeout after it is told
        // apart from a server that never answered at all.
        var connected = false
        try {
            connection.requestMethod = method
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept", accept)
            connection.setRequestProperty("User-Agent", USER_AGENT)
            if (withKey && !config.apiKey.isNullOrBlank()) {
                connection.setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            }
            config.clientId?.takeIf { it.isNotBlank() }?.let { connection.setRequestProperty(CLIENT_HEADER, it) }
            for ((name, value) in headers) connection.setRequestProperty(name, value)
            val pin = config.fingerprint?.takeIf { it.isNotBlank() }
            if (pin != null && connection is HttpsURLConnection) {
                connection.sslSocketFactory = pinnedContext(pin).socketFactory
                // The pin replaces the name check: a home server is reached by
                // whatever address it has that day, and only the holder of the
                // pinned certificate's private key can complete the handshake.
                connection.setHostnameVerifier { _, _ -> true }
            }
            if (streamBody != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", contentType)
                connection.setChunkedStreamingMode(0)
            } else if (payload != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", contentType)
                // Audio is streamed. Small JSON bodies are not: a streamed request
                // that is answered 401 loses its error body on the JVM, and a
                // hosted agent's `session_unknown` lives in that body.
                if (payload.size > STREAM_ABOVE_BYTES) connection.setFixedLengthStreamingMode(payload.size)
            }
            onConnection?.invoke(connection)
            connection.connect()
            connected = true
            if (streamBody != null) {
                connection.outputStream.use(streamBody)
            } else if (payload != null) {
                connection.outputStream.use { it.write(payload) }
            }
            val status = connection.responseCode
            val stream = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?: java.io.ByteArrayInputStream(ByteArray(0))
            return stream.use { read(status, it, connection.contentType) }
        } catch (e: SSLException) {
            if (causedByMismatch(e)) {
                throw ServerException(Failure.CERTIFICATE_MISMATCH, CERTIFICATE_MISMATCH_HELP, e)
            }
            throw ServerException(Failure.UNREACHABLE, "Could not make a secure connection to the server.", e)
        } catch (e: SocketTimeoutException) {
            if (connected) {
                throw ServerException(Failure.TIMEOUT, "The server took too long to answer.", e)
            }
            throw ServerException(Failure.UNREACHABLE, "The server could not be reached.", e)
        } catch (e: IOException) {
            throw ServerException(Failure.UNREACHABLE, "The server could not be reached.", e)
        } finally {
            connection.disconnect()
        }
    }

    /**
     * An `http://` address that reached an HTTPS port: the proxy in front
     * (Tailscale, Caddy, nginx) answers 400 in plain text, not the service's
     * JSON. Said plainly, since nothing else in that answer helps.
     */
    private fun wrongScheme(status: Int, body: String): ServerException? {
        if (status != 400 || Endpoint.isHttps(config.endpoint)) return null
        if (Json.parseObject(body)?.get("error") is Map<*, *>) return null
        return ServerException(Failure.WRONG_SCHEME, WRONG_SCHEME_HELP)
    }

    /** The server's own message when it sent one in OpenAI's error envelope. */
    private fun errorFor(response: Response): ServerException {
        wrongScheme(response.status, response.body)?.let { return it }
        val error = Json.parseObject(response.body)?.get("error") as? Map<*, *>
        val message = error?.get("message") as? String
        return when (response.status) {
            401, 403 -> ServerException(
                Failure.UNAUTHORIZED,
                message ?: "The API key was not accepted. Paste the server's pairing code again.",
            )
            503 -> ServerException(Failure.BUSY, message ?: "The server is busy. Try again in a moment.")
            // A hosted agent answers 429 both when it is busy and when the plan's
            // allowance is used up; its message says which (voxagent, D-13).
            429 -> ServerException(Failure.BUSY, message ?: "The agent is busy. Try again in a moment.")
            else -> ServerException(Failure.SERVER_ERROR, message ?: "The server answered with an error (HTTP ${response.status}).", status = response.status)
        }
    }

    private fun firstModel(body: String): String? {
        val data = Json.parseObject(body)?.get("data") as? List<*> ?: return null
        return (data.firstOrNull() as? Map<*, *>)?.get("id") as? String
    }

    companion object {
        /** Said when Devices is used with a service that keeps no data key on this phone. */
        const val NO_DEVICE_KEYS =
            "This agent does not use end-to-end encryption with a data key on this phone, so there are no devices to manage."

        /**
         * Whether a server that answered a streamed upload with [status] might
         * take the same recording as an ordinary upload: one that does not
         * take chunked requests (411 Length Required and the like, from an
         * OpenAI-compatible server or a proxy). The same statuses as the
         * desktop app's `streaming_rejected`. Any other refusal (a wrong key,
         * a busy server) would only be repeated.
         */
        fun streamRefused(status: Int): Boolean = status in setOf(400, 411, 415, 501, 505)

        /**
         * Short, as in the desktop app: a server that is off or on another
         * network does not refuse the connection, it just never answers.
         */
        const val CONNECT_TIMEOUT_MS = 4_000
        const val READ_TIMEOUT_MS = 30_000

        /**
         * How long a finished dictation may take to come back. Longer than
         * [READ_TIMEOUT_MS]: the user is waiting for exactly this answer, and
         * a server isolating a long dictation on its CPU can take a while.
         */
        const val DICTATION_READ_TIMEOUT_MS = 90_000

        /** For [recordingNotes] and [combineNotes]: a little longer than the service's own 90 seconds. */
        const val NOTES_READ_TIMEOUT_MS = 100_000
        const val USER_AGENT = "voxctrl-keys"

        /** Intel's collateral is kept at most this long in memory. */
        private const val COLLATERAL_KEEP_MS = 6 * 60 * 60 * 1000L

        /** For [Approvals]: a check waits this long at most for GitHub to connect, and to answer. */
        private const val APPROVALS_TIMEOUT_MS = 4_000

        private const val INTEL_MAX_BYTES = 2 * 1024 * 1024

        /** Intel's collateral by platform (FMSPC/CA): until when it is good, and the collateral. */
        private val collateralCache = HashMap<String, Pair<Long, Tdx.Collateral>>()

        /** Request bodies larger than this (audio) are streamed rather than buffered. */
        private const val STREAM_ABOVE_BYTES = 256 * 1024

        /** What a transcription request is for; see [transcribe]. */
        const val PURPOSE_HEADER = "X-VoxCtrl-Purpose"
        const val PURPOSE_LIVE = "live"

        /** Names this keyboard to the server for voice isolation; see [ServerConfig.clientId]. */
        const val CLIENT_HEADER = "X-VoxCtrl-Client"

        /** Said when the server will not take a reply voice from this key. */
        const val REPLY_VOICE_UNSUPPORTED =
            "This server can't set a reply voice for your key. It needs VoxCtrl server 1.0.16 or newer."

        const val CERTIFICATE_MISMATCH = "the server's certificate is not the one this app was paired with"
        const val WRONG_SCHEME_HELP =
            "The address starts with http://, but the server only speaks https://. Change the address to start with https://."
        const val CERTIFICATE_MISMATCH_HELP =
            "The server's certificate is not the one this keyboard was paired with. If the server was " +
                "reinstalled or its certificate replaced, paste its new pairing code. Otherwise something " +
                "else is answering at this address."

        /**
         * A client for the account server at [server] (`https://host`, see
         * [AccountRules.server]), signed in with [sessionToken] when there is one.
         */
        fun forAccount(server: String, sessionToken: String?, readTimeoutMs: Int = ACCOUNT_READ_TIMEOUT_MS) =
            ServerClient(ServerConfig("${server.trimEnd('/')}/account", sessionToken, null), readTimeoutMs = readTimeoutMs)

        const val ACCOUNT_READ_TIMEOUT_MS = 20_000

        /** A command on the PC: the server waits up to 40 s for the PC's answer. */
        const val REMOTE_READ_TIMEOUT_MS = 50_000

        /** Making a voice waits for Gradium: up to two minutes on the service's side. */
        const val VOICE_READ_TIMEOUT_MS = 180_000

        /** SHA-256 of a certificate's DER bytes, in lowercase hex: what a pairing code carries. */
        fun fingerprintOf(certificateDer: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(certificateDer).joinToString("") { "%02x".format(it) }

        /** TLS settings that trust only the certificate with this fingerprint. */
        fun pinnedContext(fingerprint: String): SSLContext {
            val expected = fingerprint.trim().lowercase()
            val trust = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    throw CertificateException("client certificates are not used")
                }

                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    val leaf = chain?.firstOrNull() ?: throw CertificateException(CERTIFICATE_MISMATCH)
                    if (fingerprintOf(leaf.encoded) != expected) throw CertificateException(CERTIFICATE_MISMATCH)
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            return SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        }

        private fun causedByMismatch(error: Throwable): Boolean {
            var e: Throwable? = error
            var depth = 0
            while (e != null && depth++ < 8) {
                if (e.message?.contains(CERTIFICATE_MISMATCH) == true) return true
                e = e.cause
            }
            return false
        }
    }
}

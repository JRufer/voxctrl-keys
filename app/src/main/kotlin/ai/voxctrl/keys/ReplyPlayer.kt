package ai.voxctrl.keys

import ai.voxctrl.keys.core.ServerClient
import ai.voxctrl.keys.core.ServerConfig
import ai.voxctrl.keys.core.ServerException
import ai.voxctrl.keys.core.Wav
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * Speaks an agent's reply, a sentence at a time and in order, so the first
 * sentence is heard while the rest is still being written.
 *
 * Each sentence is made into speech on this phone ([PhoneVoice], Phonon)
 * when that is in use (signed in to a VoxCtrl account, or turned on in
 * Settings → Vox AI Agent → Reply voice, and the model downloaded): it plays as it is made and
 * no audio crosses the network. Otherwise it is sent to the user's VoxCtrl
 * server (`POST /v1/audio/speech`, in the voice picked in the VoxCtrl
 * desktop app, else the server's default).
 *
 * The audio is held in memory for as long as it plays and nowhere else. Other
 * sound is asked to lower itself while a reply plays.
 */
class ReplyPlayer(
    private val audio: AudioManager?,
    private val config: () -> ServerConfig,
    /** Called on the main thread when everything queued has been spoken, or speech was stopped. */
    private val onIdle: () -> Unit,
    /**
     * Called on the main thread with the reason the first time a sentence
     * cannot be spoken since the last [stop]. The rest are still tried.
     */
    private val onFailure: (SpeechFailure) -> Unit = {},
    /** With these, replies are spoken on the phone when [PhoneVoice.speaksHere] says so. */
    private val context: Context? = null,
    private val prefs: Prefs? = null,
) {
    private val main = Handler(Looper.getMainLooper())
    private val queue = LinkedBlockingQueue<Pair<Int, String>>()

    /** Goes up on every [stop]: sentences queued before it are dropped. */
    private val generation = AtomicInteger(0)

    @Volatile
    private var current: AudioTrack? = null

    @Volatile
    private var pending = 0

    @Volatile
    private var released = false

    /** The [generation] whose failure has already been reported. */
    @Volatile
    private var reported = -1
    private var focus: android.media.AudioFocusRequest? = null

    private val worker = Thread({ loop() }, "voxctrl-speech").apply {
        isDaemon = true
        start()
    }

    /** True while a sentence is being fetched or played, or one is waiting. */
    val speaking: Boolean get() = pending > 0

    fun say(sentence: String) {
        if (sentence.isBlank() || released) return
        synchronized(this) { pending++ }
        queue.put(generation.get() to sentence)
    }

    /** Stops the sentence being spoken and drops the ones waiting. */
    fun stop() {
        generation.incrementAndGet()
        queue.clear()
        current?.let {
            try {
                it.pause()
                it.flush()
            } catch (_: IllegalStateException) {
            }
        }
        synchronized(this) { pending = 0 }
        abandonFocus()
        main.post(onIdle)
    }

    fun release() {
        released = true
        stop()
        worker.interrupt()
    }

    private fun loop() {
        while (!released) {
            val (made, sentence) = try {
                queue.take()
            } catch (_: InterruptedException) {
                return
            }
            if (made == generation.get()) {
                val failure = try {
                    play(made, sentence)
                } catch (e: ServerException) {
                    SpeechFailure(SpeechFailure.Kind.SERVER, e.message?.takeIf { it.isNotBlank() })
                } catch (e: java.io.IOException) {
                    // The phone's own voice failed (its model, or a voice file).
                    SpeechFailure(SpeechFailure.Kind.PHONE, e.message?.takeIf { it.isNotBlank() })
                } catch (_: InterruptedException) {
                    return
                } catch (_: Exception) {
                    // Android's own audio refusing, most often.
                    SpeechFailure(SpeechFailure.Kind.PLAYBACK, null)
                }
                // The sentence is still on screen; say once why it was not heard.
                if (failure != null && made == generation.get() && reported != made) {
                    reported = made
                    main.post { onFailure(failure) }
                }
            }
            val idle = synchronized(this) {
                if (made == generation.get() && pending > 0) pending--
                pending == 0
            }
            if (idle && made == generation.get()) {
                abandonFocus()
                main.post(onIdle)
            }
        }
    }

    /** Null when the sentence was played, or stopped; otherwise why it could not be. */
    private fun play(made: Int, sentence: String): SpeechFailure? {
        val ctx = context
        val p = prefs
        if (ctx != null && p != null && PhoneVoice.speaksHere(ctx, p)) return playOnPhone(ctx, p, made, sentence)
        return playFromServer(made, sentence)
    }

    /**
     * Speaks [sentence] on the phone, playing each piece as it is made
     * (Phonon makes speech several times faster than it plays).
     */
    private fun playOnPhone(ctx: Context, p: Prefs, made: Int, sentence: String): SpeechFailure? {
        val rate = ai.voxctrl.keys.core.Phonon.SAMPLE_RATE
        val minBuffer = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            // Half a second: enough to ride out a slow piece, small enough that stop is quick.
            .setBufferSizeInBytes(maxOf(minBuffer, rate * 4 / 2))
            .build()
        var frames = 0L
        try {
            current = track
            var started = false
            PhoneVoice.speak(ctx, p, PhoneVoice.setting(p), sentence) { pcm ->
                if (made != generation.get()) return@speak false
                if (!started) {
                    requestFocus()
                    track.play()
                    started = true
                }
                val wrote = track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                if (wrote < 0) return@speak false
                frames += wrote
                made == generation.get()
            }
            if (!started) return if (made == generation.get()) SpeechFailure(SpeechFailure.Kind.EMPTY, null) else null
            // Let what is buffered finish playing.
            val deadline = System.currentTimeMillis() + frames * 1000L / rate + 1500
            while (made == generation.get() && track.playbackHeadPosition < frames && System.currentTimeMillis() < deadline) {
                Thread.sleep(40)
            }
        } finally {
            current = null
            try {
                track.release()
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun playFromServer(made: Int, sentence: String): SpeechFailure? {
        // In the voice picked in the VoxCtrl desktop app, which shares it with the server.
        val wav = ServerClient(config(), readTimeoutMs = SPEECH_READ_TIMEOUT_MS).speech(sentence, agentVoice = true)
        val pcm = Wav.decode(wav) ?: return SpeechFailure(SpeechFailure.Kind.FORMAT, null)
        if (Wav.isEmptySpeech(pcm)) return SpeechFailure(SpeechFailure.Kind.EMPTY, null)
        if (made != generation.get()) return null
        requestFocus()
        val frames = pcm.data.size / (2 * pcm.channels)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(pcm.sampleRate)
                    .setChannelMask(if (pcm.channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.data.size)
            .build()
        try {
            if (track.write(pcm.data, 0, pcm.data.size) < 0) return SpeechFailure(SpeechFailure.Kind.PLAYBACK, null)
            current = track
            if (made != generation.get()) return null
            track.play()
            val deadline = System.currentTimeMillis() + frames * 1000L / pcm.sampleRate + 1500
            while (made == generation.get() && track.playbackHeadPosition < frames && System.currentTimeMillis() < deadline) {
                Thread.sleep(40)
            }
        } finally {
            current = null
            try {
                track.release()
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun requestFocus() {
        if (focus != null) return
        val request = android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .build()
        audio?.requestAudioFocus(request)
        focus = request
    }

    private fun abandonFocus() {
        focus?.let { audio?.abandonAudioFocusRequest(it) }
        focus = null
    }

    private companion object {
        /** A long sentence in a large voice model on a CPU takes a while. */
        const val SPEECH_READ_TIMEOUT_MS = 60_000
    }
}

/** Why a sentence of a reply was not heard. */
data class SpeechFailure(val kind: Kind, val serverMessage: String?) {
    enum class Kind {
        /** The server refused or failed the speech request; [serverMessage] says why when it did. */
        SERVER,

        /** The server answered with audio this phone cannot play. */
        FORMAT,

        /** Android would not play it. */
        PLAYBACK,

        /** The phone's own voice could not speak it; [serverMessage] holds why, when known. */
        PHONE,

        /**
         * The server sent audio with nothing to hear (a fraction of a second,
         * or silence): its engine could not speak in the voice, most often an
         * uploaded clip it could not clone.
         */
        EMPTY,
    }
}

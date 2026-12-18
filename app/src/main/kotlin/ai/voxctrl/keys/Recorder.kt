package ai.voxctrl.keys

import ai.voxctrl.keys.core.Wav
import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import kotlin.math.sqrt

/**
 * Records the microphone into memory as 16 kHz mono 16-bit PCM, the format
 * the server takes without converting.
 *
 * The audio exists only in this object's buffer. It is never written to
 * storage, and [stop] followed by dropping the object is all it takes to
 * forget it.
 *
 * [onChunk] is called on the recording thread about ten times a second with
 * the number of samples held, the loudness of the latest chunk (0 to 1) and
 * the chunk itself (a copy). [onLimit] is called once, on the same thread, if
 * [MAX_SAMPLES] are held.
 *
 * Hands-free mode sends a recording in parts: [takeAll] hands over what is
 * held and starts the buffer afresh, while the microphone stays open.
 * Positions given to [snapshotRange] count from the start of the recording.
 *
 * In a hands-free conversation with the agent, [echoCancelWanted] moves the
 * recording to the microphone Android uses for calls, with the phone's echo
 * canceller, so the agent's voice is taken out of it; [muted] records
 * silence instead while a reply plays and nothing cancels it. Either way the
 * agent is not heard as the user.
 */
class Recorder(
    private val onChunk: (totalSamples: Int, level: Float, chunk: ShortArray) -> Unit,
    private val onLimit: () -> Unit,
) {
    private val lock = Any()
    private var buffer = ShortArray(Wav.SAMPLE_RATE * 15)
    private var size = 0
    /** Samples handed over by [takeAll]: the recording position of buffer[0]. */
    private var dropped = 0

    @Volatile
    private var running = false
    @Volatile
    private var record: AudioRecord? = null
    private var thread: Thread? = null
    private var canceller: AcousticEchoCanceler? = null

    /** Asked for from the main thread; the recording thread switches microphones within a chunk. */
    @Volatile
    var echoCancelWanted = false

    /** True while the recording comes from the call microphone with the echo canceller on. */
    @Volatile
    var echoCancelled = false
        private set

    /** The call microphone couldn't be opened: don't keep trying. */
    @Volatile
    private var echoUnavailable = false

    /** True while a reply plays with nothing to cancel it: chunks are recorded as silence. */
    @Volatile
    var muted = false

    val samples: Int get() = synchronized(lock) { size }

    /** Starts recording. False when the microphone could not be opened. */
    fun start(): Boolean {
        val audio = open(MediaRecorder.AudioSource.VOICE_RECOGNITION) ?: return false
        record = audio
        running = true
        thread = Thread({ loop(audio) }, "voxctrl-recorder").also { it.start() }
        return true
    }

    /** A started microphone from [source], or null when it can't be opened. */
    @SuppressLint("MissingPermission") // the caller checks RECORD_AUDIO before starting
    private fun open(source: Int): AudioRecord? {
        val minimum = AudioRecord.getMinBufferSize(
            Wav.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minimum <= 0) return null
        val audio = try {
            AudioRecord(
                source,
                Wav.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minimum, Wav.SAMPLE_RATE), // room for half a second
            )
        } catch (_: Exception) {
            return null
        }
        if (audio.state != AudioRecord.STATE_INITIALIZED) {
            audio.release()
            return null
        }
        try {
            audio.startRecording()
        } catch (_: Exception) {
            audio.release()
            return null
        }
        if (audio.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            audio.release()
            return null
        }
        return audio
    }

    /**
     * On the recording thread: move to the call microphone with the echo
     * canceller, or back. The new microphone is opened before the old one
     * closes; if it can't be, recording carries on as it was.
     */
    private fun switchMicrophone(current: AudioRecord, echo: Boolean): AudioRecord {
        val source = if (echo) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val next = open(source)
        if (next == null) {
            if (echo) echoUnavailable = true
            return current
        }
        releaseCanceller()
        try {
            current.stop()
        } catch (_: Exception) {
        }
        current.release()
        record = next
        if (echo) {
            canceller = try {
                if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(next.audioSessionId) else null
            } catch (_: Exception) {
                null
            }
            canceller?.let {
                try {
                    it.enabled = true
                } catch (_: Exception) {
                }
            }
            echoCancelled = canceller?.enabled == true
        }
        return next
    }

    private fun releaseCanceller() {
        canceller?.release()
        canceller = null
        echoCancelled = false
    }

    /** Stops recording and waits for the last chunk. Safe to call twice. */
    fun stop() {
        running = false
        thread?.let {
            if (it !== Thread.currentThread()) {
                try {
                    it.join(1000)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }
        thread = null
        releaseCanceller()
        record?.let {
            try {
                it.stop()
            } catch (_: Exception) {
            }
            it.release()
        }
        record = null
    }

    /** Everything recorded so far, as raw samples. */
    fun snapshotPcm(): ShortArray = synchronized(lock) { buffer.copyOf(size) }

    /** Everything recorded so far, as a WAV file. */
    fun snapshotWav(): ByteArray = synchronized(lock) { Wav.encode(buffer, size) }

    /** Samples [from] until [to], counted from the start of the recording; what is still held of them. */
    fun snapshotRange(from: Int, to: Int): ShortArray = synchronized(lock) {
        val start = (from - dropped).coerceIn(0, size)
        val end = (to - dropped).coerceIn(start, size)
        buffer.copyOfRange(start, end)
    }

    /** Hands over everything held and starts afresh; recording carries on. */
    fun takeAll(): ShortArray = synchronized(lock) { takeLocked(size) }

    /**
     * Hands over what is held up to [position] (counted from the start of
     * the recording) and keeps the rest, which begins the next part.
     */
    fun takeUntil(position: Int): ShortArray = synchronized(lock) { takeLocked((position - dropped).coerceIn(0, size)) }

    private fun takeLocked(count: Int): ShortArray {
        val taken = buffer.copyOf(count)
        System.arraycopy(buffer, count, buffer, 0, size - count)
        size -= count
        dropped += count
        return taken
    }

    private fun loop(first: AudioRecord) {
        var audio = first
        var onCallMic = false
        val chunk = ShortArray(Wav.SAMPLE_RATE / 10)
        while (running) {
            val wanted = echoCancelWanted && !echoUnavailable
            if (wanted != onCallMic) {
                audio = switchMicrophone(audio, wanted)
                onCallMic = wanted && !echoUnavailable
            }
            val read = audio.read(chunk, 0, chunk.size)
            if (read <= 0) {
                if (read < 0) break
                continue
            }
            if (muted) chunk.fill(0, 0, read)
            var total = 0
            var full = false
            synchronized(lock) {
                val take = minOf(read, MAX_SAMPLES - size)
                if (size + take > buffer.size) {
                    buffer = buffer.copyOf(minOf(MAX_SAMPLES, maxOf(buffer.size * 2, size + take)))
                }
                System.arraycopy(chunk, 0, buffer, size, take)
                size += take
                total = size
                full = size >= MAX_SAMPLES
            }
            onChunk(total, level(chunk, read), chunk.copyOf(read))
            if (full) {
                running = false
                onLimit()
            }
        }
    }

    private fun level(chunk: ShortArray, length: Int): Float {
        var sum = 0.0
        for (i in 0 until length) {
            val s = chunk[i].toDouble()
            sum += s * s
        }
        val rms = sqrt(sum / length) / Short.MAX_VALUE
        // Speech sits low on a linear scale; a square root spreads it out.
        return sqrt(rms * 6.0).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        /** Five minutes: about 10 MB as a WAV, well inside the server's default upload limit. */
        const val MAX_SAMPLES = Wav.SAMPLE_RATE * 60 * 5
    }
}

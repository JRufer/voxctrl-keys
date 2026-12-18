package ai.voxctrl.keys.core

import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A recording handed to [ServerClient.transcribeStreaming] while it is being
 * made: the recorder [push]es each chunk as it is read, then [end]s it.
 * [abort] gives the upload up, at once, wherever it is, including a write
 * that a dead network has left waiting.
 *
 * Safe to use from two threads: one pushing, the upload reading.
 */
class AudioFeed {
    private val queue = LinkedBlockingQueue<ShortArray>()
    private val closed = AtomicBoolean(false)

    @Volatile
    private var aborted = false

    @Volatile
    private var drained = false

    @Volatile
    private var onAbort: (() -> Unit)? = null

    /** When the upload last took a chunk to send ([System.nanoTime]). */
    @Volatile
    private var movedAt = System.nanoTime()

    /** True once the upload has sent the last of the recording; see [end]. */
    val sent: Boolean get() = drained

    val isAborted: Boolean get() = aborted

    /**
     * True when the recording has ended and the upload has neither sent all
     * of it nor taken a chunk to send for [STALL_MS]: the connection is as
     * good as dead (a network that went away mid-recording leaves writes
     * waiting for minutes), and the finished recording is better sent anew.
     */
    fun stalled(now: Long = System.nanoTime()): Boolean =
        closed.get() && !aborted && !drained && (now - movedAt) / 1_000_000 >= STALL_MS

    /** Adds a chunk of 16 kHz mono 16-bit samples. Ignored once ended or aborted. */
    fun push(chunk: ShortArray) {
        if (closed.get() || chunk.isEmpty()) return
        queue.put(chunk)
    }

    /** The recording is over: the upload sends the end of the request and waits for the transcript. */
    fun end() {
        if (closed.compareAndSet(false, true)) queue.put(END)
    }

    /** Gives the upload up: it fails as [Failure.UNREACHABLE] and nothing more is sent. */
    fun abort() {
        aborted = true
        closed.set(true)
        queue.put(END)
        onAbort?.invoke()
    }

    /** Called by the upload with what stops it, such as closing its connection. */
    internal fun whenAborted(action: () -> Unit) {
        onAbort = action
        if (aborted) action()
    }

    /** The next chunk, waiting for one; null once the recording has ended. */
    internal fun next(): ShortArray? {
        val chunk = queue.take()
        movedAt = System.nanoTime()
        if (aborted) throw IOException("The upload was given up.")
        return if (chunk === END) null else chunk
    }

    /** Called by the upload once the whole request has gone. */
    internal fun markSent() {
        drained = true
    }

    companion object {
        private val END = ShortArray(0)

        /** How long an ended recording's upload may make no progress before it counts as [stalled]. */
        const val STALL_MS = 8_000L
    }
}

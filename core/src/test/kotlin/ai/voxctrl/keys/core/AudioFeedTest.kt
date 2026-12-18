package ai.voxctrl.keys.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class AudioFeedTest {
    private val later = System.nanoTime() + (AudioFeed.STALL_MS + 1) * 1_000_000

    @Test
    fun chunksComeOutInOrderUntilTheEnd() {
        val feed = AudioFeed()
        feed.push(shortArrayOf(1, 2))
        feed.push(shortArrayOf(3))
        feed.end()
        feed.push(shortArrayOf(4)) // after the end: ignored
        assertArrayEquals(shortArrayOf(1, 2), feed.next())
        assertArrayEquals(shortArrayOf(3), feed.next())
        assertNull(feed.next())
    }

    @Test
    fun anAbortedFeedFailsTheUploadAndStopsIt() {
        val feed = AudioFeed()
        var stopped = false
        feed.whenAborted { stopped = true }
        feed.push(shortArrayOf(1))
        feed.abort()
        assertTrue(stopped)
        try {
            feed.next()
            fail("expected the upload to fail")
        } catch (_: IOException) {
        }
    }

    @Test
    fun anAbortBeforeTheUploadOpensStopsItAsItOpens() {
        val feed = AudioFeed()
        feed.abort()
        var stopped = false
        feed.whenAborted { stopped = true }
        assertTrue(stopped)
    }

    @Test
    fun onlyAnEndedRecordingWhoseUploadStoppedMovingIsStalled() {
        val feed = AudioFeed()
        feed.push(shortArrayOf(1))
        // Still recording: a slow upload catches up later.
        assertFalse(feed.stalled(later))
        feed.end()
        assertFalse(feed.stalled())
        assertTrue(feed.stalled(later))
        feed.next()
        feed.next()
        feed.markSent()
        assertFalse(feed.stalled(later + (AudioFeed.STALL_MS + 1) * 1_000_000))
    }
}

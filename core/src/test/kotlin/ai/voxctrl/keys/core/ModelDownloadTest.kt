package ai.voxctrl.keys.core

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest

/** Downloads from a stand-in for Hugging Face: a redirect carrying the checksum, then the file. */
class ModelDownloadTest {
    private val body = ByteArray(300_000) { (it * 31 + 7).toByte() }.also {
        "GGUF".toByteArray().copyInto(it)
    }
    private val sha = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
    private var model = LocalModels.MOONSHINE_SMALL.copy(bytes = body.size.toLong(), sha256 = null)
    private val dir: File = Files.createTempDirectory("models").toFile()
    private val target = File(dir, "model.gguf")
    private val ranges = mutableListOf<String?>()
    private var statedSha: String? = sha
    private var served: ByteArray = body
    private var cutAfter = Int.MAX_VALUE

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/resolve") { ex ->
            statedSha?.let { ex.responseHeaders.add("X-Linked-Etag", "\"$it\"") }
            ex.responseHeaders.add("Location", "/storage/file")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        createContext("/storage") { ex ->
            val range = ex.requestHeaders.getFirst("Range")
            ranges += range
            val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
            val slice = served.copyOfRange(from, served.size)
            val send = minOf(slice.size, cutAfter)
            ex.sendResponseHeaders(if (from > 0) 206 else 200, slice.size.toLong())
            try {
                ex.responseBody.write(slice, 0, send)
                ex.responseBody.flush()
            } catch (_: Exception) {
            }
            ex.close()
        }
        start()
    }

    private val download = ModelDownload(
        urlFor = { "http://127.0.0.1:${server.address.port}/resolve/${it.file}" },
        allowedHost = { it.host == "127.0.0.1" },
        readTimeoutMs = 2_000,
    )

    @After
    fun stop() {
        server.stop(0)
        dir.deleteRecursively()
    }

    @Test
    fun aWholeCheckedFileIsSavedUnderItsName() {
        val seen = mutableListOf<Long>()
        assertEquals(sha, download.download(model, target, { done, _ -> seen += done }))
        assertArrayEquals(body, target.readBytes())
        assertFalse(File(target.path + ".part").exists())
        assertEquals(body.size.toLong(), seen.last())
        assertEquals(listOf<String?>(null), ranges)
    }

    @Test
    fun aDamagedFileIsRefusedAndThrownAway() {
        served = body.copyOf().also { it[1000] = (it[1000] + 1).toByte() }
        try {
            download.download(model, target, { _, _ -> })
            fail("damaged file accepted")
        } catch (e: ModelDownloadException) {
            assertTrue(e.message!!.contains("Checksum"))
        }
        assertFalse(target.exists())
        assertFalse(File(target.path + ".part").exists())
    }

    @Test
    fun withoutAStatedChecksumSizeAndHeaderStillDecide() {
        statedSha = null
        assertNull(download.download(model, target, { _, _ -> }))
        assertTrue(target.exists())

        target.delete()
        served = body.copyOf().also { "JUNK".toByteArray().copyInto(it) }
        try {
            download.download(model, target, { _, _ -> })
            fail("not a GGUF file, accepted")
        } catch (e: ModelDownloadException) {
            assertEquals("Not a model file", e.message)
        }
    }

    @Test
    fun aDownloadThatStoppedIsResumedWhereItStopped() {
        cutAfter = 100_000
        try {
            download.download(model, target, { _, _ -> })
            fail("short download accepted")
        } catch (_: Exception) {
        }
        val part = File(target.path + ".part")
        assertTrue(part.length() in 1 until body.size.toLong())
        val had = part.length()

        cutAfter = Int.MAX_VALUE
        assertEquals(sha, download.download(model, target, { _, _ -> }))
        assertArrayEquals(body, target.readBytes())
        assertEquals("bytes=$had-", ranges.last())
    }

    @Test
    fun aRedirectAwayFromAllowedHostsIsRefused() {
        val strict = ModelDownload(
            urlFor = { "http://127.0.0.1:${server.address.port}/resolve/${it.file}" },
            allowedHost = { it.path.startsWith("/resolve") },
        )
        try {
            strict.download(model, target, { _, _ -> })
            fail("followed a redirect to a host that is not allowed")
        } catch (e: ModelDownloadException) {
            assertTrue(e.message!!.startsWith("Refused"))
        }
    }

    @Test
    fun aPinnedChecksumDecidesAndAChangedFileIsRefusedUpFront() {
        model = model.copy(sha256 = sha)
        statedSha = null
        assertEquals(sha, download.download(model, target, { _, _ -> }))
        target.delete()

        // Hugging Face says the file is now something else: nothing is downloaded.
        statedSha = "0".repeat(64)
        try {
            download.download(model, target, { _, _ -> })
            fail("a changed file was accepted")
        } catch (e: ModelDownloadException) {
            assertTrue(e.message!!.contains("different"))
        }
        assertEquals(1, ranges.size)

        // Served bytes that do not match the pin, with no checksum stated.
        statedSha = null
        served = body.copyOf().also { it[5] = (it[5] + 1).toByte() }
        try {
            download.download(model, target, { _, _ -> })
            fail("bytes not matching the pinned checksum were accepted")
        } catch (e: ModelDownloadException) {
            assertTrue(e.message!!.contains("Checksum"))
        }
    }

    @Test
    fun checksumHeadersAreRead() {
        assertEquals(sha, ModelDownload.parseSha256("\"$sha\""))
        assertEquals(sha, ModelDownload.parseSha256("W/\"${sha.uppercase()}\""))
        assertNull(ModelDownload.parseSha256("\"abc\""))
        assertNull(ModelDownload.parseSha256(null))
    }
}

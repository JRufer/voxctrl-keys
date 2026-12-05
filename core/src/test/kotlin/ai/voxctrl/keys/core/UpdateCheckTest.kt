package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress

class UpdateCheckTest {
    private fun release(tag: String, extra: String = "", assets: String = defaultAssets(tag)) =
        """{"tag_name":"$tag","draft":false,"prerelease":false,"html_url":"https://github.com/JRufer/voxctrl-keys/releases/tag/$tag",
            "body":"Hermes from the keyboard.\n\n- Reply panel","assets":[$assets]$extra}"""

    private fun defaultAssets(tag: String): String {
        val base = "https://github.com/JRufer/voxctrl-keys/releases/download/$tag"
        val name = "voxctrl-keys-${tag.removePrefix("v")}"
        return """{"name":"$name.apk","size":4200000,"browser_download_url":"$base/$name.apk"},
                  {"name":"$name.apk.sha256","size":90,"browser_download_url":"$base/$name.apk.sha256"}"""
    }

    @Test
    fun versionsCompareAsNumbersNotText() {
        assertTrue(UpdateCheck.isNewer("0.10.0", "0.9.9"))
        assertTrue(UpdateCheck.isNewer("v1.0.0", "0.99.99"))
        assertFalse(UpdateCheck.isNewer("0.5.0", "0.5.0"))
        assertFalse(UpdateCheck.isNewer("0.4.9", "0.5.0"))
        // A pre-release is never offered, and nothing that is not a version is.
        assertFalse(UpdateCheck.isNewer("0.5.0-rc.1", "0.4.0"))
        assertFalse(UpdateCheck.isNewer("nonsense", "0.4.0"))
    }

    @Test
    fun aNewerReleaseWithItsChecksumIsOffered() {
        val update = UpdateCheck.newerRelease(release("v0.6.0"), "0.5.0")
        assertNotNull(update)
        assertEquals("0.6.0", update!!.version)
        assertEquals("https://github.com/JRufer/voxctrl-keys/releases/download/v0.6.0/voxctrl-keys-0.6.0.apk", update.apkUrl)
        assertTrue(update.checksumUrl.endsWith(".apk.sha256"))
        assertEquals(4_200_000L, update.apkBytes)
        assertTrue(update.notes.startsWith("Hermes from the keyboard."))
    }

    @Test
    fun whatCannotBeVerifiedIsNotOffered() {
        assertNull("the same version", UpdateCheck.newerRelease(release("v0.5.0"), "0.5.0"))
        assertNull("a draft", UpdateCheck.newerRelease(release("v0.6.0").replace("\"draft\":false", "\"draft\":true"), "0.5.0"))
        assertNull(
            "a pre-release",
            UpdateCheck.newerRelease(release("v0.6.0").replace("\"prerelease\":false", "\"prerelease\":true"), "0.5.0"),
        )
        val noChecksum = """{"name":"voxctrl-keys-0.6.0.apk","size":1,"browser_download_url":"https://github.com/JRufer/voxctrl-keys/releases/download/v0.6.0/voxctrl-keys-0.6.0.apk"}"""
        assertNull("no checksum", UpdateCheck.newerRelease(release("v0.6.0", assets = noChecksum), "0.5.0"))
        val elsewhere = defaultAssets("v0.6.0").replace("https://github.com/JRufer/voxctrl-keys/", "https://example.com/")
        assertNull("a download from somewhere else", UpdateCheck.newerRelease(release("v0.6.0", assets = elsewhere), "0.5.0"))
        assertNull("not JSON", UpdateCheck.newerRelease("<html>", "0.5.0"))
    }

    @Test
    fun checksumsAreReadAndComputed() {
        val hash = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
        assertEquals(hash, UpdateCheck.parseChecksum("$hash  voxctrl-keys-0.6.0.apk\n"))
        assertEquals(hash, UpdateCheck.parseChecksum(hash.uppercase()))
        assertNull(UpdateCheck.parseChecksum("not a hash"))
        assertEquals(hash, UpdateCheck.sha256("test".byteInputStream()))
    }

    /**
     * GitHub's answer for a release as the release workflow publishes it:
     * the real asset names (`VoxCtrl-Keys-<version>.apk`), sizes as JSON
     * numbers, and the extra fields GitHub sends, in the shape of the answer
     * for the drafts v0.5.5 to v0.6.1.
     */
    private val publishedByTheWorkflow = """
        {"url":"https://api.github.com/repos/JRufer/voxctrl-keys/releases/1","id":1,
         "html_url":"https://github.com/JRufer/voxctrl-keys/releases/tag/v0.6.2",
         "tag_name":"v0.6.2","target_commitish":"367b692","name":"VoxCtrl Keys 0.6.2",
         "draft":false,"immutable":false,"prerelease":false,
         "created_at":"2026-12-05T08:00:00Z","published_at":"2026-12-05T08:05:00Z",
         "assets":[
           {"name":"VoxCtrl-Keys-0.6.2.apk","content_type":"application/vnd.android.package-archive","size":6123456,
            "browser_download_url":"https://github.com/JRufer/voxctrl-keys/releases/download/v0.6.2/VoxCtrl-Keys-0.6.2.apk"},
           {"name":"VoxCtrl-Keys-0.6.2.apk.sha256","content_type":"text/plain","size":89,
            "browser_download_url":"https://github.com/JRufer/voxctrl-keys/releases/download/v0.6.2/VoxCtrl-Keys-0.6.2.apk.sha256"}],
         "body":"## Fixed\r\n\r\n- **Check for updates finds new versions.**"}
    """.trimIndent()

    @Test
    fun aReleaseAsTheWorkflowPublishesItIsOffered() {
        val update = UpdateCheck.newerRelease(publishedByTheWorkflow, "0.6.1")
        assertNotNull(update)
        assertEquals("0.6.2", update!!.version)
        assertEquals("https://github.com/JRufer/voxctrl-keys/releases/download/v0.6.2/VoxCtrl-Keys-0.6.2.apk", update.apkUrl)
        assertEquals("https://github.com/JRufer/voxctrl-keys/releases/download/v0.6.2/VoxCtrl-Keys-0.6.2.apk.sha256", update.checksumUrl)
        assertEquals(6_123_456L, update.apkBytes)
        assertEquals("https://github.com/JRufer/voxctrl-keys/releases/tag/v0.6.2", update.pageUrl)
        // From the version it replaces, and from older ones; never from itself.
        assertNotNull(UpdateCheck.newerRelease(publishedByTheWorkflow, "0.5.4"))
        assertNull(UpdateCheck.newerRelease(publishedByTheWorkflow, "0.6.2"))
    }

    /** A local stand-in for api.github.com answering [status] with [body]. */
    private fun withGitHub(status: Int, body: String, test: (String) -> Unit) {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var userAgent: String? = null
        http.createContext("/repos/JRufer/voxctrl-keys/releases/latest") { exchange ->
            userAgent = exchange.requestHeaders.getFirst("User-Agent")
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        http.start()
        try {
            test("http://127.0.0.1:${http.address.port}/repos/JRufer/voxctrl-keys/releases/latest")
            assertEquals("VoxCtrlKeys/0.6.1", userAgent)
        } finally {
            http.stop(0)
        }
    }

    @Test
    fun checkFindsThePublishedRelease() = withGitHub(200, publishedByTheWorkflow) { url ->
        assertEquals("0.6.2", UpdateCheck.check("0.6.1", url)?.version)
    }

    @Test
    fun noPublishedReleaseIsReportedAsSuch() {
        // What releases/latest answers when every release is a draft or a
        // pre-release, as it did for 0.5.5 to 0.6.1: not "up to date".
        withGitHub(404, """{"message":"Not Found","status":"404"}""") { url ->
            try {
                UpdateCheck.check("0.6.1", url)
                fail("a missing release must not read as up to date")
            } catch (e: UpdateCheck.UpdateException) {
                assertEquals("No published release was found on GitHub.", e.message)
            }
        }
    }
}

package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}

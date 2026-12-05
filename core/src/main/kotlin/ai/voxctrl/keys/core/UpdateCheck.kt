package ai.voxctrl.keys.core

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

/** A newer VoxCtrl Keys on GitHub, and where its files are. */
data class AvailableUpdate(
    val version: String,
    /** The start of the release notes; the rest is on [pageUrl]. */
    val notes: String,
    val pageUrl: String,
    val apkUrl: String,
    /** The `.sha256` file published beside the APK. */
    val checksumUrl: String,
    val apkBytes: Long,
)

/**
 * Checking GitHub for a newer VoxCtrl Keys and fetching it.
 *
 * This is the one piece of the keyboard that talks to anything other than the
 * user's own VoxCtrl server, and it does so only when they press "Check for
 * updates", or once a day after they turn automatic checks on. It sends
 * nothing but the request itself: no identifier, no version history, no
 * device details beyond the `User-Agent` naming this app and its version.
 * See docs/privacy.md.
 */
object UpdateCheck {
    const val LATEST_URL = "https://api.github.com/repos/JRufer/voxctrl-keys/releases/latest"
    private const val NOTES_CHARS = 600
    private const val DOWNLOAD_HOSTS = "github.com"

    class UpdateException(message: String, cause: Throwable? = null) : Exception(message, cause)

    /** `1.4.12` as numbers, or null for anything that is not a plain release version. */
    fun parseVersion(version: String): List<Int>? {
        val parts = version.trim().removePrefix("v").split('.')
        if (parts.size != 3) return null
        return parts.map { it.toIntOrNull()?.takeIf { n -> n >= 0 } ?: return null }
    }

    /** True when [candidate] is a later release than [current]. A pre-release is never newer. */
    fun isNewer(candidate: String, current: String): Boolean {
        val a = parseVersion(candidate) ?: return false
        val b = parseVersion(current.substringBefore('-')) ?: return false
        for (i in 0..2) if (a[i] != b[i]) return a[i] > b[i]
        return false
    }

    /**
     * Reads GitHub's "latest release" answer. Null when it holds nothing
     * newer than [current], is a draft or pre-release, or lacks the APK or
     * its checksum: an update that cannot be verified is not offered.
     */
    fun newerRelease(json: String, current: String): AvailableUpdate? {
        val release = Json.parseObject(json) ?: return null
        if (release["draft"] == true || release["prerelease"] == true) return null
        val version = (release["tag_name"] as? String)?.removePrefix("v") ?: return null
        if (!isNewer(version, current)) return null
        val assets = (release["assets"] as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }
        fun named(suffix: String) = assets.firstOrNull { (it["name"] as? String)?.endsWith(suffix) == true }
        val apk = named(".apk") ?: return null
        val checksum = named(".apk.sha256") ?: return null
        val apkUrl = apk["browser_download_url"] as? String ?: return null
        val checksumUrl = checksum["browser_download_url"] as? String ?: return null
        if (!trusted(apkUrl) || !trusted(checksumUrl)) return null
        val notes = (release["body"] as? String).orEmpty().trim()
        return AvailableUpdate(
            version = version,
            notes = if (notes.length > NOTES_CHARS) notes.take(NOTES_CHARS).trimEnd() + "…" else notes,
            pageUrl = (release["html_url"] as? String)?.takeIf { trusted(it) }
                ?: "https://github.com/JRufer/voxctrl-keys/releases",
            apkUrl = apkUrl,
            checksumUrl = checksumUrl,
            apkBytes = (apk["size"] as? Double)?.toLong() ?: 0L,
        )
    }

    /** Only GitHub's own release addresses are ever downloaded from. */
    private fun trusted(url: String): Boolean =
        url.startsWith("https://$DOWNLOAD_HOSTS/JRufer/voxctrl-keys/")

    /** The hash in a `.sha256` file: its first 64 hex digits, as `sha256sum` writes them. */
    fun parseChecksum(text: String): String? =
        text.trim().split(Regex("\\s+")).firstOrNull()?.lowercase()?.takeIf { it.length == 64 && it.all { c -> c in "0123456789abcdef" } }

    fun sha256(bytes: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = bytes.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Asks GitHub for the latest release; null when this version is the latest. */
    fun check(currentVersion: String, latestUrl: String = LATEST_URL): AvailableUpdate? {
        val body = open(latestUrl, currentVersion, "application/vnd.github+json").use { String(it.readBytes(), Charsets.UTF_8) }
        return newerRelease(body, currentVersion)
    }

    /** The checksum published for [update]. */
    fun fetchChecksum(update: AvailableUpdate, currentVersion: String): String {
        val text = open(update.checksumUrl, currentVersion, "text/plain").use { String(it.readBytes(), Charsets.UTF_8) }
        return parseChecksum(text) ?: throw UpdateException("The update's checksum file could not be read.")
    }

    /**
     * Opens [url] for reading, following GitHub's redirect to where it keeps
     * release files. The caller closes the stream.
     */
    fun open(url: String, currentVersion: String, accept: String = "application/octet-stream"): InputStream {
        var address = url
        repeat(5) {
            val connection = try {
                URI(address).toURL().openConnection() as HttpURLConnection
            } catch (e: Exception) {
                throw UpdateException("The update address is not valid.", e)
            }
            try {
                connection.connectTimeout = 10_000
                connection.readTimeout = 30_000
                connection.instanceFollowRedirects = false
                connection.setRequestProperty("User-Agent", "VoxCtrlKeys/$currentVersion")
                connection.setRequestProperty("Accept", accept)
                when (val status = connection.responseCode) {
                    200 -> return connection.inputStream
                    301, 302, 303, 307, 308 -> {
                        val next = connection.getHeaderField("Location")
                        connection.disconnect()
                        if (next == null || !next.startsWith("https://")) {
                            throw UpdateException("GitHub sent the download somewhere that is not secure.")
                        }
                        address = next
                    }
                    404 -> {
                        connection.disconnect()
                        throw UpdateException("No published release was found on GitHub.")
                    }
                    403, 429 -> {
                        connection.disconnect()
                        throw UpdateException("GitHub is limiting requests from this network. Try again later.")
                    }
                    else -> {
                        connection.disconnect()
                        throw UpdateException("GitHub answered with an error (HTTP $status).")
                    }
                }
            } catch (e: IOException) {
                connection.disconnect()
                throw UpdateException("GitHub could not be reached. Check the connection and try again.", e)
            }
        }
        throw UpdateException("The download was redirected too many times.")
    }
}

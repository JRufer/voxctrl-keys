package ai.voxctrl.keys.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest

class ModelDownloadException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * A file fetched from Hugging Face: a transcription model ([LocalModel]) or
 * one of the files of the on-phone reply voice ([Phonon]).
 */
interface ModelFile {
    /** Where the download starts: always `https://huggingface.co/...`. */
    val url: String

    /** Where it is saved, relative to the models folder ("a.gguf", "phonon-31m-en/config.json"). */
    val path: String

    /** Its exact size; a download of any other size is refused. */
    val bytes: Long

    /** Its SHA-256, when pinned; a download is then accepted only if it matches. */
    val sha256: String?
}

/** What one Download button fetches: one or more [ModelFile]s. */
interface ModelPack {
    /** Stable id, for the settings and the download in progress. */
    val id: String
    val files: List<ModelFile>
    val totalBytes: Long get() = files.sumOf { it.bytes }
}

/**
 * Fetching a [ModelFile] from Hugging Face, only when the user presses
 * Download for it (or, for a reply voice of 256 KB, picks it).
 *
 * The request starts at `https://huggingface.co/<repo>/resolve/<rev>/<file>`,
 * which redirects to Hugging Face's file storage. Redirects are followed by
 * hand so every hop is checked: HTTPS only, and only to Hugging Face's own
 * hosts ([allowedHost]). Nothing is sent but the request itself and a
 * `User-Agent` naming the app; no account, no token. See docs/privacy.md.
 *
 * The file is written beside its final name as `.part` and is only renamed
 * into place once it is whole and checked:
 *
 * - its size is exactly the one pinned ([ModelFile.bytes]);
 * - its SHA-256 matches the one pinned in [ModelFile.sha256], and the one
 *   Hugging Face states for the file (`X-Linked-Etag`, the Git LFS object
 *   id) when the first answer carries it; a stated checksum that differs
 *   from the pinned one is refused before anything is downloaded;
 * - it looks like what its name says ([looksRight]): a `.gguf` begins with
 *   `GGUF`, a `.json` with `{`, a `.safetensors` with its JSON header.
 *
 * A download that stops part way is resumed from where it stopped (a `Range`
 * request) the next time, re-reading the part already saved for the
 * checksum. The VoxCtrl desktop app's `download_file`
 * (crates/voxctrl-inference/src/util.rs) does the same `.part` then rename,
 * without resuming.
 */
class ModelDownload(
    /** Tests point this at a local server; the app never changes it. */
    private val urlFor: (ModelFile) -> String = { it.url },
    private val allowedHost: (URL) -> Boolean = ::allowedHost,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
    private val userAgent: String = "VoxCtrl-Keys",
) {
    /** Bytes saved so far and the total, at most every [PROGRESS_STEP] bytes. */
    fun interface Progress {
        fun update(done: Long, total: Long)
    }

    /**
     * Downloads [model] to [target]. Blocks: call it off the main thread.
     * [cancelled] is asked between reads; a cancelled download keeps its part
     * for next time. Returns the SHA-256 it checked against, or null when
     * none was pinned or stated (size and header still checked).
     */
    fun download(model: ModelFile, target: File, progress: Progress, cancelled: () -> Boolean = { false }): String? {
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        var url = URL(urlFor(model))
        var statedSha: String? = null
        var redirects = 0
        val have = if (part.exists() && part.length() < model.bytes) part.length() else 0L
        if (part.exists() && have == 0L) part.delete()

        while (true) {
            if (!allowedHost(url)) throw ModelDownloadException("Refused to download from ${url.host}")
            val connection = url.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.setRequestProperty("User-Agent", userAgent)
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (have > 0) connection.setRequestProperty("Range", "bytes=$have-")
            try {
                val code = connection.responseCode
                // Hugging Face states the file's SHA-256 on its first answer, the redirect.
                if (statedSha == null) {
                    statedSha = sha256Header(connection)
                    if (statedSha != null && model.sha256 != null && statedSha != model.sha256) {
                        throw ModelDownloadException("Hugging Face now has a different ${model.path}; this version of the app can't use it")
                    }
                }
                when (code) {
                    in 300..399 -> {
                        val location = connection.getHeaderField("Location")
                            ?: throw ModelDownloadException("Redirect without a location")
                        if (++redirects > MAX_REDIRECTS) throw ModelDownloadException("Too many redirects")
                        url = URI(url.toString()).resolve(location).toURL()
                        continue
                    }
                    HttpURLConnection.HTTP_OK, HttpURLConnection.HTTP_PARTIAL -> {
                        val resume = code == HttpURLConnection.HTTP_PARTIAL && have > 0
                        save(connection, part, resume, model, progress, cancelled)
                    }
                    416 -> {
                        // The part is not something the server can continue: start again.
                        part.delete()
                        return download(model, target, progress, cancelled)
                    }
                    404 -> throw ModelDownloadException("${model.path} is no longer on Hugging Face")
                    else -> throw ModelDownloadException("Hugging Face answered $code")
                }
            } finally {
                connection.disconnect()
            }
            break
        }

        if (part.length() != model.bytes) {
            if (part.length() > model.bytes) part.delete()
            throw ModelDownloadException("Got ${part.length()} of ${model.bytes} bytes")
        }
        val sha = sha256(part)
        val expected = model.sha256 ?: statedSha
        if (expected != null && sha != expected) {
            part.delete()
            throw ModelDownloadException("Checksum does not match: the download was damaged")
        }
        if (!looksRight(part, model.path)) {
            part.delete()
            throw ModelDownloadException("Not a model file")
        }
        if (!part.renameTo(target)) throw ModelDownloadException("Could not save the model")
        return expected
    }

    private fun save(
        connection: HttpURLConnection,
        part: File,
        append: Boolean,
        model: ModelFile,
        progress: Progress,
        cancelled: () -> Boolean,
    ) {
        if (!append) part.delete()
        var done = if (append) part.length() else 0L
        var reported = done
        progress.update(done, model.bytes)
        connection.inputStream.use { input ->
            FileOutputStream(part, append).use { out ->
                val buffer = ByteArray(BUFFER)
                while (true) {
                    if (cancelled()) throw ModelDownloadException("Cancelled")
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (done + read > model.bytes) throw ModelDownloadException("The file is larger than expected")
                    out.write(buffer, 0, read)
                    done += read
                    if (done - reported >= PROGRESS_STEP) {
                        reported = done
                        progress.update(done, model.bytes)
                    }
                }
                out.fd.sync()
            }
        }
        progress.update(done, model.bytes)
    }

    companion object {
        const val MAX_REDIRECTS = 5
        private const val BUFFER = 64 * 1024
        private const val PROGRESS_STEP = 1L shl 20

        /**
         * Hugging Face and its file storage: `huggingface.co`, `hf.co` and
         * their subdomains (`cas-bridge.xethub.hf.co`, `cdn-lfs.hf.co`, …).
         * HTTPS only.
         */
        fun allowedHost(url: URL): Boolean {
            if (url.protocol != "https") return false
            val host = url.host.lowercase()
            return listOf("huggingface.co", "hf.co").any { host == it || host.endsWith(".$it") }
        }

        /** The 64 hex digits of `X-Linked-Etag` (Git LFS's SHA-256), or null. */
        fun sha256Header(connection: HttpURLConnection): String? =
            parseSha256(connection.getHeaderField("X-Linked-Etag"))

        fun parseSha256(value: String?): String? {
            val bare = value?.trim()?.removePrefix("W/")?.trim('"')?.lowercase() ?: return null
            return bare.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
        }

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(BUFFER)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        fun isGguf(file: File): Boolean = file.inputStream().use { input ->
            val head = ByteArray(4)
            input.read(head) == 4 && String(head, Charsets.US_ASCII) == "GGUF"
        }

        /**
         * Whether [file] is what a file called [name] should be. Anything but
         * a `.gguf`, `.json` or `.safetensors` is refused.
         */
        fun looksRight(file: File, name: String): Boolean = when (name.substringAfterLast('.')) {
            "gguf" -> isGguf(file)
            "json" -> file.inputStream().use { input ->
                generateSequence { input.read().takeIf { it >= 0 } }.firstOrNull { it.toChar() !in " \t\r\n" } == '{'.code
            }
            // An 8-byte little-endian header length, then that many bytes of JSON.
            "safetensors" -> file.inputStream().use { input ->
                val head = ByteArray(9)
                if (input.read(head) != 9) return@use false
                val length = (0 until 8).fold(0L) { acc, i -> acc or ((head[i].toLong() and 0xff) shl (8 * i)) }
                length in 2..(file.length() - 8) && head[8] == '{'.code.toByte()
            }
            else -> false
        }
    }
}

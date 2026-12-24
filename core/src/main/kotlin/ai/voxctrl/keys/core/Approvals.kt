package ai.voxctrl.keys.core

import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.util.Base64

/**
 * Signed approvals: Vox AI server builds trusted without an app release, by
 * the same rules as the desktop app's `voxagent_client::approvals`
 * (docs/protocol.md "Signed approvals").
 *
 * The list is one public file on GitHub ([URL]): JSON followed by an SSH
 * signature (`ssh-keygen -Y sign`) over its exact text, by a key that is
 * part of this app ([publishedKeys]). It approves builds until it expires,
 * can withdraw a build for good (also one built in), and is only ever
 * replaced by one with a higher serial. Without an answer from GitHub the
 * builds in the app and the kept list still work.
 *
 * An approved build still has to pass every other check in [Tdx].
 */
class Approvals(
    /** Where the newest list is kept. */
    private val file: File,
    private val keys: List<String> = publishedKeys(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** A list whose signature and form checked out. Times are Unix seconds. */
    data class ApprovedList(
        val serial: Long,
        val issued: Long,
        val expires: Long,
        val builds: List<Tdx.Measurement>,
        val withdrawn: List<String>,
    )

    /** When the list was last asked for ([clock]); null before the first time. */
    private var tried: Long? = null

    /** The newest list seen, if its signature still checks out. */
    fun kept(): ApprovedList? = runCatching { read(file.readText(), keys) }.getOrNull()

    /** The builds to trust now: [builtIn] and the kept list's while it is good, without the withdrawn ones. */
    fun apply(builtIn: List<Tdx.Measurement>): List<Tdx.Measurement> {
        val list = kept() ?: return builtIn
        val approved = if (clock() / 1000 < list.expires) list.builds else emptyList()
        return (builtIn + approved).filterNot { b ->
            b.composeHash != null && list.withdrawn.any { it.equals(b.composeHash.trim(), ignoreCase = true) }
        }
    }

    /**
     * Asks for the list with [fetch] when it is time to: twice a day, or at
     * once with [unknown] (the server runs a build on no list). True when a
     * newer list was kept. A failure changes nothing.
     */
    @Synchronized
    fun refresh(unknown: Boolean, fetch: () -> String?): Boolean {
        val now = clock()
        if (keys.isEmpty()) return false
        if (!unknown && now - file.lastModified() in 0 until FRESH_MS) return false
        val wait = if (unknown) RETRY_UNKNOWN_MS else RETRY_MS
        tried?.let { if (now - it in 0 until wait) return false }
        tried = now
        return keep(fetch() ?: return false)
    }

    /** Keeps [text] when it is signed and newer than the kept list; the same list again only marks it as fresh. */
    private fun keep(text: String): Boolean {
        val list = runCatching { read(text, keys) }.getOrNull() ?: return false
        if (list.issued > clock() / 1000 + DAY_S) return false
        val kept = kept()
        val newer = kept == null || list.serial > kept.serial
        if (!newer && kept != list) return false
        val part = File(file.path + ".part")
        val written = runCatching {
            part.writeText(text)
            part.renameTo(file) && file.setLastModified(clock())
        }.getOrDefault(false)
        return written && newer
    }

    companion object {
        /** The list's public address. */
        const val URL = "https://raw.githubusercontent.com/JRufer/voxagent-client/main/approvals/current.txt"

        /** Longer than any list; a bigger answer is not read. */
        const val MAX_BYTES = 64 * 1024

        /** What the signature must say it is for. */
        private const val NAMESPACE = "voxagent-approvals"

        /** The longest a list may be good for. */
        private const val MAX_DAYS = 120
        private const val DAY_S = 86_400L
        private const val FRESH_MS = 12 * 60 * 60 * 1000L
        private const val RETRY_MS = 60 * 60 * 1000L
        private const val RETRY_UNKNOWN_MS = 30 * 1000L

        private const val SIG_BEGIN = "-----BEGIN SSH SIGNATURE-----"
        private const val SIG_END = "-----END SSH SIGNATURE-----"

        /** The public keys that may sign (`approval_keys.txt`, as in the `voxagent-client` crate). */
        fun publishedKeys(): List<String> =
            Approvals::class.java.getResourceAsStream("/voxagent/approval_keys.txt")
                ?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
                .lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

        /**
         * Reads a published list: its signature by one of [keys], then its
         * form. Does not look at the clock. Throws [TdxException] with the
         * reason.
         */
        fun read(text: String, keys: List<String>): ApprovedList {
            val at = text.indexOf("\n$SIG_BEGIN\n")
            if (at < 0) throw TdxException("the list has no signature")
            val message = text.substring(0, at + 1)
            verify(message.toByteArray(Charsets.UTF_8), text.substring(at + 1), keys)
            val doc = Json.parseObject(message) ?: throw TdxException("the list could not be read")
            return parse(doc)
        }

        private fun parse(doc: Map<String, Any?>): ApprovedList {
            fun bad(): Nothing = throw TdxException("the list could not be read")
            fun hex(v: Any?, size: Int): String =
                (v as? String)?.takeIf { s -> s.length == size && s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } }
                    ?: throw TdxException("an entry on the list is incomplete")
            fun time(v: Any?): Long =
                (v as? String)?.let { runCatching { OffsetDateTime.parse(it).toEpochSecond() }.getOrNull() } ?: bad()
            if (doc["version"] != 1.0) throw TdxException("unknown list version")
            val serial = (doc["serial"] as? Double)?.takeIf { it in 0.0..4294967295.0 && it % 1.0 == 0.0 }?.toLong() ?: bad()
            val issued = time(doc["issued"])
            val expires = time(doc["expires"])
            if (expires <= issued || expires - issued > MAX_DAYS * DAY_S) {
                throw TdxException("the list must expire within $MAX_DAYS days")
            }
            val builds = (doc["builds"] as? List<*> ?: bad()).map { item ->
                val m = item as? Map<*, *> ?: bad()
                Tdx.Measurement(
                    name = m["name"] as? String ?: bad(),
                    mrtd = hex(m["mrtd"], 96),
                    rtmr0 = hex(m["rtmr0"], 96),
                    rtmr1 = hex(m["rtmr1"], 96),
                    rtmr2 = hex(m["rtmr2"], 96),
                    rtmr3 = m["rtmr3"]?.let { hex(it, 96) },
                    // Without it an entry would approve any app on that machine image.
                    composeHash = hex(m["compose_hash"], 64),
                )
            }
            val withdrawn = if ("withdrawn" in doc) (doc["withdrawn"] as? List<*> ?: bad()).map { hex(it, 64) } else emptyList()
            return ApprovedList(serial, issued, expires, builds, withdrawn)
        }

        /**
         * Checks an armored SSH signature (OpenSSH's PROTOCOL.sshsig) by one
         * of [keys] over [message]. Ed25519 keys, plain or on a security key
         * (then with a touch).
         */
        private fun verify(message: ByteArray, armored: String, keys: List<String>) {
            fun bad(): Nothing = throw TdxException("the list's signature could not be read")
            val body = armored.trim()
            if (!body.startsWith(SIG_BEGIN) || !body.endsWith(SIG_END)) bad()
            val base64 = body.removePrefix(SIG_BEGIN).removeSuffix(SIG_END).filterNot { it.isWhitespace() }
            val blob = Wire(runCatching { Base64.getDecoder().decode(base64) }.getOrNull() ?: bad())
            if (!blob.take(6).contentEquals("SSHSIG".toByteArray()) || !blob.take(4).contentEquals(byteArrayOf(0, 0, 0, 1))) bad()
            val key = blob.string()
            val namespace = blob.string()
            val reserved = blob.string()
            val hash = blob.string()
            val signature = Wire(blob.string())
            if (!blob.done) bad()
            if (String(namespace) != NAMESPACE || String(hash) != "sha512") {
                throw TdxException("the list's signature is for something else")
            }
            val known = keys.any { line ->
                val encoded = line.split(' ').getOrNull(1) ?: return@any false
                runCatching { Base64.getDecoder().decode(encoded) }.getOrNull()?.contentEquals(key) == true
            }
            if (!known) throw TdxException("the list is signed by a key this app does not know")

            var signed = "SSHSIG".toByteArray()
            for (part in listOf(namespace, reserved, hash, digest("SHA-512", message))) {
                signed += ByteBuffer.allocate(4).putInt(part.size).array() + part
            }
            val public = Wire(key)
            val kind = String(public.string())
            val point = public.string()
            if (String(signature.string()) != kind) bad()
            val sig = signature.string()
            when (kind) {
                "ssh-ed25519" -> Unit
                // PROTOCOL.u2f: the security key signs hashes, its flags and its counter.
                "sk-ssh-ed25519@openssh.com" -> {
                    val application = public.string()
                    val flagsCounter = signature.take(5)
                    if (flagsCounter[0].toInt() and 1 == 0) {
                        throw TdxException("the list was signed without touching the security key")
                    }
                    signed = digest("SHA-256", application) + flagsCounter + digest("SHA-256", signed)
                }
                else -> throw TdxException("the list is signed with an unsupported kind of key")
            }
            if (!public.done || !signature.done || point.size != 32 || sig.size != 64) bad()
            val good = runCatching {
                Ed25519Signer().run {
                    init(false, Ed25519PublicKeyParameters(point, 0))
                    update(signed, 0, signed.size)
                    verifySignature(sig)
                }
            }.getOrDefault(false)
            if (!good) throw TdxException("the list's signature does not match its text")
        }

        private fun digest(name: String, bytes: ByteArray) = MessageDigest.getInstance(name).digest(bytes)

        /** SSH's wire format, read from the front. */
        private class Wire(private val b: ByteArray) {
            private var at = 0
            val done: Boolean get() = at == b.size

            fun take(n: Int): ByteArray {
                if (n < 0 || b.size - at < n) throw TdxException("the list's signature could not be read")
                return b.copyOfRange(at, at + n).also { at += n }
            }

            fun string(): ByteArray = take(ByteBuffer.wrap(take(4)).int)
        }
    }
}

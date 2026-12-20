package ai.voxctrl.keys.core

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Getting a hosted agent's data key to a new device without the service ever
 * holding it, byte for byte as `voxagent_crypto::devices` does it
 * (JRufer/voxagent-client; `vectors/v1.json` → `devices`, checked by
 * `DeviceCodesTest`).
 *
 * - **Recovery code.** 128 random bits shown once as 26 characters in groups
 *   of four. HKDF-SHA256 (salt `voxagent/v1/recovery`, info `recovery key
 *   pair`) makes the 32-byte seed of the `recovery` X-Wing key pair the data
 *   key is wrapped to.
 * - **Pairing code.** A new device shows the first 60 bits of
 *   SHA-256(`voxagent/v1/pairing` ‖ its public key) as 12 characters; a device
 *   that has the key wraps it only to the waiting key whose code matches.
 *
 * Crockford's base32 (no I, L, O or U); typing ignores case, spaces and
 * dashes, and reads I/L as 1 and O as 0.
 */
object DeviceCodes {
    const val RECOVERY_HOLDER = "recovery"
    const val RECOVERY_BYTES = 16
    const val RECOVERY_CHARS = 26
    const val PAIRING_CHARS = 12

    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    fun encode(bytes: ByteArray, chars: Int): String {
        val out = StringBuilder(chars)
        var buf = 0L
        var bits = 0
        for (b in bytes) {
            if (out.length == chars) return out.toString()
            buf = (buf shl 8) or (b.toLong() and 0xff)
            bits += 8
            while (bits >= 5 && out.length < chars) {
                bits -= 5
                out.append(ALPHABET[((buf shr bits) and 31).toInt()])
            }
            buf = buf and ((1L shl bits) - 1)
        }
        if (bits > 0 && out.length < chars) out.append(ALPHABET[((buf shl (5 - bits)) and 31).toInt()])
        return out.toString()
    }

    /** Typed text as code characters, or null when something else is in it. */
    fun normalise(typed: String): String? {
        val out = StringBuilder()
        for (raw in typed) {
            val c = when (val u = raw.uppercaseChar()) {
                ' ', '-', '\t' -> continue
                'I', 'L' -> '1'
                'O' -> '0'
                else -> if (u in ALPHABET) u else return null
            }
            out.append(c)
        }
        return out.toString()
    }

    private fun decode(chars: String): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        var buf = 0L
        var bits = 0
        for (c in chars) {
            val v = ALPHABET.indexOf(c).takeIf { it >= 0 } ?: return null
            buf = (buf shl 5) or v.toLong()
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out.write(((buf shr bits) and 0xff).toInt())
                buf = buf and ((1L shl bits) - 1)
            }
        }
        return out.toByteArray()
    }

    private fun grouped(s: String) = s.chunked(4).joinToString("-")

    /** A new recovery code, as shown to the user. */
    fun newRecoveryCode(random: SecureRandom = SecureRandom()): String {
        val b = ByteArray(RECOVERY_BYTES).also { random.nextBytes(it) }
        return try {
            recoveryCodeFromBytes(b)
        } finally {
            b.fill(0)
        }
    }

    fun recoveryCodeFromBytes(bytes: ByteArray): String {
        require(bytes.size == RECOVERY_BYTES)
        return grouped(encode(bytes, RECOVERY_CHARS))
    }

    /**
     * The seed of the recovery key pair for a typed code, to pass as
     * `recipientIkm` to [VoxagentCrypto.unwrap] or [VoxagentCrypto.derivePublicKey].
     * Null when [typed] is not a recovery code.
     */
    fun recoverySeed(typed: String): ByteArray? {
        val chars = normalise(typed)?.takeIf { it.length == RECOVERY_CHARS } ?: return null
        val bytes = decode(chars)?.takeIf { it.size == RECOVERY_BYTES } ?: return null
        return try {
            ByteArray(32).also {
                HKDFBytesGenerator(SHA256Digest()).apply {
                    init(HKDFParameters(bytes, "voxagent/v1/recovery".toByteArray(), "recovery key pair".toByteArray()))
                    generateBytes(it, 0, 32)
                }
            }
        } finally {
            bytes.fill(0)
        }
    }

    /** The pairing code a new device shows for its public key. */
    fun pairingCode(publicKey: ByteArray): String {
        val h = MessageDigest.getInstance("SHA-256")
        h.update("voxagent/v1/pairing".toByteArray())
        h.update(publicKey)
        return grouped(encode(h.digest(), PAIRING_CHARS))
    }

    /** Whether [typed] is the pairing code of [publicKey]. */
    fun pairingCodeMatches(typed: String, publicKey: ByteArray): Boolean {
        val want = pairingCode(publicKey).replace("-", "").toByteArray()
        val got = normalise(typed)?.toByteArray() ?: return false
        return MessageDigest.isEqual(got, want)
    }
}

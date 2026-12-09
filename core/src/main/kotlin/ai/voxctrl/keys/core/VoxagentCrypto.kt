package ai.voxctrl.keys.core

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.hpke.HPKE
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

/** A sealed message that would not open: wrong key, wrong session, tampered or replayed. */
open class SealedException(message: String) : Exception(message)

/**
 * The formats of a hosted agent's end-to-end encryption, byte for byte as
 * the voxagent-crypto crate writes them (JRufer/voxagent-client,
 * docs/protocol.md "Hosted agents" → "Sealed transport"). The crate's
 * `vectors/v1.json` is checked by `VoxagentCryptoTest`.
 *
 * Public-key encryption is HPKE (RFC 9180) base mode with the X-Wing KEM
 * (ML-KEM-768 + X25519), HKDF-SHA256 and ChaCha20-Poly1305, from Bouncy
 * Castle. Everything else is XChaCha20-Poly1305.
 */
object VoxagentCrypto {
    /** The HPKE suite: X-Wing, HKDF-SHA256, ChaCha20-Poly1305. */
    fun hpke() = HPKE(HPKE.mode_base, HPKE.kem_X_WING, HPKE.kdf_HKDF_SHA256, HPKE.aead_CHACHA20_POLY1305)

    const val PUBLIC_KEY_LEN = 1216
    const val ENC_LEN = 1120

    // ── Sealed frames ────────────────────────────────────────────────────────

    /** Which way a sealed frame goes; part of its nonce and its associated data. */
    enum class Direction(val byte: Int) { CLIENT_TO_SERVER(1), SERVER_TO_CLIENT(2) }

    fun sealedNonce(dir: Direction, n: Long): ByteArray =
        ByteArray(24).also {
            it[0] = dir.byte.toByte()
            ByteBuffer.wrap(it, 16, 8).putLong(n)
        }

    fun sealedAad(dir: Direction, sid: String, n: Long): ByteArray {
        val s = sid.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(SEALED_LABEL.size + 1 + 2 + s.size + 8)
            .put(SEALED_LABEL).put(dir.byte.toByte()).putShort(s.size.toShort()).put(s).putLong(n)
            .array()
    }

    fun seal(key: ByteArray, dir: Direction, sid: String, n: Long, plaintext: ByteArray): ByteArray =
        xchacha(true, key, sealedNonce(dir, n), sealedAad(dir, sid, n), plaintext)

    fun open(key: ByteArray, dir: Direction, sid: String, n: Long, ciphertext: ByteArray): ByteArray =
        xchacha(false, key, sealedNonce(dir, n), sealedAad(dir, sid, n), ciphertext)

    // ── Session handshake ────────────────────────────────────────────────────

    /** What the enclave's quote must carry: SHA-256(nonce ‖ enclave key ‖ build id). */
    fun reportData(nonce: ByteArray, enclavePublicKey: ByteArray, buildId: String): ByteArray =
        MessageDigest.getInstance("SHA-256").run {
            update(nonce)
            update(enclavePublicKey)
            update(buildId.toByteArray(Charsets.UTF_8))
            digest()
        }

    /** The HPKE `info` that binds the session to its id, the client's nonce and the quote. */
    fun sessionInfo(sid: String, nonce: ByteArray, reportData: ByteArray): ByteArray {
        val s = sid.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(SESSION_LABEL.size + 2 + s.size + nonce.size + reportData.size)
            .put(SESSION_LABEL).putShort(s.size.toShort()).put(s).put(nonce).put(reportData)
            .array()
    }

    /** The client's half of a session: the message for `/v2/session/{sid}/open` and the two directions' keys. */
    class ClientOpen(val message: ByteArray, val c2s: ByteArray, val s2c: ByteArray)

    /**
     * Seals [sessionOpenJson] (`{"access_token","keys"}`) to the enclave's
     * key and derives the session keys. [randomness] (64 bytes) is for the
     * test vectors only; normally it is drawn fresh.
     */
    fun clientOpen(
        enclavePublicKey: ByteArray,
        info: ByteArray,
        sessionOpenJson: ByteArray,
        randomness: ByteArray? = null,
    ): ClientOpen {
        if (enclavePublicKey.size != PUBLIC_KEY_LEN) throw SealedException("The agent's key has the wrong length.")
        val h = hpke()
        val pk = try {
            h.deserializePublicKey(enclavePublicKey)
        } catch (e: Exception) {
            throw SealedException("The agent's key is not valid.")
        }
        val ctx = if (randomness == null) h.setupBaseS(pk, info) else h.setupBaseS(pk, info, randomness)
        val ct = ctx.seal(EMPTY, sessionOpenJson)
        return ClientOpen(
            ctx.encapsulation + ct,
            ctx.export("voxagent/v1/c2s".toByteArray(), 32),
            ctx.export("voxagent/v1/s2c".toByteArray(), 32),
        )
    }

    /** The JSON the handshake seals: the access token and the content keys released to the enclave (none, for now). */
    fun sessionOpenJson(accessToken: String, keys: List<Pair<Int, ByteArray>> = emptyList()): ByteArray {
        val released = keys.joinToString(",") { (version, dek) ->
            "{\"key_version\":$version,\"dek\":${Json.quote(java.util.Base64.getEncoder().encodeToString(dek))}}"
        }
        return "{\"access_token\":${Json.quote(accessToken)},\"keys\":[$released]}".toByteArray(Charsets.UTF_8)
    }

    // ── Wrapped keys ─────────────────────────────────────────────────────────

    fun wrapInfo(user: UUID, keyVersion: Int, holder: String): ByteArray {
        val h = holder.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(WRAP_LABEL.size + 16 + 2 + h.size)
            .put(WRAP_LABEL).put(uuidBytes(user)).putShort(keyVersion.toShort()).put(h)
            .array()
    }

    /** A content key sealed to [recipientPublicKey]: enc ‖ ct (1168 bytes). */
    fun wrap(
        recipientPublicKey: ByteArray,
        user: UUID,
        keyVersion: Int,
        holder: String,
        dek: ByteArray,
        randomness: ByteArray? = null,
    ): ByteArray {
        val h = hpke()
        val pk = h.deserializePublicKey(recipientPublicKey)
        val info = wrapInfo(user, keyVersion, holder)
        val ctx = if (randomness == null) h.setupBaseS(pk, info) else h.setupBaseS(pk, info, randomness)
        return ctx.encapsulation + ctx.seal(EMPTY, dek)
    }

    /** Opens a wrapped content key with the key pair derived from [recipientIkm]. */
    fun unwrap(recipientIkm: ByteArray, user: UUID, keyVersion: Int, holder: String, wrapped: ByteArray): ByteArray {
        if (wrapped.size != ENC_LEN + 32 + 16) throw SealedException("A wrapped key has the wrong length.")
        val h = hpke()
        val pair = h.deriveKeyPair(recipientIkm)
        val dek = try {
            h.setupBaseR(wrapped.copyOfRange(0, ENC_LEN), pair, wrapInfo(user, keyVersion, holder))
                .open(EMPTY, wrapped.copyOfRange(ENC_LEN, wrapped.size))
        } catch (e: Exception) {
            throw SealedException("The wrapped key would not open.")
        }
        if (dek.size != 32) throw SealedException("The wrapped key would not open.")
        return dek
    }

    /** The X-Wing public key for [ikm] (HPKE DeriveKeyPair). */
    fun derivePublicKey(ikm: ByteArray): ByteArray = hpke().run { serializePublicKey(deriveKeyPair(ikm).public) }

    // ── Stored content ───────────────────────────────────────────────────────

    fun contentSubkey(dek: ByteArray, table: String): ByteArray =
        ByteArray(32).also {
            HKDFBytesGenerator(SHA256Digest()).apply {
                init(HKDFParameters(dek, null, "voxagent/v1/$table".toByteArray()))
                generateBytes(it, 0, 32)
            }
        }

    fun contentAad(user: UUID, table: String, row: UUID, keyVersion: Int): ByteArray {
        val t = table.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(AAD_LABEL.size + 16 + 1 + t.size + 16 + 2)
            .put(AAD_LABEL).put(uuidBytes(user)).put(t.size.toByte()).put(t).put(uuidBytes(row))
            .putShort(keyVersion.toShort())
            .array()
    }

    /** `0x01 ‖ key_version ‖ nonce(24) ‖ ciphertext+tag`. */
    fun contentSeal(
        dek: ByteArray,
        keyVersion: Int,
        user: UUID,
        table: String,
        row: UUID,
        nonce: ByteArray,
        plaintext: ByteArray,
    ): ByteArray {
        val ct = xchacha(true, contentSubkey(dek, table), nonce, contentAad(user, table, row, keyVersion), plaintext)
        return ByteBuffer.allocate(3 + 24 + ct.size).put(1).putShort(keyVersion.toShort()).put(nonce).put(ct).array()
    }

    fun contentOpen(dek: ByteArray, user: UUID, table: String, row: UUID, blob: ByteArray): ByteArray {
        if (blob.size < 3 + 24 + 16 || blob[0].toInt() != 1) throw SealedException("Unknown content format.")
        val keyVersion = ((blob[1].toInt() and 0xff) shl 8) or (blob[2].toInt() and 0xff)
        return xchacha(
            false,
            contentSubkey(dek, table),
            blob.copyOfRange(3, 27),
            contentAad(user, table, row, keyVersion),
            blob.copyOfRange(27, blob.size),
        )
    }

    // ── XChaCha20-Poly1305 ───────────────────────────────────────────────────

    /** XChaCha20-Poly1305: HChaCha20 makes a subkey from the first 16 nonce bytes, then RFC 8439 with the last 8. */
    fun xchacha(encrypt: Boolean, key: ByteArray, nonce: ByteArray, aad: ByteArray, input: ByteArray): ByteArray {
        require(key.size == 32 && nonce.size == 24)
        val subkey = hchacha20(key, nonce.copyOfRange(0, 16))
        val shortNonce = ByteArray(12).also { System.arraycopy(nonce, 16, it, 4, 8) }
        val aead = ChaCha20Poly1305()
        aead.init(encrypt, AEADParameters(KeyParameter(subkey), 128, shortNonce, aad))
        val out = ByteArray(aead.getOutputSize(input.size))
        return try {
            val len = aead.processBytes(input, 0, input.size, out, 0)
            val total = len + aead.doFinal(out, len)
            if (total == out.size) out else out.copyOf(total)
        } catch (e: Exception) {
            throw SealedException("A sealed message would not open.")
        } finally {
            subkey.fill(0)
        }
    }

    /** HChaCha20 (draft-irtf-cfrg-xchacha, section 2.2). */
    fun hchacha20(key: ByteArray, nonce16: ByteArray): ByteArray {
        val s = IntArray(16)
        s[0] = 0x61707865
        s[1] = 0x3320646e
        s[2] = 0x79622d32
        s[3] = 0x6b206574
        for (i in 0 until 8) s[4 + i] = le32(key, 4 * i)
        for (i in 0 until 4) s[12 + i] = le32(nonce16, 4 * i)
        repeat(10) {
            quarter(s, 0, 4, 8, 12)
            quarter(s, 1, 5, 9, 13)
            quarter(s, 2, 6, 10, 14)
            quarter(s, 3, 7, 11, 15)
            quarter(s, 0, 5, 10, 15)
            quarter(s, 1, 6, 11, 12)
            quarter(s, 2, 7, 8, 13)
            quarter(s, 3, 4, 9, 14)
        }
        val out = ByteArray(32)
        for (i in 0 until 4) putLe32(out, 4 * i, s[i])
        for (i in 0 until 4) putLe32(out, 16 + 4 * i, s[12 + i])
        s.fill(0)
        return out
    }

    private fun quarter(s: IntArray, a: Int, b: Int, c: Int, d: Int) {
        s[a] += s[b]; s[d] = Integer.rotateLeft(s[d] xor s[a], 16)
        s[c] += s[d]; s[b] = Integer.rotateLeft(s[b] xor s[c], 12)
        s[a] += s[b]; s[d] = Integer.rotateLeft(s[d] xor s[a], 8)
        s[c] += s[d]; s[b] = Integer.rotateLeft(s[b] xor s[c], 7)
    }

    private fun le32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xff) or ((b[off + 1].toInt() and 0xff) shl 8) or
            ((b[off + 2].toInt() and 0xff) shl 16) or ((b[off + 3].toInt() and 0xff) shl 24)

    private fun putLe32(b: ByteArray, off: Int, v: Int) {
        b[off] = v.toByte()
        b[off + 1] = (v ushr 8).toByte()
        b[off + 2] = (v ushr 16).toByte()
        b[off + 3] = (v ushr 24).toByte()
    }

    fun uuidBytes(u: UUID): ByteArray =
        ByteBuffer.allocate(16).putLong(u.mostSignificantBits).putLong(u.leastSignificantBits).array()

    private val EMPTY = ByteArray(0)
    private val SEALED_LABEL = "voxagent/v1/sealed".toByteArray()
    private val SESSION_LABEL = "voxagent/v1/session".toByteArray()
    private val WRAP_LABEL = "voxagent/v1/wrap".toByteArray()
    private val AAD_LABEL = "voxagent/v1/aad".toByteArray()
}

/**
 * Counters seen in one direction of a sealed session, so a frame is opened at
 * most once (voxagent-crypto `ReplayWindow`): anything above the highest
 * seen, or within [WINDOW] below it and not seen yet.
 */
class ReplayWindow {
    private var top = -1L
    private val seen = java.util.BitSet(WINDOW)

    @Synchronized
    fun check(n: Long): Boolean = when {
        n < 0 -> false
        top < 0 || n > top -> true
        else -> top - n < WINDOW && !seen[(top - n).toInt()]
    }

    @Synchronized
    fun accept(n: Long) {
        if (!check(n)) throw SealedException("A sealed message was replayed.")
        if (top >= 0 && n <= top) {
            seen.set((top - n).toInt())
            return
        }
        val shift = if (top < 0) WINDOW.toLong() else n - top
        if (shift >= WINDOW) {
            seen.clear()
        } else {
            for (i in WINDOW - 1 downTo 0) {
                val from = i - shift.toInt()
                seen[i] = from >= 0 && seen[from]
            }
        }
        top = n
        seen.set(0)
    }

    companion object {
        const val WINDOW = 1024
    }
}

package ai.voxctrl.keys.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

/**
 * The voxagent-crypto test vectors (JRufer/voxagent-client at ec5c042,
 * crates/voxagent-crypto/vectors/v1.json), copied to
 * src/test/resources/voxagent/v1.json. Every ciphertext is reproduced and
 * every sealed value opened, as that crate's README asks of other clients.
 */
class VoxagentCryptoTest {
    private val vectors: Map<String, Any?> =
        Json.parseObject(javaClass.getResource("/voxagent/v1.json")!!.readText())!!

    @Suppress("UNCHECKED_CAST")
    private fun list(key: String) = vectors[key] as List<Map<String, Any?>>

    private fun Map<String, Any?>.bytes(key: String): ByteArray = hex(this[key] as String)
    private fun Map<String, Any?>.str(key: String) = this[key] as String
    private fun Map<String, Any?>.int(key: String) = (this[key] as Double).toInt()

    @Test
    fun vectorsAreVersionOne() {
        assertEquals(1, (vectors["version"] as Double).toInt())
    }

    @Test
    fun contentIsReproducedAndOpened() {
        val content = list("content")
        assertEquals(4, content.size)
        for (v in content) {
            val user = UUID.fromString(v.str("user_id"))
            val row = UUID.fromString(v.str("row_id"))
            val table = v.str("table")
            val kv = v.int("key_version")
            assertArrayEquals(table, v.bytes("subkey"), VoxagentCrypto.contentSubkey(v.bytes("dek"), table))
            assertArrayEquals(table, v.bytes("aad"), VoxagentCrypto.contentAad(user, table, row, kv))
            val sealed = VoxagentCrypto.contentSeal(v.bytes("dek"), kv, user, table, row, v.bytes("nonce"), v.bytes("plaintext"))
            assertArrayEquals(table, v.bytes("ciphertext"), sealed)
            assertArrayEquals(table, v.bytes("plaintext"), VoxagentCrypto.contentOpen(v.bytes("dek"), user, table, row, sealed))
            // Bound to its row: another row's id does not open it.
            assertRefused { VoxagentCrypto.contentOpen(v.bytes("dek"), user, table, user, sealed) }
        }
    }

    @Test
    fun sealedFramesAreReproducedAndOpened() {
        val sealed = list("sealed")
        assertEquals(3, sealed.size)
        for (v in sealed) {
            val dir = if (v.int("direction") == 1) VoxagentCrypto.Direction.CLIENT_TO_SERVER else VoxagentCrypto.Direction.SERVER_TO_CLIENT
            val n = v.int("n").toLong()
            val sid = v.str("sid")
            val plaintext = v.str("plaintext").toByteArray(Charsets.UTF_8)
            assertArrayEquals(v.bytes("nonce"), VoxagentCrypto.sealedNonce(dir, n))
            assertArrayEquals(v.bytes("aad"), VoxagentCrypto.sealedAad(dir, sid, n))
            assertArrayEquals(v.bytes("ciphertext"), VoxagentCrypto.seal(v.bytes("key"), dir, sid, n, plaintext))
            assertArrayEquals(plaintext, VoxagentCrypto.open(v.bytes("key"), dir, sid, n, v.bytes("ciphertext")))
            // The other direction, another counter or another session do not open it.
            val other = if (dir == VoxagentCrypto.Direction.CLIENT_TO_SERVER) VoxagentCrypto.Direction.SERVER_TO_CLIENT else VoxagentCrypto.Direction.CLIENT_TO_SERVER
            assertRefused { VoxagentCrypto.open(v.bytes("key"), other, sid, n, v.bytes("ciphertext")) }
            assertRefused { VoxagentCrypto.open(v.bytes("key"), dir, sid, n + 1, v.bytes("ciphertext")) }
            assertRefused { VoxagentCrypto.open(v.bytes("key"), dir, "$sid.", n, v.bytes("ciphertext")) }
        }
    }

    @Test
    fun theSessionHandshakeIsReproduced() {
        @Suppress("UNCHECKED_CAST")
        val v = vectors["session"] as Map<String, Any?>
        val pk = v.bytes("enclave_public_key")
        assertArrayEquals(pk, VoxagentCrypto.derivePublicKey(v.bytes("enclave_ikm")))
        val rd = VoxagentCrypto.reportData(v.bytes("nonce"), pk, v.str("build_id"))
        assertArrayEquals(v.bytes("report_data"), rd)
        val info = VoxagentCrypto.sessionInfo(v.str("sid"), v.bytes("nonce"), rd)
        assertArrayEquals(v.bytes("info"), info)
        val open = VoxagentCrypto.clientOpen(
            pk,
            info,
            v.str("session_open_json").toByteArray(Charsets.UTF_8),
            seeded(v.str("rng_seed"), 64),
        )
        assertArrayEquals(v.bytes("message"), open.message)
        assertArrayEquals(v.bytes("c2s"), open.c2s)
        assertArrayEquals(v.bytes("s2c"), open.s2c)
    }

    @Test
    fun theSessionMessageIsWrittenAsTheCrateWritesIt() {
        @Suppress("UNCHECKED_CAST")
        val v = vectors["session"] as Map<String, Any?>
        val dek = hex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
        assertEquals(
            v.str("session_open_json"),
            String(VoxagentCrypto.sessionOpenJson("test-access-token", listOf(1 to dek)), Charsets.UTF_8),
        )
        assertEquals(
            "{\"access_token\":\"k\",\"keys\":[]}",
            String(VoxagentCrypto.sessionOpenJson("k"), Charsets.UTF_8),
        )
    }

    @Test
    fun wrappedKeysAreReproducedAndOpened() {
        val wraps = list("wrap")
        assertEquals(2, wraps.size)
        for (v in wraps) {
            assertEquals("hpke-xwing-hkdfsha256-chacha20poly1305", v.str("alg"))
            val user = UUID.fromString(v.str("user_id"))
            val kv = v.int("key_version")
            val holder = v.str("holder")
            assertArrayEquals(v.bytes("info"), VoxagentCrypto.wrapInfo(user, kv, holder))
            assertArrayEquals(v.bytes("recipient_public_key"), VoxagentCrypto.derivePublicKey(v.bytes("recipient_ikm")))
            val wrapped = VoxagentCrypto.wrap(
                v.bytes("recipient_public_key"), user, kv, holder, v.bytes("dek"), seeded(v.str("rng_seed"), 64),
            )
            assertArrayEquals(holder, v.bytes("wrapped"), wrapped)
            assertArrayEquals(holder, v.bytes("dek"), VoxagentCrypto.unwrap(v.bytes("recipient_ikm"), user, kv, holder, v.bytes("wrapped")))
            // Bound to its holder and key version.
            assertRefused { VoxagentCrypto.unwrap(v.bytes("recipient_ikm"), user, kv + 1, holder, v.bytes("wrapped")) }
            assertRefused { VoxagentCrypto.unwrap(v.bytes("recipient_ikm"), user, kv, "$holder!", v.bytes("wrapped")) }
        }
    }

    @Test
    fun freshHandshakesDiffer() {
        @Suppress("UNCHECKED_CAST")
        val v = vectors["session"] as Map<String, Any?>
        val a = VoxagentCrypto.clientOpen(v.bytes("enclave_public_key"), v.bytes("info"), "{}".toByteArray())
        val b = VoxagentCrypto.clientOpen(v.bytes("enclave_public_key"), v.bytes("info"), "{}".toByteArray())
        assertEquals(VoxagentCrypto.ENC_LEN + 2 + 16, a.message.size)
        assertFalse(a.c2s.contentEquals(b.c2s))
        assertFalse(a.c2s.contentEquals(a.s2c))
    }

    @Test
    fun hchacha20MatchesTheDraftsVector() {
        // draft-irtf-cfrg-xchacha-03, section 2.2.1.
        val key = hex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
        val nonce = hex("000000090000004a0000000031415927")
        assertArrayEquals(
            hex("82413b4227b27bfed30e42508a877d73a0f9e4d58a74a853c12ec41326d3ecdc"),
            VoxagentCrypto.hchacha20(key, nonce),
        )
    }

    @Test
    fun theReplayWindowOpensEachCounterOnce() {
        val w = ReplayWindow()
        w.accept(5)
        w.accept(3)
        assertFalse(w.check(3))
        assertFalse(w.check(5))
        assertTrue(w.check(4))
        w.accept(2000)
        assertFalse("far behind the newest", w.check(4))
        assertTrue(w.check(2000 - 1023))
        assertFalse(w.check(2000 - 1024))
        w.accept(1999)
        w.accept(2001)
        assertFalse(w.check(1999))
        assertFalse(w.check(2000))
        assertTrue(w.check(1998))
        assertRefused { w.accept(2001) }
    }

    private fun assertRefused(block: () -> Unit) {
        try {
            block()
            fail("expected SealedException")
        } catch (_: SealedException) {
        }
    }

    companion object {
        fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

        /** voxagent-crypto's `SeededRng`: SHA-256(SHA-256(seed) ‖ counter) blocks. For vectors only. */
        fun seeded(seed: String, size: Int): ByteArray {
            val s = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray())
            val out = ByteArray(size)
            var pos = 0
            var counter = 0L
            while (pos < size) {
                val block = MessageDigest.getInstance("SHA-256").run {
                    update(s)
                    update(ByteBuffer.allocate(8).putLong(counter++).array())
                    digest()
                }
                val take = minOf(32, size - pos)
                System.arraycopy(block, 0, out, pos, take)
                pos += take
            }
            return out
        }
    }
}

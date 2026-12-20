package ai.voxctrl.keys.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** Recovery and pairing codes, against the `devices` vectors of voxagent-crypto's v1.json. */
class DeviceCodesTest {
    @Suppress("UNCHECKED_CAST")
    private val d = Json.parseObject(javaClass.getResource("/voxagent/v1.json")!!.readText())!!["devices"] as Map<String, Any?>

    private fun bytes(key: String) = hex(d[key] as String)

    @Test
    fun recoveryCodeMatchesTheVectors() {
        val code = d["recovery_code"] as String
        assertEquals(code, DeviceCodes.recoveryCodeFromBytes(bytes("recovery_bytes")))
        val seed = DeviceCodes.recoverySeed(code)!!
        assertArrayEquals(bytes("recovery_public_key"), VoxagentCrypto.derivePublicKey(seed))
        // Typed loosely: lower case, spaces, O for 0 and l for 1.
        val typed = code.lowercase().replace("-", " ").replace("0", "o").replace("1", "l")
        assertArrayEquals(seed, DeviceCodes.recoverySeed(typed))
    }

    @Test
    fun pairingCodeMatchesTheVectors() {
        val pk = bytes("device_public_key")
        assertEquals(d["pairing_code"], DeviceCodes.pairingCode(pk))
        assertTrue(DeviceCodes.pairingCodeMatches((d["pairing_code"] as String).lowercase(), pk))
        assertFalse(DeviceCodes.pairingCodeMatches("0000-0000-0000", pk))
        assertFalse(DeviceCodes.pairingCodeMatches((d["pairing_code"] as String).dropLast(1), pk))
        assertFalse(DeviceCodes.pairingCodeMatches("", pk))
    }

    @Test
    fun notRecoveryCodesAreRefused() {
        assertNull(DeviceCodes.recoverySeed("hello"))
        assertNull(DeviceCodes.recoverySeed("UUUU-UUUU-UUUU-UUUU-UUUU-UUUU-UU"))
        val code = DeviceCodes.newRecoveryCode()
        assertEquals(26 + 6, code.length)
        assertNotNull(DeviceCodes.recoverySeed(code))
        assertNull(DeviceCodes.recoverySeed(code + "1"))
    }

    @Test
    fun aRecoveryCopyOpensWithTheCodeOnly() {
        val user = UUID.randomUUID()
        val dek = ByteArray(32) { 9 }
        val code = DeviceCodes.newRecoveryCode()
        val pk = VoxagentCrypto.derivePublicKey(DeviceCodes.recoverySeed(code)!!)
        val w = VoxagentCrypto.wrap(pk, user, 1, DeviceCodes.RECOVERY_HOLDER, dek)
        assertArrayEquals(dek, VoxagentCrypto.unwrap(DeviceCodes.recoverySeed(code)!!, user, 1, DeviceCodes.RECOVERY_HOLDER, w))
        val other = DeviceCodes.recoverySeed(DeviceCodes.newRecoveryCode())!!
        assertTrue(runCatching { VoxagentCrypto.unwrap(other, user, 1, DeviceCodes.RECOVERY_HOLDER, w) }.isFailure)
    }

    @Test
    fun base32IsCrockfords() {
        assertEquals("ZZZZZZZZ", DeviceCodes.encode(ByteArray(5) { -1 }, 8))
        assertEquals("00000000", DeviceCodes.encode(ByteArray(5), 8))
        assertEquals("ABCD110", DeviceCodes.normalise("ab-cd il o"))
        assertNull(DeviceCodes.normalise("U"))
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}

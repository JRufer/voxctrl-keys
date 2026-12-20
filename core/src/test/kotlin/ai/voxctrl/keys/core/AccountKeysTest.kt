package ai.voxctrl.keys.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64
import java.util.UUID

/**
 * The data-key steps against an in-memory stand-in for voxagent's `/v1/keys`
 * and `/v1/devices/pending` (JRufer/voxctrl-cloud, migration 0009), which
 * stores what it is sent and can open none of it.
 */
class AccountKeysTest {
    private val user = UUID.fromString("0a0b0c0d-0000-4000-8000-000000000001")

    private class Service : AccountKeys.Api {
        /** holder → version → base64 of the wrapped key. */
        val keys = linkedMapOf<String, MutableMap<Int, String>>()
        val pending = linkedMapOf<String, String>()

        override fun call(method: String, path: String, body: String): InnerResponse {
            val fields = if (body.isEmpty()) emptyMap() else Json.parseObject(body)!!
            return when {
                method == "GET" && path == "/v1/keys" -> {
                    val data = keys.flatMap { (h, vs) ->
                        vs.map { (v, w) -> "{\"holder\":${Json.quote(h)},\"key_version\":$v,\"wrapped\":${Json.quote(w)}}" }
                    }
                    val current = keys.values.flatMap { it.keys }.maxOrNull()
                    InnerResponse(200, "{\"current_key_version\":$current,\"data\":[${data.joinToString(",")}]}")
                }
                method == "PUT" && path.startsWith("/v1/keys/") -> {
                    val (holder, version) = path.removePrefix("/v1/keys/").split("/")
                    keys.getOrPut(holder) { mutableMapOf() }[version.toInt()] = fields["wrapped"] as String
                    pending.remove(holder)
                    InnerResponse(204, "")
                }
                method == "GET" && path == "/v1/devices/pending" -> {
                    val data = pending.map { (h, pk) -> "{\"holder\":${Json.quote(h)},\"public_key\":${Json.quote(pk)}}" }
                    InnerResponse(200, "{\"data\":[${data.joinToString(",")}]}")
                }
                method == "PUT" && path.startsWith("/v1/devices/pending/") -> {
                    pending[path.removePrefix("/v1/devices/pending/")] = fields["public_key"] as String
                    InnerResponse(204, "")
                }
                else -> InnerResponse(404, "")
            }
        }
    }

    private fun device(id: String, b: Int) = DeviceKey(id, ByteArray(32) { b.toByte() })

    private fun refused(contains: String, block: () -> Unit) {
        try {
            block()
            fail("expected a refusal")
        } catch (e: DeviceKeysException) {
            assertTrue(e.message, e.message!!.contains(contains))
        }
    }

    @Test
    fun theFirstDeviceMakesTheKeyAndANewOneIsApprovedByItsCode() {
        val service = Service()
        val laptop = device("laptop", 1)
        val keys = AccountKeys.find(service, laptop) { user }
        assertEquals(1, keys.single().first)
        assertEquals(setOf("device:laptop"), service.keys.keys)
        // Found again, not made again.
        assertArrayEquals(keys.single().second, AccountKeys.find(service, laptop) { user }.single().second)

        val phone = device("phone", 2)
        try {
            AccountKeys.find(service, phone) { user }
            fail("the phone has no copy")
        } catch (e: NeedsApproval) {
            assertEquals(phone.pairingCode, e.code)
            assertTrue(e.message!!.contains(phone.pairingCode))
        }
        // Only its public key was posted.
        assertEquals(Base64.getEncoder().encodeToString(phone.publicKey), service.pending["device:phone"])
        assertEquals(DeviceStatus(hasRecovery = false, devices = 1, waiting = 1), AccountKeys.status(service))

        refused("No device") { AccountKeys.approve(service, keys, user, "0000-0000-0000") }
        AccountKeys.approve(service, keys, user, phone.pairingCode.lowercase().replace("-", " "))
        assertTrue(service.pending.isEmpty())
        assertArrayEquals(keys.single().second, AccountKeys.find(service, phone) { user }.single().second)
    }

    @Test
    fun aSwappedKeyIsNotApproved() {
        val service = Service()
        val keys = AccountKeys.find(service, device("laptop", 1)) { user }
        val phone = device("phone", 2)
        // The service puts its own key in the phone's place.
        service.pending["device:phone"] = Base64.getEncoder().encodeToString(device("evil", 3).publicKey)
        refused("No device") { AccountKeys.approve(service, keys, user, phone.pairingCode) }
        assertEquals(setOf("device:laptop"), service.keys.keys)
    }

    @Test
    fun theRecoveryCodeLetsANewPhoneIn() {
        val service = Service()
        val laptop = device("laptop", 1)
        val keys = AccountKeys.find(service, laptop) { user }
        val phone = device("phone", 2)
        refused("no recovery code") { AccountKeys.useRecoveryCode(service, phone, { user }, DeviceCodes.newRecoveryCode()) }
        val code = AccountKeys.newRecoveryCode(service, keys, user)
        assertTrue(AccountKeys.status(service).hasRecovery)
        refused("not a recovery code") { AccountKeys.useRecoveryCode(service, phone, { user }, "hello") }
        refused("does not open") { AccountKeys.useRecoveryCode(service, phone, { user }, DeviceCodes.newRecoveryCode()) }
        AccountKeys.useRecoveryCode(service, phone, { user }, code)
        assertArrayEquals(keys.single().second, AccountKeys.find(service, phone) { user }.single().second)
        assertEquals(2, AccountKeys.status(service).devices)
    }
}

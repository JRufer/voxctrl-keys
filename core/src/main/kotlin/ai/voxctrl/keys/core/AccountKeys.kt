package ai.voxctrl.keys.core

import java.util.Base64
import java.util.UUID

/**
 * This phone's key for a hosted agent's data key: an X-Wing key pair derived
 * from a 32-byte seed that never leaves the phone (the app keeps it encrypted
 * with an Android Keystore key). [holder] is the name the service stores the
 * wrapped data key under.
 */
class DeviceKey(val deviceId: String, private val seed: ByteArray) {
    init {
        require(seed.size == 32) { "A device key seed is 32 bytes." }
        require(deviceId.length in 1..64 && deviceId.all { it.isLetterOrDigit() && it.code < 128 || it == '-' || it == '_' })
    }

    val holder: String get() = "device:$deviceId"
    val publicKey: ByteArray by lazy { VoxagentCrypto.derivePublicKey(seed) }

    /** The code this phone shows so another device can approve it. */
    val pairingCode: String get() = DeviceCodes.pairingCode(publicKey)

    fun unwrap(user: UUID, version: Int, wrapped: ByteArray): ByteArray =
        VoxagentCrypto.unwrap(seed, user, version, holder, wrapped)
}

/** A data-key step that failed, in words for the person (not a broken session). */
open class DeviceKeysException(message: String) : SealedException(message)

/** This phone has no copy of the data key yet and has asked to be approved; [code] is what it shows. */
class NeedsApproval(val code: String, message: String) : DeviceKeysException(message)

/** The account's data keys as this phone sees them (Settings → Account → Devices). */
data class DeviceStatus(val hasRecovery: Boolean, val devices: Int, val waiting: Int)

/**
 * Finding, making and handing on a hosted agent's data key (docs/protocol.md
 * "Device codes"), as the desktop app does: the first device makes it; every
 * device keeps it wrapped to its own key (`/v1/keys`); a new device asks to be
 * approved (`/v1/devices/pending`) and gets it from a device that has it, or
 * from the recovery code. The service never holds the key unwrapped outside an
 * attested session. Every call goes through the sealed session ([Api]).
 */
object AccountKeys {
    /** One `/v1` call inside the sealed session. */
    fun interface Api {
        fun call(method: String, path: String, body: String): InnerResponse
    }

    const val APPROVAL_MINUTES = 15

    private class Wrapped(val holder: String, val version: Int, val wrapped: ByteArray)

    private fun list(api: Api, path: String, what: String): List<Map<*, *>> {
        val answer = api.call("GET", path, "")
        if (answer.status != 200) throw DeviceKeysException("The agent would not list $what (HTTP ${answer.status}).")
        return (Json.parseObject(answer.body)?.get("data") as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
    }

    private fun keys(api: Api): Pair<List<Wrapped>, Int?> {
        val answer = api.call("GET", "/v1/keys", "")
        if (answer.status != 200) throw DeviceKeysException("The agent would not list your account's keys (HTTP ${answer.status}).")
        val body = Json.parseObject(answer.body)
        val current = (body?.get("current_key_version") as? Double)?.toInt()
        val entries = (body?.get("data") as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty().mapNotNull { e ->
            val holder = e["holder"] as? String ?: return@mapNotNull null
            val version = (e["key_version"] as? Double)?.toInt() ?: return@mapNotNull null
            val wrapped = runCatching { Base64.getDecoder().decode(e["wrapped"] as? String ?: "") }.getOrNull()
                ?: return@mapNotNull null
            Wrapped(holder, version, wrapped)
        }
        return entries to current
    }

    private fun put(api: Api, holder: String, version: Int, wrapped: ByteArray) {
        val body = "{\"alg\":\"hpke-xwing-hkdfsha256-chacha20poly1305\",\"wrapped\":${Json.quote(Base64.getEncoder().encodeToString(wrapped))}}"
        val answer = api.call("PUT", "/v1/keys/$holder/$version", body)
        if (answer.status !in 200..299) throw DeviceKeysException("The agent would not store the key (HTTP ${answer.status}).")
    }

    /**
     * The data keys this phone can open, making the account's first one when
     * it has none. [user] gives the account id once the session is open.
     *
     * @throws NeedsApproval when another device holds the key and this phone has no copy.
     */
    fun find(api: Api, device: DeviceKey, user: () -> UUID): List<Pair<Int, ByteArray>> {
        val (entries, current) = keys(api)
        val account = user()
        val mine = entries.filter { it.holder == device.holder }.map { w ->
            val dek = try {
                device.unwrap(account, w.version, w.wrapped)
            } catch (e: SealedException) {
                throw DeviceKeysException("This phone's copy of your data key does not open. Was the app's data cleared?")
            }
            w.version to dek
        }
        if (entries.isEmpty()) {
            val dek = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
            put(api, device.holder, 1, VoxagentCrypto.wrap(device.publicKey, account, 1, device.holder, dek))
            return listOf(1 to dek)
        }
        if (mine.isEmpty() || (current != null && mine.none { it.first == current })) {
            val body = "{\"public_key\":${Json.quote(Base64.getEncoder().encodeToString(device.publicKey))}}"
            val asked = runCatching { api.call("PUT", "/v1/devices/pending/${device.holder}", body).status in 200..299 }
                .getOrDefault(false)
            val code = device.pairingCode
            throw NeedsApproval(
                code,
                if (asked) {
                    "This phone needs your approval before it can open your agent's data. On a computer or phone " +
                        "that already uses it, open Devices (Settings → Account on a computer, Vox AI Agent on a " +
                        "phone) and approve a new device with this code: $code. No other device? Enter your " +
                        "recovery code under Vox AI Agent → Devices and backup on this phone."
                } else {
                    "Your agent's data key is held by another device and this phone has no copy. Enter your " +
                        "recovery code under Vox AI Agent → Devices and backup, or approve this phone from a device that " +
                        "has it (code $code)."
                },
            )
        }
        return mine
    }

    fun status(api: Api): DeviceStatus {
        val (entries, _) = keys(api)
        val pending = list(api, "/v1/devices/pending", "devices waiting for approval")
        return DeviceStatus(
            hasRecovery = entries.any { it.holder == DeviceCodes.RECOVERY_HOLDER },
            devices = entries.map { it.holder }.filter { it.startsWith("device:") }.distinct().size,
            waiting = pending.size,
        )
    }

    /** A new recovery code (replacing any earlier one); the data key is stored wrapped to it. Shown once. */
    fun newRecoveryCode(api: Api, keys: List<Pair<Int, ByteArray>>, user: UUID): String {
        val code = DeviceCodes.newRecoveryCode()
        val seed = DeviceCodes.recoverySeed(code) ?: throw DeviceKeysException("Could not make a recovery code.")
        val pk = try {
            VoxagentCrypto.derivePublicKey(seed)
        } finally {
            seed.fill(0)
        }
        for ((version, dek) in keys) {
            put(api, DeviceCodes.RECOVERY_HOLDER, version, VoxagentCrypto.wrap(pk, user, version, DeviceCodes.RECOVERY_HOLDER, dek))
        }
        return code
    }

    /** Approves the waiting device that shows [typed]: only the key whose pairing code matches gets the data key. */
    fun approve(api: Api, keys: List<Pair<Int, ByteArray>>, user: UUID, typed: String) {
        val matching = list(api, "/v1/devices/pending", "devices waiting for approval").mapNotNull { e ->
            val holder = e["holder"] as? String ?: return@mapNotNull null
            val pk = runCatching { Base64.getDecoder().decode(e["public_key"] as? String ?: "") }.getOrNull()
                ?: return@mapNotNull null
            (holder to pk).takeIf { holder.startsWith("device:") && DeviceCodes.pairingCodeMatches(typed, pk) }
        }
        val (holder, pk) = matching.singleOrNull() ?: throw DeviceKeysException(
            "No device waiting for approval shows that code. Check the code on the new device; each request " +
                "lasts $APPROVAL_MINUTES minutes and is made again when the agent is opened there.",
        )
        for ((version, dek) in keys) put(api, holder, version, VoxagentCrypto.wrap(pk, user, version, holder, dek))
    }

    /** Gives this phone the data key with the recovery code. */
    fun useRecoveryCode(api: Api, device: DeviceKey, user: () -> UUID, typed: String) {
        val seed = DeviceCodes.recoverySeed(typed)
            ?: throw DeviceKeysException("That is not a recovery code: it has 26 letters and digits.")
        try {
            val (entries, _) = keys(api)
            val account = user()
            val copies = entries.filter { it.holder == DeviceCodes.RECOVERY_HOLDER }
            if (copies.isEmpty()) throw DeviceKeysException("Your account has no recovery code yet.")
            for (w in copies) {
                val dek = try {
                    VoxagentCrypto.unwrap(seed, account, w.version, DeviceCodes.RECOVERY_HOLDER, w.wrapped)
                } catch (e: SealedException) {
                    throw DeviceKeysException("That recovery code does not open your data key. Check it and try again.")
                }
                try {
                    put(api, device.holder, w.version, VoxagentCrypto.wrap(device.publicKey, account, w.version, device.holder, dek))
                } finally {
                    dek.fill(0)
                }
            }
        } finally {
            seed.fill(0)
        }
    }
}

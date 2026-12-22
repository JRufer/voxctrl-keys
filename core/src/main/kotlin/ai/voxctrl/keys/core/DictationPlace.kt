package ai.voxctrl.keys.core

/** Where dictation is turned into text: the choice on Settings → Where dictation runs. */
enum class DictationPlace {
    /** A model downloaded to this phone. */
    PHONE,

    /** The user's own VoxCtrl server. */
    SERVER,

    /** The speech server of the account signed in to, when the account includes one. */
    SERVICE,
    ;

    companion object {
        /**
         * The place chosen. [onDevice] is the setting, [canRunHere] whether
         * this phone's processor can run the models at all, and
         * [accountSpeech] whether the server saved is the account's.
         */
        fun of(onDevice: Boolean, canRunHere: Boolean, accountSpeech: Boolean): DictationPlace = when {
            onDevice && canRunHere -> PHONE
            accountSpeech -> SERVICE
            else -> SERVER
        }

        /**
         * Whether a dictation would work now. The phone needs its model; without
         * it, dictation goes to the server, so a server that answers will do.
         */
        fun ready(place: DictationPlace, modelReady: Boolean, serverOk: Boolean): Boolean =
            (place == PHONE && modelReady) || serverOk
    }
}

/** What the one box for a server (address, or pairing code) means, given the server already saved. */
object ServerBox {
    /**
     * The addresses a pairing code could mean, the saved one first. Two when
     * the server saved has another host than the code says: a phone often
     * reaches the same server by another name (its tailnet one), but it may
     * as well be a different server, so the user is asked.
     */
    fun addresses(code: PairingCode, saved: String): List<String> {
        val own = Endpoint.hostOf(saved) ?: return listOf(code.endpoint(""))
        val kept = code.endpoint(own, preferTyped = true)
        val fromCode = code.host?.takeIf { it.isNotEmpty() }?.let { code.endpoint("") } ?: return listOf(kept)
        return listOf(kept, fromCode).distinctBy { it.lowercase() }
    }

    /**
     * The address typed, completed. For a paired server ([paired]) a bare
     * host keeps the saved port: it is the same server by another name, and
     * the pairing code is where its port came from.
     */
    fun address(typed: String, saved: String, paired: Boolean): String {
        val address = Endpoint.normalize(typed, encrypted = paired)
        val host = typed.trim()
        val bare = host.isNotEmpty() && host.none { it == ':' || it == '/' }
        if (!paired || !bare) return address
        val port = Regex("^https?://(?:\\[[^]]*]|[^/:]*):(\\d+)", RegexOption.IGNORE_CASE).find(saved)?.groupValues?.get(1)
            ?: return address
        return "https://$host:$port/v1"
    }
}

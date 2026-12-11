package ai.voxctrl.keys.core

/**
 * The account's own reply voices (docs/protocol.md, "Accounts"): voices the
 * account service made from the user's recordings through Gradium's API,
 * each a small Phonon voice file the phone downloads and speaks in
 * ([Phonon]). The recording itself is not kept by the service.
 */
data class AccountVoices(
    /** The account's reply voice: see [AccountInfo.replyVoice]. */
    val replyVoice: String,
    /** The account can make a new voice from a recording. */
    val cloning: Boolean,
    /** Voices the account may keep. */
    val max: Int,
    val voices: List<Voice>,
) {
    data class Voice(
        val id: String,
        val name: String,
        /** What [AccountInfo.replyVoice] holds when this voice is picked: `custom:<id>`. */
        val setting: String,
        /** The voice file's SHA-256, checked after download. */
        val sha256: String?,
        val bytes: Long,
    )

    val full: Boolean get() = max in 1..voices.size

    fun find(setting: String?): Voice? = voices.firstOrNull { it.setting == setting }

    companion object {
        fun parse(body: String): AccountVoices {
            val f = Json.parseObject(body) ?: throw AccountException("The account server sent an answer this app can't read.")
            return of(f)
        }

        fun of(f: Map<*, *>): AccountVoices = AccountVoices(
            replyVoice = (f["reply_voice"] as? String)?.trim().orEmpty(),
            cloning = f["cloning"] == true,
            max = (f["max"] as? Number)?.toInt() ?: 0,
            voices = (f["voices"] as? List<*>).orEmpty().mapNotNull { v ->
                val m = v as? Map<*, *> ?: return@mapNotNull null
                val id = (m["id"] as? String)?.trim()?.takeIf { Phonon.ownVoiceId(Phonon.OWN_PREFIX + it) != null }
                    ?: return@mapNotNull null
                Voice(
                    id = id,
                    name = (m["name"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: id,
                    setting = Phonon.OWN_PREFIX + id,
                    sha256 = ModelDownload.parseSha256(m["sha256"] as? String),
                    bytes = (m["bytes"] as? Number)?.toLong() ?: 0,
                )
            },
        )

        /** A voice name the account takes: 1-40 characters, none of them control characters. */
        fun cleanName(typed: String): String? =
            typed.trim().takeIf { it.isNotEmpty() && it.length <= 40 && it.none(Char::isISOControl) }
    }
}

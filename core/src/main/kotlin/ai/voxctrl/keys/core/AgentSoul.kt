package ai.voxctrl.keys.core

/**
 * The user's soul.md: how they want their agent to sound (personality, tone
 * and style). A hosted agent keeps one per account, so the phone and the
 * VoxCtrl desktop app share it, and reads it on every turn, so a saved change
 * shapes the very next reply (docs/protocol.md "Hosted agents", voxagent
 * design doc Section 7.3.1 in JRufer/voxctrl-cloud).
 *
 * [text] is what the agent uses now: the service's default when [isDefault].
 */
data class AgentSoul(
    val text: String,
    val isDefault: Boolean,
    val updatedAt: String?,
    val maxChars: Int,
) {
    companion object {
        /** The longest soul.md, when the agent's answer does not say. */
        const val DEFAULT_MAX_CHARS = 4000

        /** `GET`/`PUT /v1/me/soul` (or the VoxCtrl server's `/v1/agent/soul`); null without a soul.md in it. */
        fun parse(body: String): AgentSoul? {
            val fields = Json.parseObject(body) ?: return null
            val text = fields["soul"] as? String ?: return null
            return AgentSoul(
                text = text,
                isDefault = fields["default"] == true,
                updatedAt = fields["updated_at"] as? String,
                maxChars = (fields["max_chars"] as? Double)?.toInt()?.takeIf { it > 0 } ?: DEFAULT_MAX_CHARS,
            )
        }

        /** Characters as the agent counts them: code points of the trimmed text, Windows line ends as one. */
        fun length(text: String): Int {
            val clean = text.replace("\r\n", "\n").trim()
            return clean.codePointCount(0, clean.length)
        }

        /**
         * The body of `PUT`: blank text goes back to the default. Over
         * [maxChars] is refused here, so the user is told why without a round trip.
         */
        fun body(text: String, maxChars: Int): String {
            val n = length(text)
            if (n > maxChars) {
                throw ServerException(Failure.SERVER_ERROR, "Your description is $n characters; the most is $maxChars.")
            }
            return "{\"soul\":${Json.quote(text.replace("\r\n", "\n"))}}"
        }
    }
}

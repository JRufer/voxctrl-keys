package ai.voxctrl.keys.core

/**
 * The user's memory file: the facts their agent keeps about them ("Home:
 * Huntsville, Alabama", "Birthday: 3 May"), in Markdown, one fact per line
 * under headings. A hosted agent keeps one per account, so the phone and the
 * VoxCtrl desktop app share it, adds to it when told something worth keeping,
 * and reads all of it on every turn (docs/protocol.md "Hosted agents",
 * voxagent design doc Section 8.3 in JRufer/voxctrl-cloud).
 *
 * [text] is empty when nothing is saved; [updatedAt] is null until it is first saved.
 */
data class AgentMemory(
    val text: String,
    val updatedAt: String?,
    val maxChars: Int,
) {
    companion object {
        /** The longest memory file, when the agent's answer does not say. */
        const val DEFAULT_MAX_CHARS = 6000

        /** `GET`/`PUT /v1/me/memory` (or the VoxCtrl server's `/v1/agent/memory`); null without a memory file in it. */
        fun parse(body: String): AgentMemory? {
            val fields = Json.parseObject(body) ?: return null
            val text = fields["memory"] as? String ?: return null
            return AgentMemory(
                text = text,
                updatedAt = fields["updated_at"] as? String,
                maxChars = (fields["max_chars"] as? Double)?.toInt()?.takeIf { it > 0 } ?: DEFAULT_MAX_CHARS,
            )
        }

        /** Characters as the agent counts them: code points of the trimmed text, Windows line ends as one. */
        fun length(text: String): Int = AgentSoul.length(text)

        /**
         * The body of `PUT`: blank text empties the file. Over [maxChars] is
         * refused here, so the user is told why without a round trip.
         */
        fun body(text: String, maxChars: Int): String {
            val n = length(text)
            if (n > maxChars) {
                throw ServerException(Failure.SERVER_ERROR, "The memory file is $n characters; the most is $maxChars.")
            }
            return "{\"memory\":${Json.quote(text.replace("\r\n", "\n"))}}"
        }
    }
}

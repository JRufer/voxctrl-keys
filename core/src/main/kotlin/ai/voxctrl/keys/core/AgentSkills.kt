package ai.voxctrl.keys.core

/**
 * One of the skills the user taught their hosted agent: what Settings → AI
 * agent → Skills lists. The agent keeps them per account, so the phone and
 * the VoxCtrl desktop app see the same ones (docs/protocol.md "Hosted
 * agents", `/v1/skills` in JRufer/voxctrl-cloud).
 *
 * [version] is the agent's store version: a save names it, so a skill changed
 * on another device since it was opened is refused rather than overwritten.
 */
data class SkillInfo(
    val id: String,
    val name: String,
    val description: String,
    val enabled: Boolean,
    val version: Long,
    val fromGallery: Boolean,
)

/** The user's skills, and the plan's limit on how many they may keep (null: none said). */
data class SkillList(val skills: List<SkillInfo>, val limit: Int?) {
    val atLimit: Boolean get() = limit != null && skills.size >= limit
}

/** One skill with its `SKILL.md` text, to edit. */
data class SkillText(val skill: SkillInfo, val skillMd: String)

object AgentSkills {
    /** The longest `SKILL.md` the agent takes, in bytes (UTF-8). */
    const val MAX_BYTES = 16 * 1024

    /** What a new skill starts as: the frontmatter the agent needs, then the instructions. */
    const val NEW_SKILL = "---\n" +
        "name: my-new-skill\n" +
        "description: When I say \"…\", do this. One sentence on when to use it.\n" +
        "---\n" +
        "Write what the agent should do, step by step, in plain words.\n"

    /** A skill id as the agent gives them (a UUID): nothing else goes into a path. */
    fun validId(id: String): Boolean = id.length == 36 && id.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == '-' }

    /** `GET /v1/skills` (or the VoxCtrl server's `/v1/agent/skills`); null without a list in it. */
    fun parseList(body: String): SkillList? {
        val fields = Json.parseObject(body) ?: return null
        val skills = fields["skills"] as? List<*> ?: return null
        return SkillList(
            skills = skills.mapNotNull { info(it as? Map<*, *>) },
            limit = (fields["limit"] as? Double)?.toInt(),
        )
    }

    /** `GET /v1/skills/{id}`: the skill and its text; null when either is missing. */
    fun parseText(body: String): SkillText? {
        val fields = Json.parseObject(body) ?: return null
        val skill = info(fields["skill"] as? Map<*, *>) ?: return null
        val md = fields["skill_md"] as? String ?: return null
        return SkillText(skill, md)
    }

    /** The saved skill a `POST` or `PUT` answers with. */
    fun parseSaved(body: String): SkillInfo? = info(Json.parseObject(body))

    private fun info(fields: Map<*, *>?): SkillInfo? {
        fields ?: return null
        val id = fields["id"] as? String ?: return null
        val name = fields["name"] as? String ?: return null
        return SkillInfo(
            id = id,
            name = name,
            description = fields["description"] as? String ?: "",
            enabled = fields["enabled"] != false,
            version = (fields["version"] as? Double)?.toLong() ?: 0,
            fromGallery = (fields["gallery_slug"] as? String)?.isNotEmpty() == true,
        )
    }

    /** Bytes as the agent counts them, Windows line ends as one. */
    fun bytes(text: String): Int = text.replace("\r\n", "\n").toByteArray(Charsets.UTF_8).size

    /**
     * The body of a save. Empty or over [MAX_BYTES] is refused here, so the
     * user is told why without a round trip.
     */
    fun body(skillMd: String, expectedVersion: Long?): String {
        val text = skillMd.replace("\r\n", "\n")
        if (text.isBlank()) {
            throw ServerException(Failure.SERVER_ERROR, "The skill is empty. Write its name, description and instructions.")
        }
        val n = bytes(text)
        if (n > MAX_BYTES) {
            throw ServerException(Failure.SERVER_ERROR, "The skill is $n bytes; the most is $MAX_BYTES.")
        }
        val version = expectedVersion?.let { ",\"expected_version\":$it" } ?: ""
        return "{\"skill_md\":${Json.quote(text)}$version}"
    }
}

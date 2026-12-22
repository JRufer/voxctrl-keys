package ai.voxctrl.keys.core

import java.util.Calendar

/**
 * What an import brought back into the hosted agent (`POST /v1/me/import`,
 * or the VoxCtrl server's `POST /v1/agent/import`), and why it left anything
 * out: each reason in [skipped] is a sentence for the user.
 */
data class ImportReport(
    val soul: Boolean,
    val settings: Boolean,
    val memory: Boolean,
    val memories: Int,
    val tasks: Int,
    val skillsAdded: Int,
    val skillsUpdated: Int,
    val skipped: List<String>,
)

/**
 * Settings → Vox AI Agent → Devices and backup: everything the hosted agent keeps
 * for the user (soul.md, memory, skills, to-dos, settings, conversations) in
 * one export file, and that file put back to rebuild the agent. The same
 * card as the VoxCtrl desktop app. See docs/protocol.md "Hosted agents" and
 * docs/agent.md.
 */
object AgentBackup {
    /** The largest body the agent takes on an import. */
    const val MAX_IMPORT_BYTES = 1024 * 1024

    /** Whether [body] is an agent export (`POST /v1/me/export`). */
    fun isExport(body: Map<*, *>?): Boolean =
        (body?.get("format") as? String)?.startsWith("voxagent-export-") == true

    /** Whether [text] is an agent export. */
    fun isExport(text: String): Boolean = isExport(Json.parseObject(text))

    /**
     * The body of an import from an export file's text: the export without
     * its conversations, which the agent does not restore and which would
     * make it too large. A file that is not an export is refused here, so
     * nothing leaves the phone.
     */
    fun importBody(fileText: String): String {
        val export = Json.parseObject(fileText)
        if (!isExport(export)) {
            throw ServerException(Failure.SERVER_ERROR, "That file is not an agent export. Choose a file made by Export all.")
        }
        val body = Json.write(export!!.filterKeys { it != "conversations" })
        val n = body.toByteArray(Charsets.UTF_8).size
        if (n > MAX_IMPORT_BYTES) {
            throw ServerException(
                Failure.SERVER_ERROR,
                "That export is ${n / 1024} KB without its conversations; the agent takes at most ${MAX_IMPORT_BYTES / 1024} KB.",
            )
        }
        return body
    }

    /** The agent's answer to an import; null when it is not an import report. */
    fun parseReport(body: String): ImportReport? {
        val fields = Json.parseObject(body) ?: return null
        val imported = fields["imported"] as? Map<*, *> ?: return null
        fun count(key: String) = (imported[key] as? Double)?.toInt() ?: 0
        return ImportReport(
            soul = imported["soul"] == true,
            settings = imported["settings"] == true,
            memory = imported["memory"] == true,
            memories = count("memories"),
            tasks = count("tasks"),
            skillsAdded = count("skills_added"),
            skillsUpdated = count("skills_updated"),
            skipped = (fields["skipped"] as? List<*>)?.filterIsInstance<String>() ?: emptyList(),
        )
    }

    /** One sentence on what an import brought back, much as the desktop app says it. */
    fun summary(r: ImportReport): String {
        fun count(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
        val parts = buildList {
            if (r.soul) add("personality")
            if (r.memory) add("memory")
            if (r.memories > 0) add(count(r.memories, "memory", "memories"))
            if (r.skillsAdded > 0) add(count(r.skillsAdded, "new skill", "new skills"))
            if (r.skillsUpdated > 0) add(count(r.skillsUpdated, "updated skill", "updated skills"))
            if (r.tasks > 0) add(count(r.tasks, "to-do", "to-dos"))
            if (r.settings) add("settings")
        }
        if (parts.isEmpty()) return "Nothing new to import: your agent already has everything in that file."
        val list = if (parts.size == 1) parts[0] else parts.dropLast(1).joinToString(", ") + " and " + parts.last()
        return "Imported $list."
    }

    /** The file name Export all suggests: the agent's name and the day. */
    fun fileName(agentName: String, now: Calendar = Calendar.getInstance()): String {
        val slug = agentName.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "agent" }
        val day = "%04d-%02d-%02d".format(now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH))
        return "$slug-export-$day.json"
    }
}

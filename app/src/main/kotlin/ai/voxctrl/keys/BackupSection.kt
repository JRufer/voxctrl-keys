package ai.voxctrl.keys

import ai.voxctrl.keys.core.AgentBackend
import ai.voxctrl.keys.core.AgentBackup
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.Button
import android.widget.TextView
import java.util.concurrent.ExecutorService

/**
 * Settings → Vox AI Agent → Devices and backup → Backup: Export all saves everything the
 * agent keeps for the user (soul.md, memory, skills, to-dos, settings,
 * conversations) to a file they choose; Import puts such a file back, here
 * or on another account, to rebuild the agent. Import only adds. The same
 * card as the VoxCtrl desktop app. Nothing is kept on the phone except the
 * file the user saves. See docs/agent.md.
 */
class BackupSection(
    private val activity: Activity,
    private val prefs: Prefs,
    private val network: ExecutorService,
    /** After an import: the soul.md and skills on screen may have changed. */
    private val onImported: () -> Unit,
) {
    private val card: View = activity.findViewById(R.id.backup_card)
    private val exportButton: Button = activity.findViewById(R.id.btn_agent_export)
    private val importButton: Button = activity.findViewById(R.id.btn_agent_import)
    private val result: TextView = activity.findViewById(R.id.agent_backup_result)

    private var backend: AgentBackend? = null
    private var busy = false

    init {
        exportButton.setOnClickListener { chooseExportFile() }
        importButton.setOnClickListener { chooseImportFile() }
        render()
    }

    /** Shows the card for [agent], or hides it when there is no agent to ask. */
    fun load(agent: AgentBackend?) {
        backend = agent
        card.visibility = if (agent == null) View.GONE else View.VISIBLE
        if (agent == null) result.visibility = View.GONE
        render()
    }

    private val agentName: String get() = prefs.agentName.ifEmpty { Prefs.DEFAULT_AGENT_NAME }

    private fun chooseExportFile() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/json")
            .putExtra(Intent.EXTRA_TITLE, AgentBackup.fileName(agentName))
        pick(intent, REQUEST_EXPORT)
    }

    private fun chooseImportFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
        pick(intent, REQUEST_IMPORT)
    }

    private fun pick(intent: Intent, request: Int) {
        try {
            activity.startActivityForResult(intent, request)
        } catch (_: Exception) {
            show(activity.getString(R.string.soul_no_picker), ok = false)
        }
    }

    /** The answer to a file chooser, passed on by the activity. True when it was ours. */
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQUEST_EXPORT && requestCode != REQUEST_IMPORT) return false
        val uri = data?.data
        if (resultCode != Activity.RESULT_OK || uri == null) return true
        if (requestCode == REQUEST_EXPORT) exportTo(uri) else importFrom(uri)
        return true
    }

    private fun exportTo(uri: Uri) {
        val agent = backend ?: return
        val name = agentName
        run({
            val text = agent.exportAll()
            activity.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                ?: throw java.io.IOException(activity.getString(R.string.backup_not_saved))
            activity.getString(R.string.backup_exported, name)
        }) { _ -> }
    }

    private fun importFrom(uri: Uri) {
        val agent = backend ?: return
        run({
            val text = readFile(uri) ?: throw java.io.IOException(activity.getString(R.string.backup_unreadable))
            val report = agent.importAll(text)
            buildString {
                append(AgentBackup.summary(report))
                for (reason in report.skipped) append('\n').append(activity.getString(R.string.backup_left_out, reason))
            }
        }) { ok -> if (ok) onImported() }
    }

    /** The file's text, or null when it can't be read or is far too large to be an export. */
    private fun readFile(uri: Uri): String? = runCatching {
        activity.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (out.size() <= MAX_FILE_BYTES) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
            }
            if (out.size() > MAX_FILE_BYTES) null else String(out.toByteArray(), Charsets.UTF_8)
        }
    }.getOrNull()

    /** Runs [call] off the main thread and shows what it answered, or why it failed. */
    private fun run(call: () -> String, done: (Boolean) -> Unit) {
        busy = true
        result.visibility = View.GONE
        render()
        try {
            network.execute {
                val outcome = runCatching(call)
                activity.runOnUiThread {
                    if (activity.isDestroyed) return@runOnUiThread
                    busy = false
                    val message = outcome.getOrNull()
                    if (message != null) {
                        show(message, ok = true)
                    } else {
                        show(outcome.exceptionOrNull()?.message ?: activity.getString(R.string.soul_failed), ok = false)
                    }
                    render()
                    done(message != null)
                }
            }
        } catch (_: Exception) {
            // The screen is closing.
        }
    }

    private fun show(message: String, ok: Boolean) {
        result.text = message
        result.setTextColor(activity.getColor(if (ok) R.color.good_on_surface else R.color.bad_on_surface))
        result.visibility = View.VISIBLE
    }

    private fun render() {
        exportButton.isEnabled = backend != null && !busy
        importButton.isEnabled = backend != null && !busy
        exportButton.setText(if (busy) R.string.backup_working else R.string.backup_export)
    }

    companion object {
        const val REQUEST_EXPORT = 10
        const val REQUEST_IMPORT = 11

        /** Conversations can make an export large; past this it is not one this phone should read. */
        private const val MAX_FILE_BYTES = 32 * 1024 * 1024
    }
}

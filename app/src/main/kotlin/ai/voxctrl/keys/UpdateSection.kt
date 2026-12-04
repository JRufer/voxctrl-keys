package ai.voxctrl.keys

import ai.voxctrl.keys.core.AvailableUpdate
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import java.util.concurrent.ExecutorService

/**
 * Settings → Updates: check GitHub for a newer VoxCtrl Keys, read what is
 * new, and install it. Nothing here contacts GitHub until "Check for
 * updates" is pressed or "Check automatically" has been turned on.
 */
class UpdateSection(
    private val activity: Activity,
    private val prefs: Prefs,
    private val network: ExecutorService,
) {
    private val status: TextView = activity.findViewById(R.id.update_status)
    private val notes: TextView = activity.findViewById(R.id.update_notes)
    private val check: Button = activity.findViewById(R.id.btn_check_update)
    private val install: Button = activity.findViewById(R.id.btn_install_update)
    private val page: Button = activity.findViewById(R.id.btn_update_page)
    private val auto: Switch = activity.findViewById(R.id.switch_auto_update)
    private val progress: ProgressBar = activity.findViewById(R.id.update_progress)

    private var found: AvailableUpdate? = null
    private var busy = false

    init {
        val version = Updater.currentVersion(activity)
        if (!Updater.selfUpdates(activity)) {
            // A store installed this copy and updates it.
            status.setText(R.string.update_by_store)
            listOf(check, install, page, auto, notes, progress).forEach { it.visibility = View.GONE }
        } else {
            status.text = if (prefs.updateAvailable.isNotEmpty()) {
                activity.getString(R.string.update_found_earlier, prefs.updateAvailable)
            } else {
                activity.getString(R.string.update_current, version)
            }
            auto.isChecked = prefs.autoUpdateCheck
            auto.setOnCheckedChangeListener { _, checked -> prefs.autoUpdateCheck = checked }
            check.setOnClickListener { checkNow() }
            install.setOnClickListener { found?.let(::installNow) }
            page.setOnClickListener {
                val url = found?.pageUrl ?: "https://github.com/JRufer/voxctrl-keys/releases"
                try {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: Exception) {
                    // No browser on this phone.
                }
            }
        }
    }

    private fun checkNow() {
        if (busy) return
        busy = true
        status.setText(R.string.update_checking)
        install.visibility = View.GONE
        notes.visibility = View.GONE
        inBackground {
            val update = Updater.check(activity.applicationContext, prefs)
            activity.runOnUiThread {
                found = update
                if (update == null) {
                    status.text = activity.getString(R.string.update_none, Updater.currentVersion(activity))
                } else {
                    status.text = activity.getString(R.string.update_found, update.version)
                    notes.text = update.notes
                    notes.visibility = if (update.notes.isEmpty()) View.GONE else View.VISIBLE
                    install.visibility = View.VISIBLE
                    page.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun installNow(update: AvailableUpdate) {
        if (busy) return
        busy = true
        status.text = activity.getString(R.string.update_downloading, update.version)
        progress.progress = 0
        progress.visibility = View.VISIBLE
        inBackground {
            Updater.downloadAndInstall(activity.applicationContext, update) { percent ->
                activity.runOnUiThread { progress.progress = percent }
            }
            activity.runOnUiThread { status.setText(R.string.update_handed_over) }
        }
    }

    /** Runs [work] off the main thread; whatever goes wrong is said in the status line. */
    private fun inBackground(work: () -> Unit) {
        try {
            network.execute {
                try {
                    work()
                } catch (e: Exception) {
                    val message = e.message?.takeIf { it.isNotBlank() } ?: activity.getString(R.string.update_failed)
                    activity.runOnUiThread { status.text = message }
                } finally {
                    activity.runOnUiThread {
                        busy = false
                        progress.visibility = View.GONE
                    }
                }
            }
        } catch (_: Exception) {
            busy = false
        }
    }
}

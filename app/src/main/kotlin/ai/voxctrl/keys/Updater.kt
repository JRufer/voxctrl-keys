package ai.voxctrl.keys

import ai.voxctrl.keys.core.AvailableUpdate
import ai.voxctrl.keys.core.UpdateCheck
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ExecutorService

/**
 * Updating VoxCtrl Keys from its GitHub releases, as the VoxCtrl desktop app
 * updates itself: a check when the user presses the button (or once a day,
 * if they turned that on), then a download that is verified before Android
 * is asked to install it.
 *
 * Verified means: the file's SHA-256 matches the one published beside it,
 * it is this app and a newer version of it, and, where Android lets the app
 * read that, it is signed with the same key as the copy installed now.
 * Android itself refuses any update signed with a different key, and asks
 * the user before installing. See docs/updates.md.
 */
object Updater {
    private const val DAY_MS = 24 * 60 * 60 * 1000L
    private const val PLAY_STORE = "com.android.vending"

    fun currentVersion(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0.0.0"

    /**
     * False when a store installed this app: the store updates it then, and
     * this updater stays out of the way.
     */
    fun selfUpdates(context: Context): Boolean {
        val installer = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getInstallerPackageName(context.packageName)
            }
        } catch (_: Exception) {
            null
        }
        return installer != PLAY_STORE
    }

    /** Asks GitHub now. Blocks; call it off the main thread. */
    fun check(context: Context, prefs: Prefs): AvailableUpdate? {
        val update = UpdateCheck.check(currentVersion(context))
        prefs.lastUpdateCheck = System.currentTimeMillis()
        prefs.updateAvailable = update?.version.orEmpty()
        return update
    }

    /**
     * The daily automatic check: does nothing unless the user turned it on,
     * and nothing if GitHub was asked in the last day. [onFound] is called on
     * the main thread, once per newly found version.
     */
    fun checkQuietly(context: Context, prefs: Prefs, executor: ExecutorService, onFound: (String) -> Unit) {
        if (!prefs.autoUpdateCheck || !selfUpdates(context)) return
        if (System.currentTimeMillis() - prefs.lastUpdateCheck < DAY_MS) return
        // Marked before asking, so a phone that is offline does not ask again at every key press.
        prefs.lastUpdateCheck = System.currentTimeMillis()
        val app = context.applicationContext
        val known = prefs.updateAvailable
        try {
            executor.execute {
                val found = try {
                    check(app, prefs)
                } catch (_: Exception) {
                    null // tomorrow's check tries again
                }
                if (found != null && found.version != known) {
                    Handler(Looper.getMainLooper()).post { onFound(found.version) }
                }
            }
        } catch (_: Exception) {
            // The executor is shutting down with its owner.
        }
    }

    /**
     * Downloads [update], verifies it and hands it to Android, which asks the
     * user to confirm. Blocks; [onProgress] gets 0–100 on the calling thread.
     */
    fun downloadAndInstall(context: Context, update: AvailableUpdate, onProgress: (Int) -> Unit) {
        val version = currentVersion(context)
        val expected = UpdateCheck.fetchChecksum(update, version)
        val file = File(context.cacheDir, "voxctrl-keys-update.apk")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            UpdateCheck.open(update.apkUrl, version).use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    var shown = -1
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        done += read
                        if (done > MAX_APK_BYTES) throw UpdateCheck.UpdateException("The download is far larger than an update should be.")
                        val percent = if (update.apkBytes > 0) (done * 100 / update.apkBytes).toInt().coerceIn(0, 100) else 0
                        if (percent != shown) {
                            shown = percent
                            onProgress(percent)
                        }
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != expected) {
                throw UpdateCheck.UpdateException("The download does not match its published checksum, so it was not installed.")
            }
            verifyIsOurs(context, file)
            install(context, file)
        } finally {
            file.delete()
        }
    }

    /** The file is this app, newer, and (where it can be read) signed like the installed copy. */
    private fun verifyIsOurs(context: Context, file: File) {
        val packages = context.packageManager
        val archive = packages.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: throw UpdateCheck.UpdateException("The download is not an app Android can read.")
        if (archive.packageName != context.packageName) {
            throw UpdateCheck.UpdateException("The download is a different app, so it was not installed.")
        }
        val installed = packages.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        if (archive.longVersionCode <= installed.longVersionCode) {
            throw UpdateCheck.UpdateException("The download is not newer than the version installed.")
        }
        val theirs = signers(archive)
        val ours = signers(installed)
        // Some Android versions do not report a file's signers; Android's own
        // check at install time still refuses a different key.
        if (theirs.isNotEmpty() && ours.isNotEmpty() && theirs != ours) {
            throw UpdateCheck.UpdateException("The download is not signed with VoxCtrl Keys' key, so it was not installed.")
        }
    }

    private fun signers(info: PackageInfo): Set<String> {
        val signing = info.signingInfo ?: return emptySet()
        val signatures = if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
        return signatures.orEmpty().map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    private fun install(context: Context, file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("voxctrl-keys.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            // Android fills in the result, so the intent has to be mutable where that is a choice.
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val result = PendingIntent.getBroadcast(
                context,
                id,
                Intent(context, UpdateReceiver::class.java).setPackage(context.packageName),
                flags,
            )
            session.commit(result.intentSender)
        }
    }

    /** No release of this app is anywhere near this size; a download that is, is something else. */
    private const val MAX_APK_BYTES = 200L * 1024 * 1024
}

/**
 * Hears back from Android about an update handed to it: shows Android's own
 * "install this update?" screen when it asks for the user's say-so.
 */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) return
        val confirm: Intent = (
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            }
            ) ?: return
        try {
            context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            // The settings screen still offers the release page.
        }
    }
}

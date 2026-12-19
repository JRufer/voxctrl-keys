package ai.voxctrl.keys

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/**
 * Lets the assistant sheet hear the microphone when no text field is
 * focused.
 *
 * Android only gives an app the microphone while it is "in use": an activity
 * on top, the keyboard showing in some app, or a foreground service of type
 * microphone. The sheet is none of these. Android binds it as a voice
 * interaction session without passing on the microphone, so with the keyboard
 * down the recording starts, its counter runs, and every sample is silence.
 *
 * So the sheet runs this service in the foreground for as long as it
 * listens, and stops it when it stops. Android allows the start because the
 * sheet's window is showing. It records nothing itself; [AssistantSession]'s
 * own [Recorder] does, and Android shows its usual microphone indicator and
 * this service's "Listening" notification while it runs.
 */
class AssistantMicService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android insists on startForeground after startForegroundService,
        // even when the sheet has already stopped listening: so call it
        // first, then stop at once if it is no longer wanted.
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (_: Exception) {
            // Android refused (the sheet was put away first, or the microphone is no longer allowed).
        }
        running = this
        if (!wanted) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (running === this) running = null
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager != null && manager.getNotificationChannel(CHANNEL) == null) {
            val channel = NotificationChannel(
                CHANNEL, getString(R.string.assistant_listening_channel), NotificationManager.IMPORTANCE_LOW,
            )
            channel.description = getString(R.string.assistant_listening_channel_description)
            channel.setShowBadge(false)
            manager.createNotificationChannel(channel)
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.assistant_listening_notification))
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "assistant_listening"
        private const val NOTIFICATION_ID = 7301

        /** Whether the sheet is listening; only touched on the main thread. */
        private var wanted = false

        /** The started service, once it has called startForeground; cleared in onDestroy. */
        @SuppressLint("StaticFieldLeak")
        private var running: AssistantMicService? = null

        /** Called on the main thread before the sheet opens the microphone. */
        fun start(context: Context) {
            wanted = true
            try {
                context.startForegroundService(Intent(context, AssistantMicService::class.java))
            } catch (_: Exception) {
                // Not allowed to start: the recording may be silent, which the sheet reports.
            }
        }

        /**
         * Called on the main thread when the sheet stops listening. A service
         * still starting stops itself once it has called startForeground.
         */
        fun stop() {
            wanted = false
            running?.stopSelf()
        }
    }
}

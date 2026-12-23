package ai.voxctrl.keys

import ai.voxctrl.keys.core.Failure
import ai.voxctrl.keys.core.PastConversation
import ai.voxctrl.keys.core.SchedulePlan
import ai.voxctrl.keys.core.ServerException
import ai.voxctrl.keys.core.SkillInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import java.time.Instant
import java.time.ZonedDateTime

/**
 * Runs the skills whose scheduled time has come ([SkillSchedules]) and puts
 * each reply in a notification (docs/daily.md). Started by the schedule's
 * alarm, with the screen off and the app closed: a foreground service, so
 * Android lets it reach the network while the phone is idle, of the kind that
 * may run for about three minutes.
 */
class RunSkillsService : Service() {
    private class Run(val skill: String, val sessionId: String)

    private val main = Handler(Looper.getMainLooper())
    private var working = false

    /** Time is up, or the service has gone: a reply that still comes is not told. */
    @Volatile
    private var over = false

    /** The run the agent is on now. */
    @Volatile
    private var running: Run? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val notification = working()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
            notStarted(this)
            stopSelf()
            return START_NOT_STICKY
        }
        if (working) return START_NOT_STICKY
        working = true
        main.postDelayed(::timeUp, LIMIT_MS)
        Thread({
            try {
                work()
            } finally {
                main.post(::finish)
            }
        }, "voxctrl-skills").start()
        return START_NOT_STICKY
    }

    private fun work() {
        val prefs = Prefs(this)
        if (!SkillSchedules.on(prefs)) return SkillSchedules.update(this, emptyList())
        val skills = try {
            fetch(prefs)
        } catch (e: Exception) {
            return refuse(this, e.message)
        }
        // Changed, turned off or deleted on another device since: that counts.
        SkillSchedules.update(this, skills)
        for ((entry, at) in SkillSchedules.plan(this).due(ZonedDateTime.now())) {
            if (over) return
            val run = (prefs.scheduledAgent() ?: return).runScheduled(entry.name) { session ->
                SkillSchedules.change(this) { it.started(entry.id, at) }
                running = Run(entry.name, session)
            }
            if (over) return
            running = null
            when {
                run.reply != null -> tell(this, entry.name, run.reply.orEmpty(), run.sessionId)
                run.started -> tell(this, entry.name, getString(R.string.daily_run_failed, run.error), run.sessionId)
                else -> refuse(this, run.error, entry.id)
            }
        }
    }

    private fun fetch(prefs: Prefs): List<SkillInfo> {
        fun ask() = prefs.agentBackend(AgentConversation.SOURCE_KEYS).skills().skills
        return try {
            ask()
        } catch (e: ServerException) {
            // Vox AI's token lasts a day; the account renews it.
            if (e.failure != Failure.UNAUTHORIZED || !Accounts.renewAfterRefusal(applicationContext)) throw e
            ask()
        }
    }

    private fun timeUp() {
        if (over) return
        val now = running
        // The agent goes on without the phone, and keeps the reply in the conversation.
        if (now != null) tell(this, now.skill, getString(R.string.daily_run_slow), now.sessionId)
        finish()
    }

    /** Android's own limit, a little after [LIMIT_MS]. */
    override fun onTimeout(startId: Int) = timeUp()

    private fun finish() {
        if (over) return
        over = true
        // What is still due and never started is tried again in a few minutes.
        refuse(this, null)
        main.removeCallbacksAndMessages(null)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        over = true
        letSleep()
        super.onDestroy()
    }

    private fun working(): Notification {
        val channel = channel(
            this, CHANNEL, R.string.daily_running_channel, R.string.daily_running_channel_description, NotificationManager.IMPORTANCE_LOW,
        )
        return Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_agent)
            .setContentTitle(getString(R.string.daily_running))
            .setCategory(Notification.CATEGORY_SERVICE)
            .setProgress(0, 0, true)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "skills_running"
        private const val READY_CHANNEL = "scheduled_skills"
        private const val NOTIFICATION_ID = 7304

        /** Under the three minutes Android allows. */
        private const val LIMIT_MS = 150_000L

        private var awake: PowerManager.WakeLock? = null

        /** From the alarm. The phone is kept awake until the service has finished, at most [LIMIT_MS] and a bit. */
        fun start(context: Context) {
            stayAwake(context)
            try {
                context.startForegroundService(Intent(context, RunSkillsService::class.java))
            } catch (_: Exception) {
                // Without exact alarms Android may not let the app start one from the background.
                notStarted(context)
                letSleep()
            }
        }

        private fun notStarted(context: Context) = refuse(context, context.getString(R.string.daily_not_allowed))

        @Synchronized
        private fun stayAwake(context: Context) {
            letSleep()
            awake = context.getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "voxctrl-keys:skills")
                ?.also { it.acquire(LIMIT_MS + 10_000) }
        }

        @Synchronized
        private fun letSleep() {
            awake?.takeIf { it.isHeld }?.release()
            awake = null
        }

        /**
         * The runs due now ([id]: only that one) could not start. They stay due
         * and are tried again in a few minutes; when it is too late for that,
         * the user is told.
         */
        private fun refuse(context: Context, why: String?, id: String? = null) {
            val now = Instant.now()
            for ((entry, at) in SkillSchedules.plan(context).due(ZonedDateTime.now())) {
                if (id != null && entry.id != id) continue
                if (SchedulePlan.tooLate(at, now)) {
                    SkillSchedules.change(context) { it.started(entry.id, at) }
                    val reason = why?.ifBlank { null } ?: context.getString(R.string.skills_failed)
                    tell(context, entry.name, context.getString(R.string.daily_run_failed, reason), null)
                } else {
                    SkillSchedules.change(context) { it.refused(entry.id, now) }
                }
            }
        }

        private fun channel(context: Context, id: String, name: Int, description: Int, importance: Int): String {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager != null && manager.getNotificationChannel(id) == null) {
                val channel = NotificationChannel(id, context.getString(name), importance)
                channel.description = context.getString(description)
                manager.createNotificationChannel(channel)
            }
            return id
        }

        /** The reply, or why there is none. Tapped, it opens the conversation and is read aloud. */
        private fun tell(context: Context, skill: String, text: String, sessionId: String?) {
            if (!ReminderAlarms.allowed(context)) return
            val open = Intent(context, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (sessionId != null) {
                open.putExtra(SettingsActivity.EXTRA_CONVERSATION, sessionId)
                    // One of its own for each conversation, so a later briefing does not replace this one's.
                    .setData(android.net.Uri.fromParts("conversation", sessionId, null))
            }
            val channel = channel(
                context, READY_CHANNEL, R.string.daily_channel, R.string.daily_channel_description, NotificationManager.IMPORTANCE_DEFAULT,
            )
            val notification = Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_agent)
                .setContentTitle(PastConversation.skillTitle(skill))
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(
                    PendingIntent.getActivity(context, 3, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
                )
                .setAutoCancel(true)
                // A day's meetings are not for the lock screen, where the user hides such things.
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .build()
            try {
                context.getSystemService(NotificationManager::class.java)?.notify(skill.hashCode(), notification)
            } catch (_: Exception) {
            }
        }
    }
}

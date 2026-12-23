package ai.voxctrl.keys

import ai.voxctrl.keys.core.Reminder
import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.SystemClock

/**
 * Reminders and timers the hosted agent set, shown as notifications when due
 * (docs/agent.md, "Reminders and timers"). The list is fetched after every
 * agent turn, when the keyboard or the settings open, and every 15 minutes;
 * each reminder gets an alarm of its own, so it goes off on time even when
 * the phone is idle. Nothing is pushed to the phone: it asks.
 */
object ReminderAlarms {
    const val CHANNEL = "reminders"
    private const val STORE = "reminder_alarms"
    private const val SCHEDULED = "scheduled"
    private const val SHOWN = "shown"
    private const val EVERY_MS = 15 * 60 * 1000L

    /** Fetches the list on a thread of its own and sets the alarms. [done] runs on that thread. */
    fun sync(context: Context, done: () -> Unit = {}) {
        val app = context.applicationContext
        Thread({
            try {
                val prefs = Prefs(app)
                val list = if (prefs.agentOn && prefs.agentConfigured) {
                    try {
                        prefs.agentBackend("keys").reminders()
                    } catch (_: Exception) {
                        null // Hermes sets none, an old server cannot pass them on, or no network: keep what is set
                    }
                } else {
                    emptyList()
                }
                if (list != null) schedule(app, list)
                keepChecking(app, list?.isNotEmpty() == true || prefs.agentOn)
                SkillSchedules.sync(app)
            } finally {
                done()
            }
        }, "reminders").start()
    }

    /** One alarm per reminder; alarms for reminders no longer listed are cancelled. */
    private fun schedule(context: Context, list: List<Reminder>) {
        val store = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val now = System.currentTimeMillis()
        val wanted = list.associateBy { key(it) }
        val before = store.getStringSet(SCHEDULED, emptySet()).orEmpty()
        for (gone in before - wanted.keys) {
            alarms.cancel(showIntent(context, gone, "", "", PendingIntent.FLAG_NO_CREATE) ?: continue)
        }
        val shown = store.getStringSet(SHOWN, emptySet()).orEmpty()
        val agent = Prefs(context).agentName.ifBlank { Prefs.DEFAULT_AGENT_NAME }
        for ((k, reminder) in wanted) {
            if (k in shown) continue
            val (title, body) = reminder.notification(agent)
            val intent = showIntent(context, k, title, body, 0) ?: continue
            val at = reminder.dueAtMillis.coerceAtLeast(now)
            // On time where Android allows exact alarms; otherwise within a few minutes.
            val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()
            try {
                if (exact) {
                    alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
                } else {
                    alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
                }
            } catch (_: SecurityException) {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            }
        }
        // Forget what was shown long ago, so the list stays small.
        val recent = shown.filter { k -> wanted.containsKey(k) }.toSet()
        store.edit().putStringSet(SCHEDULED, wanted.keys).putStringSet(SHOWN, recent).apply()
    }

    /** The 15-minute check, on while the agent is on. */
    private fun keepChecking(context: Context, on: Boolean) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val check = PendingIntent.getBroadcast(
            context, 0, Intent(context, ReminderReceiver::class.java).setAction(ReminderReceiver.CHECK), flags,
        )
        if (on) {
            alarms.setInexactRepeating(
                AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + EVERY_MS, EVERY_MS, check,
            )
        } else {
            alarms.cancel(check)
        }
    }

    /** Reminder id and due time: a reminder moved to a new time is a new alarm. */
    private fun key(r: Reminder) = "${r.id}|${r.dueAtMillis}"

    private fun showIntent(context: Context, key: String, title: String, body: String, extra: Int): PendingIntent? {
        val intent = Intent(context, ReminderReceiver::class.java)
            .setAction(ReminderReceiver.SHOW)
            .setData(android.net.Uri.fromParts("reminder", key, null))
            .putExtra(ReminderReceiver.EXTRA_KEY, key)
            .putExtra(ReminderReceiver.EXTRA_TITLE, title)
            .putExtra(ReminderReceiver.EXTRA_BODY, body)
        return PendingIntent.getBroadcast(
            context, 1, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT or extra,
        )
    }

    /** Whether notifications may be shown (Android 13 asks the user). */
    fun allowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Shows one reminder, once. */
    fun show(context: Context, key: String, title: String, body: String) {
        val store = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        val shown = store.getStringSet(SHOWN, emptySet()).orEmpty()
        if (key in shown || title.isBlank()) return
        store.edit().putStringSet(SHOWN, shown + key).apply()
        if (!allowed(context)) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL) == null) {
            val channel = NotificationChannel(
                CHANNEL, context.getString(R.string.reminders_channel), NotificationManager.IMPORTANCE_HIGH,
            )
            channel.description = context.getString(R.string.reminders_channel_description)
            channel.setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build(),
            )
            manager.createNotificationChannel(channel)
        }
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, SettingsActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = android.app.Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_agent)
            .setContentTitle(title)
            .setContentText(body)
            .setCategory(android.app.Notification.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        manager.notify(key.hashCode(), notification)
    }
}

/** A reminder's or a scheduled skill's alarm going off, the 15-minute check, and a restart (alarms do not survive one). */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            SHOW -> ReminderAlarms.show(
                context,
                intent.getStringExtra(EXTRA_KEY).orEmpty(),
                intent.getStringExtra(EXTRA_TITLE).orEmpty(),
                intent.getStringExtra(EXTRA_BODY).orEmpty(),
            )
            RUN_SKILLS -> RunSkillsService.start(context)
            // A new time zone moves every skill's time.
            CHECK, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIMEZONE_CHANGED -> {
                val pending = goAsync()
                ReminderAlarms.sync(context) { pending.finish() }
            }
        }
    }

    companion object {
        const val SHOW = "ai.voxctrl.keys.REMINDER"
        const val CHECK = "ai.voxctrl.keys.REMINDER_CHECK"

        /** A skill's scheduled time ([SkillSchedules]). */
        const val RUN_SKILLS = "ai.voxctrl.keys.RUN_SKILLS"
        const val EXTRA_KEY = "key"
        const val EXTRA_TITLE = "title"
        const val EXTRA_BODY = "body"
    }
}

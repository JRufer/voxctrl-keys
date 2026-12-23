package ai.voxctrl.keys

import ai.voxctrl.keys.core.SchedulePlan
import ai.voxctrl.keys.core.SkillInfo
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.Instant
import java.time.ZonedDateTime

/**
 * The skills this phone runs by itself, such as a morning briefing
 * (docs/daily.md): which ones, when each last ran, and the alarm for the next
 * ([RunSkillsService] does the running). Only with "Run on this phone" on.
 * The plan is kept on the phone, so an alarm works out what to do without the
 * app having been open.
 */
object SkillSchedules {
    private const val STORE = "skill_schedules"
    private const val PLAN = "plan"

    fun on(prefs: Prefs): Boolean = prefs.runSchedules && prefs.schedulesOffered

    fun plan(context: Context): SchedulePlan =
        SchedulePlan.parse(context.getSharedPreferences(STORE, Context.MODE_PRIVATE).getString(PLAN, null))

    /** Changes the plan and sets the alarm to match. */
    @Synchronized
    fun change(context: Context, how: (SchedulePlan) -> SchedulePlan) {
        val before = plan(context)
        val after = how(before)
        // Written before the alarm and before a run goes on, so no time runs twice.
        if (after != before) {
            context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().putString(PLAN, after.toJson()).commit()
        }
        arm(context, after)
    }

    /** A fresh list of the skills. Turned off, nothing is planned: what falls due meanwhile is not made up for. */
    fun update(context: Context, skills: List<SkillInfo>) {
        val on = on(Prefs(context))
        change(context) { if (on) it.with(skills, Instant.now()) else SchedulePlan() }
    }

    /** Fetches the skills and plans them; without the network the plan stays as it is. Blocks. */
    fun sync(context: Context) {
        val prefs = Prefs(context)
        val skills = if (on(prefs)) {
            try {
                prefs.agentBackend(AgentConversation.SOURCE_KEYS).skills().skills
            } catch (_: Exception) {
                return change(context) { it }
            }
        } else {
            emptyList()
        }
        update(context, skills)
    }

    /** One alarm, for the next time something is due. Exact where Android allows it, and also while the phone is idle. */
    private fun arm(context: Context, plan: SchedulePlan) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val alarm = PendingIntent.getBroadcast(
            context, 0, Intent(context, ReminderReceiver::class.java).setAction(ReminderReceiver.RUN_SKILLS),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val at = plan.nextLook(ZonedDateTime.now()) ?: return alarms.cancel(alarm)
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarm)
                return
            }
        } catch (_: SecurityException) {
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarm)
    }
}

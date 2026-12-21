package ai.voxctrl.keys

import ai.voxctrl.keys.core.Directions
import ai.voxctrl.keys.core.PhoneAction
import ai.voxctrl.keys.core.PhoneActions
import ai.voxctrl.keys.core.PhoneAnswer
import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.CalendarContract
import android.telecom.TelecomManager
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Carries out a phone action Vox AI asked for (docs/protocol.md, "Phone
 * actions"): calls, texts and events only after the user said yes, directions
 * at once. Every action works without its Android permission by opening the
 * app that does it, filled in, for the user to finish there; with it, calls
 * and events finish themselves. Nothing here opens a network connection.
 *
 * The answer is the short note the agent is told ("Calling now.").
 */
object PhoneActionRunner {
    /** Whether Android lets this app finish [kind] itself (otherwise it opens the app for the user). */
    fun allowed(context: Context, kind: String): Boolean = when (kind) {
        PhoneActions.CALL -> granted(context, Manifest.permission.CALL_PHONE)
        PhoneActions.EVENT ->
            granted(context, Manifest.permission.WRITE_CALENDAR) && granted(context, Manifest.permission.READ_CALENDAR)
        else -> true
    }

    /** Runs [action]; any thread. */
    fun run(context: Context, action: PhoneAction): PhoneAnswer = try {
        when (action.kind) {
            PhoneActions.CALL -> call(context, action)
            PhoneActions.TEXT -> text(context, action)
            PhoneActions.EVENT -> event(context, action)
            PhoneActions.DIRECTIONS -> directions(context, action)
            else -> PhoneAnswer(false, "this phone cannot do that")
        }
    } catch (e: ActivityNotFoundException) {
        PhoneAnswer(false, "no app on this phone can do that")
    } catch (e: SecurityException) {
        PhoneAnswer(false, "Android did not allow it")
    }

    private fun granted(context: Context, permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun start(context: Context, intent: Intent) {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // CALL_PHONE is checked by allowed() just before placeCall.
    @SuppressLint("MissingPermission")
    private fun call(context: Context, action: PhoneAction): PhoneAnswer {
        val uri = Uri.fromParts("tel", action.dialString(), null)
        if (allowed(context, PhoneActions.CALL)) {
            context.getSystemService(TelecomManager::class.java).placeCall(uri, Bundle())
            return PhoneAnswer(true, "Calling now.")
        }
        start(context, Intent(Intent.ACTION_DIAL, uri))
        return PhoneAnswer(true, "The dialer is open with the number; the user presses call.")
    }

    private fun text(context: Context, action: PhoneAction): PhoneAnswer {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", action.dialString(), null))
            .putExtra("sms_body", action.message)
        start(context, intent)
        return PhoneAnswer(true, "The messaging app is open with the text ready; the user sends it.")
    }

    private fun event(context: Context, action: PhoneAction): PhoneAnswer {
        val zone = ZoneId.systemDefault()
        val (begin, end) = action.eventMillis(zone)
        if (allowed(context, PhoneActions.EVENT)) {
            val calendar = writableCalendar(context)
            if (calendar != null) {
                val values = ContentValues().apply {
                    put(CalendarContract.Events.CALENDAR_ID, calendar.first)
                    put(CalendarContract.Events.TITLE, action.title)
                    put(CalendarContract.Events.DTSTART, begin)
                    put(CalendarContract.Events.DTEND, end)
                    put(CalendarContract.Events.ALL_DAY, if (action.allDay) 1 else 0)
                    put(CalendarContract.Events.EVENT_TIMEZONE, if (action.allDay) ZoneOffset.UTC.id else zone.id)
                    action.location?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
                }
                context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
                    ?: return PhoneAnswer(false, "the calendar did not take the event")
                return PhoneAnswer(true, "Added to the calendar \u201c${calendar.second}\u201d.")
            }
        }
        // No permission or no calendar it may write to: the calendar app, filled in.
        val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, action.title)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, action.allDay)
        action.location?.let { intent.putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
        start(context, intent)
        return PhoneAnswer(true, "The calendar app is open with the event filled in; the user saves it.")
    }

    /** The calendar new events go to: a visible one this app may add to, the primary first. (id, name) */
    private fun writableCalendar(context: Context): Pair<Long, String>? {
        val columns = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.IS_PRIMARY,
        )
        val where = "${CalendarContract.Calendars.VISIBLE} = 1 AND " +
            "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR}"
        context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, columns, where, null, null)?.use { c ->
            var best: Pair<Long, String>? = null
            while (c.moveToNext()) {
                val one = c.getLong(0) to (c.getString(1) ?: "Calendar")
                if (c.getInt(2) == 1) return one
                if (best == null) best = one
            }
            return best
        }
        return null
    }

    private fun directions(context: Context, action: PhoneAction): PhoneAnswer {
        val destination = action.destination ?: return PhoneAnswer(false, "no destination")
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(destination)))
        // The app that opens places on this phone (AndroidManifest <queries> lets us see it).
        val default = context.packageManager.resolveActivity(geo, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName?.takeIf { it != "android" }
        for (opener in Directions.openers(destination, action.mode, default)) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(opener.uri))
            opener.app?.let { intent.setPackage(it) }
            try {
                start(context, intent)
            } catch (e: ActivityNotFoundException) {
                continue
            }
            val label = (opener.app ?: default)?.let { label(context, it) } ?: "the maps app"
            val note = if (opener.app == null) "The place is open in $label; the user starts directions there." else "Directions are open in $label."
            return PhoneAnswer(true, note)
        }
        return PhoneAnswer(false, "no maps app on this phone can open it")
    }

    private fun label(context: Context, pkg: String): String? = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }
}

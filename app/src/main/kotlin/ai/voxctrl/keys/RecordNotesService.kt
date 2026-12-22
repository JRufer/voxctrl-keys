package ai.voxctrl.keys

import ai.voxctrl.keys.core.Failure
import ai.voxctrl.keys.core.LocalModel
import ai.voxctrl.keys.core.LocalModels
import ai.voxctrl.keys.core.NoteCutter
import ai.voxctrl.keys.core.RecognitionPrompt
import ai.voxctrl.keys.core.RecordedNote
import ai.voxctrl.keys.core.ServerClient
import ai.voxctrl.keys.core.ServerException
import ai.voxctrl.keys.core.SoundTags
import ai.voxctrl.keys.core.Wav
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Records a meeting or a memo for its notes, with the screen on or off
 * (docs/recording-notes.md). Started by the Record notes button and stopped
 * by the Stop button there or on its notification.
 *
 * The audio is only ever in memory. [NoteCutter] cuts it into parts at
 * pauses; each part is transcribed where dictation runs (this phone's model,
 * or the speech server), added to the note's text on the phone, and dropped.
 * A phone slower than speech catches up after Stop. Then the agent writes the
 * notes from the text ([Notes.write]) and the service ends.
 */
class RecordNotesService : Service() {
    /** What is going on, for the notes page. Main thread only. */
    data class Running(
        val id: String,
        /** When the recording began, on the elapsed-time clock. */
        val since: Long,
        /** Still recording; otherwise transcribing what is left. */
        val recording: Boolean = true,
    )

    private val main = Handler(Looper.getMainLooper())
    private val transcriber = Executors.newSingleThreadExecutor { Thread(it, "voxctrl-notes-transcriber") }
    private val cutter = NoteCutter()

    /** Samples recorded but not transcribed yet, all of them in memory. */
    private val waiting = AtomicLong()

    @Volatile
    private var recorder: Recorder? = null
    private var wakeLock: PowerManager.WakeLock? = null

    /** The last part could not be transcribed for want of a server: the next ones are not waited for as long. */
    private var serverDown = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            if (current == null) stopSelf() else stopRecording(null)
            return START_NOT_STICKY
        }
        if (current != null) return START_NOT_STICKY
        val now = System.currentTimeMillis()
        val running = Running(now.toString(), SystemClock.elapsedRealtime())
        try {
            startForeground(NOTIFICATION_ID, notification(running), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (_: Exception) {
            // Android refused: the app is no longer in front, or has no microphone.
            return giveUp()
        }
        val ear = Ear.of(this) ?: return giveUp()
        val made = Recorder({ _, _, chunk -> onChunk(chunk, running.id, ear) }, {})
        try {
            Notes.store(this).save(RecordedNote(startedAt = now))
        } catch (_: Exception) {
            return giveUp()
        }
        recorder = made
        if (!made.start()) {
            Notes.store(this).delete(running.id)
            return giveUp()
        }
        wakeLock = getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "voxctrl-keys:notes")
            ?.also { it.acquire(WAKE_LIMIT_MS) }
        this.ear = ear
        message = null
        current = running
        service = this
        Notes.changed()
        return START_NOT_STICKY
    }

    private var ear: Ear? = null

    private fun giveUp(): Int {
        message = getString(R.string.notes_no_microphone)
        Notes.changed()
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        recorder?.stop()
        recorder = null
        transcriber.shutdownNow()
        wakeLock?.takeIf { it.isHeld }?.release()
        if (service === this) {
            service = null
            current = null
            Notes.changed()
        }
        super.onDestroy()
    }

    /** Samples cut off the recording so far. Recording thread, then the main thread once that has ended. */
    private var cutAt = 0

    /** On the recording thread, ten times a second. */
    private fun onChunk(chunk: ShortArray, id: String, ear: Ear) {
        val end = cutter.push(chunk) ?: return
        val part = recorder?.takeUntil(end) ?: return
        cutAt = end
        transcribe(part, id, ear)
        when {
            end >= MAX_SAMPLES -> main.post { stopRecording(getString(R.string.notes_stopped_long)) }
            waiting.get() * 2 > Runtime.getRuntime().maxMemory() / 4 ->
                main.post { stopRecording(getString(R.string.notes_stopped_behind)) }
        }
    }

    /** Ends the recording; what is left is transcribed and the notes written. [why] is told when it was not the user. */
    private fun stopRecording(why: String?) {
        val running = current?.takeIf { it.recording } ?: return
        val ear = ear ?: return
        message = why
        val made = recorder ?: return
        made.stop()
        recorder = null
        val rest = made.takeAll()
        cutAt += rest.size
        transcribe(rest, running.id, ear)
        current = running.copy(recording = false)
        try {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(running.copy(recording = false)))
        } catch (_: Exception) {
        }
        Notes.changed()
        transcriber.execute { finish(running.id) }
    }

    private fun transcribe(part: ShortArray, id: String, ear: Ear) {
        val seconds = cutAt / Wav.SAMPLE_RATE
        waiting.addAndGet(part.size.toLong())
        transcriber.execute {
            val text = hear(part, ear)
            waiting.addAndGet(-part.size.toLong())
            try {
                Notes.store(this).update(id) {
                    (if (text == null) it.copy(missed = it.missed + 1) else it.withPart(text)).copy(seconds = seconds)
                }
            } catch (_: Exception) {
                // No room on the phone, say: the next part tries again with all but this one.
            }
            Notes.changed()
        }
    }

    /** A part's words; "" for silence, null when it could not be transcribed. */
    private fun hear(part: ShortArray, ear: Ear): String? {
        if (part.none { abs(it.toInt()) >= Wav.SILENT_PEAK }) return ""
        val until = SystemClock.elapsedRealtime() + if (serverDown) 0 else SERVER_PATIENCE_MS
        var tries = 0
        while (!Thread.currentThread().isInterrupted) {
            tries++
            val again = try {
                return ear.hear(part).also { serverDown = false }
            } catch (e: ServerException) {
                // Out of reach for a while, on the train say, is waited out.
                val away = e.failure == Failure.UNREACHABLE || e.failure == Failure.TIMEOUT
                if (away && SystemClock.elapsedRealtime() >= until) serverDown = true
                if (away) !serverDown else tries < SERVER_TRIES
            } catch (_: Exception) {
                // The keyboard stops the phone's model to have it for a dictation.
                tries < PHONE_TRIES
            }
            if (!again) return null
            try {
                Thread.sleep(if (ear.model == null) SERVER_WAIT_MS else PHONE_WAIT_MS)
            } catch (_: InterruptedException) {
                return null
            }
        }
        return null
    }

    /** On the transcriber thread, after the last part. */
    private fun finish(id: String) {
        val store = Notes.store(this)
        val heard = store.find(id)
        val note = when {
            heard == null -> null
            heard.transcript.isNotEmpty() -> Notes.write(this, id)
            heard.missed > 0 -> store.update(id) { it.copy(complete = true, problem = getString(R.string.notes_not_transcribed)) }
            else -> {
                store.delete(id)
                null
            }
        }
        main.post {
            if (note == null && heard != null) message = getString(R.string.notes_nothing_heard)
            if (!Notes.watched) tell(note)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    // ── Notifications ─────────────────────────────────────────────────────────

    private fun openApp(id: String?): PendingIntent {
        val intent = Intent(this, SettingsActivity::class.java)
            .putExtra(SettingsActivity.EXTRA_NOTE, id.orEmpty())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(this, 2, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun channel(id: String, name: Int, description: Int, importance: Int): String {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager != null && manager.getNotificationChannel(id) == null) {
            val channel = NotificationChannel(id, getString(name), importance)
            channel.description = getString(description)
            channel.setShowBadge(false)
            manager.createNotificationChannel(channel)
        }
        return id
    }

    private fun notification(running: Running): Notification {
        val channel = channel(
            CHANNEL, R.string.notes_recording_channel, R.string.notes_recording_channel_description, NotificationManager.IMPORTANCE_LOW,
        )
        val builder = Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentIntent(openApp(null))
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (!running.recording) {
            return builder.setContentTitle(getString(R.string.notes_finishing)).setProgress(0, 0, true).build()
        }
        val stop = PendingIntent.getService(
            this, 0, Intent(this, RecordNotesService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return builder
            .setContentTitle(getString(R.string.notes_recording))
            .setContentText(getString(R.string.notes_recording_text))
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setUsesChronometer(true)
            .addAction(
                Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stop), getString(R.string.notes_stop), stop).build(),
            )
            .build()
    }

    /** That the notes are ready, or why not, for a user who has left the app. */
    private fun tell(note: RecordedNote?) {
        if (!ReminderAlarms.allowed(this)) return
        val title = when {
            note == null -> message ?: return
            note.notes != null -> getString(R.string.notes_ready)
            else -> getString(R.string.notes_not_written)
        }
        val channel = channel(
            READY_CHANNEL, R.string.notes_ready_channel, R.string.notes_ready_channel_description, NotificationManager.IMPORTANCE_DEFAULT,
        )
        val builder = Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_agent)
            .setContentTitle(title)
            .setContentIntent(openApp(note?.id))
            .setAutoCancel(true)
            // What was said at a meeting is not for the lock screen.
            .setVisibility(Notification.VISIBILITY_PRIVATE)
        if (note != null) builder.setContentText(if (note.notes != null) Notes.title(this, note) else note.problem)
        try {
            getSystemService(NotificationManager::class.java)?.notify(READY_ID, builder.build())
        } catch (_: Exception) {
        }
    }

    /** Where this recording is transcribed: the same place as dictation. */
    private class Ear(private val context: Context, val model: LocalModel?) {
        private val prefs = Prefs(context)

        fun hear(part: ShortArray): String {
            if (model != null) {
                val file = ModelStore.file(context, model)
                return SoundTags.strip(LocalEngine.transcribeWith(model, file, prefs.localThreads, Wav.toFloats(part), prefs.language))
            }
            // No client id: with voice isolation the server would leave out everyone but the user.
            val client = ServerClient(prefs.serverConfig().copy(clientId = null), readTimeoutMs = ServerClient.DICTATION_READ_TIMEOUT_MS)
            return client.transcribe(Wav.encode(part), RecognitionPrompt.build(prefs.vocabulary, null), prefs.language)
        }

        companion object {
            /** Null when dictation is not set up. */
            fun of(context: Context): Ear? {
                val prefs = Prefs(context)
                val model = LocalModels.find(prefs.localModel)
                    ?.takeIf { prefs.onDevice && LocalEngine.supported && ModelStore.ready(context, it) }
                return if (model != null || prefs.serverConfig().configured) Ear(context.applicationContext, model) else null
            }
        }
    }

    companion object {
        private const val CHANNEL = "recording_notes"
        private const val READY_CHANNEL = "notes_ready"
        private const val NOTIFICATION_ID = 7302
        private const val READY_ID = 7303
        private const val ACTION_STOP = "ai.voxctrl.keys.STOP_NOTES"

        /** Four hours: a longer one is most likely forgotten. */
        private const val MAX_SAMPLES = Wav.SAMPLE_RATE * 60 * 60 * 4
        private const val WAKE_LIMIT_MS = 8 * 60 * 60 * 1000L

        private const val SERVER_PATIENCE_MS = 10 * 60 * 1000L
        private const val SERVER_WAIT_MS = 10_000L
        private const val SERVER_TRIES = 3
        private const val PHONE_WAIT_MS = 500L
        private const val PHONE_TRIES = 10

        /** The recording under way; null for none. Main thread only. */
        var current: Running? = null
            private set

        /** What the user should know about the last recording, when it did not end as usual. Main thread only. */
        var message: String? = null
            private set

        private var service: RecordNotesService? = null

        /** Whether dictation is set up, so that a recording could be transcribed. */
        fun canTranscribe(context: Context): Boolean = Ear.of(context) != null

        /** From the Record notes button, with the microphone allowed. */
        fun start(context: Context) {
            message = null
            try {
                context.startForegroundService(Intent(context, RecordNotesService::class.java))
            } catch (_: Exception) {
                message = context.getString(R.string.notes_no_microphone)
                Notes.changed()
            }
        }

        fun stop() {
            service?.stopRecording(null)
        }
    }
}

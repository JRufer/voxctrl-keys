package ai.voxctrl.keys

import ai.voxctrl.keys.core.ServerClient
import ai.voxctrl.keys.core.ServerException
import ai.voxctrl.keys.core.VoiceSample
import ai.voxctrl.keys.core.VoiceSampleStatus
import ai.voxctrl.keys.core.Wav
import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import java.util.concurrent.ExecutorService
import kotlin.math.roundToInt

/**
 * Settings → Voice isolation: record a voice sample, then turn on "Only
 * transcribe my voice". The switch stays disabled until the server offers
 * voice isolation and either already holds this keyboard's sample or a good
 * one has just been recorded.
 *
 * The sample is held in memory only, like every recording this app makes.
 * Turning the switch on sends it to the user's own server, which keeps it to
 * isolate their voice; turning it off removes it from the server again. See
 * docs/voice-isolation.md.
 */
class VoiceIsolationSection(
    private val activity: Activity,
    private val prefs: Prefs,
    private val network: ExecutorService,
) {
    private val status: TextView = activity.findViewById(R.id.voice_status)
    private val toggle: Switch = activity.findViewById(R.id.switch_isolation)
    private val record: Button = activity.findViewById(R.id.btn_record_sample)
    private val progress: ProgressBar = activity.findViewById(R.id.sample_progress)
    private val result: TextView = activity.findViewById(R.id.sample_result)

    /** What the server last said; null until asked, or when it could not be reached. */
    private var server: VoiceSampleStatus? = null

    /** A good sample recorded in this visit, as a WAV, not yet given to the server. */
    private var pending: ByteArray? = null
    private var recorder: Recorder? = null
    private var busy = false

    init {
        progress.max = VoiceSample.RECORD_SECONDS * Wav.SAMPLE_RATE
        record.setOnClickListener { if (recorder == null) startRecording() else stopRecording() }
        toggle.isChecked = prefs.voiceIsolation
        toggle.setOnCheckedChangeListener { _, checked -> if (checked != prefs.voiceIsolation) setEnabled(checked) }
        render()
    }

    /** Asks the server where things stand. Called when the screen is shown and after the server changes. */
    fun refresh() {
        if (!prefs.serverConfig().configured) {
            server = null
            status.setText(R.string.voice_needs_server)
            render()
            return
        }
        status.setText(R.string.voice_checking)
        val config = prefs.voiceSampleConfig()
        network.execute {
            val answer = try {
                Result.success(ServerClient(config).voiceSampleStatus())
            } catch (e: ServerException) {
                Result.failure(e)
            } catch (e: Exception) {
                Result.failure(e)
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                answer.onSuccess {
                    server = it
                    // The server is the record: a sample removed there (or a
                    // reinstalled server) means isolation is off here too.
                    if (prefs.voiceIsolation && !(it.available && it.enrolled)) prefs.voiceIsolation = false
                    if (!prefs.voiceIsolation && it.available && it.enrolled) prefs.voiceIsolation = true
                }
                answer.onFailure {
                    server = null
                    status.text = activity.getString(R.string.voice_cant_check, it.message ?: "")
                }
                render()
            }
        }
    }

    /** Stops a recording in progress when the screen goes away. */
    fun pause() {
        if (recorder != null) stopRecording(keep = false)
    }

    private fun render() {
        val s = server
        if (s != null) {
            status.setText(
                when {
                    !s.available -> R.string.voice_server_off
                    s.enrolled -> R.string.voice_enrolled
                    pending != null -> R.string.voice_ready_to_turn_on
                    else -> R.string.voice_record_first
                },
            )
        }
        val canTurnOn = s != null && s.available && (s.enrolled || pending != null)
        toggle.isEnabled = !busy && recorder == null && (prefs.voiceIsolation || canTurnOn)
        if (toggle.isChecked != prefs.voiceIsolation) toggle.isChecked = prefs.voiceIsolation
        record.isEnabled = !busy
        record.setText(
            when {
                recorder != null -> R.string.voice_stop
                s?.enrolled == true || pending != null -> R.string.voice_record_again
                else -> R.string.voice_record
            },
        )
        progress.visibility = if (recorder != null) View.VISIBLE else View.GONE
    }

    // ── Recording ─────────────────────────────────────────────────────────────

    private fun startRecording() {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            result.setText(R.string.voice_needs_mic)
            return
        }
        val total = VoiceSample.RECORD_SECONDS * Wav.SAMPLE_RATE
        val rec = Recorder(
            onChunk = { samples, _, _ ->
                activity.runOnUiThread {
                    progress.progress = samples
                    val left = ((total - samples) / Wav.SAMPLE_RATE.toDouble()).roundToInt().coerceAtLeast(0)
                    result.text = activity.getString(R.string.voice_recording, left)
                    if (samples >= total && recorder != null) stopRecording()
                }
            },
            onLimit = {},
        )
        if (!rec.start()) {
            result.setText(R.string.mic_unavailable)
            return
        }
        recorder = rec
        progress.progress = 0
        result.text = activity.getString(R.string.voice_recording, VoiceSample.RECORD_SECONDS)
        render()
    }

    private fun stopRecording(keep: Boolean = true) {
        val rec = recorder ?: return
        recorder = null
        rec.stop()
        if (!keep) {
            result.text = ""
            render()
            return
        }
        val pcm = rec.snapshotPcm()
        val report = VoiceSample.assess(pcm)
        val problem = report.problem
        if (problem != null) {
            result.text = activity.getString(problemText(problem), report.speechSeconds.roundToInt())
            render()
            return
        }
        // The server takes at most 30 seconds; the keyboard records 20.
        val wav = Wav.encode(pcm, minOf(pcm.size, 30 * Wav.SAMPLE_RATE))
        result.text = activity.getString(R.string.voice_good_sample, report.speechSeconds.roundToInt())
        if (prefs.voiceIsolation) {
            upload(wav, replacing = true)
        } else {
            pending = wav
            render()
        }
    }

    private fun problemText(problem: VoiceSample.Problem) = when (problem) {
        VoiceSample.Problem.NO_VOICE -> R.string.voice_problem_no_voice
        VoiceSample.Problem.TOO_LITTLE_SPEECH -> R.string.voice_problem_too_little
        VoiceSample.Problem.TOO_QUIET -> R.string.voice_problem_quiet
        VoiceSample.Problem.CLIPPING -> R.string.voice_problem_clipping
    }

    // ── The switch ────────────────────────────────────────────────────────────

    private fun setEnabled(on: Boolean) {
        if (on) {
            val wav = pending
            if (wav != null) {
                upload(wav, replacing = false)
            } else if (server?.enrolled == true) {
                prefs.voiceIsolation = true
                render()
            } else {
                result.setText(R.string.voice_record_first)
                render()
            }
            return
        }
        busy = true
        render()
        val config = prefs.voiceSampleConfig()
        network.execute {
            val error = try {
                ServerClient(config).deleteVoiceSample()
                null
            } catch (e: Exception) {
                e.message ?: activity.getString(R.string.cant_reach_server)
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                busy = false
                if (error == null) {
                    prefs.voiceIsolation = false
                    server = server?.copy(enrolled = false)
                    result.setText(R.string.voice_turned_off)
                } else {
                    result.text = activity.getString(R.string.voice_cant_turn_off, error)
                }
                render()
            }
        }
    }

    private fun upload(wav: ByteArray, replacing: Boolean) {
        busy = true
        result.setText(R.string.voice_sending)
        render()
        val config = prefs.voiceSampleConfig()
        network.execute {
            val error = try {
                ServerClient(config).putVoiceSample(wav)
                null
            } catch (e: Exception) {
                e.message ?: activity.getString(R.string.cant_reach_server)
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                busy = false
                if (error == null) {
                    pending = null
                    prefs.voiceIsolation = true
                    server = server?.copy(enrolled = true) ?: VoiceSampleStatus(true, true, 0.0)
                    result.setText(if (replacing) R.string.voice_replaced else R.string.voice_turned_on)
                } else {
                    result.text = activity.getString(R.string.voice_cant_send, error)
                }
                render()
            }
        }
    }
}

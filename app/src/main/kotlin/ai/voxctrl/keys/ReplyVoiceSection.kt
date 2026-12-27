package ai.voxctrl.keys

import ai.voxctrl.keys.core.AgentVoiceSetting
import ai.voxctrl.keys.core.ReplyVoice
import ai.voxctrl.keys.core.ServerClient
import ai.voxctrl.keys.core.SpeechOffer
import ai.voxctrl.keys.core.VoiceSample
import ai.voxctrl.keys.core.Wav
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import java.util.concurrent.ExecutorService
import kotlin.math.roundToInt

/**
 * Settings → Reply voice: pick the voice agent replies are spoken in, and
 * add a voice of your own by recording it on the phone or choosing a WAV
 * file. Everything is kept on the VoxCtrl server: uploaded voices under this
 * keyboard's client id, and the pick with the server key, so a hosted
 * subscriber's pick follows their account to every device (docs/protocol.md,
 * "Reply voice").
 *
 * Like every recording this app makes, a recorded voice is held in memory
 * only, and a chosen file is read straight into memory; both go to the
 * user's own VoxCtrl server and nowhere else.
 */
class ReplyVoiceSection(
    private val activity: Activity,
    private val prefs: Prefs,
    private val network: ExecutorService,
) {
    private val status: TextView = activity.findViewById(R.id.reply_voice_status)
    private val picker: Spinner = activity.findViewById(R.id.spinner_reply_voice)
    private val name: EditText = activity.findViewById(R.id.edit_reply_voice_name)
    private val record: Button = activity.findViewById(R.id.btn_record_reply_voice)
    private val pickFile: Button = activity.findViewById(R.id.btn_reply_voice_file)
    private val remove: Button = activity.findViewById(R.id.btn_remove_reply_voice)
    private val test: Button = activity.findViewById(R.id.btn_test_reply_voice)
    private val progress: ProgressBar = activity.findViewById(R.id.reply_voice_progress)
    private val result: TextView = activity.findViewById(R.id.reply_voice_result)

    private var offer: SpeechOffer? = null
    private var current: AgentVoiceSetting? = null
    private var choices: List<ReplyVoice.Choice> = emptyList()
    private var recorder: Recorder? = null
    private var busy = false

    /**
     * The entry the picker was last put on, by [fill] or by the user. A
     * selection callback for it is the picker catching up with [fill], which
     * can arrive late (after the page is first shown), not the user picking.
     */
    private var shown = 0

    /** Speaks the sample for **Play**: the same speech request an agent reply makes. */
    private val player = ReplyPlayer(
        activity.getSystemService(AudioManager::class.java),
        { prefs.voiceSampleConfig() },
        onIdle = {
            testing = false
            render()
        },
        onFailure = ::onTestFailed,
    )
    private var testing = false

    init {
        progress.max = ReplyVoice.RECORD_SECONDS * Wav.SAMPLE_RATE
        name.setText(ReplyVoice.DEFAULT_NAME)
        record.setOnClickListener { if (recorder == null) startRecording() else stopRecording() }
        pickFile.setOnClickListener { chooseFile() }
        remove.setOnClickListener { removeSelected() }
        test.setOnClickListener { if (testing) stopTest() else startTest() }
        picker.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, index: Int, id: Long) {
                if (index != shown) {
                    shown = index
                    pick(index)
                }
                render()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        render()
    }

    /** Asks the server what it offers and what is picked. Called when the screen is shown and after the server changes. */
    fun refresh() {
        if (!prefs.serverConfig().configured) {
            offer = null
            status.setText(R.string.reply_voice_needs_server)
            fill(emptyList(), 0, R.string.reply_voice_none)
            return
        }
        status.setText(R.string.reply_voice_checking)
        // Never an empty box with only its arrow: say what is going on in it.
        if (choices.isEmpty()) fill(emptyList(), 0, R.string.reply_voice_checking_short)
        val config = prefs.voiceSampleConfig()
        network.execute {
            val answer = runCatching {
                val api = ServerClient(config)
                val offered = api.speechOffer()
                val uploaded = if (offered.available && offered.customVoices) runCatching { api.voices() }.getOrDefault(emptyList()) else emptyList()
                val now = if (offered.available) api.agentVoice() else null
                Triple(offered, uploaded, now)
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                answer.onSuccess { (offered, uploaded, now) ->
                    offer = offered
                    current = now
                    if (!offered.available) {
                        status.setText(R.string.reply_voice_no_tts)
                        fill(emptyList(), 0, R.string.reply_voice_none)
                        return@onSuccess
                    }
                    val list = ReplyVoice.choices(offered, uploaded, activity.getString(R.string.reply_voice_default))
                    val at = ReplyVoice.indexOf(list, now)
                    status.text = when {
                        at < 0 -> activity.getString(R.string.reply_voice_missing, now?.voice.orEmpty())
                        else -> activity.getString(R.string.reply_voice_now, list[at].label)
                    }
                    fill(list, at.coerceAtLeast(0))
                }
                answer.onFailure {
                    offer = null
                    status.text = activity.getString(R.string.reply_voice_cant_check, it.message ?: "")
                    fill(emptyList(), 0, R.string.reply_voice_none)
                }
            }
        }
    }

    /** Stops a recording in progress when the screen goes away. */
    fun pause() {
        if (recorder != null) stopRecording(keep = false)
        stopTest()
    }

    /** The screen is closing for good. */
    fun release() {
        player.release()
    }

    /**
     * Puts [list] in the picker with [selected] showing. With no voices, the
     * box shows [emptyLabel] instead, so it is never blank.
     */
    private fun fill(list: List<ReplyVoice.Choice>, selected: Int, emptyLabel: Int = R.string.reply_voice_none) {
        choices = list
        val labels = if (list.isEmpty()) listOf(activity.getString(emptyLabel)) else list.map { it.label }
        // The closed box draws the one-line item; the open list, the taller
        // dropdown rows. Using the dropdown row for both left the closed box
        // blank on a phone (only its arrow showed).
        picker.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_item, labels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        // Not setSelection(index, false): that lays the box out at once, and
        // on a page not yet shown (zero width) its label could stay empty.
        shown = if (list.isEmpty()) 0 else selected.coerceIn(0, list.size - 1)
        picker.setSelection(shown)
        render()
    }

    private fun render() {
        val ready = offer?.available == true && choices.isNotEmpty()
        val canUpload = ready && offer?.customVoices == true && offer?.engines?.any { it.customVoices } == true
        picker.isEnabled = ready && !busy && recorder == null
        record.isEnabled = canUpload && !busy
        pickFile.isEnabled = canUpload && !busy && recorder == null
        name.isEnabled = canUpload && !busy && recorder == null
        record.setText(if (recorder != null) R.string.voice_stop else R.string.reply_voice_record)
        val selected = choices.getOrNull(picker.selectedItemPosition)
        remove.visibility = if (selected?.uploaded == true) View.VISIBLE else View.GONE
        remove.isEnabled = !busy && recorder == null
        test.isEnabled = testing || (ready && !busy && recorder == null)
        test.setText(if (testing) R.string.voice_stop else R.string.reply_voice_test)
        progress.visibility = if (recorder != null) View.VISIBLE else View.GONE
    }

    // ── Trying the voice ──────────────────────────────────────────────────────

    /** Speaks a sample sentence in the voice set now (each pick is saved on the server at once). */
    private fun startTest() {
        if (busy || recorder != null) return
        testing = true
        result.text = ""
        render()
        player.say(activity.getString(R.string.reply_voice_test_sentence))
    }

    private fun stopTest() {
        if (!testing) return
        player.stop()
    }

    private fun onTestFailed(failure: SpeechFailure) {
        result.text = when (failure.kind) {
            SpeechFailure.Kind.SERVER -> failure.serverMessage?.let { activity.getString(R.string.agent_not_spoken_because, it) }
                ?: activity.getString(R.string.agent_not_spoken_server)
            SpeechFailure.Kind.FORMAT -> activity.getString(R.string.agent_not_spoken_format)
            SpeechFailure.Kind.PLAYBACK -> activity.getString(R.string.agent_not_spoken_playback)
            SpeechFailure.Kind.PHONE -> failure.serverMessage?.let { activity.getString(R.string.agent_not_spoken_phone_because, it) }
                ?: activity.getString(R.string.agent_not_spoken_phone)
            SpeechFailure.Kind.EMPTY -> activity.getString(R.string.agent_not_spoken_empty)
        }
    }

    // ── Picking ───────────────────────────────────────────────────────────────

    private fun pick(index: Int) {
        val choice = choices.getOrNull(index) ?: return
        if (choice.setting == current) return
        busy = true
        result.setText(R.string.reply_voice_saving)
        render()
        val config = prefs.voiceSampleConfig()
        network.execute {
            val error = runCatching { ServerClient(config).setAgentVoice(choice.setting) }.exceptionOrNull()
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                busy = false
                if (error == null) {
                    current = choice.setting
                    status.text = activity.getString(R.string.reply_voice_now, choice.label)
                    result.setText(R.string.reply_voice_saved)
                } else {
                    result.text = activity.getString(R.string.reply_voice_cant_save, error.message ?: "")
                    // Show what is really set again.
                    refresh()
                }
                render()
            }
        }
    }

    private fun removeSelected() {
        val choice = choices.getOrNull(picker.selectedItemPosition)?.takeIf { it.uploaded } ?: return
        val voiceName = choice.voice?.removePrefix(ReplyVoice.CUSTOM_PREFIX) ?: return
        busy = true
        render()
        val config = prefs.voiceSampleConfig()
        network.execute {
            val error = runCatching {
                val api = ServerClient(config)
                // Back to the default first, so replies never ask for a voice that is gone.
                if (current?.voice == choice.voice) api.setAgentVoice(AgentVoiceSetting(null, null))
                api.deleteVoice(voiceName)
            }.exceptionOrNull()
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                busy = false
                result.text = if (error == null) {
                    activity.getString(R.string.reply_voice_removed, voiceName)
                } else {
                    activity.getString(R.string.reply_voice_cant_save, error.message ?: "")
                }
                refresh()
            }
        }
    }

    // ── Adding a voice ────────────────────────────────────────────────────────

    private fun voiceName(): String? {
        val clean = ReplyVoice.cleanName(name.text.toString())
        if (clean == null) result.setText(R.string.reply_voice_bad_name)
        return clean
    }

    private fun startRecording() {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            result.setText(R.string.voice_needs_mic)
            return
        }
        voiceName() ?: return
        val total = ReplyVoice.RECORD_SECONDS * Wav.SAMPLE_RATE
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
        result.text = activity.getString(R.string.voice_recording, ReplyVoice.RECORD_SECONDS)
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
        val voice = voiceName() ?: return render()
        upload(voice, Wav.encode(pcm, minOf(pcm.size, 30 * Wav.SAMPLE_RATE)))
    }

    private fun problemText(problem: VoiceSample.Problem) = when (problem) {
        VoiceSample.Problem.NO_VOICE -> R.string.voice_problem_no_voice
        VoiceSample.Problem.TOO_LITTLE_SPEECH -> R.string.voice_problem_too_little
        VoiceSample.Problem.TOO_QUIET -> R.string.voice_problem_quiet
        VoiceSample.Problem.CLIPPING -> R.string.voice_problem_clipping
    }

    private fun chooseFile() {
        voiceName() ?: return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("audio/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave"))
        try {
            activity.startActivityForResult(intent, REQUEST_FILE)
        } catch (_: Exception) {
            result.setText(R.string.reply_voice_no_picker)
        }
    }

    /** The answer to [chooseFile], passed on by the activity. True when it was ours. */
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQUEST_FILE) return false
        val uri = data?.data
        if (resultCode != Activity.RESULT_OK || uri == null) return true
        val voice = voiceName() ?: return true
        busy = true
        result.setText(R.string.reply_voice_reading)
        render()
        network.execute {
            val bytes = runCatching { read(uri) }.getOrNull()
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                busy = false
                when {
                    bytes == null -> result.text = activity.getString(R.string.reply_voice_too_big, ReplyVoice.MAX_FILE_BYTES shr 20)
                    !ReplyVoice.isWav(bytes) -> result.setText(R.string.reply_voice_not_wav)
                    else -> return@runOnUiThread upload(voice, bytes)
                }
                render()
            }
        }
        return true
    }

    /** The file's bytes, or null when it is larger than the keyboard sends. */
    private fun read(uri: Uri): ByteArray? {
        val input = activity.contentResolver.openInputStream(uri) ?: return null
        return input.use {
            val out = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (true) {
                val n = it.read(chunk)
                if (n < 0) break
                out.write(chunk, 0, n)
                if (out.size() > ReplyVoice.MAX_FILE_BYTES) return null
            }
            out.toByteArray()
        }
    }

    /**
     * Transcribes the clip (some engines need to know what is said in it),
     * uploads it, and makes it the reply voice with an engine that can speak
     * in it.
     */
    private fun upload(voice: String, wav: ByteArray) {
        val offered = offer ?: return
        busy = true
        result.setText(R.string.reply_voice_sending)
        render()
        // Never with voice isolation: it keeps only this phone's enrolled
        // voice, so a clip of anyone else came back as fragments or nothing,
        // and a transcript that does not match the clip spoils cloning.
        val transcribeWith = prefs.serverConfig().copy(clientId = null)
        val config = prefs.voiceSampleConfig()
        val before = current
        network.execute {
            val outcome = runCatching {
                val api = ServerClient(config)
                // Without a transcript most engines still clone; the ones that need it say so when used.
                val transcript = runCatching { ServerClient(transcribeWith).transcribe(wav) }.getOrNull()
                api.putVoice(voice, wav, transcript)
                val engine = ReplyVoice.engineFor(offered, before)
                engine?.also { api.setAgentVoice(AgentVoiceSetting(it, ReplyVoice.CUSTOM_PREFIX + voice)) }
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                busy = false
                outcome.onSuccess { engine ->
                    result.text = if (engine != null) {
                        activity.getString(R.string.reply_voice_uploaded, voice)
                    } else {
                        activity.getString(R.string.reply_voice_uploaded_no_engine, voice)
                    }
                }
                outcome.onFailure { result.text = activity.getString(R.string.reply_voice_cant_send, it.message ?: "") }
                refresh()
            }
        }
    }

    companion object {
        const val REQUEST_FILE = 7
    }
}

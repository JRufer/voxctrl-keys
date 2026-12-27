package ai.voxctrl.keys

import ai.voxctrl.keys.core.AccountVoices
import ai.voxctrl.keys.core.NeuTts
import ai.voxctrl.keys.core.PhoneEngine
import ai.voxctrl.keys.core.Phonon
import ai.voxctrl.keys.core.PocketTts
import ai.voxctrl.keys.core.ReplyVoice
import ai.voxctrl.keys.core.Wav
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.media.AudioManager
import android.net.Uri
import android.text.format.Formatter
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import java.util.concurrent.ExecutorService
import kotlin.math.roundToInt

/**
 * Settings → Vox AI Agent → Reply voice, on this phone: replies made into speech on
 * the phone with Phonon ([PhoneVoice]), so no reply audio crosses the
 * network. See docs/on-device.md.
 *
 * Signed in to a VoxCtrl account it is always used, and the voice is the
 * account's (shared with the desktop app); the account can also make a voice
 * of the user's own from a recording. Otherwise the user turns it on here and
 * picks a voice for this phone.
 *
 * The model can be switched to Kyutai's Pocket TTS, which makes a voice of
 * the user's own from the same Record or Choose file buttons, on the phone
 * ([PhoneVoice.makeOwnVoice]), signed in or not. Its voices are this phone's
 * only.
 *
 * NeuTTS, experimental, does the same in seven languages, but needs the
 * words said in the recording: speech recognition fills them in, the user
 * checks them, and **Make the voice** makes it ([NeuVoice]). Voices made
 * with Pocket TTS are in its list too: picking one makes a NeuTTS voice from
 * the recording kept with it ([useFromPocket]). A line under
 * the voice model says what its licence does not allow, with the full text a
 * tap away.
 */
class PhoneVoiceSection(
    private val activity: Activity,
    private val prefs: Prefs,
    private val network: ExecutorService,
) {
    private val status: TextView = activity.findViewById(R.id.phone_voice_status)
    private val switch: Switch = activity.findViewById(R.id.switch_phone_voice)
    private val note: HelpText = activity.findViewById(R.id.phone_voice_note)
    private val licenceRow: View = activity.findViewById(R.id.neutts_license_row)
    private val modelState: TextView = activity.findViewById(R.id.phone_model_state)
    private val modelProgress: ProgressBar = activity.findViewById(R.id.phone_model_progress)
    private val modelButton: Button = activity.findViewById(R.id.btn_phone_model)
    private val modelDelete: Button = activity.findViewById(R.id.btn_phone_model_delete)
    private val engine: Spinner = activity.findViewById(R.id.spinner_phone_engine)
    private val picker: Spinner = activity.findViewById(R.id.spinner_phone_voice)
    private val test: Button = activity.findViewById(R.id.btn_test_phone_voice)
    private val removeOwn: Button = activity.findViewById(R.id.btn_remove_own_voice)
    private val result: TextView = activity.findViewById(R.id.phone_voice_result)
    private val elsewhere: TextView = activity.findViewById(R.id.phone_voice_elsewhere)
    private val ownCard: View = activity.findViewById(R.id.own_voice_card)
    private val ownNote: HelpText = activity.findViewById(R.id.own_voice_note)
    private val ownName: EditText = activity.findViewById(R.id.edit_own_voice_name)
    private val consent: CheckBox = activity.findViewById(R.id.check_own_voice_consent)
    private val record: Button = activity.findViewById(R.id.btn_record_own_voice)
    private val pickFile: Button = activity.findViewById(R.id.btn_own_voice_file)
    private val recordProgress: ProgressBar = activity.findViewById(R.id.own_voice_progress)
    private val ownNeedsModel: TextView = activity.findViewById(R.id.own_voice_needs_model)
    private val ownResult: TextView = activity.findViewById(R.id.own_voice_result)
    private val languageRow: View = activity.findViewById(R.id.own_voice_language_row)
    private val language: Spinner = activity.findViewById(R.id.spinner_own_voice_language)
    private val wordsCard: View = activity.findViewById(R.id.own_voice_words)
    private val words: EditText = activity.findViewById(R.id.edit_own_voice_words)
    private val wordsState: TextView = activity.findViewById(R.id.own_voice_words_state)
    private val makeButton: Button = activity.findViewById(R.id.btn_make_own_voice)
    private val serverViews = listOf(
        activity.findViewById<View>(R.id.server_voice_heading),
        activity.findViewById<View>(R.id.server_voice_card),
        activity.findViewById<View>(R.id.server_voice_add_card),
    )

    /** [fromPocket]: with NeuTTS, a voice made with Pocket TTS that NeuTTS has none of yet. */
    private data class Choice(val label: String, val setting: String, val fromPocket: PhoneVoice.OwnVoice? = null)

    /** NeuTTS: a recording waiting for its words. [fromPocket]: the id of the Pocket TTS voice it was kept with. */
    private class Sample(val pcm: FloatArray, val fromPocket: String = "")

    private var choices: List<Choice> = emptyList()
    private var own: AccountVoices? = null
    private var shown = 0

    /** NeuTTS: the recording waiting for its words to be checked. */
    private var sample: Sample? = null
    private val languages = NeuTts.LANGUAGES.keys.toList()
    private var busy = false
    private var recorder: Recorder? = null
    private var testing = false
    private val onModelChange: () -> Unit = { render() }

    private val player = ReplyPlayer(
        activity.getSystemService(AudioManager::class.java),
        { prefs.agentConfig() },
        onIdle = {
            testing = false
            render()
        },
        onFailure = { f ->
            result.text = f.serverMessage?.let { activity.getString(R.string.agent_not_spoken_phone_because, it) }
                ?: activity.getString(R.string.agent_not_spoken_phone)
        },
        context = activity.applicationContext,
        prefs = prefs,
    )

    private val pocket: Boolean get() = prefs.phoneEngine == PhoneEngine.POCKET
    private val neu: Boolean get() = prefs.phoneEngine == PhoneEngine.NEUTTS

    /** Voices of the user's own are made on this phone, not by the account. */
    private val madeHere: Boolean get() = pocket || neu
    private val engines = PhoneEngine.entries.filter { it != PhoneEngine.NEUTTS || NeuVoice.supported }

    private fun model() = PhoneVoice.model(prefs.phoneEngine)

    init {
        ownName.setText(ReplyVoice.DEFAULT_NAME)
        switch.isChecked = prefs.phoneVoice
        switch.setOnCheckedChangeListener { _, on ->
            prefs.phoneVoice = on
            if (on && PhoneVoice.supported) ModelStore.download(activity, model())
            render()
        }
        engine.adapter = ArrayAdapter(
            activity,
            android.R.layout.simple_spinner_item,
            engines.map {
                activity.getString(
                    when (it) {
                        PhoneEngine.PHONON -> R.string.phone_engine_phonon
                        PhoneEngine.POCKET -> R.string.phone_engine_pocket
                        PhoneEngine.NEUTTS -> R.string.phone_engine_neutts
                    },
                )
            },
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        engine.setSelection(engines.indexOf(prefs.phoneEngine))
        engine.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, index: Int, id: Long) {
                val picked = engines[index]
                if (picked == prefs.phoneEngine) return
                pickEngine(picked)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        language.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_item, languages.map { NeuTts.LANGUAGES.getValue(it) })
            .apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        language.setSelection(languages.indexOf(NeuTts.language(prefs.language)))
        makeButton.setOnClickListener { makeWithWords() }
        activity.findViewById<Button>(R.id.btn_neutts_license).setOnClickListener { showLicence() }
        modelButton.setOnClickListener {
            when (ModelStore.state(activity, model())) {
                is ModelStore.State.Downloading -> ModelStore.cancel(model())
                else -> ModelStore.download(activity, model())
            }
        }
        modelDelete.setOnClickListener { ModelStore.delete(activity, model()) }
        test.setOnClickListener { if (testing) player.stop() else startTest() }
        removeOwn.setOnClickListener { removeSelected() }
        record.setOnClickListener { if (recorder == null) startRecording() else stopRecording() }
        pickFile.setOnClickListener { chooseFile() }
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
        if (!PhoneVoice.supported) {
            switch.isEnabled = false
            engine.isEnabled = false
        }
        fill()
    }

    private fun pickEngine(picked: PhoneEngine) {
        prefs.phoneEngine = picked
        sample = null
        // One model in memory at a time: the next sentence loads the new one.
        network.execute { PhoneVoice.release() }
        if (PhoneVoice.supported && (prefs.signedIn || prefs.phoneVoice)) ModelStore.download(activity, model())
        result.text = ""
        ownResult.text = ""
        fill()
    }

    /** NeuTTS's own licence, in full: its users are bound by it. */
    private fun showLicence() {
        AlertDialog.Builder(activity)
            .setTitle(R.string.neutts_license_title)
            .setMessage(NeuVoice.licence(activity))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /** Called when the page is shown, and after signing in or out. */
    fun refresh() {
        own = null
        fill()
        if (!prefs.signedIn) return
        Accounts.voices(activity) { voices, _ ->
            if (activity.isDestroyed) return@voices
            own = voices
            fill()
        }
    }

    /** Called by the activity in onResume and onPause. */
    fun attach(on: Boolean) {
        if (on) ModelStore.listen(onModelChange) else ModelStore.unlisten(onModelChange)
        if (on) render()
    }

    fun pause() {
        if (recorder != null) stopRecording(keep = false)
        if (testing) player.stop()
    }

    fun release() = player.release()

    private fun current(): String = PhoneVoice.setting(prefs)

    /**
     * The picker's entries. Phonon: the model's own, the account's voices,
     * then the catalog. Pocket TTS and NeuTTS: the voices made on this
     * phone, then the model's. NeuTTS also lists the voices made with
     * Pocket TTS, whose recordings it can make voices from.
     */
    private fun fill() {
        note.set(
            activity.getString(R.string.phone_voice_note_short),
            when (prefs.phoneEngine) {
                PhoneEngine.PHONON -> activity.getString(R.string.phone_voice_note, Phonon.sizeLabel)
                PhoneEngine.POCKET -> activity.getString(R.string.phone_voice_note_pocket, PocketTts.sizeLabel)
                PhoneEngine.NEUTTS -> activity.getString(R.string.phone_voice_note_neutts, NeuTts.sizeLabel)
            },
        )
        ownNote.set(
            activity.getString(if (neu) R.string.own_voice_note_neutts_short else if (pocket) R.string.own_voice_note_pocket_short else R.string.own_voice_note_short),
            activity.getString(if (neu) R.string.own_voice_note_neutts else if (pocket) R.string.own_voice_note_pocket else R.string.own_voice_note),
        )
        val list = mutableListOf<Choice>()
        if (madeHere) {
            val ownHere = if (neu) NeuVoice.ownVoices(activity) else PhoneVoice.ownVoices(activity)
            ownHere.forEach { list += Choice(activity.getString(R.string.phone_voice_own, it.name), it.setting) }
            if (neu) {
                val used = NeuVoice.madeFromPocket(activity)
                PhoneVoice.ownVoices(activity).filter { it.id !in used }
                    .forEach { list += Choice(activity.getString(R.string.phone_voice_from_pocket, it.name), "", it) }
                NeuTts.VOICES.forEach { list += Choice("${it.name} (${NeuTts.LANGUAGES[it.language]}, ${it.gender})", it.name) }
            } else {
                PocketTts.VOICES.forEach { list += Choice("${it.name} (${it.gender})", it.name) }
            }
        } else {
            list += Choice(activity.getString(R.string.phone_voice_default), "")
            if (prefs.signedIn) own?.voices?.forEach { list += Choice(activity.getString(R.string.phone_voice_own, it.name), it.setting) }
            Phonon.VOICES.forEach { list += Choice("${it.name} (${it.accent} ${it.gender})", it.name) }
        }
        choices = list
        picker.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_item, list.map { it.label }).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        val fallback = if (neu) NeuTts.DEFAULT_VOICE.name else if (pocket) PocketTts.DEFAULT_VOICE.name else ""
        fun at(setting: String) = list.indexOfFirst { it.setting.equals(setting, ignoreCase = true) }
        shown = at(current().ifEmpty { fallback }).takeIf { it >= 0 } ?: at(fallback).coerceAtLeast(0)
        picker.setSelection(shown)
        render()
    }

    private fun size(bytes: Long) = Formatter.formatShortFileSize(activity, bytes)

    private fun render() {
        val signedIn = prefs.signedIn
        val supported = PhoneVoice.supported
        val ready = PhoneVoice.modelReady(activity, prefs)
        val inUse = signedIn || prefs.phoneVoice
        status.text = when {
            !supported -> activity.getString(R.string.phone_voice_unsupported)
            inUse && !ready -> activity.getString(R.string.phone_voice_status_waiting)
            inUse && pocket -> activity.getString(R.string.phone_voice_status_pocket)
            inUse && neu -> activity.getString(R.string.phone_voice_status_neutts)
            signedIn -> activity.getString(R.string.phone_voice_status_account)
            prefs.phoneVoice -> activity.getString(R.string.phone_voice_status_on)
            else -> activity.getString(R.string.phone_voice_status_off)
        }
        switch.visibility = if (signedIn) View.GONE else View.VISIBLE
        val state = ModelStore.state(activity, model())
        modelState.text = when (state) {
            ModelStore.State.Missing -> activity.getString(R.string.model_missing)
            ModelStore.State.Ready -> activity.getString(R.string.model_ready)
            is ModelStore.State.Partial -> activity.getString(R.string.model_partial, size(state.done), size(state.total))
            is ModelStore.State.Downloading -> activity.getString(R.string.model_downloading, size(state.done), size(state.total))
            is ModelStore.State.Failed -> activity.getString(R.string.model_failed, state.message)
        }
        val progressOf = when (state) {
            is ModelStore.State.Downloading -> state.done to state.total
            is ModelStore.State.Partial -> state.done to state.total
            else -> null
        }
        modelProgress.visibility = if (progressOf != null) View.VISIBLE else View.GONE
        progressOf?.let { (done, total) -> modelProgress.progress = (done * 1000 / total.coerceAtLeast(1)).toInt() }
        modelButton.visibility = if (state == ModelStore.State.Ready || !supported) View.GONE else View.VISIBLE
        modelButton.setText(
            when (state) {
                is ModelStore.State.Downloading -> R.string.model_stop
                is ModelStore.State.Partial -> R.string.model_resume
                else -> R.string.model_download
            },
        )
        modelDelete.visibility = when (state) {
            ModelStore.State.Ready, is ModelStore.State.Partial, is ModelStore.State.Failed -> View.VISIBLE
            else -> View.GONE
        }
        picker.isEnabled = supported && !busy && recorder == null
        test.isEnabled = testing || (supported && ready && !busy && recorder == null)
        test.setText(if (testing) R.string.voice_stop else R.string.reply_voice_test)
        // The account's voices are files only Phonon reads: say where they went.
        val atAccount = if (madeHere && signedIn) own?.voices.orEmpty() else emptyList()
        elsewhere.visibility = if (atAccount.isEmpty()) View.GONE else View.VISIBLE
        elsewhere.text = activity.getString(R.string.phone_voice_elsewhere, atAccount.joinToString { it.name })
        val selected = choices.getOrNull(picker.selectedItemPosition)
        val removable = if (madeHere) PocketTts.ownVoiceId(selected?.setting) != null else signedIn && Phonon.ownVoiceId(selected?.setting) != null
        removeOwn.visibility = if (removable) View.VISIBLE else View.GONE
        removeOwn.isEnabled = !busy
        val offered = if (madeHere) supported && PocketTts.cloningAllowed(signedIn, prefs.accountInfo?.subscriber == true) else signedIn && supported && own?.cloning == true
        // The voice is made with the model, so it has to be here first.
        val canMake = offered && (!madeHere || ready)
        ownCard.visibility = if (offered) View.VISIBLE else View.GONE
        ownNeedsModel.visibility = if (offered && !canMake) View.VISIBLE else View.GONE
        record.isEnabled = canMake && !busy
        pickFile.isEnabled = canMake && !busy && recorder == null
        ownName.isEnabled = !busy && recorder == null
        licenceRow.visibility = if (neu) View.VISIBLE else View.GONE
        languageRow.visibility = if (neu) View.VISIBLE else View.GONE
        language.isEnabled = !busy && recorder == null && sample == null
        wordsCard.visibility = if (neu && sample != null) View.VISIBLE else View.GONE
        words.isEnabled = !busy
        makeButton.isEnabled = !busy && recorder == null
        record.setText(if (recorder != null) R.string.voice_stop else R.string.reply_voice_record)
        recordProgress.visibility = if (recorder != null) View.VISIBLE else View.GONE
        // Signed in, the server's voices are never used for replies.
        serverViews.forEach { it.visibility = if (signedIn && supported) View.GONE else View.VISIBLE }
    }

    private fun startTest() {
        if (!PhoneVoice.modelReady(activity, prefs)) return
        testing = true
        result.text = ""
        render()
        player.say(activity.getString(R.string.reply_voice_test_sentence))
    }

    private fun pick(index: Int) {
        val choice = choices.getOrNull(index) ?: return
        if (choice.fromPocket != null) return useFromPocket(choice.fromPocket)
        if (madeHere) {
            savePick(choice.setting)
            return
        }
        if (!prefs.signedIn) {
            prefs.phoneVoiceName = choice.setting
            return
        }
        busy = true
        result.setText(R.string.phone_voice_saving)
        render()
        Accounts.setReplyVoice(activity, choice.setting) { error ->
            if (activity.isDestroyed) return@setReplyVoice
            busy = false
            result.text = if (error == null) activity.getString(R.string.reply_voice_saved) else activity.getString(R.string.reply_voice_cant_save, error)
            if (error != null) fill() else render()
        }
    }

    /** Keeps the voice picked for Pocket TTS or NeuTTS, on this phone. */
    private fun savePick(setting: String) {
        if (neu) prefs.neuVoiceName = setting else prefs.pocketVoiceName = setting
    }

    private fun removeSelected() {
        if (madeHere) {
            val setting = choices.getOrNull(picker.selectedItemPosition)?.setting
            val id = PocketTts.ownVoiceId(setting) ?: return
            if (neu) NeuVoice.deleteOwnVoice(activity, id) else PhoneVoice.deleteOwnVoice(activity, id)
            if (current() == setting) savePick("")
            result.text = ""
            fill()
            return
        }
        val id = Phonon.ownVoiceId(choices.getOrNull(picker.selectedItemPosition)?.setting) ?: return
        busy = true
        render()
        Accounts.deleteVoice(activity, id) { error ->
            if (activity.isDestroyed) return@deleteVoice
            busy = false
            result.text = if (error == null) "" else activity.getString(R.string.reply_voice_cant_save, error)
            refresh()
        }
    }

    // ── Making a voice of the user's own ──────────────────────────────────────

    /**
     * Says how making a voice is going, in the card where the buttons are:
     * the result line above belongs to the voice picker, and is off the
     * screen when the user is down here.
     */
    private fun sayOwn(text: String) {
        ownResult.text = text
        if (text.isEmpty()) return
        ownResult.post { ownResult.requestRectangleOnScreen(Rect(0, 0, ownResult.width, ownResult.height)) }
    }

    private fun sayOwn(text: Int) = sayOwn(activity.getString(text))

    /** The new voice's name, or null with what is missing said. [agreed]: the speaker's consent was given before. */
    private fun ready(agreed: Boolean = false): String? {
        if (!agreed && !consent.isChecked) {
            sayOwn(R.string.own_voice_needs_consent)
            return null
        }
        if (!madeHere && own?.full == true) {
            sayOwn(R.string.own_voice_full)
            return null
        }
        val name = AccountVoices.cleanName(ownName.text.toString())
        if (name == null) sayOwn(R.string.reply_voice_bad_name)
        return name
    }

    private fun startRecording() {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            sayOwn(R.string.voice_needs_mic)
            return
        }
        ready() ?: return
        sample = null
        val total = (if (neu) NeuTts.MAX_SECONDS else ReplyVoice.RECORD_SECONDS) * Wav.SAMPLE_RATE
        recordProgress.max = total
        val rec = Recorder(
            onChunk = { samples, _, _ ->
                activity.runOnUiThread {
                    recordProgress.progress = samples
                    val left = ((total - samples) / Wav.SAMPLE_RATE.toDouble()).roundToInt().coerceAtLeast(0)
                    ownResult.text = activity.getString(R.string.voice_recording, left)
                    if (samples >= total && recorder != null) stopRecording()
                }
            },
            onLimit = {},
        )
        if (!rec.start()) {
            sayOwn(R.string.mic_unavailable)
            return
        }
        recorder = rec
        recordProgress.progress = 0
        render()
    }

    private fun stopRecording(keep: Boolean = true) {
        val rec = recorder ?: return
        recorder = null
        rec.stop()
        if (!keep) {
            sayOwn("")
            render()
            return
        }
        val pcm = rec.snapshotPcm()
        val name = ready() ?: return render()
        make(name, Wav.encode(pcm, minOf(pcm.size, 30 * Wav.SAMPLE_RATE)))
    }

    /** Only the account's voices are sent anywhere. */
    private val maxFileBytes: Int get() = if (madeHere) ReplyVoice.MAX_FILE_BYTES_HERE else ReplyVoice.MAX_FILE_BYTES

    private fun chooseFile() {
        ready() ?: return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            // Some apps hand out a WAV without saying that it is audio; what isn't is refused when read.
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "application/ogg", "application/octet-stream"))
        try {
            activity.startActivityForResult(intent, REQUEST_FILE)
        } catch (_: Exception) {
            sayOwn(R.string.reply_voice_no_picker)
        }
    }

    /** The answer to [chooseFile], passed on by the activity. True when it was ours. */
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQUEST_FILE) return false
        val uri = data?.data
        if (resultCode != Activity.RESULT_OK || uri == null) return true
        val name = ready() ?: return true
        busy = true
        render()
        network.execute {
            val bytes = runCatching { read(uri) }.getOrNull()
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                busy = false
                if (bytes == null) {
                    sayOwn(activity.getString(R.string.reply_voice_too_big, maxFileBytes shr 20))
                    render()
                } else {
                    make(name, bytes)
                }
            }
        }
        return true
    }

    private fun read(uri: Uri): ByteArray? {
        val input = activity.contentResolver.openInputStream(uri) ?: return null
        return input.use {
            val out = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (true) {
                val n = it.read(chunk)
                if (n < 0) break
                out.write(chunk, 0, n)
                if (out.size() > maxFileBytes) return null
            }
            out.toByteArray()
        }
    }

    private fun make(name: String, recording: ByteArray) {
        if (neu) return writeWords(recording)
        if (pocket) return makeHere(name, recording)
        busy = true
        sayOwn(R.string.own_voice_making)
        render()
        Accounts.makeVoice(activity, name, recording, consent.isChecked) { error ->
            if (activity.isDestroyed) return@makeVoice
            busy = false
            sayOwn(if (error == null) activity.getString(R.string.own_voice_made, name) else error)
            if (error == null) consent.isChecked = false
            refresh()
        }
    }

    /** Pocket TTS: the voice is made on this phone, from the same recording or file. */
    private fun makeHere(name: String, recording: ByteArray) {
        busy = true
        sayOwn(R.string.own_voice_making_here)
        render()
        network.execute {
            val made = runCatching { PhoneVoice.makeOwnVoice(activity.applicationContext, name, recording) }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                busy = false
                made.onSuccess {
                    prefs.pocketVoiceName = it.setting
                    consent.isChecked = false
                    sayOwn(activity.getString(R.string.own_voice_made, name))
                }
                made.onFailure { sayOwn(activity.getString(R.string.own_voice_cant_make, it.message ?: it.javaClass.simpleName)) }
                fill()
            }
        }
    }

    /** NeuTTS, first step: keep the recording and let speech recognition fill in its words. */
    private fun writeWords(recording: ByteArray) {
        busy = true
        sample = null
        sayOwn(R.string.own_voice_transcribing)
        val spoken = languages[language.selectedItemPosition]
        val app = activity.applicationContext
        render()
        network.execute {
            val heard = runCatching { NeuVoice.sample(recording) }
            val text = heard.getOrNull()?.let { runCatching { NeuVoice.transcribe(app, prefs, it, spoken) }.getOrNull() }.orEmpty()
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                busy = false
                heard.onSuccess {
                    // Unless another model was picked meanwhile.
                    if (neu) sample = Sample(it)
                    words.setText(text)
                    sayOwn("")
                    wordsState.setText(if (text.isEmpty()) R.string.own_voice_type_words else R.string.own_voice_check_words)
                }
                heard.onFailure { sayOwn(activity.getString(R.string.own_voice_cant_make, it.message ?: it.javaClass.simpleName)) }
                render()
            }
        }
    }

    /** NeuTTS, second step: the words are checked. */
    private fun makeWithWords() {
        val from = sample ?: return
        val name = ready(agreed = from.fromPocket.isNotEmpty()) ?: return
        val said = NeuTts.cleanLine(words.text.toString())
        if (said.isEmpty()) {
            wordsState.setText(R.string.own_voice_needs_words)
            return
        }
        busy = true
        sayOwn(R.string.own_voice_making_here)
        val info = NeuTts.OwnInfo(name, languages[language.selectedItemPosition], said, from.fromPocket)
        val app = activity.applicationContext
        render()
        network.execute {
            val made = runCatching { NeuVoice.makeOwnVoice(app, info, from.pcm) }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                busy = false
                sayOwn(finish(made, name))
                fill()
            }
        }
    }

    /** Picks the NeuTTS voice just made, and returns what to tell the user about it. */
    private fun finish(made: Result<NeuVoice.Made>, name: String): String = made.fold(
        onSuccess = {
            prefs.neuVoiceName = it.voice.setting
            // Making a voice is asking to hear it: with this off, the server would go on speaking.
            if (!prefs.signedIn) switch.isChecked = true
            consent.isChecked = false
            sample = null
            activity.getString(if (it.doubtful) R.string.own_voice_doubtful else R.string.own_voice_made, name)
        },
        onFailure = { activity.getString(R.string.own_voice_cant_make, it.message ?: it.javaClass.simpleName) },
    )

    /**
     * NeuTTS, with a voice made with Pocket TTS picked: the two can't read
     * each other's voices, but Pocket TTS keeps the recording, so NeuTTS
     * makes its own voice from that. The speaker's consent was given when
     * the recording was made into a voice; the user is asked here because
     * the recording may go to the speech server for its words.
     */
    private fun useFromPocket(voice: PhoneVoice.OwnVoice) {
        if (!PhoneVoice.modelReady(activity, prefs)) {
            result.setText(R.string.own_voice_needs_model)
            picker.post { fill() }
            return
        }
        val about = activity.getString(R.string.from_pocket_note)
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.from_pocket_title, voice.name))
            .setMessage(if (NeuVoice.transcribesOnServer(activity, prefs)) about + "\n\n" + activity.getString(R.string.from_pocket_server) else about)
            .setPositiveButton(R.string.own_voice_make) { _, _ -> makeFromPocket(voice) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> fill() }
            .setOnCancelListener { fill() }
            .show()
    }

    private fun makeFromPocket(voice: PhoneVoice.OwnVoice) {
        busy = true
        sample = null
        ownResult.text = ""
        result.setText(R.string.own_voice_making_here)
        // Pocket TTS speaks English only, and so do the recordings kept with its voices.
        val spoken = "en"
        val app = activity.applicationContext
        render()
        network.execute {
            val heard = runCatching { NeuVoice.sample(PhoneVoice.ownRecording(app, voice.id)) }
            val said = heard.getOrNull()?.let { runCatching { NeuVoice.transcribe(app, prefs, it, spoken) }.getOrNull() }.orEmpty()
            // Null when nothing could write the words down: the user has to.
            val made: Result<NeuVoice.Made>? = heard.fold(
                onSuccess = { pcm ->
                    if (said.isEmpty()) null else runCatching { NeuVoice.makeOwnVoice(app, NeuTts.OwnInfo(voice.name, spoken, said, voice.id), pcm) }
                },
                onFailure = { Result.failure(it) },
            )
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                busy = false
                if (made != null) {
                    result.text = finish(made, voice.name)
                } else {
                    result.text = ""
                    if (neu) {
                        sample = Sample(heard.getOrThrow(), voice.id)
                        ownName.setText(voice.name)
                        language.setSelection(languages.indexOf(spoken))
                        words.setText("")
                        wordsState.setText(R.string.own_voice_type_words)
                        sayOwn(R.string.own_voice_needs_words)
                    }
                }
                fill()
            }
        }
    }

    companion object {
        const val REQUEST_FILE = 8
    }
}

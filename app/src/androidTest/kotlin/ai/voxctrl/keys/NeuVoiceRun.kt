package ai.voxctrl.keys

import ai.voxctrl.keys.core.LocalModels
import ai.voxctrl.keys.core.ModelDownload
import ai.voxctrl.keys.core.ModelPack
import ai.voxctrl.keys.core.NeuTts
import ai.voxctrl.keys.core.PhoneEngine
import ai.voxctrl.keys.core.PocketTts
import ai.voxctrl.keys.core.Wav
import ai.voxctrl.keys.core.WordErrorRate
import ai.voxctrl.keys.speech.NeuTtsNative
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

/**
 * NeuTTS on the emulator. What needs no model is always checked: the
 * library loads, reports no usage, says why it can't open a missing model,
 * the licence and voices are in the APK, and a recording is cut and its words
 * written down by dictation on the phone. The rest (the model's download, a
 * voice made from `jfk.wav`, and speech that dictation understands) runs once this project's copy of the model is
 * public; until then `neutts-results.txt` says it did not.
 */
@RunWith(AndroidJUnit4::class)
class NeuVoiceRun {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val results = File(File(context.filesDir, "screenshots").apply { mkdirs() }, "neutts-results.txt")

    private fun say(line: String) = results.appendText(line + "\n")

    private fun fetch(model: ModelPack) {
        for (f in model.files) {
            val file = ModelStore.file(context, f)
            if (file.length() != f.bytes) ModelDownload().download(f, file, { _, _ -> })
        }
    }

    @Test
    fun theLibraryLoadsAndTheModelSpeaks() {
        if (!NeuVoice.supported) {
            // An emulator whose CPU hides AVX2 can't run it; with the CPU it needs, the library must load.
            val cpu = LocalEngine.cpuHas("avx2", "fma", "f16c") || LocalEngine.cpuHas("asimddp", "fphp")
            say(if (cpu) "The library did not load" else "NOT RUN: this emulator's CPU has no AVX2")
            assertFalse("The library did not load", cpu)
            return
        }
        assertFalse("The runtime can send usage reports", NeuTtsNative.nReports())
        val missing = "/nowhere".toByteArray()
        val refused = runCatching { NeuTtsNative.nOpen(missing, missing, missing, 1) }.exceptionOrNull()
        assertTrue("Opening nothing gave $refused", refused is IOException)
        say("Library loaded; a missing model: ${refused?.message}")
        assertTrue(NeuVoice.licence(context).contains("NeuTTS"))
        val bundled = context.assets.list("neutts/voices").orEmpty()
        NeuTts.VOICES.forEach { assertTrue("${it.fileName} is not in the APK", it.fileName in bundled) }

        // The first half of making a voice, as the settings do it: no model of NeuTTS's needed.
        val prefs = Prefs(context)
        prefs.onDevice = true
        prefs.localModel = LocalModels.MOONSHINE_SMALL.id
        fetch(LocalModels.MOONSHINE_SMALL)
        val sample = NeuVoice.sample(context.assets.open("jfk.wav").use { it.readBytes() })
        val seconds = sample.size / NeuTts.SAMPLE_RATE.toDouble()
        val said = NeuVoice.transcribe(context, prefs, sample, "en")
        say("%.1f s sample; the words filled in: %s".format(seconds, said))
        assertTrue("$seconds s", seconds in 5.0..NeuTts.MAX_SECONDS.toDouble())
        assertTrue(said, said.contains("fellow Americans", ignoreCase = true))

        val answer = (URL(NeuTts.DECODER.url).openConnection() as HttpURLConnection).run {
            instanceFollowRedirects = false
            requestMethod = "HEAD"
            responseCode.also { disconnect() }
        }
        if (answer !in 200..399) {
            say("NOT RUN: speech and voice making; ${NeuTts.MODEL_REPO} answered $answer")
            return
        }
        fetch(NeuTts.MODEL)

        prefs.phoneEngine = PhoneEngine.NEUTTS
        try {
            val t0 = SystemClock.elapsedRealtime()
            val mine = NeuVoice.makeOwnVoice(context, NeuTts.OwnInfo("Test voice", "en", said), sample)
            say("Loaded the model and made a voice in ${SystemClock.elapsedRealtime() - t0} ms; words doubted: ${mine.doubtful}")
            assertTrue(NeuVoice.ownVoices(context).any { it.id == mine.voice.id })
            val english = "I found three meetings on your calendar tomorrow. The first one starts at 9:30 with the design team."
            for ((setting, text) in listOf("Amelia" to english, mine.voice.setting to english, "Lena" to "Das Treffen beginnt morgen um halb zehn.")) {
                val t1 = SystemClock.elapsedRealtime()
                var first = -1L
                val spoken = mutableListOf<Float>()
                var peak = 0f
                val whole = PhoneVoice.speak(context, prefs, setting, text) { pcm ->
                    if (first < 0) first = SystemClock.elapsedRealtime() - t1
                    pcm.forEach { spoken += it }
                    pcm.forEach { peak = maxOf(peak, abs(it)) }
                    true
                }
                val took = SystemClock.elapsedRealtime() - t1
                val length = spoken.size.toDouble() / NeuTts.SAMPLE_RATE
                val line = "$setting: %.2f s of audio in %d ms (%.1fx real time), first audio after %d ms, peak %.2f"
                    .format(length, took, length * 1000 / took.coerceAtLeast(1), first, peak)
                say(line)
                assertTrue(line, whole && length in 1.0..20.0 && peak > 0.05f)
                if (setting == "Lena") continue // the dictation model here is English only
                val heard = NeuVoice.transcribe(context, prefs, spoken.toFloatArray(), "en")
                val wrong = WordErrorRate.of(text, heard).percent
                say("  heard back: $heard (%.0f%% of words wrong)".format(wrong))
                // "9:30" may come back in words: this is for speech that isn't speech.
                assertTrue("$setting said: $heard", wrong < 35)
            }
            NeuVoice.deleteOwnVoice(context, mine.voice.id)
        } finally {
            PhoneVoice.release()
            prefs.phoneEngine = PhoneEngine.PHONON
        }
    }

    /**
     * Settings → Reply voice with NeuTTS picked, by its buttons: what is
     * missing is said where the user is looking, a chosen WAV becomes a
     * voice, and so does a voice saved for Pocket TTS.
     */
    @Test
    fun theSettingsTakeAWavAndAVoiceSavedForPocketTts() {
        if (!NeuVoice.supported) return
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val prefs = Prefs(context)
        prefs.onDevice = true
        prefs.localModel = LocalModels.MOONSHINE_SMALL.id
        fetch(LocalModels.MOONSHINE_SMALL)
        fetch(NeuTts.MODEL)
        prefs.phoneEngine = PhoneEngine.NEUTTS
        prefs.neuVoiceName = ""
        NeuVoice.ownVoices(context).forEach { NeuVoice.deleteOwnVoice(context, it.id) }

        val jfk = context.assets.open("jfk.wav").use { it.readBytes() }
        // Over the 8 MB that a voice sent to a server may have: silence follows the speech.
        val wav = File(context.cacheDir, "chosen.wav")
        val pcm = ShortArray(5 * 1024 * 1024) { i -> (44 + 2 * i).let { if (it + 1 < jfk.size) ((jfk[it + 1].toInt() shl 8) or (jfk[it].toInt() and 0xff)).toShort() else 0 } }
        wav.writeBytes(Wav.encode(pcm))
        val pocketId = "v1"
        val saved = File(ModelStore.root(context), PocketTts.ownSamplePath(pocketId))
        saved.parentFile?.mkdirs()
        saved.writeBytes(jfk)
        File(ModelStore.root(context), PocketTts.ownNamePath(pocketId)).writeText("Saved")

        // Stands in for Android's file picker, which would be another app.
        val asked = mutableListOf<Intent>()
        val filePicker = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_OPEN_DOCUMENT) return null
                asked += intent
                return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(Uri.fromFile(wav)))
            }
        }
        instrumentation.addMonitor(filePicker)
        try {
            ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
                fun <T> ui(block: (SettingsActivity) -> T): T {
                    var value: Result<T>? = null
                    scenario.onActivity { value = runCatching { block(it) } }
                    return value!!.getOrThrow()
                }
                fun waitFor(what: String, seconds: Int = 60, done: (SettingsActivity) -> Boolean) {
                    val until = SystemClock.elapsedRealtime() + seconds * 1000
                    while (!ui(done)) {
                        if (SystemClock.elapsedRealtime() > until) {
                            val said = ui { a -> listOf(R.id.phone_voice_result, R.id.own_voice_result, R.id.own_voice_words_state).map { a.findViewById<TextView>(it).text } }
                            throw AssertionError("Timed out: $what; the page says $said")
                        }
                        SystemClock.sleep(200)
                    }
                }
                fun labels(a: SettingsActivity) = a.findViewById<Spinner>(R.id.spinner_phone_voice).adapter.let { l -> (0 until l.count).map { l.getItem(it).toString() } }
                fun text(a: SettingsActivity, id: Int) = a.findViewById<TextView>(id).text.toString()

                ui { it.show(SettingsActivity.Page.REPLY_VOICE) }
                waitFor("the page") { it.findViewById<View>(R.id.btn_own_voice_file).isShown && it.findViewById<View>(R.id.btn_own_voice_file).isEnabled }

                // Without the consent box ticked, the reason is on the screen, next to the button.
                ui { a ->
                    val button = a.findViewById<Button>(R.id.btn_own_voice_file)
                    button.requestRectangleOnScreen(Rect(0, 0, button.width, button.height), true)
                    button.performClick()
                }
                SystemClock.sleep(1000)
                ui { a ->
                    val said = a.findViewById<TextView>(R.id.own_voice_result)
                    assertTrue(said.text.toString(), said.text.toString() == a.getString(R.string.own_voice_needs_consent))
                    assertTrue("The reason is off the screen", said.getGlobalVisibleRect(Rect()))
                }
                assertTrue(asked.isEmpty())

                ui { a ->
                    a.findViewById<CheckBox>(R.id.check_own_voice_consent).isChecked = true
                    a.findViewById<EditText>(R.id.edit_own_voice_name).setText("Chosen")
                    a.findViewById<Button>(R.id.btn_own_voice_file).performClick()
                }
                waitFor("the words of the chosen WAV") { it.findViewById<View>(R.id.own_voice_words).isShown }
                val words = ui { text(it, R.id.edit_own_voice_words) }
                assertTrue(words, words.contains("fellow Americans", ignoreCase = true))
                ui { it.findViewById<Button>(R.id.btn_make_own_voice).performClick() }
                waitFor("the voice of the chosen WAV") { a -> labels(a).any { it == a.getString(R.string.phone_voice_own, "Chosen") } }
                say("Settings: a ${wav.length() shr 20} MB WAV became a voice; words: $words")

                // The voice saved for Pocket TTS: listed, asked about, made, and then NeuTTS's own.
                ui { a ->
                    val at = labels(a).indexOf(a.getString(R.string.phone_voice_from_pocket, "Saved"))
                    assertTrue("Not listed: ${labels(a)}", at >= 0)
                    a.findViewById<Spinner>(R.id.spinner_phone_voice).setSelection(at)
                }
                SystemClock.sleep(1500)
                // The dialog's own window has the focus: Make the voice is its last button.
                press(instrumentation, context.getString(R.string.own_voice_make))
                waitFor("the voice saved for Pocket TTS") { a -> labels(a).any { it == a.getString(R.string.phone_voice_own, "Saved") } }
                ui { a -> assertFalse(labels(a).any { it == a.getString(R.string.phone_voice_from_pocket, "Saved") }) }
                say("Settings: a voice saved for Pocket TTS became a NeuTTS voice; ${ui { text(it, R.id.phone_voice_result) }}")
            }
            assertTrue(NeuVoice.ownVoices(context).any { it.setting == prefs.neuVoiceName && it.name == "Saved" })
        } finally {
            instrumentation.removeMonitor(filePicker)
            NeuVoice.ownVoices(context).forEach { NeuVoice.deleteOwnVoice(context, it.id) }
            PhoneVoice.deleteOwnVoice(context, pocketId)
            wav.delete()
            PhoneVoice.release()
            prefs.neuVoiceName = ""
            prefs.phoneEngine = PhoneEngine.PHONON
        }
    }

    /** Presses the button called [label] in the window in front, as a finger would. */
    private fun press(instrumentation: Instrumentation, label: String) {
        val button = instrumentation.uiAutomation.rootInActiveWindow
            ?.findAccessibilityNodeInfosByText(label)
            ?.firstOrNull { it.isClickable && it.text?.toString().equals(label, ignoreCase = true) }
        assertTrue("No button \"$label\" in front", button != null)
        button!!.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
    }
}

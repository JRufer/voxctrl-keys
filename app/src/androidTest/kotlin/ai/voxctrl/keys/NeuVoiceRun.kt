package ai.voxctrl.keys

import ai.voxctrl.keys.core.ModelDownload
import ai.voxctrl.keys.core.NeuTts
import ai.voxctrl.keys.core.PhoneEngine
import ai.voxctrl.keys.speech.NeuTtsNative
import android.os.SystemClock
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
 * and the licence and voices are in the APK. The rest (downloads, a voice
 * made from `jfk.wav`, speech) runs once this project's copy of the model is
 * public; until then `neutts-results.txt` says it did not.
 */
@RunWith(AndroidJUnit4::class)
class NeuVoiceRun {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val results = File(File(context.filesDir, "screenshots").apply { mkdirs() }, "neutts-results.txt")

    private fun say(line: String) = results.appendText(line + "\n")

    @Test
    fun theLibraryLoadsAndTheModelSpeaks() {
        results.writeText("")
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

        val answer = (URL(NeuTts.DECODER.url).openConnection() as HttpURLConnection).run {
            instanceFollowRedirects = false
            requestMethod = "HEAD"
            responseCode.also { disconnect() }
        }
        if (answer !in 200..399) {
            say("NOT RUN: speech and voice making; ${NeuTts.MODEL_REPO} answered $answer")
            return
        }
        for (f in NeuTts.MODEL.files + NeuTts.ENCODER_PACK.files) {
            val file = ModelStore.file(context, f)
            if (file.length() != f.bytes) ModelDownload().download(f, file, { _, _ -> })
        }

        val prefs = Prefs(context).apply { phoneEngine = PhoneEngine.NEUTTS }
        try {
            val sample = NeuVoice.sample(context.assets.open("jfk.wav").use { it.readBytes() })
            val words = runCatching { NeuVoice.transcribe(context, prefs, sample, "en") }.getOrNull()
            say("${sample.size / NeuTts.SAMPLE_RATE.toDouble()} s sample; recognised: ${words ?: "nothing set up to recognise it"}")
            val said = words?.ifBlank { null }
                ?: "And so, my fellow Americans, ask not what your country can do for you, ask what you can do for your country."
            val t0 = SystemClock.elapsedRealtime()
            val mine = NeuVoice.makeOwnVoice(context, NeuTts.OwnInfo("Test voice", "en", said), sample)
            say("Loaded the model and made a voice in ${SystemClock.elapsedRealtime() - t0} ms; words doubted: ${mine.doubtful}")
            assertTrue(NeuVoice.ownVoices(context).any { it.id == mine.voice.id })
            val english = "I found three meetings on your calendar tomorrow. The first one starts at 9:30 with the design team."
            for ((setting, text) in listOf("Amelia" to english, mine.voice.setting to english, "Lena" to "Das Treffen beginnt morgen um halb zehn.")) {
                val t1 = SystemClock.elapsedRealtime()
                var first = -1L
                var samples = 0L
                var peak = 0f
                val whole = PhoneVoice.speak(context, prefs, setting, text) { pcm ->
                    if (first < 0) first = SystemClock.elapsedRealtime() - t1
                    samples += pcm.size
                    pcm.forEach { peak = maxOf(peak, abs(it)) }
                    true
                }
                val took = SystemClock.elapsedRealtime() - t1
                val seconds = samples.toDouble() / NeuTts.SAMPLE_RATE
                val line = "$setting: %.2f s of audio in %d ms (%.1fx real time), first audio after %d ms, peak %.2f"
                    .format(seconds, took, seconds * 1000 / took.coerceAtLeast(1), first, peak)
                say(line)
                assertTrue(line, whole && seconds in 1.0..20.0 && peak > 0.05f)
            }
            NeuVoice.deleteOwnVoice(context, mine.voice.id)
        } finally {
            PhoneVoice.release()
            prefs.phoneEngine = PhoneEngine.PHONON
        }
    }
}

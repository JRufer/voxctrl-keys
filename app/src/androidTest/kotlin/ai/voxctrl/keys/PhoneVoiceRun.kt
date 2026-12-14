package ai.voxctrl.keys

import ai.voxctrl.keys.core.ModelDownload
import ai.voxctrl.keys.core.PhoneEngine
import ai.voxctrl.keys.core.Phonon
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * The on-phone reply voice end to end, on the emulator: Phonon's files are
 * downloaded from Hugging Face by [ModelDownload] (pinned size, checksum and
 * header), the native library loads the model, and sentences are spoken in
 * the model's own voice and in two catalog voices. Timings and levels go to
 * `voice-results.txt` beside the screenshots.
 *
 * The emulator's CPU (x86-64 without AVX for the library's generic build)
 * says nothing about a phone's speed: this checks that it works.
 */
@RunWith(AndroidJUnit4::class)
class PhoneVoiceRun {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val out = File(context.filesDir, "screenshots").apply { mkdirs() }
    private val results = File(out, "voice-results.txt")

    @Test
    fun theModelDownloadsAndSpeaksInEachVoice() {
        check(PhoneVoice.supported) { "The on-phone voice is not available on this device" }
        results.writeText("")
        val started = SystemClock.elapsedRealtime()
        for (f in Phonon.MODEL.files) {
            val file = ModelStore.file(context, f)
            if (file.length() != f.bytes) ModelDownload().download(f, file, { _, _ -> })
        }
        check(PhoneVoice.modelReady(context, PhoneEngine.PHONON)) { "Phonon did not download" }
        results.appendText("Downloaded ${Phonon.sizeLabel} in ${(SystemClock.elapsedRealtime() - started) / 1000} s\n")

        val prefs = Prefs(context).apply { phoneEngine = PhoneEngine.PHONON }
        val text = "I found three meetings on your calendar tomorrow. The first one starts at 9:30 with the design team."
        val failures = mutableListOf<String>()
        for (voice in listOf("", "Maeve", "Easton", "Maeve")) {
            val t0 = SystemClock.elapsedRealtime()
            var first = -1L
            var samples = 0L
            var peak = 0f
            val whole = PhoneVoice.speak(context, prefs, voice, text) { pcm ->
                if (first < 0) first = SystemClock.elapsedRealtime() - t0
                samples += pcm.size
                pcm.forEach { peak = maxOf(peak, abs(it)) }
                true
            }
            val took = SystemClock.elapsedRealtime() - t0
            val seconds = samples.toDouble() / Phonon.SAMPLE_RATE
            val line = "${voice.ifEmpty { "default" }}: %.2f s of audio in %d ms (%.1fx real time), first audio after %d ms, peak %.2f%s"
                .format(seconds, took, seconds * 1000 / took.coerceAtLeast(1), first, peak, if (whole) "" else ", stopped early")
            results.appendText(line + "\n")
            if (!whole || seconds < 3 || seconds > 20 || peak < 0.05f) failures += line
        }
        PhoneVoice.release()
        check(failures.isEmpty()) { "Phonon did not speak as expected:\n${failures.joinToString("\n")}" }
    }
}

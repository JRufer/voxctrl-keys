package ai.voxctrl.keys

import ai.voxctrl.keys.core.ModelDownload
import ai.voxctrl.keys.core.PhoneEngine
import ai.voxctrl.keys.core.PocketTts
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * Pocket TTS end to end, on the emulator: its files are downloaded from
 * Hugging Face by [ModelDownload] (pinned size and checksum), the native
 * library loads it, a voice is made on the phone from the bundled 11-second
 * speech sample (`jfk.wav`, the same path a recording or chosen file takes),
 * and sentences are spoken in a Kyutai voice and in the voice just made.
 * Timings and levels go to `pocket-results.txt` beside the screenshots.
 *
 * The emulator's CPU says nothing about a phone's speed: this checks that it
 * works, and gives a number to compare with Phonon on the same machine.
 */
@RunWith(AndroidJUnit4::class)
class PocketVoiceRun {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val out = File(context.filesDir, "screenshots").apply { mkdirs() }
    private val results = File(out, "pocket-results.txt")

    @Test
    fun theModelDownloadsMakesAVoiceAndSpeaks() {
        check(PhoneVoice.supported) { "The on-phone voice is not available on this device" }
        results.writeText("")
        val started = SystemClock.elapsedRealtime()
        for (f in PocketTts.MODEL.files) {
            val file = ModelStore.file(context, f)
            if (file.length() != f.bytes) ModelDownload().download(f, file, { _, _ -> })
        }
        check(PhoneVoice.modelReady(context, PhoneEngine.POCKET)) { "Pocket TTS did not download" }
        results.appendText("Downloaded ${PocketTts.sizeLabel} in ${(SystemClock.elapsedRealtime() - started) / 1000} s\n")

        val prefs = Prefs(context).apply { phoneEngine = PhoneEngine.POCKET }
        val failures = mutableListOf<String>()
        try {
            // A sample that is too short is refused with a message, not a crash.
            val short = context.assets.open("jfk.wav").use { it.readBytes() }.copyOf(44 + 16_000 * 2 * 2)
            val refused = runCatching { PhoneVoice.makeOwnVoice(context, "Too short", short) }.exceptionOrNull()
            results.appendText("Two-second sample: ${refused?.message ?: "accepted (wrong)"}\n")
            if (refused == null) failures += "a two-second sample was accepted"

            val sample = context.assets.open("jfk.wav").use { it.readBytes() }
            val t0 = SystemClock.elapsedRealtime()
            val mine = PhoneVoice.makeOwnVoice(context, "Test voice", sample)
            results.appendText("Loaded the model and made a voice from the sample in ${SystemClock.elapsedRealtime() - t0} ms\n")
            check(PhoneVoice.ownVoices(context).any { it.id == mine.id && it.name == "Test voice" }) { "The voice was not kept" }

            val text = "I found three meetings on your calendar tomorrow. The first one starts at 9:30 with the design team."
            for ((label, setting) in listOf("Alba" to "Alba", "own voice" to mine.setting, "own voice again" to mine.setting)) {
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
                val seconds = samples.toDouble() / PocketTts.SAMPLE_RATE
                val line = "$label: %.2f s of audio in %d ms (%.1fx real time), first audio after %d ms, peak %.2f%s"
                    .format(seconds, took, seconds * 1000 / took.coerceAtLeast(1), first, peak, if (whole) "" else ", stopped early")
                results.appendText(line + "\n")
                if (!whole || seconds < 3 || seconds > 20 || peak < 0.05f) failures += line
            }

            // After a fresh load the voice is made again from its kept sample.
            PhoneVoice.release()
            val t2 = SystemClock.elapsedRealtime()
            var reloaded = 0L
            PhoneVoice.speak(context, prefs, mine.setting, "Hello again.") { pcm -> reloaded += pcm.size; true }
            results.appendText("Reloaded and spoke in the kept voice in ${SystemClock.elapsedRealtime() - t2} ms (${reloaded / PocketTts.SAMPLE_RATE.toDouble()} s of audio)\n")
            if (reloaded < PocketTts.SAMPLE_RATE / 2) failures += "nothing spoken in the kept voice after reloading"

            PhoneVoice.deleteOwnVoice(context, mine.id)
            check(PhoneVoice.ownVoices(context).none { it.id == mine.id }) { "The voice was not deleted" }
        } finally {
            PhoneVoice.release()
            prefs.phoneEngine = PhoneEngine.PHONON
        }
        check(failures.isEmpty()) { "Pocket TTS did not work as expected:\n${failures.joinToString("\n")}" }
    }
}

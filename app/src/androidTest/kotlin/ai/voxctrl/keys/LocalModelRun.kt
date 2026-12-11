package ai.voxctrl.keys

import ai.voxctrl.keys.core.LocalModels
import ai.voxctrl.keys.core.ModelDownload
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Button
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * On-device transcription end to end, on the emulator: each model is
 * downloaded from Hugging Face by [ModelDownload] (size, checksum and header
 * checked), then run on the bundled sample clip through the real Model test
 * page, which is captured. The results go to `model-results.txt` beside the
 * screenshots.
 *
 * An emulator's x86-64 CPU says nothing about a phone's speed; this checks
 * that the downloads, the native engine and every model work, and what each
 * heard. scripts/readme-screenshots.sh runs it before the settings
 * screenshots, so those show the models downloaded.
 */
@RunWith(AndroidJUnit4::class)
class LocalModelRun {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val out = File(context.filesDir, "screenshots").apply { mkdirs() }
    private val results = File(out, "model-results.txt")

    @Test
    fun everyModelDownloadsAndTranscribesTheSample() {
        check(LocalEngine.supported) { "The engine is not available on this device" }
        results.writeText("transcribe.cpp ${LocalEngine.version()}\n\n")
        val prefs = Prefs(context)
        prefs.onDevice = true
        prefs.localModel = LocalModels.MOONSHINE_SMALL.id
        prefs.localThreads = 4

        for (model in LocalModels.ALL) {
            val file = ModelStore.file(context, model)
            if (!ModelStore.ready(context, model)) {
                val started = SystemClock.elapsedRealtime()
                val sha = ModelDownload().download(model, file, { _, _ -> })
                results.appendText(
                    "${model.name}: downloaded ${file.length()} bytes in ${(SystemClock.elapsedRealtime() - started) / 1000} s, " +
                        "SHA-256 ${sha ?: "not stated"}\n",
                )
            }
        }

        val failures = mutableListOf<String>()
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            lateinit var activity: SettingsActivity
            scenario.onActivity {
                activity = it
                it.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
                it.show(SettingsActivity.Page.MODEL_TEST)
            }
            settle(1500)
            for ((index, model) in LocalModels.ALL.withIndex()) {
                main {
                    activity.findViewById<Spinner>(R.id.spinner_test_model).setSelection(index)
                    activity.findViewById<Button>(R.id.btn_test_sample).performClick()
                }
                val status = waitForResult(activity)
                var result = ""
                main { result = activity.findViewById<TextView>(R.id.test_result).text.toString() }
                results.appendText("\n== ${model.name}\n$status\n$result\n")
                if (!status.startsWith(model.name)) failures += "${model.name}: $status"
                // The result card, scrolled into view.
                main {
                    val card = activity.findViewById<TextView>(R.id.test_result)
                    activity.findViewById<ScrollView>(R.id.page_scroll).scrollTo(0, (card.parent as android.view.View).top)
                }
                settle(800)
                capture("model-test-${model.id}")
            }
            var history = ""
            main { history = activity.findViewById<TextView>(R.id.test_history).text.toString() }
            results.appendText("\n== Runs\n$history\n")
        }
        main { LocalEngine.release() }
        check(failures.isEmpty()) { failures.joinToString("\n") }
    }

    /** The status line once the run has finished or failed; up to 15 minutes, for a slow emulator. */
    private fun waitForResult(activity: SettingsActivity): String {
        val deadline = SystemClock.elapsedRealtime() + 15 * 60_000L
        var status = ""
        while (SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(1000)
            var enabled = false
            main {
                status = activity.findViewById<TextView>(R.id.test_status).text.toString()
                enabled = activity.findViewById<Button>(R.id.btn_test_sample).isEnabled
            }
            if (enabled && !status.startsWith("Loading") && !status.startsWith("Running")) return status
        }
        return "Timed out: $status"
    }

    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun settle(ms: Long = 600) {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(ms)
    }

    private fun capture(name: String) {
        val bitmap: Bitmap = instrumentation.uiAutomation.takeScreenshot()
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

package ai.voxctrl.keys

import ai.voxctrl.keys.core.LocalModel
import ai.voxctrl.keys.core.LocalModels
import ai.voxctrl.keys.core.ModelTest
import ai.voxctrl.keys.core.Wav
import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import android.widget.TextView
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Settings → Model test, a debug page: runs a downloaded model on the
 * bundled sample clip or on a sentence the user reads, and shows what it
 * cost on this phone (latency, CPU, memory) and how well it heard (word
 * error rate against what was said). The numbers and their arithmetic are
 * in [ModelTest]; this page measures and shows them.
 *
 * Each test reloads the model, runs the clip once to warm it up (reported
 * as "First run") and again to measure, as the keyboard runs a model it
 * already has loaded.
 */
class ModelTestSection(private val activity: Activity, private val prefs: Prefs) {
    private val modelSpinner: Spinner = activity.findViewById(R.id.spinner_test_model)
    private val threadSpinner: Spinner = activity.findViewById(R.id.spinner_test_threads)
    private val sentence: TextView = activity.findViewById(R.id.test_sentence)
    private val record: Button = activity.findViewById(R.id.btn_test_record)
    private val sample: Button = activity.findViewById(R.id.btn_test_sample)
    private val status: TextView = activity.findViewById(R.id.test_status)
    private val result: TextView = activity.findViewById(R.id.test_result)
    private val history: TextView = activity.findViewById(R.id.test_history)
    private val threadChoices = activity.resources.getStringArray(R.array.test_threads).map { it.toInt() }
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "voxctrl-model-test") }

    private var sentenceIndex = 0
    private var recorder: Recorder? = null
    private var busy = false
    private var last: ModelTest.Run? = null
    private val runs = ArrayList<String>()

    init {
        refreshModels()
        modelSpinner.setSelection(LocalModels.ALL.indexOfFirst { it.id == prefs.localModel }.coerceAtLeast(0))
        threadSpinner.setSelection(threadChoices.indexOf(prefs.localThreads).takeIf { it >= 0 } ?: 2)
        threadSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, index: Int, id: Long) {
                // The keyboard uses the count that tested best last.
                prefs.localThreads = threadChoices[index]
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        activity.findViewById<TextView>(R.id.test_device).text = activity.getString(
            R.string.test_device,
            LocalEngine.version(),
            Build.SUPPORTED_ABIS.firstOrNull() ?: "?",
            Runtime.getRuntime().availableProcessors(),
        )
        status.setText(if (LocalEngine.supported) R.string.test_idle else R.string.on_device_unsupported)
        showSentence()
        sample.setOnClickListener { runSample() }
        record.setOnClickListener { if (recorder == null) startRecording() else stopRecording() }
        activity.findViewById<Button>(R.id.btn_test_next).setOnClickListener {
            sentenceIndex = (sentenceIndex + 1) % ModelTest.SENTENCES.size
            showSentence()
        }
        activity.findViewById<Button>(R.id.btn_test_copy).setOnClickListener { copy() }
        activity.findViewById<Button>(R.id.btn_test_unload).setOnClickListener {
            if (busy) return@setOnClickListener
            worker.execute {
                LocalEngine.release()
                activity.runOnUiThread { status.setText(R.string.test_unloaded) }
            }
        }
        if (!LocalEngine.supported) listOf(sample, record).forEach { it.isEnabled = false }
    }

    /** The model list, marking those not downloaded yet. Called again when the page is shown. */
    fun refreshModels() {
        val names = LocalModels.ALL.map {
            if (ModelStore.ready(activity, it)) it.name else activity.getString(R.string.test_not_downloaded, it.name)
        }
        val keep = modelSpinner.selectedItemPosition
        modelSpinner.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_item, names).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        if (keep >= 0) modelSpinner.setSelection(keep)
    }

    /** The page was left or the screen closed: a recording in progress stops and is thrown away. */
    fun stop() {
        recorder?.stop()
        recorder = null
        record.setText(R.string.test_record)
    }

    private fun showSentence() {
        sentence.text = ModelTest.SENTENCES[sentenceIndex]
    }

    private fun chosen(): LocalModel? {
        val model = LocalModels.ALL.getOrNull(modelSpinner.selectedItemPosition) ?: return null
        if (!ModelStore.ready(activity, model)) {
            status.text = activity.getString(R.string.test_needs_download, model.name)
            return null
        }
        return model
    }

    private fun runSample() {
        if (busy) return
        val model = chosen() ?: return
        val pcm = activity.assets.open(ModelTest.SAMPLE_ASSET).use { it.readBytes() }
            .let { Wav.decode(it) }?.let { Wav.floatsOf(it) } ?: return
        measure(model, pcm, ModelTest.SAMPLE_TEXT, activity.getString(R.string.test_source_sample))
    }

    private fun startRecording() {
        if (busy) return
        chosen() ?: return
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status.setText(R.string.test_needs_mic)
            return
        }
        val started = Recorder(
            onChunk = { total, _, _ -> if (total >= MAX_TEST_SAMPLES) activity.runOnUiThread { stopRecording() } },
            onLimit = { activity.runOnUiThread { stopRecording() } },
        )
        if (!started.start()) {
            status.setText(R.string.mic_unavailable)
            return
        }
        recorder = started
        record.setText(R.string.test_stop_record)
        status.setText(R.string.test_listening)
    }

    private fun stopRecording() {
        val recording = recorder ?: return
        recording.stop()
        recorder = null
        record.setText(R.string.test_record)
        val model = chosen() ?: return
        val pcm = recording.snapshotPcm()
        measure(model, Wav.toFloats(pcm), ModelTest.SENTENCES[sentenceIndex], activity.getString(R.string.test_source_voice))
    }

    private fun measure(model: LocalModel, pcm: FloatArray, reference: String, source: String) {
        busy = true
        listOf(sample, record).forEach { it.isEnabled = false }
        status.text = activity.getString(R.string.test_loading, model.name)
        val threads = threadChoices[threadSpinner.selectedItemPosition.coerceAtLeast(0)]
        val file = ModelStore.file(activity, model)
        val language = prefs.language
        worker.execute {
            val outcome: Any = try {
                run(model, file, threads, pcm, reference, language)
            } catch (e: Throwable) {
                e
            }
            activity.runOnUiThread {
                busy = false
                listOf(sample, record).forEach { it.isEnabled = true }
                when (outcome) {
                    is ModelTest.Run -> show(outcome, source)
                    is Throwable -> status.text = activity.getString(
                        R.string.test_failed,
                        outcome.message ?: outcome.javaClass.simpleName,
                    )
                }
            }
        }
    }

    /** On the worker thread. */
    private fun run(
        model: LocalModel,
        file: File,
        threads: Int,
        pcm: FloatArray,
        reference: String,
        language: String,
    ): ModelTest.Run {
        LocalEngine.release()
        val before = memory()
        val loadMs = LocalEngine.load(model, file, threads)
        activity.runOnUiThread { status.text = activity.getString(R.string.test_running, model.name) }

        // Resident memory, sampled while the model runs; the most seen is the peak.
        val peak = AtomicLong(before.residentKb)
        val sampling = AtomicBoolean(true)
        val sampler = Thread({
            while (sampling.get()) {
                val now = memory().residentKb
                peak.accumulateAndGet(now) { a, b -> maxOf(a, b) }
                SystemClock.sleep(SAMPLE_EVERY_MS)
            }
        }, "voxctrl-model-test-memory").apply { start() }

        try {
            val firstStart = SystemClock.elapsedRealtime()
            LocalEngine.transcribe(pcm, language)
            val firstRunMs = SystemClock.elapsedRealtime() - firstStart
            val loaded = memory()

            val cpuStart = Process.getElapsedCpuTime()
            val start = SystemClock.elapsedRealtime()
            val text = LocalEngine.transcribe(pcm, language)
            val latencyMs = SystemClock.elapsedRealtime() - start
            val cpuMs = Process.getElapsedCpuTime() - cpuStart
            val timings = LocalEngine.timings()
            sampling.set(false)
            sampler.join()
            return ModelTest.Run(
                model = model,
                threads = threads,
                audioMs = pcm.size * 1000L / Wav.SAMPLE_RATE,
                loadMs = loadMs,
                latencyMs = latencyMs,
                firstRunMs = firstRunMs,
                cpuMs = cpuMs,
                cores = Runtime.getRuntime().availableProcessors(),
                rssBeforeLoadKb = before.residentKb,
                rssLoadedKb = loaded.residentKb,
                rssPeakKb = maxOf(peak.get(), loaded.residentKb),
                encodeMs = timings[2],
                decodeMs = timings[3],
                transcript = text,
                reference = reference,
            )
        } finally {
            sampling.set(false)
        }
    }

    private fun memory(): ModelTest.Memory =
        ModelTest.parseStatus(File("/proc/self/status").readText()) ?: ModelTest.Memory(0, 0)

    private fun show(run: ModelTest.Run, source: String) {
        last = run
        status.text = activity.getString(R.string.test_done, run.model.name, source)
        result.text = buildString {
            run.lines().forEach { (label, value) -> append(label).append(": ").append(value).append('\n') }
            append('\n').append("Heard: ").append(run.transcript.ifEmpty { "(nothing)" })
        }
        val wer = run.accuracy?.let { String.format(Locale.ROOT, "%4.1f%%", it.percent) } ?: "   -"
        runs.add(
            0,
            String.format(
                Locale.ROOT,
                "%-6s t%d %-6s %6s %4.1fx %3.0f%% %s %s",
                run.model.id.removePrefix("moonshine-streaming-").removePrefix("cohere-transcribe-2.0-"),
                // Columns: model, threads, clip, latency, speed, CPU share, peak memory, WER.
                run.threads,
                source.take(6),
                ModelTest.ms(run.latencyMs).replace(" ", ""),
                run.speed,
                run.cpuPercent,
                ModelTest.mb(run.rssPeakKb).replace(" ", ""),
                wer,
            ),
        )
        history.text = runs.joinToString("\n")
    }

    private fun copy() {
        val run = last ?: return
        val text = run.report() + "\n\n" + runs.joinToString("\n")
        activity.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText(activity.getString(R.string.page_model_test), text))
        status.setText(R.string.test_copied)
    }

    private companion object {
        /** A test recording stops itself at 30 seconds. */
        const val MAX_TEST_SAMPLES = Wav.SAMPLE_RATE * 30
        const val SAMPLE_EVERY_MS = 20L
    }
}

package ai.voxctrl.keys.core

import java.util.Locale

/**
 * Settings → Model test: what a model cost to run on this phone and how
 * well it heard. The app measures; this holds the numbers, the arithmetic
 * and how they are said, so both are tested off the phone.
 */
object ModelTest {
    /** A clip that ships with the app, so every model can be compared on the same audio. */
    const val SAMPLE_ASSET = "jfk.wav"

    /** What is said in [SAMPLE_ASSET]: John F. Kennedy's inaugural address, 1961 (public domain). */
    const val SAMPLE_TEXT =
        "And so, my fellow Americans, ask not what your country can do for you, ask what you can do for your country."

    /**
     * Sentences to read aloud for a test in the user's own voice and room.
     * Ordinary dictation: names, numbers said as words, a question, an
     * aside, the kind of thing a keyboard is used for.
     */
    val SENTENCES = listOf(
        "Can you pick up some milk and eggs on your way home tonight?",
        "The meeting moved to Thursday at three, so let's push the review to Friday morning.",
        "I left the keys on the kitchen counter next to the blue coffee mug.",
        "Please send the final report to the whole team before the end of the week.",
        "We drove up the coast for two hours and stopped for lunch at a small fish restaurant.",
        "Remind me to call the dentist tomorrow about moving my appointment.",
        "The quick brown fox jumps over the lazy dog while the farmer watches from the barn.",
        "Thanks for the update, I will take a look at it after lunch and get back to you.",
    )

    /** Memory of the app's process, read from `/proc/self/status`, in kilobytes. */
    data class Memory(val residentKb: Long, val peakKb: Long)

    /** Reads VmRSS (resident now) and VmHWM (the most it has been resident) from `/proc/self/status` text. */
    fun parseStatus(status: String): Memory? {
        fun field(name: String): Long? = status.lineSequence()
            .firstOrNull { it.startsWith("$name:") }
            ?.substringAfter(':')?.trim()?.substringBefore(' ')?.toLongOrNull()
        val rss = field("VmRSS") ?: return null
        return Memory(rss, field("VmHWM") ?: rss)
    }

    /** One run of a model on one clip. Times in milliseconds, memory in kilobytes. */
    data class Run(
        val model: LocalModel,
        val threads: Int,
        val audioMs: Long,
        /** Reading the model. */
        val loadMs: Long,
        /**
         * From handing the audio over to having the text, on the second run
         * of the clip: what a dictation waits for once the keyboard has the
         * model loaded.
         */
        val latencyMs: Long,
        /** The same for the first run straight after loading, which pays for warming up. */
        val firstRunMs: Long,
        /** CPU time the app's process used during the second run, on all cores together. */
        val cpuMs: Long,
        val cores: Int,
        val rssBeforeLoadKb: Long,
        /**
         * Resident after loading and the first run. Weights are memory-mapped,
         * so they only become resident once a run reads them.
         */
        val rssLoadedKb: Long,
        /** The most resident memory seen while either run ran, sampled every few milliseconds. */
        val rssPeakKb: Long,
        /** transcribe.cpp's own split of the run, when it reports one. */
        val encodeMs: Float,
        val decodeMs: Float,
        val transcript: String,
        val reference: String?,
    ) {
        /** Seconds of audio per second of work: above 1 is faster than real time. */
        val speed: Double get() = if (latencyMs <= 0) 0.0 else audioMs.toDouble() / latencyMs

        /** Cores kept busy on average while it ran. */
        val coresBusy: Double get() = if (latencyMs <= 0) 0.0 else cpuMs.toDouble() / latencyMs

        /** Of the whole phone's CPU, in percent. */
        val cpuPercent: Double get() = if (cores <= 0) 0.0 else coresBusy * 100.0 / cores

        val accuracy: WordErrorRate? get() = reference?.let { WordErrorRate.of(it, transcript) }

        /** The model's own memory: what loading it (and its first run) added to the process. */
        val modelKb: Long get() = (rssLoadedKb - rssBeforeLoadKb).coerceAtLeast(0)

        /** What running it added on top of the loaded model. */
        val workingKb: Long get() = (rssPeakKb - rssLoadedKb).coerceAtLeast(0)

        /** Label and value, in the order the page shows them. */
        fun lines(): List<Pair<String, String>> {
            val out = ArrayList<Pair<String, String>>()
            out += "Audio" to "%.1f s".format(Locale.ROOT, audioMs / 1000.0)
            out += "Latency" to "${ms(latencyMs)} (%.1f× real time)".format(Locale.ROOT, speed)
            if (encodeMs > 0 || decodeMs > 0) out += "Encode / decode" to "${ms(encodeMs.toLong())} / ${ms(decodeMs.toLong())}"
            out += "First run" to ms(firstRunMs)
            out += "Load" to ms(loadMs)
            out += "CPU" to "${ms(cpuMs)} CPU time · %.1f of $cores cores · %.0f%%".format(Locale.ROOT, coresBusy, cpuPercent)
            out += "Threads" to threads.toString()
            out += "Memory" to "${mb(rssPeakKb)} peak · model ${mb(modelKb)} · run +${mb(workingKb)}"
            accuracy?.let { wer ->
                out += "Accuracy" to "%.1f%% WER (%d of %d words) · published %.2f%%".format(
                    Locale.ROOT,
                    wer.percent, wer.errors, wer.referenceWords, model.publishedWer,
                )
                if (wer.mistakes.isNotEmpty()) out += "Mistakes" to wer.mistakes.joinToString("  ")
            }
            return out
        }

        /** The whole run as plain text, for copying into a bug report or a chat. */
        fun report(): String = buildString {
            append(model.name).append('\n')
            this@Run.lines().forEach { (label, value) -> append(label).append(": ").append(value).append('\n') }
            append("Heard: ").append(transcript.ifEmpty { "(nothing)" })
            reference?.let { append("\nSaid: ").append(it) }
        }
    }

    fun ms(value: Long): String = if (value < 1000) "$value ms" else "%.2f s".format(Locale.ROOT, value / 1000.0)

    fun mb(kb: Long): String = "${(kb + 512) / 1024} MB"
}

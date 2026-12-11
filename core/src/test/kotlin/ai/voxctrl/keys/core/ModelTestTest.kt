package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelTestTest {
    @Test
    fun memoryIsReadFromProcStatus() {
        val status = "Name:\tai.voxctrl.keys\nVmPeak:\t 9000000 kB\nVmHWM:\t  512000 kB\nVmRSS:\t  400000 kB\nThreads:\t40\n"
        assertEquals(ModelTest.Memory(400_000, 512_000), ModelTest.parseStatus(status))
        assertNull(ModelTest.parseStatus("Name:\tx\n"))
    }

    private fun run(transcript: String, reference: String? = ModelTest.SAMPLE_TEXT) = ModelTest.Run(
        model = LocalModels.MOONSHINE_SMALL, threads = 4, audioMs = 11_000, loadMs = 850, latencyMs = 1_100, firstRunMs = 1_900,
        cpuMs = 3_850, cores = 8, rssBeforeLoadKb = 100 * 1024, rssLoadedKb = 300 * 1024, rssPeakKb = 360 * 1024,
        encodeMs = 400f, decodeMs = 650f, transcript = transcript, reference = reference,
    )

    @Test
    fun speedCpuAndMemoryAreWorkedOut() {
        val r = run(ModelTest.SAMPLE_TEXT)
        assertEquals(10.0, r.speed, 1e-9)
        assertEquals(3.5, r.coresBusy, 1e-9)
        assertEquals(43.75, r.cpuPercent, 1e-9)
        assertEquals(200L * 1024, r.modelKb)
        assertEquals(60L * 1024, r.workingKb)
        assertEquals(0.0, r.accuracy!!.percent, 0.0)
    }

    @Test
    fun thePageShowsEveryMeasure() {
        val lines = run("and so my fellow americans ask not what your county can do for you").lines().toMap()
        assertEquals("11.0 s", lines["Audio"])
        assertEquals("1.10 s (10.0× real time)", lines["Latency"])
        assertEquals("400 ms / 650 ms", lines["Encode / decode"])
        assertEquals("850 ms", lines["Load"])
        assertEquals("1.90 s", lines["First run"])
        assertEquals("3.85 s CPU time · 3.5 of 8 cores · 44%", lines["CPU"])
        assertEquals("360 MB peak · model 200 MB · run +60 MB", lines["Memory"])
        assertTrue(lines["Accuracy"]!!.startsWith("40.9% WER (9 of 22 words) · published 2.54%"))
        assertTrue(lines["Mistakes"]!!.startsWith("country→county"))
    }

    @Test
    fun withoutAReferenceThereIsNoAccuracy() {
        val r = run("hello", reference = null)
        assertNull(r.accuracy)
        assertTrue(r.lines().none { it.first == "Accuracy" })
        assertTrue(r.report().startsWith("Moonshine Streaming small\nAudio: 11.0 s"))
    }

    @Test
    fun audioBecomesFloatsForTheModel() {
        val pcm = shortArrayOf(0, 16384, -32768, 32767)
        val floats = Wav.toFloats(pcm)
        assertEquals(0f, floats[0], 0f)
        assertEquals(0.5f, floats[1], 0f)
        assertEquals(-1f, floats[2], 0f)
        assertTrue(floats[3] < 1f)
        val decoded = Wav.decode(Wav.encode(pcm))!!
        assertEquals(floats.toList(), Wav.floatsOf(decoded)!!.toList())
        assertNull(Wav.floatsOf(Wav.decode(Wav.encode(pcm, sampleRate = 8000))!!))
    }
}

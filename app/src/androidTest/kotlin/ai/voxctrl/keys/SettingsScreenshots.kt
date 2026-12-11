package ai.voxctrl.keys

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.ScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import kotlin.concurrent.thread

/**
 * Screenshots of the settings screen: home and its pages, as the real
 * SettingsActivity draws them. Not a test of behaviour.
 *
 * scripts/readme-screenshots.sh runs this once per window size and theme
 * (the Fold's cover screen and its unfolded screen, light and dark) and
 * passes `-e prefix <name>` to name the files.
 *
 * A stand-in VoxCtrl server answers the screen's questions, so it shows a
 * connected server named "homeserver". It is reached as an HTTP proxy, chosen
 * for that one host in this process only; nothing leaves the emulator.
 */
@RunWith(AndroidJUnit4::class)
class SettingsScreenshots {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val out = File(context.filesDir, "screenshots").apply { mkdirs() }
    private val prefix = InstrumentationRegistry.getArguments().getString("prefix") ?: "settings"
    private val server = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    private var previousSelector: ProxySelector? = null
    private val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val failures = java.util.Collections.synchronizedList(mutableListOf<String>())

    @Before
    fun setUp() {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                thread(isDaemon = true) { answer(socket) }
            }
        }
        // Requests to "homeserver" go to the stand-in; anything else as before.
        val stand = Proxy(Proxy.Type.HTTP, InetSocketAddress(InetAddress.getLoopbackAddress(), server.localPort))
        val before = ProxySelector.getDefault()
        previousSelector = before
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> =
                if (uri?.host == "homeserver") listOf(stand) else before?.select(uri) ?: listOf(Proxy.NO_PROXY)

            override fun connectFailed(uri: URI?, address: SocketAddress?, e: IOException?) {
                failures.add("$uri: $e")
            }
        })

        val prefs = Prefs(context)
        prefs.endpoint = "http://homeserver:8787/v1"
        prefs.apiKey = "vx_screenshot"
        prefs.liveText = true
        prefs.language = "en"
        prefs.vocabulary = "VoxCtrl, Tailscale, Hermes"
        prefs.voiceIsolation = true
        prefs.agentEnabled = true
        prefs.agentHosted = false
        prefs.agentName = "Hermes"
        prefs.speakReplies = true
        prefs.autoUpdateCheck = true
        prefs.updateAvailable = ""
        prefs.onDevice = true
        prefs.localModel = ai.voxctrl.keys.core.LocalModels.MOONSHINE_SMALL.id
        keyboard(on = true)
    }

    @After
    fun tearDown() {
        ProxySelector.setDefault(previousSelector)
        server.close()
        keyboard(on = true)
    }

    @Test
    fun settings() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            lateinit var activity: SettingsActivity
            scenario.onActivity {
                activity = it
                it.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
                it.currentFocus?.clearFocus()
            }
            settle(2500)
            capture("home")
            var status = ""
            var voiceLabel = ""
            main { status = activity.findViewById<android.widget.TextView>(R.id.server_status).text.toString() }

            main {
                activity.findViewById<ScrollView>(R.id.home_pane).fullScroll(View.FOCUS_DOWN)
                activity.currentFocus?.clearFocus()
            }
            settle()
            capture("home-groups")
            main { activity.findViewById<ScrollView>(R.id.home_pane).scrollTo(0, 0) }

            for (page in listOf(
                SettingsActivity.Page.SERVER,
                SettingsActivity.Page.DICTATION,
                SettingsActivity.Page.ON_DEVICE,
                SettingsActivity.Page.VOICE,
                SettingsActivity.Page.AGENT,
                SettingsActivity.Page.MODEL_TEST,
            )) {
                main {
                    activity.show(page)
                    activity.currentFocus?.clearFocus()
                }
                settle(1200)
                capture(page.name.lowercase())
                if (page == SettingsActivity.Page.VOICE) {
                    // The reply voice box shows the voice set on the server, not just its arrow.
                    main {
                        val picker = activity.findViewById<android.widget.Spinner>(R.id.spinner_reply_voice)
                        val label = picker.selectedView as? android.widget.TextView
                        voiceLabel = if (label == null || label.width == 0) "" else label.text.toString()
                    }
                }
            }
            check(voiceLabel == "Kokoro: af_heart") { "The reply voice box showed \"$voiceLabel\"" }
            check(status.startsWith("Connected")) {
                "The stand-in server was not reached: \"$status\"; requests $requests; proxy failures $failures"
            }
        }

        // A first run: the keyboard not turned on and no server yet.
        Prefs(context).endpoint = ""
        keyboard(on = false)
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
                it.currentFocus?.clearFocus()
            }
            settle(1500)
            capture("first-run")
        }
    }

    // ── The stand-in server ───────────────────────────────────────────────────

    /** Answers one request, made through the proxy: `GET http://homeserver:8787/health HTTP/1.1`. */
    private fun answer(socket: Socket) {
        socket.use { respond(it) }
    }

    private fun respond(it: Socket) {
        val input = it.getInputStream().bufferedReader()
        val request = input.readLine() ?: return
        requests.add(request)
        var length = 0
        while (true) {
            val header = input.readLine() ?: break
            if (header.isEmpty()) break
            if (header.startsWith("Content-Length:", ignoreCase = true)) length = header.substringAfter(':').trim().toIntOrNull() ?: 0
        }
        repeat(length) { input.read() }
        val path = request.split(' ').getOrNull(1).orEmpty().substringBefore('?')
        val body = when {
            path.endsWith("/health") ->
                """{"status":"ok","version":"0.9.26","model":"large-v3-turbo","contract":1,"voice_isolation":true,"tts":true}"""
            path.endsWith("/v1/models") -> """{"object":"list","data":[{"id":"large-v3-turbo","object":"model"}]}"""
            path.endsWith("/v1/voice-sample") -> """{"available":true,"enrolled":true,"seconds":21.5}"""
            path.endsWith("/v1/audio/speech") ->
                """{"available":true,"custom_voices":true,"engines":[{"id":"kokoro","name":"Kokoro","voices":["af_heart","am_adam"],"custom_voices":false},{"id":"pocket","name":"Pocket-TTS","voices":["alba"],"custom_voices":true}]}"""
            path.endsWith("/v1/voices") -> """{"voices":[{"name":"My voice","fingerprint":"0123456789abcdef"}]}"""
            path.endsWith("/v1/agent/voice") -> """{"shared":true,"engine":"kokoro","voice":"af_heart"}"""
            path.endsWith("/v1/agent") ->"""{"available":true,"name":"Hermes","deliver":["type","rewrite"]}"""
            else -> null
        }
        val status = if (body != null) "200 OK" else "404 Not Found"
        val bytes = (body ?: """{"error":"not found"}""").toByteArray()
        val output = it.getOutputStream()
        output.write(
            "HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                .toByteArray(),
        )
        output.write(bytes)
        output.flush()
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun keyboard(on: Boolean) {
        val ime = "${context.packageName}/.VoxKeyboardService"
        if (on) {
            shell("ime enable $ime")
            shell("ime set $ime")
        } else {
            shell("ime reset")
            shell("ime disable $ime")
        }
    }

    private fun shell(command: String) {
        val output = instrumentation.uiAutomation.executeShellCommand(command)
        val text = android.os.ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readText() }
        android.util.Log.i("SettingsScreenshots", "$command: $text")
    }

    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun settle(ms: Long = 600) {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(ms)
    }

    private fun capture(name: String) {
        val bitmap: Bitmap = instrumentation.uiAutomation.takeScreenshot()
        File(out, "$prefix-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

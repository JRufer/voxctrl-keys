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
        prefs.shortcuts = listOf(
            ai.voxctrl.keys.core.Shortcut("my address", "12 Main Street, Springfield"),
            ai.voxctrl.keys.core.Shortcut("sign off", "Kind regards,\nSam"),
        )
        prefs.voiceIsolation = true
        prefs.agentEnabled = true
        prefs.agentHosted = false
        prefs.agentName = "Hermes"
        prefs.speakReplies = true
        prefs.autoUpdateCheck = true
        prefs.updateAvailable = ""
        prefs.onDevice = true
        prefs.localModel = ai.voxctrl.keys.core.LocalModels.MOONSHINE_SMALL.id
        // Signed out, as a previous run may have left it.
        prefs.accountSession = null
        prefs.accountInfo = null
        prefs.accountBackup = null
        prefs.accountManagesSpeech = false
        prefs.accountManagesAgent = false
        prefs.accountProblem = ""
        prefs.accountSpeechProblem = ""
        prefs.accountServer = ""
        prefs.hostedName = ""
        keyboard(on = true)
    }

    @After
    fun tearDown() {
        ProxySelector.setDefault(previousSelector)
        server.close()
        keyboard(on = true)
    }

    /**
     * Signed in as a subscriber without going through the account server.
     * Just renewed, so nothing asks the account server for more.
     */
    private fun subscribed(prefs: Prefs) {
        prefs.accountSession = "vxs_screenshot"
        prefs.accountInfo = ai.voxctrl.keys.core.AccountInfo(
            username = "josh", name = null, email = null, plan = "plus", status = "active", subscriber = true, agentName = "",
        )
        prefs.accountRenewedAt = System.currentTimeMillis()
    }

    @Test
    fun settings() {
        // Signed out first: everything works without an account, the agent
        // behind your own VoxCtrl server included (docs/agent.md, "Who can use the agent").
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
            var lockShown = false
            var switchOn = true
            main { status = activity.findViewById<android.widget.TextView>(R.id.server_status).text.toString() }

            main {
                activity.findViewById<ScrollView>(R.id.home_pane).fullScroll(View.FOCUS_DOWN)
                activity.currentFocus?.clearFocus()
            }
            settle()
            capture("home-groups")
            main { activity.findViewById<ScrollView>(R.id.home_pane).scrollTo(0, 0) }

            for (page in listOf(
                SettingsActivity.Page.PLACE,
                SettingsActivity.Page.DICTATION,
                SettingsActivity.Page.SHORTCUTS,
                SettingsActivity.Page.VOICE,
                SettingsActivity.Page.AGENT,
                SettingsActivity.Page.REPLY_VOICE,
                SettingsActivity.Page.CONVERSATION,
                SettingsActivity.Page.CONNECTION,
                SettingsActivity.Page.MODEL_TEST,
                SettingsActivity.Page.ABOUT,
            )) {
                main {
                    activity.show(page)
                    activity.currentFocus?.clearFocus()
                }
                settle(1200)
                // Signed out, the AI agent page is usable: it is your own server's agent.
                capture(if (page == SettingsActivity.Page.AGENT) "agent-signed-out" else page.name.lowercase())
                if (page == SettingsActivity.Page.AGENT) {
                    main {
                        lockShown = activity.findViewById<View>(R.id.agent_locked).visibility == View.VISIBLE
                        switchOn = activity.findViewById<View>(R.id.switch_agent).isEnabled
                    }
                }
                if (page == SettingsActivity.Page.REPLY_VOICE) {
                    // The reply voice box shows the voice set on the server, not just its arrow.
                    main {
                        val picker = activity.findViewById<android.widget.Spinner>(R.id.spinner_reply_voice)
                        val label = picker.selectedView as? android.widget.TextView
                        voiceLabel = if (label == null || label.width == 0) "" else label.text.toString()
                    }
                }
            }
            check(voiceLabel == "Kokoro: af_heart") { "The reply voice box showed \"$voiceLabel\"" }
            check(!lockShown && switchOn) { "Signed out, the AI agent page was locked (note shown $lockShown, switch enabled $switchOn)" }
            check(status.startsWith("Connected")) {
                "The stand-in server was not reached: \"$status\"; requests $requests; proxy failures $failures"
            }
        }

        // A subscriber: the AI agent page, with the stand-in agent's skills.
        subscribed(Prefs(context))
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            lateinit var activity: SettingsActivity
            scenario.onActivity {
                activity = it
                it.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
                it.show(SettingsActivity.Page.AGENT)
                it.currentFocus?.clearFocus()
            }
            settle(1200)
            capture("agent")
            for (page in listOf(SettingsActivity.Page.KNOWS, SettingsActivity.Page.MEMORY, SettingsActivity.Page.PERSONALITY, SettingsActivity.Page.DEVICES)) {
                main {
                    activity.show(page)
                    activity.currentFocus?.clearFocus()
                }
                settle(1200)
                capture("agent-${page.name.lowercase()}")
            }
            // Learn more opens the rest of a setting's help in place.
            var help = "" to ""
            main {
                activity.show(SettingsActivity.Page.AGENT)
                val note = activity.findViewById<HelpText>(R.id.agent_also_heard_note)
                val before = note.text.toString()
                note.performClick()
                help = before to note.text.toString()
            }
            settle()
            capture("agent-learn-more")
            check(help.second.length > help.first.length) { "Learn more showed nothing more: \"${help.second}\"" }
            main {
                activity.show(SettingsActivity.Page.SKILLS)
                activity.currentFocus?.clearFocus()
            }
            // The stand-in agent's two skills are in the dropdown, and the first one's text is in the box.
            val shown = {
                var n = 0
                var box = ""
                main {
                    n = activity.findViewById<android.widget.Spinner>(R.id.spinner_skill).adapter?.count ?: 0
                    box = activity.findViewById<android.widget.EditText>(R.id.edit_skill).text.toString()
                }
                n to box
            }
            runCatching { waitFor("listing skills") { shown().let { it.first == 2 && it.second.contains("morning-summary") } } }
            val skillRows = shown().let { (n, box) -> if (box.contains("morning-summary")) n else -n }
            settle()
            capture("agent-skills")
            check(skillRows == 2) {
                "The skills dropdown held ${kotlin.math.abs(skillRows)} skills, not the stand-in agent's 2" +
                    if (skillRows < 0) ", and the first one's text was not in the box" else ""
            }
            // Back goes up one page at a time.
            val up = mutableListOf<SettingsActivity.Page?>()
            repeat(2) {
                main {
                    activity.findViewById<View>(R.id.btn_back).performClick()
                    up.add(activity.current)
                }
            }
            check(up == listOf(SettingsActivity.Page.KNOWS, SettingsActivity.Page.AGENT)) { "Back from Skills went to $up" }
        }

        // Vox AI (the account's agent) with an account that is not a subscriber: locked.
        Prefs(context).accountManagesAgent = true
        Prefs(context).accountInfo = ai.voxctrl.keys.core.AccountInfo(
            username = "josh", name = null, email = null, plan = "plus", status = "active", subscriber = false, agentName = "",
        )
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            lateinit var activity: SettingsActivity
            scenario.onActivity {
                activity = it
                it.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
                it.show(SettingsActivity.Page.AGENT)
                it.currentFocus?.clearFocus()
            }
            settle(1200)
            capture("agent-locked")
            var lockShown = false
            var switchOn = true
            main {
                lockShown = activity.findViewById<View>(R.id.agent_locked).visibility == View.VISIBLE
                switchOn = activity.findViewById<View>(R.id.switch_agent).isEnabled
            }
            // The pages under it are out of reach too.
            var redirected: SettingsActivity.Page? = null
            var rowsOn = true
            main {
                activity.show(SettingsActivity.Page.MEMORY)
                redirected = activity.current
                val rows = activity.findViewById<android.view.ViewGroup>(R.id.group_agent_yours)
                rowsOn = (0 until rows.childCount).any { rows.getChildAt(it).isEnabled }
            }
            check(redirected == SettingsActivity.Page.AGENT && !rowsOn) { "Locked, Memory opened $redirected (rows enabled $rowsOn)" }
            check(lockShown && !switchOn) { "Vox AI without a subscription was not locked (note shown $lockShown, switch enabled $switchOn)" }
        }
        Prefs(context).accountManagesAgent = false
        Prefs(context).accountSession = null
        Prefs(context).accountInfo = null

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

    /**
     * Settings → Where dictation runs: choosing a place saves it, a pairing
     * code goes in the same box as an address, and home counts dictation as
     * ready on the phone alone once its model is here.
     */
    @Test
    fun place() {
        val prefs = Prefs(context)
        prefs.endpoint = ""
        prefs.apiKey = null
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            lateinit var activity: SettingsActivity
            scenario.onActivity {
                activity = it
                it.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
                it.show(SettingsActivity.Page.PLACE)
                it.currentFocus?.clearFocus()
            }
            settle(800)
            capture("place-no-server")
            var detail = ""
            main {
                detail = activity.findViewById<View>(R.id.check_dictation)
                    .findViewById<android.widget.TextView>(R.id.check_detail).text.toString()
            }
            val model = ai.voxctrl.keys.core.LocalModels.MOONSHINE_SMALL
            if (LocalEngine.supported) {
                val expected = if (ModelStore.ready(context, model)) "On this phone" else "Download the speech model"
                check(detail.startsWith(expected)) { "Home said \"$detail\" with no server" }
            }

            main { activity.findViewById<View>(R.id.pick_server).performClick() }
            settle(500)
            check(!prefs.onDevice) { "Choosing the server was not saved" }
            // {"h":"homeserver","p":8787,"k":"vx_paired"}
            val json = "{\"h\":\"homeserver\",\"p\":8787,\"k\":\"vx_paired\"}"
            val code = "vxpair_" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())
            main {
                activity.findViewById<android.widget.EditText>(R.id.edit_address).setText(code)
                activity.findViewById<View>(R.id.btn_test).performClick()
            }
            val status = {
                var text = ""
                main { text = activity.findViewById<android.widget.TextView>(R.id.server_status).text.toString() }
                text
            }
            waitFor("pairing") { status().startsWith("Connected") }
            check(prefs.endpoint == "http://homeserver:8787/v1" && prefs.apiKey == "vx_paired") { "Paired to ${prefs.endpoint}" }
            main { activity.currentFocus?.clearFocus() }
            settle(500)
            capture("place-server")
        }
    }

    /**
     * Settings → Account: signed out, then signed in through the page itself
     * to a stand-in account server (on this device's loopback address, so plain http is allowed),
     * which hands out a speech server and an agent. Checks that signing in
     * applies them and signing out gives the user's own settings back.
     * scripts/readme-screenshots.sh also runs this alone in landscape.
     */
    @Test
    fun account() {
        val prefs = Prefs(context)
        val own = prefs.hostedSettings()
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            lateinit var activity: SettingsActivity
            scenario.onActivity {
                activity = it
                it.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            }
            settle(1500)
            main {
                activity.show(SettingsActivity.Page.ACCOUNT)
                activity.findViewById<android.widget.EditText>(R.id.edit_account_server).setText(standInAddress())
                activity.findViewById<android.widget.EditText>(R.id.edit_account_username).setText("josh")
                activity.currentFocus?.clearFocus()
            }
            settle(800)
            capture("account")

            main {
                activity.findViewById<android.widget.EditText>(R.id.edit_account_password).setText("correct horse battery")
                activity.findViewById<android.widget.Button>(R.id.btn_account_sign_in).performClick()
            }
            waitFor("signing in") { prefs.signedIn && prefs.accountManagesSpeech && prefs.accountManagesAgent }
            settle(2500)
            main { activity.currentFocus?.clearFocus() }
            capture("account-signed-in")
            check(prefs.endpoint == "http://homeserver:8788/v1") { "speech not applied: ${prefs.endpoint}" }
            check(prefs.agentHosted && prefs.hostedEndpoint == "http://homeserver:8090/v1") { "agent not applied: ${prefs.hostedEndpoint}" }
            check(prefs.hostedKey == "vxt_screenshot") { "agent token not applied" }
            check(prefs.hostedName == "Juniper") { "agent name not taken from the account: ${prefs.hostedName}" }
            check(prefs.accountBackup == own) { "the user's own settings were not kept" }

            for (page in listOf(
                SettingsActivity.Page.PLACE,
                SettingsActivity.Page.AGENT,
                SettingsActivity.Page.REPLY_VOICE,
                SettingsActivity.Page.CAN_USE,
                SettingsActivity.Page.DEVICES,
                SettingsActivity.Page.CONNECTION,
            )) {
                main {
                    activity.show(page)
                    activity.currentFocus?.clearFocus()
                }
                settle(1500)
                capture("${page.name.lowercase()}-account")
            }

            var signedOut = false
            main { Accounts.signOut(activity) { signedOut = true } }
            waitFor("signing out") { signedOut }
            check(!prefs.signedIn) { "still signed in" }
            check(prefs.hostedSettings() == own) { "own settings not restored: ${prefs.hostedSettings()}" }
            check(requests.any { it.startsWith("POST /account/v1/logout") }) { "the server was not told: $requests" }
        }
    }

    /**
     * The stand-in reached directly, not through the proxy. Android's loopback
     * address is `::1`, so the stand-in listens there and not on 127.0.0.1.
     */
    private fun standInAddress(): String {
        val loopback = server.inetAddress
        val host = if (loopback is java.net.Inet6Address) "[${loopback.hostAddress?.substringBefore('%')}]" else loopback.hostAddress
        return "http://$host:${server.localPort}"
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + 15_000
        while (!done()) {
            check(SystemClock.uptimeMillis() < until) {
                "Timed out $what: problem \"${Prefs(context).accountProblem}\"; requests $requests; proxy failures $failures"
            }
            SystemClock.sleep(200)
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
            path == "/account/v1/login" -> accountView(withToken = true)
            path == "/account/v1/me" -> accountView(withToken = false)
            path == "/account/v1/logout" -> "{}"
            path.endsWith("/v1/capabilities") ->
                """{"platform":"voxagent","features":{"run_submission":true,"run_events_sse":true,"run_stop":true,"run_approval":true}}"""
            path.endsWith("/v1/me/usage") ->
                """{"plan":"tester","turns":{"used":42,"limit":1000},"searches":{"used":3,"limit":100}}"""
            path.endsWith("/health") ->
                """{"status":"ok","version":"0.9.26","model":"large-v3-turbo","contract":1,"voice_isolation":true,"tts":true}"""
            path.endsWith("/v1/models") -> """{"object":"list","data":[{"id":"large-v3-turbo","object":"model"}]}"""
            path.endsWith("/v1/voice-sample") -> """{"available":true,"enrolled":true,"seconds":21.5}"""
            path.endsWith("/v1/audio/speech") ->
                """{"available":true,"custom_voices":true,"engines":[{"id":"kokoro","name":"Kokoro","voices":["af_heart","am_adam"],"custom_voices":false},{"id":"pocket","name":"Pocket-TTS","voices":["alba"],"custom_voices":true}]}"""
            path.endsWith("/v1/voices") -> """{"voices":[{"name":"My voice","fingerprint":"0123456789abcdef"}]}"""
            path.endsWith("/v1/agent/voice") -> """{"shared":true,"engine":"kokoro","voice":"af_heart"}"""
            path.endsWith("/v1/agent/memory") || path.endsWith("/v1/me/memory") ->
                """{"memory":"# Memory\n\n## Places\n- Home: Huntsville, Alabama\n\n## Important dates\n- Birthday: 3 May","updated_at":"2026-12-17T10:00:00Z","max_chars":6000}"""
            path.endsWith("/v1/agent/soul") || path.endsWith("/v1/me/soul") ->
                """{"soul":"# Soul\n\n- Be accurate and brief. Prefer short, plain sentences.\n- Be warm and direct.","default":true,"updated_at":null,"max_chars":4000}"""
            path.contains("/skills/00000000-0000-4000-8000-00000000000") ->
                """{"skill":{"id":"${path.substringAfterLast('/')}","name":"morning-summary","description":"When I say good morning, read my open tasks as three short bullets.","enabled":true,"version":3},"skill_md":"---\nname: morning-summary\ndescription: When I say good morning, read my open tasks as three short bullets.\n---\n1. List my open tasks.\n2. Pick the three most important.\n3. Read them as short bullets.\n"}"""
            path.endsWith("/v1/agent/skills") || path.endsWith("/v1/skills") ->
                """{"skills":[{"id":"00000000-0000-4000-8000-000000000001","name":"morning-summary","description":"When I say good morning, read my open tasks as three short bullets.","enabled":true,"version":3},{"id":"00000000-0000-4000-8000-000000000002","name":"groceries","description":"Keep my shopping list and read it back by aisle.","enabled":false,"version":1,"gallery_slug":"groceries"}],"limit":20}"""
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

    /** What the hosted service's account server (voxops) answers a tester. */
    private fun accountView(withToken: Boolean): String {
        val token = if (withToken) "\"session_token\":\"vxs_screenshot\"," else ""
        return """{$token"account":{"username":"josh","name":"Josh","email":null,"plan":"tester","status":"active","subscriber":true,"agent_name":"Juniper"},""" +
            """"hosted":{"agent":{"url":"http://homeserver:8090","token":"vxt_screenshot","expires_at":"2099-01-01T00:00:00Z","trust_test_attestation":false},""" +
            """"speech":{"url":"http://homeserver:8788","key":"vxu_screenshot","fingerprint":null}}}"""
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

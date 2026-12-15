package ai.voxctrl.keys

import ai.voxctrl.keys.core.KeyboardLayout
import ai.voxctrl.keys.core.Typist
import ai.voxctrl.keys.core.WordList
import ai.voxctrl.keys.core.WordPairs
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * The screenshots in the README and docs/images: the real keyboard views
 * (KeyboardBar, KeyboardView, AgentPanel, the Typist and the word list),
 * drawn by Android on an emulator and captured from the screen.
 *
 * Not a test of behaviour. The keyboard is put in each state directly, so no
 * server or microphone is needed; the swipe is real touch input. The field
 * above the keyboard stands in for the app being typed into.
 *
 * Run by .github/workflows/screenshots.yml, which saves the PNGs as an
 * artifact. Files are written to the app's files/screenshots folder.
 */
@RunWith(AndroidJUnit4::class)
class ReadmeScreenshots {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val out = File(context.filesDir, "screenshots").apply { mkdirs() }

    @Test
    fun settings() {
        Prefs(context).endpoint = "http://homeserver:8787/v1"
        // The keyboard on and chosen, so the screen shows it ready. From inside the
        // running app, where the system is sure to know the keyboard by now.
        val ime = "${context.packageName}/.VoxKeyboardService"
        shell("ime enable $ime")
        shell("ime set $ime")
        ActivityScenario.launch(SettingsActivity::class.java).use {
            settle(1500)
            save("settings", instrumentation.uiAutomation.takeScreenshot())
        }
    }

    @Test
    fun voiceBar() = onStage { stage ->
        main { stage.bar.show(BarState.Idle("homeserver", online = true, holdFor = "Agent")) }
        stage.capture("bar-idle")

        main {
            stage.bar.show(BarState.Listening())
            stage.preview("Pick up milk and eggs on the")
            // A speech-like envelope: syllables rising and falling.
            for (i in 0 until 120) {
                val level = abs(sin(i * PI / 7)) * (0.35 + 0.65 * abs(sin(i * PI / 41)))
                stage.bar.pushLevel(level.toFloat())
            }
            stage.bar.setSeconds(4)
        }
        stage.capture("bar-listening")
    }

    @Test
    fun typing() = onStage { stage ->
        main {
            stage.bar.show(BarState.Idle("homeserver", online = true))
            stage.bar.setExpanded(true)
        }
        settle()
        // Typed, then a space: the strip shows likely next words.
        main {
            "see you".forEach { c ->
                if (c == ' ') stage.typist.tapSpace(SystemClock.uptimeMillis()) else stage.typist.tapCharacter(c.toString())
            }
            stage.typist.tapSpace(SystemClock.uptimeMillis())
        }
        stage.capture("keyboard-next-word")

        // A real swipe through h-e-l-l-o, captured while the finger is still moving.
        main { stage.clear() }
        settle()
        stage.swipe("hello", captureAt = 0.42f, name = "keyboard-swipe")
        settle()
        stage.capture("keyboard-swiped")
    }

    @Test
    fun agent() = onStage { stage ->
        main {
            stage.bar.show(BarState.AgentReply("Hermes", approval = false))
            stage.bar.agentPanel.render(
                AgentUi.ReplyWindow(
                    "Hermes",
                    "Done. Milk and eggs are on the shopping list, and I moved the dentist to Thursday at 3.",
                    seconds = 8,
                ),
            )
        }
        stage.capture("agent-reply")

        main {
            stage.bar.show(BarState.AgentReply("Hermes", approval = true))
            stage.bar.agentPanel.render(
                AgentUi.Approval("Hermes", command = "git push origin main", description = "Push the release to GitHub"),
            )
        }
        stage.capture("agent-approval")
    }

    // ── The stage ─────────────────────────────────────────────────────────────

    /** A screen with a text field at the top of the keyboard, as in any app. */
    private inner class Stage(val activity: Activity) {
        private val density = activity.resources.displayMetrics.density
        val field = TextView(activity).apply {
            textSize = 18f
            setTextColor(Color.parseColor("#1B1F24"))
            setHintTextColor(Color.parseColor("#8A929C"))
            hint = "Message"
            minHeight = dp(52)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(26).toFloat()
                setStroke(dp(1), Color.parseColor("#D5DAE0"))
            }
        }
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val keyboard: View = activity.layoutInflater.inflate(R.layout.keyboard_bar, column, false)
        val keys: KeyboardView = keyboard.findViewById(R.id.keys)

        private val committed = StringBuilder()
        private var composing = ""
        private var preview = ""

        val typist = Typist(null, object : Typist.Editor {
            override fun textBeforeCursor(n: Int): CharSequence = (committed.toString() + composing).takeLast(n)
            override fun setComposing(text: String) { composing = text; showField() }
            override fun commit(text: String) { committed.append(text); composing = ""; showField() }
            override fun finishComposing() { committed.append(composing); composing = ""; showField() }
            override fun deleteBefore() { if (committed.isNotEmpty()) committed.setLength(committed.length - 1); showField() }
            override fun enter() { commit("\n") }
            override fun capsAtCursor(): Boolean = committed.isBlank() || committed.trimEnd().endsWith(".")
        })

        val bar = KeyboardBar(
            root = keyboard,
            prefs = Prefs(activity),
            haptics = Haptics(activity, Prefs(activity)),
            onPill = {}, onPillHold = { false }, onPillRelease = {}, pillReady = { true }, holdIgnored = { false },
            onKeyboardButton = {}, onKeyboardButtonLong = {}, onRight = {},
            onBackspace = {}, onAgentStop = {}, onAgentClose = {},
        )

        init {
            val words = context.assets.open("words_en.txt").bufferedReader().use { WordList.read(it) }
            val pairs = context.assets.open("bigrams_en.txt").bufferedReader().use { WordPairs.read(it, words) }
            typist.useWords(words, pairs)
            typist.onChange = { bar.refreshTyping() }
            bar.attach(typist)
            typist.startField(wordMode = true, autoCaps = true)

            column.addView(
                field,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { setMargins(dp(14), dp(18), dp(14), dp(14)) },
            )
            column.addView(keyboard)
            val screen = FrameLayout(activity).apply { setBackgroundColor(Color.parseColor("#EEF1F5")) }
            screen.addView(
                column,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM),
            )
            // Over the settings screen, which stays underneath untouched.
            activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            activity.addContentView(screen, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            screen.isFocusableInTouchMode = true
            screen.requestFocus()
        }

        fun preview(text: String) { preview = text; showField() }

        fun clear() {
            committed.clear(); composing = ""; preview = ""
            typist.startField(wordMode = true, autoCaps = true)
            showField()
        }

        private fun showField() {
            val text = SpannableStringBuilder(committed).append(composing).append(preview)
            val underlined = composing.ifEmpty { preview }
            if (underlined.isNotEmpty()) {
                text.setSpan(UnderlineSpan(), text.length - underlined.length, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            field.text = text
        }

        fun dp(v: Int) = (v * density).toInt()

        /** The column (field and keyboard) as it is on screen. */
        fun capture(name: String) {
            settle()
            crop(name, instrumentation.uiAutomation.takeScreenshot())
        }

        fun crop(name: String, screen: Bitmap) {
            val at = IntArray(2)
            main { column.getLocationOnScreen(at) }
            val r = Rect(at[0], at[1], at[0] + column.width, minOf(at[1] + column.height, screen.height))
            save(name, Bitmap.createBitmap(screen, r.left, r.top, r.width(), r.height()))
        }

        /** Swipes through [word]'s letters with real touches; screenshots at [captureAt] of the way. */
        fun swipe(word: String, captureAt: Float, name: String) {
            val at = IntArray(2)
            lateinit var layout: KeyboardLayout.Keys
            main {
                keys.getLocationOnScreen(at)
                layout = KeyboardLayout.keys(KeyboardLayout.Page.LETTERS, keys.width / density, keys.rowHeightDp)
            }
            val points = word.map { c ->
                val key = layout.keys.first { it.text == c.toString() }
                Pair(at[0] + key.centreX * density, at[1] + key.centreY * density)
            }
            val steps = 48 // ~0.6 s at about 13 ms a step, a brisk swipe
            val down = SystemClock.uptimeMillis()
            fun send(action: Int, x: Float, y: Float) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                instrumentation.uiAutomation.injectInputEvent(event, true)
                event.recycle()
            }
            send(MotionEvent.ACTION_DOWN, points[0].first, points[0].second)
            var captured: Bitmap? = null
            for (s in 1..steps) {
                val t = s.toFloat() / steps * (points.size - 1)
                val i = t.toInt().coerceAtMost(points.size - 2)
                val f = t - i
                // A doubled letter ("ll") gets a small loop, as a finger does.
                val wobble = if (points[i] == points[i + 1]) sin(f * PI).toFloat() * dp(14) else 0f
                val x = points[i].first + (points[i + 1].first - points[i].first) * f + wobble
                val y = points[i].second + (points[i + 1].second - points[i].second) * f - wobble
                send(MotionEvent.ACTION_MOVE, x, y)
                if (captured == null && s >= (steps * captureAt).toInt()) {
                    SystemClock.sleep(16) // let the frame with this move draw
                    captured = instrumentation.uiAutomation.takeScreenshot()
                } else {
                    SystemClock.sleep(13)
                }
            }
            val end = points.last()
            send(MotionEvent.ACTION_UP, end.first, end.second)
            crop(name, captured!!)
        }
    }

    private fun onStage(block: (Stage) -> Unit) {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            lateinit var stage: Stage
            scenario.onActivity { stage = Stage(it) }
            settle()
            block(stage)
        }
    }

    private fun shell(command: String) {
        val output = instrumentation.uiAutomation.executeShellCommand(command)
        val text = android.os.ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readText() }
        android.util.Log.i("ReadmeScreenshots", "$command: $text")
    }

    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun settle(ms: Long = 600) {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(ms)
    }

    private fun save(name: String, bitmap: Bitmap) {
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

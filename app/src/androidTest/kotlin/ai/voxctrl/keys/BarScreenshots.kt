package ai.voxctrl.keys

import ai.voxctrl.keys.core.Typist
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.window.layout.FoldingFeature
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * The voice bar in the window sizes of the Galaxy Z Fold: at rest with
 * "Hold for <agent>" under "Tap to speak", recording a held dictation to the
 * agent, the agent's reply after it, and the typing keyboard open. Not a test
 * of behaviour: the real KeyboardBar is put in each state directly.
 *
 * scripts/readme-screenshots.sh runs this once per window size, passing
 * `-e prefix <name>`. With `-e book true` the bar is also given a bent
 * vertical fold down the middle (the unfolded screen half-open like a book),
 * so the pill moves onto one half.
 */
@RunWith(AndroidJUnit4::class)
class BarScreenshots {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val out = File(context.filesDir, "screenshots").apply { mkdirs() }
    private val arguments = InstrumentationRegistry.getArguments()
    private val prefix = arguments.getString("prefix") ?: "bar"
    private val book = arguments.getString("book") == "true"

    @Test
    fun holdForAgent() {
        Prefs(context).endpoint = "http://homeserver:8787/v1"
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            lateinit var stage: Stage
            scenario.onActivity { stage = Stage(it) }
            settle()
            if (book) main { stage.bar.setFold(Hinge(stage.root)) }

            main { stage.bar.show(BarState.Idle("homeserver", online = true, holdFor = AGENT)) }
            stage.capture("idle")

            main {
                stage.bar.show(BarState.Listening(toAgent = AGENT))
                for (i in 0 until 120) {
                    val level = abs(sin(i * PI / 7)) * (0.35 + 0.65 * abs(sin(i * PI / 41)))
                    stage.bar.pushLevel(level.toFloat())
                }
                stage.bar.setSeconds(3)
            }
            stage.capture("held")

            main {
                stage.bar.show(BarState.Idle("homeserver", online = true, holdFor = AGENT))
                stage.bar.agentPanel.render(
                    AgentUi.ReplyWindow(
                        AGENT,
                        "Done. Milk and eggs are on the shopping list, and I moved the dentist to Thursday at 3.",
                        seconds = 8,
                        holdToReply = true,
                    ),
                )
            }
            stage.capture("held-reply")

            main {
                stage.bar.agentPanel.render(AgentUi.Hidden)
                stage.bar.setExpanded(true)
            }
            stage.capture("typing")
        }
    }

    /** A screen with the keyboard at the bottom, over the settings screen. */
    private inner class Stage(activity: Activity) {
        val root: View = activity.layoutInflater.inflate(R.layout.keyboard_bar, null)
        private val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val bar = KeyboardBar(
            root = root,
            prefs = Prefs(activity),
            haptics = Haptics(activity, Prefs(activity)),
            onPill = {}, onPillHold = { false }, onPillRelease = {}, pillReady = { true }, holdIgnored = { false },
            onKeyboardButton = {}, onKeyboardButtonLong = {}, onRight = {},
            onBackspace = {}, onAgentStop = {}, onAgentClose = {},
        )

        init {
            bar.attach(Typist(null, object : Typist.Editor {
                override fun textBeforeCursor(n: Int): CharSequence = ""
                override fun setComposing(text: String) = Unit
                override fun commit(text: String) = Unit
                override fun finishComposing() = Unit
                override fun deleteBefore() = Unit
                override fun enter() = Unit
                override fun capsAtCursor(): Boolean = true
            }))
            column.addView(root)
            val screen = FrameLayout(activity).apply { setBackgroundColor(Color.parseColor("#EEF1F5")) }
            screen.addView(
                column,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM),
            )
            activity.addContentView(screen, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }

        /** The keyboard (panel, bar and any typing keys) as it is on screen. */
        fun capture(name: String) {
            settle()
            val screen = instrumentation.uiAutomation.takeScreenshot()
            val at = IntArray(2)
            main { column.getLocationOnScreen(at) }
            val r = Rect(at[0], at[1], at[0] + column.width, minOf(at[1] + column.height, screen.height))
            save("$prefix-$name", Bitmap.createBitmap(screen, r.left, r.top, r.width(), r.height()))
        }
    }

    /** A seamless fold down the middle of [view]'s window, half open. */
    private class Hinge(view: View) : FoldingFeature {
        private val middle = view.rootView.width / 2
        override val bounds = Rect(middle, 0, middle, view.rootView.height)
        override val isSeparating = true
        override val occlusionType = FoldingFeature.OcclusionType.NONE
        override val orientation = FoldingFeature.Orientation.VERTICAL
        override val state = FoldingFeature.State.HALF_OPENED
    }

    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun settle(ms: Long = 600) {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(ms)
    }

    private fun save(name: String, bitmap: Bitmap) {
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        /** The name the agent gives; the keyboard's fallback when it gives none. */
        const val AGENT = "Agent"
    }
}

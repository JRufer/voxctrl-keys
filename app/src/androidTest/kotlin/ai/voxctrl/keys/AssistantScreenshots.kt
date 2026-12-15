package ai.voxctrl.keys

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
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
 * The phone-assistant sheet: the keyboard's voice bar with only the pill, in
 * the agent's green, over another screen (the settings stand in for the app
 * underneath). Not a test of behaviour: the sheet's own layout and
 * [assistantBar] are put in each state the way [AssistantSession] does it.
 *
 * scripts/readme-screenshots.sh runs this once per window size, passing
 * `-e prefix <name>`.
 */
@RunWith(AndroidJUnit4::class)
class AssistantScreenshots {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val out = File(context.filesDir, "screenshots").apply { mkdirs() }
    private val prefix = InstrumentationRegistry.getArguments().getString("prefix") ?: "assistant"

    @Test
    fun sheet() {
        Prefs(context).endpoint = "http://homeserver:8787/v1"
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            lateinit var sheet: View
            lateinit var bar: KeyboardBar
            scenario.onActivity { activity ->
                sheet = activity.layoutInflater.inflate(R.layout.assistant_sheet, null)
                bar = assistantBar(sheet.findViewById(R.id.bar_container), Prefs(activity), {}, {}, {})
                activity.addContentView(
                    sheet,
                    FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
                )
            }
            settle()

            // Called up: listening straight away.
            main {
                bar.show(BarState.Listening(toAgent = AGENT))
                for (i in 0 until 120) {
                    val level = abs(sin(i * PI / 7)) * (0.35 + 0.65 * abs(sin(i * PI / 41)))
                    bar.pushLevel(level.toFloat())
                }
                bar.setSeconds(2)
            }
            capture("listening")

            main {
                bar.agentPanel.render(AgentUi.Replying(AGENT, "Milk and eggs are on the shopping list"))
                bar.show(BarState.AgentBusy(AGENT))
            }
            capture("replying")

            main {
                bar.agentPanel.render(
                    AgentUi.ReplyWindow(
                        AGENT,
                        "Done. Milk and eggs are on the shopping list, and I moved the dentist to Thursday at 3.",
                        seconds = 8,
                    ),
                )
                bar.show(BarState.AgentReply(AGENT, approval = false))
            }
            capture("reply")

            // Nothing said for a while: waiting for a tap.
            main {
                bar.agentPanel.render(AgentUi.Hidden)
                bar.show(BarState.AgentReply(AGENT, approval = false, label = context.getString(R.string.agent_talk_to, AGENT)))
            }
            capture("ready")
        }
    }

    private fun capture(name: String) {
        settle()
        val screen = instrumentation.uiAutomation.takeScreenshot()
        File(out, "$prefix-$name.png").outputStream().use { screen.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun settle(ms: Long = 600) {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(ms)
    }

    private companion object {
        const val AGENT = "Carl"
    }
}

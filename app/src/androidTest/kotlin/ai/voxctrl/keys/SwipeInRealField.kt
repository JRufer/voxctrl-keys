package ai.voxctrl.keys

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real keyboard service, chosen as the input method, swiping into a real
 * text field: how long after the keyboard starts a swipe types a word rather
 * than only its first letter, and what a swipe types in a field that asks for
 * no suggestions. Touches are injected into the keyboard's window at the keys'
 * on-screen bounds (from their accessibility nodes).
 *
 * Run by .github/workflows/swipe-check.yml; it reports each attempt in the
 * instrumentation output.
 */
@RunWith(AndroidJUnit4::class)
class SwipeInRealField {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation: UiAutomation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).apply {
        serviceInfo = serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
    }

    private fun report(line: String) {
        android.util.Log.i("SwipeInRealField", line)
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "SWIPE $line\n") })
    }

    /** Runs [command] as the shell and waits for it, returning what it printed. */
    private fun shell(command: String): String =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use {
            it.readBytes().toString(Charsets.UTF_8).trim()
        }

    @Test
    fun swipeTypesAWord() {
        val ime = "${context.packageName}/ai.voxctrl.keys.VoxKeyboardService"
        // The workflow chooses the keyboard with adb (the instrumentation's shell cannot); this is a second try.
        val until = SystemClock.uptimeMillis() + 60_000
        while (!shell("settings get secure default_input_method").contains("VoxKeyboardService") && SystemClock.uptimeMillis() < until) {
            shell("ime enable $ime")
            shell("ime set $ime")
            SystemClock.sleep(2000)
        }
        report("input methods: ${shell("ime list -a -s").replace('\n', ' ')}")
        report("default input method: ${shell("settings get secure default_input_method")}")

        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            lateinit var field: EditText
            scenario.onActivity { activity ->
                field = EditText(activity).apply {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                        InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE
                }
                activity.addContentView(field, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
            }
            val started = SystemClock.uptimeMillis()
            // Ask for the keyboard until it shows: the field must be laid out and focused first.
            val bar = waitFor(30_000) {
                instrumentation.runOnMainSync {
                    field.requestFocus()
                    field.context.getSystemService(InputMethodManager::class.java).showSoftInput(field, InputMethodManager.SHOW_FORCED)
                }
                SystemClock.sleep(500)
                node("btn_switch")
            } ?: error(
                "The keyboard did not appear; windows: " +
                    automation.windows.joinToString { "${it.type}:${it.title}" },
            )
            report("keyboard shown after ${SystemClock.uptimeMillis() - started} ms")
            bar.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            waitFor(10_000) { keyBounds()['h'] } ?: error("The typing keyboard did not open")

            var typedAWord = false
            while (SystemClock.uptimeMillis() - started < 60_000) {
                val typed = swipe("hello", field)
                report("at ${SystemClock.uptimeMillis() - started} ms a swipe for \"hello\" typed \"$typed\"")
                if (typed.trim().length > 1) {
                    typedAWord = true
                    break
                }
                SystemClock.sleep(2000)
            }

            // A field that asks for no suggestions (many chat apps' boxes, browsers' address bars).
            instrumentation.runOnMainSync {
                field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                context.getSystemService(InputMethodManager::class.java).restartInput(field)
            }
            SystemClock.sleep(1500)
            val plain = swipe("hello", field)
            report("no-suggestions field: a swipe for \"hello\" typed \"$plain\"")

            assertTrue("a swipe never typed a word in a minute", typedAWord)
            assertTrue("a swipe in a no-suggestions field typed \"$plain\"", plain.trim().length > 1)
        }
    }

    /** Swipes [word] through its keys' centres, then returns what the field holds and empties it. */
    private fun swipe(word: String, field: EditText): String {
        val keys = keyBounds()
        val corners = word.map { c -> keys[c] ?: error("No key $c on screen") }.map { it.exactCenterX() to it.exactCenterY() }
        val down = SystemClock.uptimeMillis()
        var time = down
        fun send(action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(down, time, action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            automation.injectInputEvent(event, true)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, corners[0].first, corners[0].second)
        for (i in 1 until corners.size) {
            val (x0, y0) = corners[i - 1]
            val (x1, y1) = corners[i]
            for (step in 1..12) {
                time += 8
                val t = step / 12f
                send(MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * t, y0 + (y1 - y0) * t)
            }
        }
        time += 8
        send(MotionEvent.ACTION_UP, corners.last().first, corners.last().second)
        SystemClock.sleep(800)
        var text = ""
        instrumentation.runOnMainSync {
            text = field.text.toString()
            field.setText("")
        }
        SystemClock.sleep(300)
        return text
    }

    private fun imeRoot(): AccessibilityNodeInfo? =
        automation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.root

    private fun node(id: String): AccessibilityNodeInfo? =
        imeRoot()?.findAccessibilityNodeInfosByViewId("${context.packageName}:id/$id")?.firstOrNull()

    /** Each letter key's bounds on screen. */
    private fun keyBounds(): Map<Char, Rect> {
        val keys = node("keys") ?: return emptyMap()
        val out = HashMap<Char, Rect>()
        for (i in 0 until keys.childCount) {
            val child = keys.getChild(i) ?: continue
            val text = child.contentDescription?.toString()?.lowercase() ?: continue
            if (text.length == 1 && text[0] in 'a'..'z') out[text[0]] = Rect().also { child.getBoundsInScreen(it) }
        }
        return out
    }

    private fun <T> waitFor(ms: Long, find: () -> T?): T? {
        val until = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < until) {
            find()?.let { return it }
            SystemClock.sleep(250)
        }
        return null
    }
}

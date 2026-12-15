package ai.voxctrl.keys

import ai.voxctrl.keys.core.AssistantListening
import ai.voxctrl.keys.core.ServerClient
import ai.voxctrl.keys.core.Wav
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.voice.VoiceInteractionSession
import android.view.View
import android.view.WindowInsets
import android.widget.ImageButton
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * The phone-assistant sheet. Called up with the phone's assistant shortcut,
 * it listens straight away and sends everything said to the AI agent behind
 * the user's VoxCtrl server: no "Hey Carl", no "tell Carl". The reply is
 * spoken and shown, and the sheet listens again for an answer.
 *
 * As everywhere in this app, the microphone is open only while the sheet
 * shows that it is listening, the recording lives in memory, and it goes to
 * the user's own server and nowhere else.
 */
class AssistantSession(context: Context) : VoiceInteractionSession(context) {
    private val prefs = Prefs(context)
    private val main = Handler(Looper.getMainLooper())
    private val network = Executors.newSingleThreadExecutor()
    private val conversation = AgentConversation(context, prefs, AgentConversation.SOURCE_ASSISTANT, ::onAgentState)

    private var panel: AgentPanel? = null
    private var status: TextView? = null
    private var wave: WaveformView? = null
    private var mic: ImageButton? = null

    private var recorder: Recorder? = null

    /** Goes up whenever a recording starts or is thrown away, so a late answer is ignored. */
    private var generation = 0
    private var listeningSince = 0L
    private var heardSpeech = false

    /** The user started this recording (opened the sheet or tapped): only a tap ends it. */
    private var startedByUser = false
    private var busy = false

    override fun onCreateContentView(): View {
        val view = layoutInflater.inflate(R.layout.assistant_sheet, null)
        val sheet: View = view.findViewById(R.id.assistant_sheet)
        panel = AgentPanel(
            view.findViewById(R.id.agent_panel),
            onStop = { conversation.stop() },
            onClose = { conversation.dismiss() },
            closeLabel = R.string.agent_close,
        )
        status = view.findViewById(R.id.assistant_status)
        wave = view.findViewById(R.id.assistant_wave)
        mic = view.findViewById<ImageButton>(R.id.assistant_mic).also { it.setOnClickListener { onMic() } }
        // A tap above the sheet puts it away.
        view.findViewById<View>(R.id.assistant_root).setOnClickListener { hide() }
        // Keep the row clear of the navigation bar.
        sheet.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(bars.left, 0, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, 0, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        return view
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        panel?.render(conversation.ui)
        when {
            !prefs.agentConfig().configured -> say(R.string.assistant_needs_server)
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                say(R.string.assistant_needs_mic)
            else -> checkAgentThenListen()
        }
    }

    override fun onHide() {
        stopRecording()
        main.removeCallbacksAndMessages(null)
        // Putting the sheet away stops the talking at once. A reply still
        // being written finishes unspoken, so the conversation on the server
        // keeps it for next time, or for the keyboard and the desktop.
        conversation.dismiss()
        super.onHide()
    }

    override fun onDestroy() {
        stopRecording()
        conversation.release()
        network.shutdownNow()
        super.onDestroy()
    }

    /** The server may have gained or lost its agent since the keyboard last asked. */
    private fun checkAgentThenListen() {
        if (prefs.agentUsable) {
            startListening(byUser = true)
            return
        }
        if (!prefs.agentEnabled) {
            say(R.string.assistant_agent_off)
            return
        }
        say(R.string.assistant_checking)
        if (!prefs.agentConfigured) {
            say(R.string.assistant_no_hosted_agent)
            return
        }
        val backend = prefs.agentBackend(AgentConversation.SOURCE_ASSISTANT, readTimeoutMs = 6_000)
        network.execute {
            val agent = try {
                backend.status()
            } catch (_: Exception) {
                null
            }
            main.post {
                when {
                    agent == null -> say(if (prefs.agentHosted) R.string.cant_reach_hosted_agent else R.string.cant_reach_server)
                    !agent.available -> {
                        prefs.rememberAgent(agent)
                        say(if (prefs.agentHosted) R.string.assistant_no_hosted_agent else R.string.assistant_no_agent)
                    }
                    else -> {
                        prefs.rememberAgent(agent)
                        startListening(byUser = true)
                    }
                }
            }
        }
    }

    private fun onMic() {
        when {
            recorder != null -> finishListening()
            busy -> Unit
            conversation.busy -> conversation.stop()
            else -> checkAgentThenListen()
        }
    }

    private fun startListening(byUser: Boolean) {
        if (recorder != null || busy) return
        // Listening while the agent talks would record it.
        conversation.silence()
        val session = ++generation
        val started = Recorder(
            onChunk = { _, level -> main.post { onChunk(session, level) } },
            onLimit = { main.post { if (session == generation) finishListening() } },
        )
        if (!started.start()) {
            say(R.string.mic_unavailable)
            return
        }
        recorder = started
        conversation.holdReplyWindow()
        panel?.holdCountdown()
        listeningSince = SystemClock.elapsedRealtime()
        heardSpeech = false
        startedByUser = byUser
        status?.visibility = View.INVISIBLE
        wave?.visibility = View.VISIBLE
        mic?.setImageResource(R.drawable.ic_stop)
        mic?.contentDescription = context.getString(R.string.assistant_stop_listening)
    }

    /**
     * A pause never ends the recording: the user taps to send. Only a listen
     * the sheet started by itself, with nothing said, is given up
     * ([AssistantListening]).
     */
    private fun onChunk(session: Int, level: Float) {
        if (session != generation || recorder == null) return
        wave?.push(level)
        if (level >= SPEECH_LEVEL) heardSpeech = true
        if (AssistantListening.givesUp(startedByUser, heardSpeech, SystemClock.elapsedRealtime() - listeningSince)) {
            stopRecording()
            conversation.resumeReplyWindow()
            say(R.string.assistant_tap_to_speak)
        }
    }

    private fun finishListening() {
        val recording = recorder ?: return
        recording.stop()
        recorder = null
        showIdleMic()
        // A tap sends even speech too quiet to light SPEECH_LEVEL; the server says if it heard nothing.
        if (recording.samples < Wav.SAMPLE_RATE / 3) {
            conversation.resumeReplyWindow()
            say(R.string.assistant_tap_to_speak)
            return
        }
        val session = generation
        val wav = recording.snapshotWav()
        val client = ServerClient(prefs.agentConfig(), readTimeoutMs = ServerClient.DICTATION_READ_TIMEOUT_MS)
        val prompt = prefs.vocabulary
        val language = prefs.language
        busy = true
        say(R.string.finishing_up)
        network.execute {
            val text: String? = try {
                client.transcribe(wav, prompt, language)
            } catch (_: Exception) {
                null
            }
            main.post {
                busy = false
                if (session != generation) return@post
                when {
                    text == null -> say(R.string.cant_reach_server)
                    text.isEmpty() -> {
                        conversation.resumeReplyWindow()
                        say(R.string.nothing_heard)
                    }
                    // Everything said here is for the agent.
                    else -> conversation.handleTranscript(text, toAgent = true)
                }
            }
        }
    }

    private fun stopRecording() {
        generation++
        recorder?.stop()
        recorder = null
        showIdleMic()
    }

    private fun showIdleMic() {
        wave?.clear()
        wave?.visibility = View.GONE
        status?.visibility = View.VISIBLE
        mic?.setImageResource(R.drawable.ic_mic)
        mic?.contentDescription = context.getString(R.string.assistant_speak)
    }

    private fun say(message: Int) {
        status?.setText(message)
        status?.visibility = if (recorder == null) View.VISIBLE else View.INVISIBLE
    }

    private fun onAgentState(ui: AgentUi) {
        panel?.render(ui)
        val agent = prefs.agentName.ifBlank { Prefs.DEFAULT_AGENT_NAME }
        mic?.backgroundTintList = null
        when (ui) {
            is AgentUi.Hidden -> if (recorder == null && !busy) say(R.string.assistant_tap_to_speak)
            is AgentUi.Sent, is AgentUi.Working, is AgentUi.Replying, is AgentUi.Writing -> {
                status?.text = context.getString(R.string.agent_is_replying, agent)
                mic?.setImageResource(R.drawable.ic_stop)
                mic?.contentDescription = context.getString(R.string.agent_stop)
            }
            is AgentUi.ReplyWindow -> {
                showIdleMic()
                status?.text = context.getString(R.string.agent_reply_goes_to, agent)
                mic?.backgroundTintList = ColorStateList.valueOf(context.getColor(R.color.good))
                // The reply has been spoken: listen for the answer without a tap.
                startListening(byUser = false)
            }
            is AgentUi.Approval -> {
                showIdleMic()
                status?.text = context.getString(R.string.agent_yes_or_no)
                listenOnceSpoken()
            }
            // The sheet has no text field, so nothing is typed or rewritten from it.
            is AgentUi.Problem, is AgentUi.Typed, is AgentUi.ConfirmRewrite -> {
                showIdleMic()
                status?.setText(R.string.assistant_tap_to_speak)
            }
        }
    }

    /** The approval is being read out; listening before it ends would record the phone itself. */
    private fun listenOnceSpoken() {
        main.postDelayed({
            when {
                !conversation.approvalPending || recorder != null -> Unit
                conversation.speaking -> listenOnceSpoken()
                else -> startListening(byUser = false)
            }
        }, 400)
    }

    private companion object {
        /** On the recorder's 0–1 scale, what counts as someone speaking. */
        const val SPEECH_LEVEL = 0.25f
    }
}

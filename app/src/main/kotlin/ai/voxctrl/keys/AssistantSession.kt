package ai.voxctrl.keys

import ai.voxctrl.keys.core.AssistantListening
import ai.voxctrl.keys.core.PauseSend
import ai.voxctrl.keys.core.ServerClient
import ai.voxctrl.keys.core.Wav
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.voice.VoiceInteractionSession
import android.view.View
import java.util.concurrent.Executors

/**
 * The phone-assistant sheet. Called up with the phone's assistant shortcut,
 * it listens straight away and sends everything said to the AI agent behind
 * the user's VoxCtrl server: no "Hey Carl", no "tell Carl". The reply is
 * spoken and shown, and the sheet listens again for an answer.
 *
 * It looks like the keyboard's voice bar in its green agent colours, with
 * only the pill: see [assistantBar].
 *
 * As everywhere in this app, the microphone is open only while the sheet
 * shows that it is listening, and the recording lives in memory. It is turned
 * into text where dictation is: on this phone, or by the user's own server.
 */
class AssistantSession(context: Context) : VoiceInteractionSession(context) {
    private val prefs = Prefs(context)
    private val main = Handler(Looper.getMainLooper())
    private val network = Executors.newSingleThreadExecutor()
    private val conversation = AgentConversation(context, prefs, AgentConversation.SOURCE_ASSISTANT, ::onAgentState)

    private var bar: KeyboardBar? = null

    private var recorder: Recorder? = null

    /** Goes up whenever a recording starts or is thrown away, so a late answer is ignored. */
    private var generation = 0
    private var listeningSince = 0L
    private var heardSpeech = false
    /** Any sample that was not zero: Android records pure silence when it keeps the microphone from the app. */
    private var heardAnything = false

    /** Sends after a pause (Settings → Vox AI Agent → Conversation, "Send after a pause"); null when off. */
    private var pauseSend: PauseSend? = null

    /** The user started this recording (opened the sheet or tapped): only a tap ends it. */
    private var startedByUser = false
    private var busy = false

    override fun onCreateContentView(): View {
        val view = layoutInflater.inflate(R.layout.assistant_sheet, null)
        bar = assistantBar(
            view.findViewById(R.id.bar_container),
            prefs,
            onPill = ::onMic,
            onStop = { conversation.stop() },
            onClose = { conversation.dismiss() },
        )
        // A tap above the sheet puts it away.
        view.findViewById<View>(R.id.assistant_root).setOnClickListener { hide() }
        return view
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        bar?.agentPanel?.render(conversation.ui)
        ready()
        when {
            ModelStore.forDictation(context, prefs) == null && !prefs.agentConfig().configured -> say(R.string.assistant_needs_server)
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
        if (!prefs.agentUnlocked) {
            say(R.string.assistant_agent_locked)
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
        // Without a text field the keyboard is down, and Android gives the
        // sheet the microphone only through a foreground service.
        AssistantMicService.start(context)
        val started = Recorder(
            onChunk = { total, level, _ -> main.post { onChunk(session, total, level) } },
            onLimit = { main.post { if (session == generation) finishListening() } },
        )
        if (!started.start()) {
            AssistantMicService.stop()
            say(R.string.mic_unavailable)
            return
        }
        recorder = started
        conversation.holdReplyWindow()
        bar?.agentPanel?.holdCountdown()
        listeningSince = SystemClock.elapsedRealtime()
        heardSpeech = false
        heardAnything = false
        pauseSend = prefs.agentPause()
        startedByUser = byUser
        bar?.show(BarState.Listening(toAgent = agentName()))
    }

    /**
     * The user taps to send. With "Send after a pause" on, a pause after
     * speech sends too ([PauseSend]). A listen the sheet started by itself,
     * with nothing said, is given up ([AssistantListening]).
     */
    private fun onChunk(session: Int, totalSamples: Int, level: Float) {
        if (session != generation || recorder == null) return
        bar?.pushLevel(level)
        val now = SystemClock.elapsedRealtime()
        bar?.setSeconds(((now - listeningSince) / 1000).toInt())
        if (level >= PauseSend.SPEECH_LEVEL) heardSpeech = true
        if (level > 0f) heardAnything = true
        if (pauseSend?.push(totalSamples, level) == true) {
            finishListening()
            return
        }
        if (AssistantListening.givesUp(startedByUser, heardSpeech, now - listeningSince)) {
            stopRecording()
            conversation.resumeReplyWindow()
            ready()
        }
    }

    private fun finishListening() {
        val recording = recorder ?: return
        recording.stop()
        recorder = null
        AssistantMicService.stop()
        // A tap sends even speech too quiet to light PauseSend.SPEECH_LEVEL; the server says if it heard nothing.
        if (recording.samples < Wav.SAMPLE_RATE / 3) {
            conversation.resumeReplyWindow()
            ready()
            return
        }
        // Every sample zero: Android kept the microphone from the sheet. Say
        // so rather than send silence and hear "nothing heard".
        if (!heardAnything) {
            conversation.resumeReplyWindow()
            say(R.string.assistant_mic_silent)
            return
        }
        val session = generation
        val onPhone = ModelStore.forDictation(context, prefs)
        val pcm = recording.snapshotPcm()
        val client = ServerClient(prefs.agentConfig(), readTimeoutMs = ServerClient.DICTATION_READ_TIMEOUT_MS)
        val prompt = prefs.vocabulary
        val language = prefs.language
        busy = true
        bar?.show(BarState.Finishing)
        network.execute {
            val text: String? = try {
                if (onPhone != null) {
                    val file = ModelStore.file(context, onPhone)
                    PhoneNames.fix(
                        context, LocalEngine.transcribeWith(onPhone, file, prefs.localThreads, Wav.toFloats(pcm), language), prompt,
                    )
                } else {
                    client.transcribe(Wav.encode(pcm), prompt, language)
                }
            } catch (_: Throwable) {
                null
            }
            main.post {
                busy = false
                if (session != generation) return@post
                when {
                    text == null -> say(if (onPhone != null) R.string.local_failed else R.string.cant_reach_server)
                    text.isEmpty() -> {
                        conversation.resumeReplyWindow()
                        ready(context.getString(R.string.nothing_heard))
                    }
                    // Everything said here is for the agent.
                    else -> conversation.handleTranscript(text, toAgent = true)
                }
            }
        }
    }

    private fun stopRecording() {
        generation++
        val was = recorder
        recorder?.stop()
        recorder = null
        if (was != null) AssistantMicService.stop()
        if (was != null && !busy) ready()
    }

    private fun agentName() = prefs.agentName.ifBlank { Prefs.DEFAULT_AGENT_NAME }

    /** Waiting for a tap, in the agent's green: everything said here goes to it. */
    private fun ready(label: String = context.getString(R.string.agent_talk_to, agentName())) {
        bar?.show(BarState.AgentReply(agentName(), approval = false, label = label))
    }

    /** A message on the pill: something to fix, or the server that did not answer (a tap tries again). */
    private fun say(message: Int) {
        val text = context.getString(message)
        bar?.show(
            when (message) {
                R.string.cant_reach_server, R.string.cant_reach_hosted_agent ->
                    BarState.Unreachable("", holdsAudio = false, label = text)
                else -> BarState.Notice(text)
            },
        )
    }

    private fun onAgentState(ui: AgentUi) {
        bar?.agentPanel?.render(ui)
        val agent = agentName()
        when (ui) {
            is AgentUi.Hidden -> if (recorder == null && !busy) ready()
            is AgentUi.Sent, is AgentUi.Working, is AgentUi.Replying, is AgentUi.Writing ->
                bar?.show(BarState.AgentBusy(agent))
            is AgentUi.ReplyWindow -> {
                bar?.show(BarState.AgentReply(agent, approval = false))
                // The reply has been spoken: listen for the answer without a tap.
                startListening(byUser = false)
            }
            is AgentUi.Approval -> {
                bar?.show(BarState.AgentReply(agent, approval = true))
                listenOnceSpoken()
            }
            // The sheet has no text field, so nothing is typed or rewritten from it.
            is AgentUi.Problem, is AgentUi.Typed, is AgentUi.ConfirmRewrite -> ready()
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
}

/**
 * The assistant sheet's bar: the keyboard's own [KeyboardBar] on
 * `keyboard_bar.xml` with only the pill, so the sheet looks like the keyboard.
 * A tap on the pill starts or stops listening or stops the agent ([onPill]);
 * a long press does the same, since everything said here goes to the agent
 * anyway. Made here so `AssistantScreenshots` draws the same bar.
 */
fun assistantBar(
    root: View,
    prefs: Prefs,
    onPill: () -> Unit,
    onStop: () -> Unit,
    onClose: () -> Unit,
): KeyboardBar {
    // Taps on the sheet's own gaps must not reach the root, which puts it away.
    root.isClickable = true
    return KeyboardBar(
        root = root,
        prefs = prefs,
        haptics = Haptics(root.context, prefs),
        onPill = onPill,
        onPillHold = {
            onPill()
            true
        },
        onPillRelease = {},
        pillReady = { true },
        holdIgnored = { false },
        onKeyboardButton = {},
        onKeyboardButtonLong = {},
        onRight = {},
        onBackspace = {},
        onAgentStop = onStop,
        onAgentClose = onClose,
        agentCloseLabel = R.string.agent_close,
        pillOnly = true,
    )
}

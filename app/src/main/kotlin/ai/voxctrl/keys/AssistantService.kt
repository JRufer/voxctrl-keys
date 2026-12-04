package ai.voxctrl.keys

import android.content.Intent
import android.os.RemoteException
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.os.Bundle

/**
 * What makes VoxCtrl Keys selectable as the phone's digital assistant
 * (Settings → Default apps → Digital assistant app). It does nothing itself:
 * Android starts [AssistantSessionService] when the assistant is called up,
 * by a long press on the side or home button or the corner swipe.
 *
 * These three services are disabled in the manifest and turned on by "Use as
 * phone assistant" in the app's settings, so the app is not offered as an
 * assistant until the user asks for that. See docs/assistant.md.
 */
class AssistantService : VoiceInteractionService()

/** Opens the sheet: one [AssistantSession] each time the assistant is called up. */
class AssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = AssistantSession(this)
}

/**
 * Android only lists an assistant that names a speech recognition service.
 * This app's recognition is its own (the user's VoxCtrl server, through the
 * sheet), so this one answers any other app that asks it that it has none.
 */
class AssistantRecognitionService : RecognitionService() {
    override fun onStartListening(intent: Intent?, callback: Callback?) {
        try {
            callback?.error(SpeechRecognizer.ERROR_CLIENT)
        } catch (_: RemoteException) {
            // The app that asked has gone.
        }
    }

    override fun onCancel(callback: Callback?) = Unit

    override fun onStopListening(callback: Callback?) = Unit
}

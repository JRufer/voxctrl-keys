package ai.voxctrl.keys

import ai.voxctrl.keys.core.BarLayout
import ai.voxctrl.keys.core.KeyboardPlacement
import ai.voxctrl.keys.core.RecognitionPrompt
import ai.voxctrl.keys.core.ServerConfig
import ai.voxctrl.keys.core.VoiceSample
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The keyboard's settings. Everything is in this app's private preferences;
 * the API key is additionally encrypted with a key held in the Android
 * Keystore, so a copy of the preferences file alone does not reveal it.
 * Nothing here is backed up (see the manifest and docs/privacy.md).
 */
class Prefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("voxctrl_keys", Context.MODE_PRIVATE)

    /** The server's `/v1` address, or empty before setup. */
    var endpoint: String
        get() = prefs.getString(ENDPOINT, "") ?: ""
        set(value) = prefs.edit().putString(ENDPOINT, value.trim()).apply()

    /** The paired server's certificate fingerprint; null when not paired with an encrypted server. */
    var fingerprint: String?
        get() = prefs.getString(FINGERPRINT, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit().putString(FINGERPRINT, value).apply()

    var apiKey: String?
        get() = prefs.getString(API_KEY, null)?.let { decrypt(it) }
        set(value) {
            val stored = value?.trim()?.takeIf { it.isNotEmpty() }?.let { encrypt(it) }
            prefs.edit().putString(API_KEY, stored).apply()
        }

    var liveText: Boolean
        get() = prefs.getBoolean(LIVE_TEXT, true)
        set(value) = prefs.edit().putBoolean(LIVE_TEXT, value).apply()

    /** A language code for the server, or empty for the server's own setting. */
    var language: String
        get() = prefs.getString(LANGUAGE, "") ?: ""
        set(value) = prefs.edit().putString(LANGUAGE, value.trim()).apply()

    /** Names and jargon sent as the recognition prompt with each request. */
    var vocabulary: String
        get() = prefs.getString(VOCABULARY, "") ?: ""
        set(value) = prefs.edit().putString(VOCABULARY, value.trim()).apply()

    /**
     * The recognition prompt for a dictation typed with the keyboard: names
     * and jargon, led by the wake phrases and the agent's name while commands
     * for the agent are on. Null when there is nothing to send.
     */
    val dictationPrompt: String?
        get() = RecognitionPrompt.build(vocabulary, if (agentUsable) agentName else null)

    var pillPosition: BarLayout.Position
        get() = when (prefs.getString(PILL_POSITION, null)) {
            "left" -> BarLayout.Position.LEFT
            "right" -> BarLayout.Position.RIGHT
            else -> BarLayout.Position.CENTER
        }
        set(value) = prefs.edit().putString(PILL_POSITION, value.name.lowercase()).apply()

    /** Which edge the typing keyboard sits against on a wide screen. Order matches the settings' list. */
    var hand: KeyboardPlacement.Hand
        get() = if (prefs.getString(HAND, null) == "left") KeyboardPlacement.Hand.LEFT else KeyboardPlacement.Hand.RIGHT
        set(value) = prefs.edit().putString(HAND, value.name.lowercase()).apply()

    /** How firm the click on every key and button is; see [Haptics]. */
    var clickStrength: Haptics.Strength
        get() = if (prefs.getString(CLICK_STRENGTH, null) == "standard") Haptics.Strength.STANDARD else Haptics.Strength.HEAVY
        set(value) = prefs.edit().putString(CLICK_STRENGTH, value.name.lowercase()).apply()

    /**
     * Keep only the user's own voice in dictation. The server does the
     * isolating, with the voice sample this keyboard gave it; this only
     * decides whether the keyboard names itself on its requests.
     */
    var voiceIsolation: Boolean
        get() = prefs.getBoolean(VOICE_ISOLATION, false)
        set(value) = prefs.edit().putBoolean(VOICE_ISOLATION, value).apply()

    /** This keyboard's id on the server for voice isolation: random, made on first use, never shown. */
    val clientId: String
        get() = prefs.getString(CLIENT_ID, null) ?: VoiceSample.newClientId().also {
            prefs.edit().putString(CLIENT_ID, it).apply()
        }

    /** The server settings for dictation: the client id goes with them only while voice isolation is on. */
    fun serverConfig() = ServerConfig(endpoint, apiKey, fingerprint, clientId = if (voiceIsolation) clientId else null)

    /**
     * The server settings for talking to the AI agent. The client id always
     * goes with them: the server uses it to tell this phone's turns from the
     * desktop's when it fills in the desktop's History.
     */
    fun agentConfig() = ServerConfig(endpoint, apiKey, fingerprint, clientId = clientId)

    /** Send "Hey Vox, send this to Hermes" to the server's agent. Only matters when the server has one. */
    var agentEnabled: Boolean
        get() = prefs.getBoolean(AGENT_ENABLED, true)
        set(value) = prefs.edit().putBoolean(AGENT_ENABLED, value).apply()

    /** What the server last said about its agent: its name, or empty when it has none. */
    var agentName: String
        get() = prefs.getString(AGENT_NAME, "") ?: ""
        set(value) = prefs.edit().putString(AGENT_NAME, value.trim()).apply()

    /** What the server's agent replies may be for besides speech (`type`, `rewrite`); empty for an older server. */
    var agentDeliver: Set<String>
        get() = prefs.getStringSet(AGENT_DELIVER, emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit().putStringSet(AGENT_DELIVER, value).apply()

    /** True when agent commands are on and the server has an agent to send them to. */
    val agentUsable: Boolean get() = agentEnabled && agentName.isNotEmpty()

    /** Seconds after a reply in which the next dictation goes back to the agent; 0 = off. */
    var replyWindowSecs: Int
        get() = prefs.getInt(REPLY_WINDOW, 15).coerceIn(0, 120)
        set(value) = prefs.edit().putInt(REPLY_WINDOW, value.coerceIn(0, 120)).apply()

    var speakReplies: Boolean
        get() = prefs.getBoolean(SPEAK_REPLIES, true)
        set(value) = prefs.edit().putBoolean(SPEAK_REPLIES, value).apply()

    /** Show replies in a floating bubble over other apps instead of a panel in the keyboard. */
    var replyBubble: Boolean
        get() = prefs.getBoolean(REPLY_BUBBLE, false)
        set(value) = prefs.edit().putBoolean(REPLY_BUBBLE, value).apply()

    /** Offer this app to Android as the phone's digital assistant. */
    var assistantEnabled: Boolean
        get() = prefs.getBoolean(ASSISTANT, false)
        set(value) = prefs.edit().putBoolean(ASSISTANT, value).apply()

    /** Ask GitHub once a day whether a newer VoxCtrl Keys is out. Off until the user turns it on. */
    var autoUpdateCheck: Boolean
        get() = prefs.getBoolean(AUTO_UPDATE, false)
        set(value) = prefs.edit().putBoolean(AUTO_UPDATE, value).apply()

    /** When GitHub was last asked, in milliseconds since 1970. */
    var lastUpdateCheck: Long
        get() = prefs.getLong(LAST_UPDATE_CHECK, 0L)
        set(value) = prefs.edit().putLong(LAST_UPDATE_CHECK, value).apply()

    /** A newer version an automatic check found, or empty. */
    var updateAvailable: String
        get() = prefs.getString(UPDATE_AVAILABLE, "") ?: ""
        set(value) = prefs.edit().putString(UPDATE_AVAILABLE, value).apply()

    /** The server settings for managing the voice sample, which always need the client id. */
    fun voiceSampleConfig() = ServerConfig(endpoint, apiKey, fingerprint, clientId = clientId)

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String? =
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val sealed = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            Base64.encodeToString(sealed, Base64.NO_WRAP)
        } catch (_: Exception) {
            // A device whose keystore is unusable gets no saved key rather
            // than one stored in the clear; the user is asked to pair again.
            null
        }

    private fun decrypt(stored: String): String? =
        try {
            val sealed = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, sealed, 0, IV_BYTES))
            String(cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }

    private companion object {
        const val ENDPOINT = "endpoint"
        const val FINGERPRINT = "fingerprint"
        const val API_KEY = "api_key_sealed"
        const val LIVE_TEXT = "live_text"
        const val LANGUAGE = "language"
        const val VOCABULARY = "vocabulary"
        const val PILL_POSITION = "pill_position"
        const val HAND = "keyboard_hand"
        const val CLICK_STRENGTH = "key_click_strength"
        const val VOICE_ISOLATION = "voice_isolation"
        const val CLIENT_ID = "client_id"
        const val AGENT_ENABLED = "agent_enabled"
        const val AGENT_NAME = "agent_name"
        const val AGENT_DELIVER = "agent_deliver"
        const val REPLY_WINDOW = "agent_reply_window_secs"
        const val SPEAK_REPLIES = "agent_speak_replies"
        const val REPLY_BUBBLE = "agent_reply_bubble"
        const val ASSISTANT = "assistant_enabled"
        const val AUTO_UPDATE = "update_check_automatically"
        const val LAST_UPDATE_CHECK = "update_last_check"
        const val UPDATE_AVAILABLE = "update_available"

        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "voxctrl_keys_api_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}

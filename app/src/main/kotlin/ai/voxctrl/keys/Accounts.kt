package ai.voxctrl.keys

import ai.voxctrl.keys.core.AccountException
import ai.voxctrl.keys.core.AccountReply
import ai.voxctrl.keys.core.AccountRules
import ai.voxctrl.keys.core.AccountVoices
import ai.voxctrl.keys.core.HostedMode
import ai.voxctrl.keys.core.ServerClient
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Signing in to a VoxCtrl account and keeping the phone in step with it
 * (docs/configuration.md, "Account"; the API is in docs/protocol.md).
 *
 * Signing in as a subscriber points dictation, voices and the agent at the
 * VoxCtrl service at once; a copy of the user's own settings is kept, and
 * signing out (or the account no longer offering the service) puts it back.
 * The agent token (good for a day) is renewed when the keyboard opens, every
 * 6 hours or so, and at once when the agent refuses it.
 *
 * Every call runs on one background thread, so two never change the
 * settings at once; [done] is called on the main thread with null, or the
 * message to show.
 */
object Accounts {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "voxctrl-account") }
    private val main = Handler(Looper.getMainLooper())

    /** What this phone calls itself to the account (shown in the account's list of sessions). */
    private val device: String get() = "VoxCtrl Keys on ${Build.MODEL ?: "Android"}"

    fun signIn(context: Context, typedServer: String, username: String, password: String, done: (String?) -> Unit) {
        val prefs = Prefs(context)
        val server = try {
            AccountRules.server(typedServer)
        } catch (e: AccountException) {
            return done(e.message)
        }
        if (username.isBlank() || password.isEmpty()) return done(context.getString(R.string.account_enter_both))
        background(done) {
            val reply = ServerClient.forAccount(server, null).accountLogin(username, password, device)
            // Another account than before: the first one's session ends here first.
            if (prefs.signedIn) end(prefs, tellServer = true)
            prefs.accountServer = server
            prefs.accountSession = reply.sessionToken
            prefs.accountProblem = ""
            take(context, prefs, reply)
        }
    }

    fun signOut(context: Context, done: (String?) -> Unit) {
        val prefs = Prefs(context)
        background(done) {
            end(prefs, tellServer = true)
            prefs.accountProblem = ""
        }
    }

    /** Asks the account for fresh details and credentials now. */
    fun refresh(context: Context, done: (String?) -> Unit) = background(done) { renew(context, Prefs(context)) }

    /** From the keyboard and Settings: renews quietly when the last renewal is old or the agent token runs out soon. */
    fun renewIfDue(context: Context, done: (() -> Unit)? = null) {
        val prefs = Prefs(context)
        if (!prefs.signedIn) return
        if (!AccountRules.renewalDue(prefs.accountRenewedAt, System.currentTimeMillis(), prefs.accountAgentExpires)) return
        // Once per window even when it fails: a phone offline for a while doesn't ask at every field.
        prefs.accountRenewedAt = System.currentTimeMillis() - AccountRules.RENEW_EVERY_MS + RETRY_AFTER_MS
        background({ done?.invoke() }) { renew(context, prefs) }
    }

    /**
     * On a turn's own thread, after the account's agent refused its token: renews now and
     * waits for it (a few seconds at most). True when fresh credentials arrived; a session
     * that has ended signs out as [refresh] does, and the turn shows its own error.
     */
    fun renewAfterRefusal(context: Context): Boolean {
        val prefs = Prefs(context)
        if (!prefs.signedIn) return false
        val before = prefs.accountRenewedAt
        return try {
            worker.submit { renew(context, prefs) }.get(REFUSAL_RENEW_WAIT_S, TimeUnit.SECONDS)
            prefs.accountRenewedAt != before
        } catch (_: Exception) {
            false
        }
    }

    /** Renames the agent on the account, so the desktop app answers to the same name. */
    fun setAgentName(context: Context, typed: String, done: (String?) -> Unit) {
        val prefs = Prefs(context)
        val name = try {
            AccountRules.agentName(typed)
        } catch (e: AccountException) {
            return done(e.message)
        }
        background(done) {
            val session = prefs.accountSession ?: return@background
            val saved = ServerClient.forAccount(prefs.accountServer, session).accountSetAgentName(name)
            prefs.accountInfo = prefs.accountInfo?.copy(agentName = saved)
        }
    }

    fun changePassword(context: Context, current: String, new: String, done: (String?) -> Unit) {
        val prefs = Prefs(context)
        if (new.length < AccountRules.MIN_PASSWORD) {
            return done(context.getString(R.string.account_password_short, AccountRules.MIN_PASSWORD))
        }
        background(done) {
            val session = prefs.accountSession ?: throw AccountException(context.getString(R.string.account_sign_in_first))
            ServerClient.forAccount(prefs.accountServer, session).accountChangePassword(current, new)
        }
    }

    private fun renew(context: Context, prefs: Prefs) {
        val session = prefs.accountSession ?: return
        try {
            val reply = ServerClient.forAccount(prefs.accountServer, session).accountMe()
            prefs.accountProblem = ""
            take(context, prefs, reply)
        } catch (e: AccountException) {
            if (e.signedOut) {
                // Ended on the server (a new password, a removed account): the
                // service can't go on without a session, so the user's own settings come back.
                end(prefs, tellServer = false)
                prefs.accountProblem = context.getString(R.string.account_signed_out_because, e.message)
            } else {
                prefs.accountProblem = e.message.orEmpty()
            }
            throw e
        }
    }

    /** Brings the settings in line with what the account says now. */
    private fun take(context: Context, prefs: Prefs, reply: AccountReply) {
        prefs.accountInfo = reply.account
        val starting = !prefs.accountManagesAgent
        val result = HostedMode.reconcile(prefs.hostedSettings(), prefs.accountBackup, reply.credentials)
        // The backup first: if the app is stopped halfway, signing out still finds the user's own settings.
        prefs.accountBackup = result.backup
        prefs.applyHostedSettings(result.settings)
        prefs.accountManagesSpeech = result.managesSpeech
        prefs.accountManagesAgent = result.managesAgent
        prefs.accountAgentExpires = reply.credentials?.agent?.expiresAt
        prefs.accountSpeechProblem = reply.speechError.orEmpty()
        prefs.accountRenewedAt = System.currentTimeMillis()
        if (result.managesAgent) {
            // Signing in to use the service's agent means wanting it on; later the switch is the user's.
            if (starting) prefs.agentEnabled = true
            // The account's name for the agent wins; with none set, the phone's stays.
            reply.account.agentName.takeIf { it.isNotEmpty() }?.let { name ->
                prefs.hostedName = name
                if (prefs.agentName.isNotEmpty()) prefs.agentName = name
            }
        }
        prepareVoice(context, prefs, reply)
        if (result.ended) {
            prefs.accountProblem = context.getString(
                if (reply.account.paused) R.string.account_ended_paused else R.string.account_ended_not_offered,
            )
        }
    }

    /**
     * Signed in, replies are spoken on the phone (docs/on-device.md): fetch
     * the voice model (65 MB) once, and the account's own reply voice when it
     * is one. Until the model is here the VoxCtrl server speaks.
     */
    private fun prepareVoice(context: Context, prefs: Prefs, reply: AccountReply) {
        if (!reply.account.subscriber || !PhoneVoice.supported) return
        val app = context.applicationContext
        main.post { ModelStore.download(app, ai.voxctrl.keys.core.Phonon.MODEL) }
        ai.voxctrl.keys.core.Phonon.ownVoiceId(reply.account.replyVoice)?.let { id ->
            try {
                PhoneVoice.fetchOwnVoice(app, prefs, id)
            } catch (_: Exception) {
                // Tried again when the voice is first used.
            }
        }
    }

    /** Picks the reply voice on the account (the desktop app follows it) and fetches it for this phone. */
    fun setReplyVoice(context: Context, setting: String, done: (String?) -> Unit) {
        val prefs = Prefs(context)
        background(done) {
            val session = prefs.accountSession ?: throw AccountException(context.getString(R.string.account_sign_in_first))
            val saved = ServerClient.forAccount(prefs.accountServer, session).accountSetReplyVoice(setting)
            prefs.accountInfo = prefs.accountInfo?.copy(replyVoice = saved)
            ai.voxctrl.keys.core.Phonon.ownVoiceId(saved)?.let { PhoneVoice.fetchOwnVoice(context.applicationContext, prefs, it) }
        }
    }

    /** The account's own voices, for Settings. */
    fun voices(context: Context, done: (AccountVoices?, String?) -> Unit) {
        val prefs = Prefs(context)
        var answer: AccountVoices? = null
        background({ error -> done(answer, error) }) {
            val session = prefs.accountSession ?: return@background
            answer = ServerClient.forAccount(prefs.accountServer, session).accountVoices()
        }
    }

    /**
     * Has the account make a voice from [recording] (with the user's
     * [consent]) and makes it the reply voice. The recording goes to the
     * account service once, which has Gradium make the voice and does not
     * keep the recording.
     */
    fun makeVoice(context: Context, name: String, recording: ByteArray, consent: Boolean, done: (String?) -> Unit) {
        val prefs = Prefs(context)
        background(done) {
            val session = prefs.accountSession ?: throw AccountException(context.getString(R.string.account_sign_in_first))
            val setting = ServerClient.forAccount(prefs.accountServer, session, ServerClient.VOICE_READ_TIMEOUT_MS)
                .accountMakeVoice(name, recording, consent)
            val saved = ServerClient.forAccount(prefs.accountServer, session).accountSetReplyVoice(setting)
            prefs.accountInfo = prefs.accountInfo?.copy(replyVoice = saved)
            ai.voxctrl.keys.core.Phonon.ownVoiceId(saved)?.let { PhoneVoice.fetchOwnVoice(context.applicationContext, prefs, it) }
        }
    }

    /** Removes one of the account's own voices, here and on the account. */
    fun deleteVoice(context: Context, id: String, done: (String?) -> Unit) {
        val prefs = Prefs(context)
        background(done) {
            val session = prefs.accountSession ?: throw AccountException(context.getString(R.string.account_sign_in_first))
            val left = ServerClient.forAccount(prefs.accountServer, session).accountDeleteVoice(id)
            prefs.accountInfo = prefs.accountInfo?.copy(replyVoice = left.replyVoice)
            PhoneVoice.ownVoiceFile(context.applicationContext, id).delete()
        }
    }

    /** Forgets the session (on the server too, when [tellServer]) and gives the user's own settings back. */
    private fun end(prefs: Prefs, tellServer: Boolean) {
        val session = prefs.accountSession
        if (tellServer && session != null) {
            try {
                ServerClient.forAccount(prefs.accountServer, session).accountLogout()
            } catch (_: AccountException) {
                // Signed out here either way; the session runs out on the server.
            }
        }
        // The next account's words are not mixed with this one's unasked.
        prefs.syncVocabulary = false
        prefs.forgetSyncedWords()
        prefs.accountBackup?.let { prefs.applyHostedSettings(it) }
        prefs.accountBackup = null
        prefs.accountManagesSpeech = false
        prefs.accountManagesAgent = false
        prefs.accountSession = null
        prefs.accountInfo = null
        prefs.accountAgentExpires = null
        prefs.accountSpeechProblem = ""
    }

    private fun background(done: (String?) -> Unit, block: () -> Unit) {
        worker.execute {
            val error = try {
                block()
                null
            } catch (e: AccountException) {
                e.message
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
            main.post { done(error) }
        }
    }

    /** After a failed quiet renewal, the keyboard tries again this much later. */
    private const val RETRY_AFTER_MS = 15L * 60 * 1000

    /** How long a turn waits for a renewal after its token was refused. */
    private const val REFUSAL_RENEW_WAIT_S = 15L
}

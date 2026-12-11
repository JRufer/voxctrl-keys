package ai.voxctrl.keys

import ai.voxctrl.keys.core.AccountRules
import android.app.Activity
import android.app.AlertDialog
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView

/**
 * Settings → Account: sign in to a VoxCtrl account, see who is signed in and
 * what the account runs, check it now, sign out, change the password.
 * [Accounts] does the work; [onChanged] tells the activity the server and
 * agent settings may have changed, so the other pages show them.
 * See docs/configuration.md, "Account".
 */
class AccountSection(
    private val activity: Activity,
    private val prefs: Prefs,
    private val onChanged: () -> Unit,
) {
    private val status: TextView = activity.findViewById(R.id.account_status)
    private val details: TextView = activity.findViewById(R.id.account_details)
    private val problem: TextView = activity.findViewById(R.id.account_problem)
    private val signedOutGroup: View = activity.findViewById(R.id.account_signed_out)
    private val signedInGroup: View = activity.findViewById(R.id.account_signed_in)
    private val server: EditText = activity.findViewById(R.id.edit_account_server)
    private val username: EditText = activity.findViewById(R.id.edit_account_username)
    private val password: EditText = activity.findViewById(R.id.edit_account_password)
    private val signIn: Button = activity.findViewById(R.id.btn_account_sign_in)
    private val hostedNote: TextView = activity.findViewById(R.id.account_hosted_note)
    private val refresh: Button = activity.findViewById(R.id.btn_account_refresh)
    private val signOut: Button = activity.findViewById(R.id.btn_account_sign_out)
    private val current: EditText = activity.findViewById(R.id.edit_account_current)
    private val new: EditText = activity.findViewById(R.id.edit_account_new)
    private val changePassword: Button = activity.findViewById(R.id.btn_account_password)
    private val passwordResult: TextView = activity.findViewById(R.id.account_password_result)

    /** A call is out; its buttons wait for it. */
    private var busy = false

    init {
        server.setText(prefs.accountServer.ifEmpty { AccountRules.defaultServer(prefs.agentHosted, prefs.hostedEndpoint) })
        signIn.setOnClickListener { signIn() }
        refresh.setOnClickListener { check() }
        signOut.setOnClickListener {
            AlertDialog.Builder(activity)
                .setTitle(R.string.account_sign_out_title)
                .setMessage(R.string.account_sign_out_message)
                .setPositiveButton(R.string.account_sign_out) { _, _ -> signOut() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        changePassword.setOnClickListener { changePassword() }
        render()
    }

    /** When the screen is shown: the account is asked again when a renewal is due, as the keyboard would. */
    fun resume() {
        render()
        if (prefs.signedIn && !busy) {
            Accounts.renewIfDue(activity) {
                if (!activity.isDestroyed) {
                    onChanged()
                    render()
                }
            }
        }
    }

    private fun signIn() {
        busy = true
        status.setText(R.string.account_signing_in)
        render(keepStatus = true)
        Accounts.signIn(activity, server.text.toString(), username.text.toString(), password.text.toString()) { error ->
            busy = false
            if (activity.isDestroyed) return@signIn
            if (error == null) {
                password.setText("")
                username.setText("")
                onChanged()
            } else {
                prefs.accountProblem = error
            }
            render()
        }
    }

    private fun check() {
        busy = true
        status.setText(R.string.account_checking)
        render(keepStatus = true)
        Accounts.refresh(activity) {
            busy = false
            if (activity.isDestroyed) return@refresh
            onChanged()
            render()
        }
    }

    private fun signOut() {
        busy = true
        status.setText(R.string.account_signing_out)
        render(keepStatus = true)
        Accounts.signOut(activity) {
            busy = false
            if (activity.isDestroyed) return@signOut
            server.setText(prefs.accountServer)
            onChanged()
            render()
        }
    }

    private fun changePassword() {
        busy = true
        passwordResult.setText(R.string.account_password_changing)
        passwordResult.setTextColor(activity.getColor(R.color.txt_2_on_surface))
        passwordResult.visibility = View.VISIBLE
        render(keepStatus = true)
        Accounts.changePassword(activity, current.text.toString(), new.text.toString()) { error ->
            busy = false
            if (activity.isDestroyed) return@changePassword
            if (error == null) {
                current.setText("")
                new.setText("")
            }
            passwordResult.text = error ?: activity.getString(R.string.account_password_changed)
            passwordResult.setTextColor(activity.getColor(if (error == null) R.color.good_on_surface else R.color.bad_on_surface))
            render()
        }
    }

    /** Shows what is known now; [keepStatus] leaves a "Signing in…" line as it is. */
    fun render(keepStatus: Boolean = false) {
        val signedIn = prefs.signedIn
        val info = prefs.accountInfo
        signedOutGroup.visibility = if (signedIn) View.GONE else View.VISIBLE
        signedInGroup.visibility = if (signedIn) View.VISIBLE else View.GONE
        for (button in listOf(signIn, refresh, signOut, changePassword)) button.isEnabled = !busy
        if (!keepStatus) {
            status.text = when {
                !signedIn -> activity.getString(R.string.account_signed_out)
                else -> {
                    val name = info?.name
                    if (name != null) {
                        activity.getString(R.string.account_signed_in_as_named, name, info.username)
                    } else {
                        activity.getString(R.string.account_signed_in_as, info?.username.orEmpty())
                    }
                }
            }
        }
        val host = prefs.accountServer.removePrefix("https://").removePrefix("http://")
        details.visibility = if (signedIn && info != null) View.VISIBLE else View.GONE
        if (info != null) {
            val plan = info.plan?.replaceFirstChar { it.titlecase() }
            details.text = when {
                info.paused -> activity.getString(R.string.account_paused, host)
                !info.subscriber -> activity.getString(R.string.account_not_subscriber, host)
                plan != null -> activity.getString(R.string.account_subscriber, plan, host)
                else -> activity.getString(R.string.account_subscriber_no_plan, host)
            }
        }
        val notes = mutableListOf<String>()
        if (signedIn) {
            notes.add(
                activity.getString(
                    when {
                        prefs.accountManagesSpeech && prefs.accountManagesAgent -> R.string.account_hosted_all
                        prefs.accountManagesAgent -> R.string.account_hosted_agent_only
                        prefs.accountManagesSpeech -> R.string.account_hosted_speech_only
                        else -> R.string.account_hosted_none
                    },
                ),
            )
            if (prefs.onDevice && prefs.accountManagesSpeech) notes.add(activity.getString(R.string.account_on_device_note))
        }
        hostedNote.text = notes.joinToString("\n\n")
        val problems = listOfNotNull(
            prefs.accountProblem.takeIf { it.isNotEmpty() },
            prefs.accountSpeechProblem.takeIf { signedIn && it.isNotEmpty() },
        )
        problem.text = problems.joinToString("\n\n")
        problem.visibility = if (problems.isEmpty()) View.GONE else View.VISIBLE
    }
}

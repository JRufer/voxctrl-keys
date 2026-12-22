package ai.voxctrl.keys

import ai.voxctrl.keys.core.DeviceStatus
import ai.voxctrl.keys.core.NeedsApproval
import ai.voxctrl.keys.core.ServerClient
import android.app.Activity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import java.util.concurrent.ExecutorService

/**
 * Settings → Vox AI Agent → Devices and backup: the hosted agent's end-to-end data key on
 * each of the user's devices, as on the desktop (Settings → Account →
 * Devices). On a phone that holds the key: make a recovery code (shown once)
 * and approve a new device by the code it shows. On a phone that has no copy
 * yet: the code to enter elsewhere, or the recovery code. The logic is
 * [ai.voxctrl.keys.core.AccountKeys]; see docs/protocol.md "Device codes".
 * Hidden for an agent that keeps no data key on this phone. [onKeyArrived]
 * runs once this phone has been given the data key (recovery code), so the
 * rest of the page (soul.md, memory, skills) is read again with it.
 */
class DevicesSection(
    private val activity: Activity,
    private val network: ExecutorService,
    /** The card was shown, hidden or read again. */
    private val onChange: () -> Unit = {},
    private val onKeyArrived: () -> Unit = {},
) {
    private val card: View = activity.findViewById(R.id.devices_card)
    private val status: TextView = activity.findViewById(R.id.devices_status)
    private val holder: View = activity.findViewById(R.id.devices_holder)
    private val recoveryGroup: View = activity.findViewById(R.id.devices_recovery_group)
    private val recoveryState: HelpText = activity.findViewById(R.id.devices_recovery_state)
    private val recoveryCode: TextView = activity.findViewById(R.id.devices_recovery_code)
    private val recoveryNote: TextView = activity.findViewById(R.id.devices_recovery_note)
    private val makeRecovery: Button = activity.findViewById(R.id.btn_devices_recovery)
    private val approveCode: EditText = activity.findViewById(R.id.edit_devices_approve)
    private val approve: Button = activity.findViewById(R.id.btn_devices_approve)
    private val newcomer: View = activity.findViewById(R.id.devices_newcomer)
    private val thisCode: TextView = activity.findViewById(R.id.devices_this_code)
    private val recoveryInput: EditText = activity.findViewById(R.id.edit_devices_recovery)
    private val useRecovery: Button = activity.findViewById(R.id.btn_devices_use_recovery)
    private val check: Button = activity.findViewById(R.id.btn_devices_check)
    private val result: TextView = activity.findViewById(R.id.devices_result)

    private var client: ServerClient? = null

    /** The devices and the recovery code in a few words, once read. */
    var summary: String? = null
        private set
    private var busy = false

    init {
        makeRecovery.setOnClickListener {
            act({ it.newRecoveryCode() }) { code ->
                recoveryCode.text = code
                recoveryCode.visibility = View.VISIBLE
                recoveryNote.visibility = View.VISIBLE
                null
            }
        }
        approve.setOnClickListener {
            val code = approveCode.text.toString()
            act({ it.approveDevice(code) }) {
                approveCode.setText("")
                activity.getString(R.string.devices_approved)
            }
        }
        useRecovery.setOnClickListener {
            val code = recoveryInput.text.toString()
            act({ it.useRecoveryCode(code) }) {
                recoveryInput.setText("")
                onKeyArrived()
                activity.getString(R.string.devices_recovered)
            }
        }
        check.setOnClickListener { client?.let { load(it) } }
    }

    /** Reads the devices from the hosted agent's [client], or hides the card when there is none. */
    fun load(client: ServerClient?) {
        this.client = client
        if (client == null) {
            card.visibility = View.GONE
            summary = null
            onChange()
            return
        }
        if (busy) return
        busy = true
        status.setText(R.string.devices_checking)
        render()
        run({ client.deviceStatus() }) { outcome ->
            summary = null
            val error = outcome.exceptionOrNull()
            val approval = generateSequence(error) { it.cause }.filterIsInstance<NeedsApproval>().firstOrNull()
            when {
                outcome.isSuccess -> {
                    card.visibility = View.VISIBLE
                    show(outcome.getOrThrow())
                }
                approval != null -> {
                    card.visibility = View.VISIBLE
                    showHolder(false)
                    newcomer.visibility = View.VISIBLE
                    status.text = approval.message
                    thisCode.text = approval.code
                }
                error?.message == ServerClient.NO_DEVICE_KEYS -> card.visibility = View.GONE
                else -> {
                    card.visibility = View.VISIBLE
                    showHolder(false)
                    newcomer.visibility = View.GONE
                    status.text = error?.message ?: activity.getString(R.string.devices_failed)
                }
            }
            onChange()
        }
    }

    private fun show(s: DeviceStatus) {
        showHolder(true)
        newcomer.visibility = View.GONE
        recoveryState.set(
            activity.getString(if (s.hasRecovery) R.string.devices_recovery_set else R.string.devices_recovery_unset),
            activity.getString(R.string.devices_recovery_more),
        )
        summary = activity.resources.getQuantityString(R.plurals.sum_devices_count, s.devices, s.devices) + " · " +
            activity.getString(if (s.hasRecovery) R.string.sum_devices_recovery_set else R.string.sum_devices_recovery_unset)
        var text = if (s.devices <= 1) {
            activity.getString(R.string.devices_status_one)
        } else {
            activity.getString(R.string.devices_status_many, s.devices)
        }
        if (s.waiting > 0) text += "\n" + activity.getString(R.string.devices_waiting, s.waiting)
        status.text = text
        makeRecovery.setText(if (s.hasRecovery) R.string.devices_new_recovery else R.string.devices_make_recovery)
    }

    /** This phone holds the key: it can approve others and make a recovery code. */
    private fun showHolder(on: Boolean) {
        holder.visibility = if (on) View.VISIBLE else View.GONE
        recoveryGroup.visibility = holder.visibility
    }

    /** Runs [call] on the network; [done] answers the note to show (null for none), then the card is read again. */
    private fun <T> act(call: (ServerClient) -> T, done: (T) -> String?) {
        val c = client ?: return
        if (busy) return
        busy = true
        result.visibility = View.GONE
        render()
        run({ call(c) }) { outcome ->
            outcome.onSuccess { value -> done(value)?.let { note(it, ok = true) } }
            outcome.onFailure { note(it.message ?: activity.getString(R.string.devices_failed), ok = false) }
            load(c)
        }
    }

    private fun <T> run(call: () -> T, done: (Result<T>) -> Unit) {
        try {
            network.execute {
                val outcome = runCatching(call)
                activity.runOnUiThread {
                    if (activity.isDestroyed) return@runOnUiThread
                    busy = false
                    done(outcome)
                    render()
                }
            }
        } catch (_: Exception) {
            // The screen is closing.
        }
    }

    private fun note(message: String, ok: Boolean) {
        result.text = message
        result.setTextColor(activity.getColor(if (ok) R.color.good_on_surface else R.color.bad_on_surface))
        result.visibility = View.VISIBLE
    }

    private fun render() {
        makeRecovery.isEnabled = !busy
        approve.isEnabled = !busy
        useRecovery.isEnabled = !busy
        check.isEnabled = !busy
    }
}

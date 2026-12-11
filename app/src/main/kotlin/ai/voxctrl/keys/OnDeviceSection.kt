package ai.voxctrl.keys

import ai.voxctrl.keys.core.LocalModels
import android.app.Activity
import android.text.format.Formatter
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/**
 * Settings → On this phone: turn on-device transcription on, pick the
 * model, and download or delete each model. See docs/on-device.md.
 */
class OnDeviceSection(private val activity: Activity, private val prefs: Prefs) {
    private val switch: Switch = activity.findViewById(R.id.switch_on_device)
    private val status: TextView = activity.findViewById(R.id.on_device_status)
    private val list: LinearLayout = activity.findViewById(R.id.model_list)
    private val used: TextView = activity.findViewById(R.id.models_used)
    private val rows = LocalModels.ALL.associate { it.id to activity.layoutInflater.inflate(R.layout.model_row, list, false) }
    private val onChange: () -> Unit = { render() }

    init {
        LocalModels.ALL.forEach { model ->
            val row = rows.getValue(model.id)
            val pick = row.findViewById<RadioButton>(R.id.model_pick)
            pick.text = model.name
            pick.setOnClickListener {
                if (prefs.localModel != model.id) {
                    prefs.localModel = model.id
                    // The keyboard loads the new one at its next dictation.
                    if (LocalEngine.current != null && LocalEngine.current != model) Thread { LocalEngine.release() }.start()
                }
                render()
            }
            val languages = if (model.languages.size == 1) {
                activity.getString(R.string.model_english)
            } else {
                activity.getString(R.string.model_languages, model.languages.size)
            }
            row.findViewById<TextView>(R.id.model_facts).text =
                activity.getString(R.string.model_facts, model.sizeLabel, model.millionParams, languages, model.license)
            row.findViewById<Button>(R.id.model_download).setOnClickListener {
                when (ModelStore.state(activity, model)) {
                    is ModelStore.State.Downloading -> ModelStore.cancel(model)
                    else -> ModelStore.download(activity, model)
                }
            }
            row.findViewById<Button>(R.id.model_delete).setOnClickListener { ModelStore.delete(activity, model) }
            list.addView(row)
        }
        switch.isChecked = prefs.onDevice
        switch.setOnCheckedChangeListener { _, checked ->
            prefs.onDevice = checked
            if (!checked) Thread { LocalEngine.release() }.start()
            render()
        }
        if (!LocalEngine.supported) {
            switch.isEnabled = false
            list.visibility = View.GONE
        }
        render()
    }

    /** Called by the activity in onResume and onPause, so a closed screen does not hold the listener. */
    fun attach(on: Boolean) {
        if (on) ModelStore.listen(onChange) else ModelStore.unlisten(onChange)
        if (on) render()
    }

    private fun size(bytes: Long) = Formatter.formatShortFileSize(activity, bytes)

    private fun render() {
        val chosen = LocalModels.find(prefs.localModel) ?: LocalModels.MOONSHINE_SMALL
        status.text = when {
            !LocalEngine.supported -> activity.getString(R.string.on_device_unsupported)
            !prefs.onDevice -> activity.getString(R.string.on_device_off)
            ModelStore.ready(activity, chosen) -> activity.getString(R.string.on_device_using, chosen.name)
            else -> activity.getString(R.string.on_device_needs_model, chosen.name)
        }
        LocalModels.ALL.forEach { model ->
            val row = rows.getValue(model.id)
            row.findViewById<RadioButton>(R.id.model_pick).isChecked = model == chosen
            val state = ModelStore.state(activity, model)
            val progress = row.findViewById<ProgressBar>(R.id.model_progress)
            val download = row.findViewById<Button>(R.id.model_download)
            val delete = row.findViewById<Button>(R.id.model_delete)
            row.findViewById<TextView>(R.id.model_state).text = when (state) {
                ModelStore.State.Missing -> activity.getString(R.string.model_missing)
                ModelStore.State.Ready -> activity.getString(R.string.model_ready)
                is ModelStore.State.Partial -> activity.getString(R.string.model_partial, size(state.done), size(state.total))
                is ModelStore.State.Downloading ->
                    activity.getString(R.string.model_downloading, size(state.done), size(state.total))
                is ModelStore.State.Failed -> activity.getString(R.string.model_failed, state.message)
            }
            when (state) {
                is ModelStore.State.Downloading -> {
                    progress.visibility = View.VISIBLE
                    progress.progress = (state.done * 1000 / state.total.coerceAtLeast(1)).toInt()
                }
                is ModelStore.State.Partial -> {
                    progress.visibility = View.VISIBLE
                    progress.progress = (state.done * 1000 / state.total.coerceAtLeast(1)).toInt()
                }
                else -> progress.visibility = View.GONE
            }
            download.visibility = if (state == ModelStore.State.Ready) View.GONE else View.VISIBLE
            download.setText(
                when (state) {
                    is ModelStore.State.Downloading -> R.string.model_stop
                    is ModelStore.State.Partial -> R.string.model_resume
                    else -> R.string.model_download
                },
            )
            delete.visibility = when (state) {
                ModelStore.State.Ready, is ModelStore.State.Partial, is ModelStore.State.Failed -> View.VISIBLE
                else -> View.GONE
            }
        }
        used.text = activity.getString(R.string.models_used, size(ModelStore.used(activity)))
    }
}

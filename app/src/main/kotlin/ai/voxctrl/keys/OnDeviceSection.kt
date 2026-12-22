package ai.voxctrl.keys

import ai.voxctrl.keys.core.LocalModel
import ai.voxctrl.keys.core.LocalModels
import android.app.Activity
import android.text.format.Formatter
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Settings → Where dictation runs, This phone: pick the model, and download
 * or delete each model. [changed] is called when a download moves on or a
 * model comes or goes. See docs/on-device.md.
 */
class OnDeviceSection(private val activity: Activity, private val prefs: Prefs, private val changed: () -> Unit) {
    private val chosenProgress: ProgressBar = activity.findViewById(R.id.chosen_progress)
    private val chosenDownload: Button = activity.findViewById(R.id.btn_chosen_download)
    private val others: Button = activity.findViewById(R.id.btn_other_models)
    private val models: View = activity.findViewById(R.id.models_body)
    private val status: TextView = activity.findViewById(R.id.on_device_status)
    private val list: LinearLayout = activity.findViewById(R.id.model_list)
    private val used: TextView = activity.findViewById(R.id.models_used)
    private val rows = LocalModels.ALL.associate { it.id to activity.layoutInflater.inflate(R.layout.model_row, list, false) }
    private val onChange: () -> Unit = {
        render()
        changed()
    }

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
                changed()
            }
            val languages = if (model.languages.size == 1) {
                activity.getString(R.string.model_english)
            } else {
                activity.getString(R.string.model_languages, model.languages.size)
            }
            row.findViewById<TextView>(R.id.model_facts).text =
                activity.getString(R.string.model_facts, model.sizeLabel, model.millionParams, languages, model.license)
            row.findViewById<Button>(R.id.model_download).setOnClickListener { downloadOrStop(model) }
            row.findViewById<Button>(R.id.model_delete).setOnClickListener { ModelStore.delete(activity, model) }
            list.addView(row)
        }
        chosenDownload.setOnClickListener { downloadOrStop(chosen()) }
        others.setOnClickListener {
            val open = models.visibility != View.VISIBLE
            models.visibility = if (open) View.VISIBLE else View.GONE
            others.setText(if (open) R.string.models_hide else R.string.models_show)
        }
        render()
    }

    private fun chosen() = LocalModels.find(prefs.localModel) ?: LocalModels.MOONSHINE_SMALL

    private fun downloadOrStop(model: LocalModel) {
        if (ModelStore.state(activity, model) is ModelStore.State.Downloading) {
            ModelStore.cancel(model)
        } else {
            // On a phone that dictates by itself only because no server is set up yet,
            // downloading a model is choosing it: adding a server later doesn't change that.
            if (prefs.onDevice) prefs.onDevice = true
            ModelStore.download(activity, model)
        }
    }

    /** Called by the activity in onResume and onPause, so a closed screen does not hold the listener. */
    fun attach(on: Boolean) {
        if (on) ModelStore.listen(onChange) else ModelStore.unlisten(onChange)
        if (on) render()
    }

    private fun size(bytes: Long) = Formatter.formatShortFileSize(activity, bytes)

    /** Shows the settings as they are now. */
    fun render() {
        val chosen = chosen()
        val chosenState = ModelStore.state(activity, chosen)
        status.text = when {
            !LocalEngine.supported -> activity.getString(R.string.on_device_unsupported)
            chosenState is ModelStore.State.Downloading ->
                activity.getString(R.string.model_downloading, size(chosenState.done), size(chosenState.total))
            chosenState is ModelStore.State.Failed -> activity.getString(R.string.model_failed, chosenState.message)
            !prefs.onDevice -> ""
            chosenState == ModelStore.State.Ready -> activity.getString(R.string.on_device_using, chosen.name)
            prefs.endpoint.isEmpty() -> activity.getString(R.string.on_device_needs_model_alone, chosen.name)
            else -> activity.getString(R.string.on_device_needs_model, chosen.name)
        }
        status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
        chosenProgress.visibility = if (chosenState is ModelStore.State.Downloading) View.VISIBLE else View.GONE
        if (chosenState is ModelStore.State.Downloading) {
            chosenProgress.progress = (chosenState.done * 1000 / chosenState.total.coerceAtLeast(1)).toInt()
        }
        chosenDownload.visibility = if (chosenState == ModelStore.State.Ready) View.GONE else View.VISIBLE
        chosenDownload.text = when (chosenState) {
            is ModelStore.State.Downloading -> activity.getString(R.string.model_stop)
            is ModelStore.State.Partial -> activity.getString(R.string.model_resume)
            else -> activity.getString(R.string.chosen_download, chosen.name, chosen.sizeLabel)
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

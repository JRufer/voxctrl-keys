package ai.voxctrl.keys

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView

/**
 * Settings → Privacy and about: the version, what the app does with your
 * data, who it connects to and the open source it is built on, laid out as
 * the desktop app's About page. The statements here are docs/privacy.md in
 * short; a change there changes them too.
 */
class AboutSection(private val activity: Activity, version: String) {
    private class Fact(val icon: Int, val title: Int, val text: Int)
    private class Credit(val name: String, val license: String, val url: String)

    init {
        // "voxctrl", its second half in the accent color as on the desktop, then "keys".
        activity.findViewById<TextView>(R.id.about_wordmark).apply {
            text = SpannableString("voxctrl keys").apply {
                setSpan(ForegroundColorSpan(activity.getColor(R.color.settings_accent)), 3, 7, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            contentDescription = activity.getString(R.string.app_name)
        }
        activity.findViewById<TextView>(R.id.about_version).text = activity.getString(R.string.about_version, version)
        opens(activity.findViewById(R.id.btn_about_source), REPO)
        opens(activity.findViewById(R.id.btn_about_notes), "$REPO/releases")
        opens(activity.findViewById(R.id.btn_about_privacy), "$REPO/blob/main/docs/privacy.md")

        facts(R.id.about_vox_facts, VOX_AI)
        facts(R.id.about_facts, FACTS)

        val connections = activity.findViewById<ViewGroup>(R.id.about_connections)
        CONNECTIONS.forEach { (name, why) -> line(connections, activity.getString(name), activity.getString(why)) }

        val credits = activity.findViewById<ViewGroup>(R.id.about_credits_list)
        CREDITS.forEach { (group, list) ->
            credits.addView(TextView(activity, null, 0, R.style.AboutCreditGroup).apply { setText(group) })
            list.forEach { credit ->
                val row = line(credits, credit.name, credit.license)
                row.findViewById<TextView>(R.id.line_detail).apply {
                    setBackgroundResource(R.drawable.bg_tag)
                    setTextColor(activity.getColor(R.color.settings_accent))
                    val density = resources.displayMetrics.density
                    setPadding((10 * density).toInt(), (3 * density).toInt(), (10 * density).toInt(), (3 * density).toInt())
                }
                opens(row, credit.url)
            }
        }
    }

    private fun facts(group: Int, list: List<Fact>) {
        val card = activity.findViewById<ViewGroup>(group)
        list.forEach { fact ->
            val row = activity.layoutInflater.inflate(R.layout.about_fact, card, false)
            row.findViewById<ImageView>(R.id.fact_icon).setImageResource(fact.icon)
            row.findViewById<TextView>(R.id.fact_title).setText(fact.title)
            row.findViewById<TextView>(R.id.fact_text).setText(fact.text)
            card.addView(row)
        }
    }

    private fun line(group: ViewGroup, name: String, detail: String): View {
        val row = activity.layoutInflater.inflate(R.layout.about_line, group, false)
        row.findViewById<TextView>(R.id.line_name).text = name
        row.findViewById<TextView>(R.id.line_detail).text = detail
        group.addView(row)
        return row
    }

    private fun opens(view: View, url: String) = view.setOnClickListener {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            // No browser on this phone.
        }
    }

    private companion object {
        const val REPO = "https://github.com/JRufer/voxctrl-keys"

        /** Only what holds for the Vox AI service in production; see docs/privacy.md, "Vox AI". */
        val VOX_AI = listOf(
            Fact(R.drawable.ic_lock, R.string.about_vox_sealed, R.string.about_vox_sealed_text),
            Fact(R.drawable.ic_enclave, R.string.about_vox_enclave, R.string.about_vox_enclave_text),
            Fact(R.drawable.ic_unseen, R.string.about_vox_unread, R.string.about_vox_unread_text),
            Fact(R.drawable.ic_link, R.string.about_vox_outside, R.string.about_vox_outside_text),
        )

        val FACTS = listOf(
            Fact(R.drawable.ic_mic, R.string.about_voice, R.string.about_voice_text),
            Fact(R.drawable.ic_keyboard, R.string.about_typing, R.string.about_typing_text),
            Fact(R.drawable.ic_agent, R.string.about_agent, R.string.about_agent_text),
            Fact(R.drawable.ic_voice, R.string.about_sample, R.string.about_sample_text),
            Fact(R.drawable.ic_account, R.string.about_keys, R.string.about_keys_text),
            Fact(R.drawable.ic_privacy, R.string.about_tracking, R.string.about_tracking_text),
        )

        val CONNECTIONS = listOf(
            R.string.about_to_server to R.string.about_to_server_why,
            R.string.about_to_agent to R.string.about_to_agent_why,
            R.string.about_to_github to R.string.about_to_github_why,
            R.string.about_to_hugging_face to R.string.about_to_hugging_face_why,
            R.string.about_to_intel to R.string.about_to_intel_why,
        )

        val CREDITS = listOf(
            R.string.about_credits_speech to listOf(
                Credit("transcribe.cpp", "MIT", "https://github.com/handy-computer/transcribe.cpp"),
                Credit("Moonshine Streaming", "MIT", "https://huggingface.co/handy-computer/moonshine-streaming-small-gguf"),
                Credit("Cohere Transcribe 2 Nano", "Apache 2.0", "https://huggingface.co/handy-computer/cohere-transcribe-2.0-nano-gguf"),
            ),
            R.string.about_credits_voices to listOf(
                Credit("Phonon by Gradium", "Apache 2.0", "https://huggingface.co/gradium/phonon-31m-en"),
                Credit("Pocket TTS by Kyutai", "CC BY 4.0", "https://huggingface.co/kyutai/pocket-tts"),
                Credit("ptts and xn", "MIT / Apache 2.0", "https://github.com/gradium-ai/xn-ptts"),
            ),
            R.string.about_credits_typing to listOf(
                Credit("wordfreq", "CC BY-SA 4.0", "https://github.com/rspeer/wordfreq"),
                Credit("SymSpell", "MIT", "https://github.com/wolfgarbe/SymSpell"),
                Credit("codespell", "CC BY-SA 3.0", "https://github.com/codespell-project/codespell"),
            ),
            R.string.about_credits_app to listOf(
                Credit("Bouncy Castle", "MIT", "https://www.bouncycastle.org"),
                Credit("Kotlin and AndroidX", "Apache 2.0", "https://developer.android.com/jetpack/androidx"),
            ),
        )
    }
}

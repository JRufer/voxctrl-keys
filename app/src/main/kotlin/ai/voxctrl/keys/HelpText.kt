package ai.voxctrl.keys

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.AttributeSet
import android.widget.TextView

/**
 * A setting's help: one line (`android:text`), then "Learn more" for the rest
 * (`app:more`), opened and closed by a tap anywhere on it. A [warning], such
 * as a refused permission, is always in view, whether it is open or not.
 */
class HelpText(context: Context, attrs: AttributeSet?) : TextView(context, attrs) {
    private var short: CharSequence = text
    private var more: CharSequence? = null
    private var open = false

    /** Something the user must know now; null for nothing. */
    var warning: CharSequence? = null
        set(value) {
            if (value == field) return
            field = value
            draw()
        }

    init {
        val values = context.obtainStyledAttributes(attrs, R.styleable.HelpText)
        more = values.getText(R.styleable.HelpText_more)
        values.recycle()
        draw()
    }

    /** Sets the help and its [warning]. What the reader has opened stays open. */
    fun set(short: CharSequence, more: CharSequence? = null, warning: CharSequence? = null) {
        if (short == this.short && more == this.more && warning == this.warning) return
        this.short = short
        this.more = more
        this.warning = warning
        draw()
    }

    private fun draw() {
        val rest = more
        val out = SpannableStringBuilder(short)
        if (rest != null && !open) out.append(' ').append(colored(R.string.learn_more))
        warning?.let {
            if (out.isNotEmpty()) out.append('\n')
            out.append(it)
            out.setSpan(ForegroundColorSpan(context.getColor(R.color.warn_on_surface)), out.length - it.length, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (rest != null && open) out.append("\n\n").append(rest).append("\n\n").append(colored(R.string.show_less))
        text = out
        // Room to tap, also when the help is a single line.
        minHeight = if (rest == null) 0 else (40 * resources.displayMetrics.density).toInt()
        if (rest == null) {
            setOnClickListener(null)
            isClickable = false
        } else {
            setOnClickListener {
                open = !open
                draw()
            }
        }
    }

    private fun colored(label: Int): CharSequence = SpannableStringBuilder(context.getString(label)).apply {
        setSpan(ForegroundColorSpan(context.getColor(R.color.settings_accent)), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}

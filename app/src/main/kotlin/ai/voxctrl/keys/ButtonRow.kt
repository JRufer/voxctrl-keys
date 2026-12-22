package ai.voxctrl.keys

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup

/**
 * Buttons side by side; one that doesn't fit goes on the next line instead of
 * being squeezed. The buttons' own margins (SettingsButton) are the space
 * between them, and hidden ones take none.
 */
class ButtonRow(context: Context, attrs: AttributeSet?) : ViewGroup(context, attrs) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val room = if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(widthSpec)
        for (child in shown()) measureChildWithMargins(child, widthSpec, 0, heightSpec, 0)
        var width = 0
        val height = flow(room) { child, start, _ -> width = maxOf(width, start + child.measuredWidth) }
        setMeasuredDimension(resolveSize(width, widthSpec), resolveSize(height, heightSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        flow(width) { child, start, top ->
            val left = if (rtl) width - start - child.measuredWidth else start
            child.layout(left, top, left + child.measuredWidth, top + child.measuredHeight)
        }
    }

    /** Gives each shown child its place, counted from the start edge, and returns the height of all the lines. */
    private fun flow(room: Int, place: (child: View, start: Int, top: Int) -> Unit): Int {
        var start = 0
        var lineTop = 0
        var lineHeight = 0
        for (child in shown()) {
            val m = child.layoutParams as MarginLayoutParams
            // The end margin only separates it from a next button, so it need not fit.
            if (start > 0 && start + m.marginStart + child.measuredWidth > room) {
                start = 0
                lineTop += lineHeight
                lineHeight = 0
            }
            place(child, start + m.marginStart, lineTop + m.topMargin)
            start += m.marginStart + child.measuredWidth + m.marginEnd
            lineHeight = maxOf(lineHeight, m.topMargin + child.measuredHeight + m.bottomMargin)
        }
        return lineTop + lineHeight
    }

    private fun shown() = (0 until childCount).map(::getChildAt).filter { it.visibility != GONE }

    override fun generateLayoutParams(attrs: AttributeSet?): LayoutParams = MarginLayoutParams(context, attrs)
    override fun generateLayoutParams(p: LayoutParams): LayoutParams = MarginLayoutParams(p)
    override fun generateDefaultLayoutParams(): LayoutParams = MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
    override fun checkLayoutParams(p: LayoutParams?) = p is MarginLayoutParams
}

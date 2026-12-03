package com.aa30d.fullscreencamera.ui

import android.content.Context
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.aa30d.fullscreencamera.R

/** A compact two line control: a small caption above the current value. */
class ChipView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    private val captionView = TextView(context)
    private val valueView = TextView(context)

    var caption: CharSequence
        get() = captionView.text
        set(value) {
            captionView.text = value
        }

    var value: CharSequence
        get() = valueView.text
        set(value) {
            valueView.text = value
        }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        setPadding(dp(4), dp(8), dp(4), dp(8))
        setBackgroundResource(R.drawable.bg_chip)
        val out = TypedValue()
        if (context.theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)) {
            foreground = context.getDrawable(out.resourceId)
        }
        captionView.apply {
            setTextColor(context.getColor(R.color.text_secondary))
            textSize = 10f
            isAllCaps = true
            gravity = Gravity.CENTER
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        valueView.apply {
            setTextColor(context.getColor(R.color.text_primary))
            textSize = 13f
            gravity = Gravity.CENTER
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        addView(captionView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(valueView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}

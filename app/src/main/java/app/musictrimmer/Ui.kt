package app.musictrimmer

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/** 全 App 共用的外觀：字至少 20sp、按鈕至少 64dp 高、高對比配色、按鈕永遠有文字。 */
class Ui(private val context: Context) {

    val text = context.getColor(R.color.text)
    val start = context.getColor(R.color.start)
    val onStart = context.getColor(R.color.on_start)
    val end = context.getColor(R.color.end)
    val onEnd = context.getColor(R.color.on_end)
    val panel = context.getColor(R.color.panel)
    val outline = context.getColor(R.color.outline)

    private val metrics = context.resources.displayMetrics
    fun dp(value: Int) = (value * metrics.density).toInt()
    fun sp(value: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, metrics)

    fun label(value: String, size: Float = 20f, bold: Boolean = false, color: Int = text) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    /** [symbol] 只是裝飾，不會被螢幕報讀唸出來。 */
    fun button(value: String, symbol: String = "", primary: Boolean = false, onClick: () -> Unit) =
        Button(context).apply {
            isAllCaps = false
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            stateListAnimator = null
            minHeight = dp(64)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            caption(this, value, symbol)
            paint(this, primary)
            setOnClickListener { onClick() }
        }

    fun caption(button: Button, value: String, symbol: String = "") {
        val shown = if (symbol.isEmpty()) value else "$symbol $value"
        if (button.text.toString() == shown) return
        button.text = shown
        button.contentDescription = value
    }

    fun paint(button: Button, filled: Boolean) {
        button.setTextColor(if (filled) onStart else text)
        val shape = box(if (filled) start else context.getColor(R.color.bg), if (filled) start else outline)
        button.background = RippleDrawable(ColorStateList.valueOf(0x40808080), shape, null)
    }

    fun enable(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        view.alpha = if (enabled) 1f else 0.4f
    }

    fun box(fill: Int, stroke: Int = fill) = GradientDrawable().apply {
        setColor(fill)
        setStroke(dp(2), stroke)
        cornerRadius = dp(16).toFloat()
    }

    fun progressBar() = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressDrawable = LayerDrawable(
            arrayOf(box(panel, outline), ClipDrawable(box(start), Gravity.START, ClipDrawable.HORIZONTAL))
        ).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }
    }

    fun column(gap: Int, vararg children: View) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        for (child in children) addView(child, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            if (childCount > 0) topMargin = dp(gap)
        })
    }

    /** 平均分配寬度的一列。 */
    fun row(vararg children: View) = LinearLayout(context).apply {
        for (child in children) addView(child, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
            if (childCount > 0) marginStart = dp(12)
        })
    }

    fun pad(view: View, horizontal: Int, vertical: Int) = view.apply {
        setPadding(dp(horizontal), dp(vertical), dp(horizontal), dp(vertical))
    }
}

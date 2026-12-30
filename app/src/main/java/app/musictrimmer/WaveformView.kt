package app.musictrimmer

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import app.musictrimmer.audio.Fade
import app.musictrimmer.audio.Selection
import kotlin.math.abs

/**
 * 上方整條是「開始」的拖拉區，下方整條是「結束」的拖拉區，兩個把手永遠不會疊在一起，
 * 也不必精準按到把手。中間的波形點一下，就從那裡播放。
 */
@SuppressLint("ViewConstructor")
class WaveformView(context: Context, private val ui: Ui, private val trimmer: Trimmer) : View(context) {

    private val lane = ui.dp(52).toFloat()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = ui.sp(20f)
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    init {
        contentDescription = "歌曲波形。也可以用下面的按鈕調整開始和結束。"
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        // 拖到螢幕邊緣時不要變成「返回」手勢
        systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
    }

    // ---- 觸控 ----

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var dragMs = 0f
    private var dragging = false
    private var draggingEnd = false

    @SuppressLint("ClickableViewAccessibility") // 所有功能都另有按鈕可用
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val s = trimmer.state.selection
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(event.x - downX) > slop) {
                    dragging = true
                    lastX = event.x
                    draggingEnd = when {
                        downY < lane -> false
                        downY > height - lane -> true
                        else -> abs(downX - x(s.endMs, s)) < abs(downX - x(s.startMs, s))
                    }
                    dragMs = (if (draggingEnd) s.endMs else s.startMs).toFloat()
                    parent.requestDisallowInterceptTouchEvent(true)
                    trimmer.beginDrag()
                } else if (dragging) {
                    // 用相對位移，把手不會突然跳到手指下面
                    dragMs = (dragMs + (event.x - lastX) / width * s.totalMs).coerceIn(0f, s.totalMs.toFloat())
                    lastX = event.x
                    trimmer.dragTo(dragMs.toLong(), draggingEnd)
                }
            }
            MotionEvent.ACTION_UP ->
                if (dragging) trimmer.finishDrag(draggingEnd)
                else if (event.y in lane..height - lane) {
                    trimmer.playSongFrom((event.x / width * s.totalMs).toLong().coerceIn(0, s.totalMs))
                }
            MotionEvent.ACTION_CANCEL -> if (dragging) trimmer.finishDrag(draggingEnd)
        }
        return true
    }

    // ---- 繪圖 ----

    private fun x(ms: Long, s: Selection) = ms.toFloat() / s.totalMs * width

    override fun onDraw(canvas: Canvas) {
        val state = trimmer.state
        val s = state.selection
        val peaks = state.peaks
        val w = width.toFloat()
        val bottom = height - lane
        val waveHeight = bottom - lane
        val middle = height / 2f
        val startX = x(s.startMs, s)
        val endX = x(s.endMs, s)

        paint.color = ui.panel
        canvas.drawRect(0f, lane, w, bottom, paint)

        val fadeMs = Fade.lengthFor(s.lengthMs, state.fade.ms)
        val barWidth = ui.dp(3).toFloat()
        val bars = width / ui.dp(5)
        for (i in 0 until bars) {
            val from = (i.toLong() * peaks.size / bars).toInt()
            val to = ((i + 1L) * peaks.size / bars).toInt().coerceAtLeast(from + 1).coerceAtMost(peaks.size)
            var peak = 0f
            for (p in from until to) peak = maxOf(peak, peaks[p])
            val left = i * w / bars
            val selected = left + barWidth / 2 in startX..endX
            // 沒選到的部分又淡又矮，不只靠顏色區分
            var half = maxOf(ui.dp(2).toFloat(), peak * waveHeight * 0.45f)
            if (!selected) half /= 2
            // 淡入淡出的地方畫矮一點，看得出聲音慢慢變化
            else half = maxOf(ui.dp(2).toFloat(), half * state.fade.gain(((left + barWidth / 2) / w * s.totalMs).toLong() - s.startMs, s.lengthMs, fadeMs))
            paint.color = if (selected) ui.start else ui.outline
            if (!selected) paint.alpha = 130
            canvas.drawRoundRect(left, middle - half, left + barWidth, middle + half, barWidth, barWidth, paint)
        }

        if (state.playing) {
            paint.color = ui.text
            val p = x(state.positionMs, s)
            canvas.drawRect(p - ui.dp(2), lane, p + ui.dp(2), bottom, paint)
        }
        drawHandle(canvas, "◀ 開始 ▶", startX, 0f, 0f, bottom, ui.start, ui.onStart)
        drawHandle(canvas, "◀ 結束 ▶", endX, bottom, lane, height.toFloat(), ui.end, ui.onEnd)
    }

    private fun drawHandle(
        canvas: Canvas, text: String, x: Float, top: Float, lineTop: Float, lineBottom: Float, color: Int, onColor: Int,
    ) {
        paint.color = color
        val half = ui.dp(2).toFloat()
        val lineX = x.coerceIn(half, width - half)
        canvas.drawRect(lineX - half, lineTop, lineX + half, lineBottom, paint)
        val boxWidth = minOf(label.measureText(text) + ui.dp(24), width.toFloat())
        val left = (x - boxWidth / 2).coerceIn(0f, width - boxWidth)
        val r = ui.dp(12).toFloat()
        canvas.drawRoundRect(left, top, left + boxWidth, top + lane, r, r, paint)
        label.color = onColor
        canvas.drawText(text, left + boxWidth / 2, top + lane / 2 - (label.ascent() + label.descent()) / 2, label)
    }
}

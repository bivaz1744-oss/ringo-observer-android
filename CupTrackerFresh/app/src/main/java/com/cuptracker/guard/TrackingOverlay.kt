package com.cuptracker.guard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

class TrackingOverlay(context: Context, private val onSelect: (Float, Float) -> Unit) : View(context) {
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 6f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 25f; isFakeBoldText = true }
    private val panel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC101522.toInt() }
    @Volatile private var state: TrackState? = null
    @Volatile private var selected = false
    @Volatile private var message = "Нажми один раз на стаканчик с шариком"

    fun setSelected(value: TrackState) { selected = true; state = value; invalidate() }
    fun setState(value: TrackState) { state = value; invalidate() }
    fun setMessage(value: String) { message = value; invalidate() }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRoundRect(RectF(16f, 60f, width - 16f, 124f), 16f, 16f, panel)
        text.color = 0xFFFFFFFF.toInt()
        text.textSize = 22f
        canvas.drawText(message.take(64), 30f, 100f, text)
        text.textSize = 25f
        val p = state ?: return
        val color = if (p.lost || p.confidence < 0.35f) 0xFFFFB74D.toInt() else 0xFF00E5FF.toInt()
        ring.color = color
        canvas.drawCircle(p.x, p.y, 55f, ring)
        text.color = color
        val label = if (p.lost || p.confidence < 0.35f) "НЕЯСНО — ПОСЛЕДНЯЯ ПОЗИЦИЯ" else "ОТМЕЧЕННЫЙ СТАКАНЧИК"
        canvas.drawText(label, (p.x - 150f).coerceAtLeast(8f), p.y + 88f, text)
        if (p.lost || p.confidence < 0.35f) {
            text.color = 0xFFFFD7A3.toInt()
            text.textSize = 19f
            canvas.drawText("НЕ ДЕЛАЙ СТАВКУ ПО ЭТОМУ КАДРУ", 22f, height - 38f, text)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (selected) return false
        when (event.action) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                onSelect(event.x, event.y)
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
        }
        return true
    }
}

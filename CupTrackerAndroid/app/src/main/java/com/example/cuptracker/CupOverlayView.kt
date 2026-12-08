package com.example.cuptracker

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

class CupOverlayView(context: Context, private val onCupTap: (Float, Float) -> Unit) : View(context) {
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 5.5f }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 31f; isFakeBoldText = true }
    private val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC101522.toInt() }
    @Volatile private var positions: List<CupPosition> = emptyList()
    @Volatile private var message = "Нажми на стаканчик с шариком первым"
    @Volatile private var calibrating = true

    fun setCalibrationCount(count: Int) {
        message = when (count) {
            0 -> "1/3: нажми стаканчик, под которым шарик"
            1 -> "2/3: нажми второй стаканчик"
            2 -> "3/3: нажми третий стаканчик"
            else -> "Слежение запущено"
        }
        invalidate()
    }

    fun setTracking(values: List<CupPosition>) {
        positions = values
        calibrating = values.size < 3
        invalidate()
    }

    fun setMessage(value: String) {
        message = value
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (calibrating) {
            canvas.drawRoundRect(RectF(18f, 70f, width - 18f, 178f), 20f, 20f, panelPaint)
            textPaint.color = 0xFFFFFFFF.toInt()
            canvas.drawText("CUP TRACKER", 36f, 112f, textPaint)
            textPaint.textSize = 24f
            canvas.drawText(message, 36f, 151f, textPaint)
            textPaint.textSize = 31f
        } else {
            canvas.drawRoundRect(RectF(18f, 55f, width - 18f, 112f), 18f, 18f, panelPaint)
            textPaint.color = 0xFFFFFFFF.toInt()
            textPaint.textSize = 23f
            canvas.drawText(message, 34f, 91f, textPaint)
            textPaint.textSize = 31f
        }

        for (p in positions) {
            val color = when {
                p.lost -> 0xFFFFB74D.toInt()
                p.carriesBall -> 0xFF00E5FF.toInt()
                else -> 0xFFB8D7FF.toInt()
            }
            ringPaint.color = color
            fillPaint.color = color
            val radius = if (p.carriesBall) 50f else 44f
            canvas.drawCircle(p.x, p.y, radius, ringPaint)
            canvas.drawCircle(p.x, p.y, 5f, fillPaint)
            textPaint.color = color
            textPaint.textSize = 24f
            val label = when {
                p.lost && p.carriesBall -> "ШАРИК? НЕЯСНО"
                p.lost -> "НЕЯСНО"
                p.carriesBall -> "ШАРИК"
                else -> p.index.toString()
            }
            canvas.drawText(label, p.x - radius, p.y + radius + 30f, textPaint)
            textPaint.textSize = 31f
        }
        if (!calibrating && positions.any { it.lost }) {
            textPaint.color = 0xFFFFD7A3.toInt()
            textPaint.textSize = 21f
            canvas.drawText("ТРЕКЕР НЕ УВЕРЕН — НЕ ДЕЛАЙ СТАВКУ", 22f, height - 45f, textPaint)
            textPaint.textSize = 31f
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!calibrating) return false
        if (event.action == MotionEvent.ACTION_UP) {
            onCupTap(event.x, event.y)
            return true
        }
        return true
    }
}

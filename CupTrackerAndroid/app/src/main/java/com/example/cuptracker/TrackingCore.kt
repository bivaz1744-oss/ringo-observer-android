package com.example.cuptracker

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Half-resolution grayscale frame used by the lightweight template tracker. */
class GrayFrame private constructor(val width: Int, val height: Int, val pixels: ByteArray) {
    companion object {
        fun from(bitmap: Bitmap): GrayFrame {
            val outW = max(1, bitmap.width / 2)
            val outH = max(1, bitmap.height / 2)
            val source = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(source, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val out = ByteArray(outW * outH)
            for (y in 0 until outH) {
                val srcRow = (y * 2) * bitmap.width
                val dstRow = y * outW
                for (x in 0 until outW) {
                    val c = source[srcRow + x * 2]
                    val r = (c shr 16) and 255
                    val g = (c shr 8) and 255
                    val b = c and 255
                    out[dstRow + x] = ((r * 3 + g * 6 + b) / 10).toByte()
                }
            }
            return GrayFrame(outW, outH, out)
        }
    }
}

data class CupPosition(val x: Float, val y: Float, val index: Int, val carriesBall: Boolean, val confidence: Float, val lost: Boolean)

class CupTracker private constructor(
    var x: Int,
    var y: Int,
    private val templateWidth: Int,
    private val templateHeight: Int,
    private val template: ByteArray,
    val index: Int
) {
    val carriesBall: Boolean get() = index == 1
    var confidence: Float = 1f
        private set
    var lost: Boolean = false
        private set

    companion object {
        private const val TW = 24
        private const val TH = 34

        fun create(frame: GrayFrame, screenX: Float, screenY: Float, index: Int): CupTracker? {
            val cx = (screenX / 2f).toInt()
            val cy = (screenY / 2f).toInt()
            if (cx - TW / 2 < 0 || cy - TH / 2 < 0 || cx + TW / 2 >= frame.width || cy + TH / 2 >= frame.height) return null
            val patch = crop(frame, cx, cy, TW, TH) ?: return null
            return CupTracker(cx, cy, TW, TH, patch, index)
        }

        private fun crop(frame: GrayFrame, cx: Int, cy: Int, w: Int, h: Int): ByteArray? {
            val left = cx - w / 2
            val top = cy - h / 2
            if (left < 0 || top < 0 || left + w >= frame.width || top + h >= frame.height) return null
            val result = ByteArray(w * h)
            for (row in 0 until h) {
                System.arraycopy(frame.pixels, (top + row) * frame.width + left, result, row * w, w)
            }
            return result
        }
    }

    @Synchronized
    fun update(frame: GrayFrame) {
        val searchRadius = if (lost) 120 else 68
        var bestScore = Float.MAX_VALUE
        var bestX = x
        var bestY = y
        val minX = max(templateWidth / 2 + 1, x - searchRadius)
        val maxX = min(frame.width - templateWidth / 2 - 2, x + searchRadius)
        val minY = max(templateHeight / 2 + 1, y - searchRadius)
        val maxY = min(frame.height - templateHeight / 2 - 2, y + searchRadius)
        var candidateY = minY
        while (candidateY <= maxY) {
            var candidateX = minX
            while (candidateX <= maxX) {
                var error = 0
                var count = 0
                var ty = 4
                while (ty < templateHeight - 4) {
                    var tx = 4
                    while (tx < templateWidth - 4) {
                        val a = template[ty * templateWidth + tx].toInt() and 255
                        val b = frame.pixels[(candidateY + ty - templateHeight / 2) * frame.width + candidateX + tx - templateWidth / 2].toInt() and 255
                        error += abs(a - b)
                        count++
                        tx += 3
                    }
                    ty += 3
                }
                val score = error.toFloat() / max(1, count)
                if (score < bestScore) {
                    bestScore = score
                    bestX = candidateX
                    bestY = candidateY
                }
                candidateX += 2
            }
            candidateY += 2
        }

        confidence = (1f - bestScore / 90f).coerceIn(0f, 1f)
        val threshold = if (lost) 49f else 43f
        if (bestScore <= threshold) {
            x = bestX
            y = bestY
            lost = false
            // Gentle template adaptation helps with small lighting changes while avoiding fast drift.
            if (bestScore < 24f) {
                val current = crop(frame, x, y, templateWidth, templateHeight)
                if (current != null) {
                    for (i in template.indices) {
                        template[i] = ((template[i].toInt() and 255) * 0.88f + (current[i].toInt() and 255) * 0.12f).toInt().toByte()
                    }
                }
            }
        } else {
            lost = true
        }
    }

    fun toPosition(): CupPosition = CupPosition(x * 2f, y * 2f, index, carriesBall, confidence, lost)
}

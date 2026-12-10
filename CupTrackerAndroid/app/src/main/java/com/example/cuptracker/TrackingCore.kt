package com.example.cuptracker

import android.media.Image
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Half-resolution luminance frame, read directly from ImageReader to reduce memory pressure. */
class GrayFrame private constructor(val width: Int, val height: Int, val pixels: ByteArray) {
    companion object {
        fun from(image: Image): GrayFrame {
            require(image.planes.isNotEmpty()) { "Кадр не содержит цветовой плоскости" }
            val plane = image.planes[0]
            val buffer = plane.buffer.duplicate()
            val base = buffer.position()
            val limit = buffer.limit()
            val outW = max(1, image.width / 2)
            val outH = max(1, image.height / 2)
            val out = ByteArray(outW * outH)
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride

            require(rowStride > 0 && pixelStride >= 3) { "Неподдерживаемый формат кадра" }

            for (y in 0 until outH) {
                val sourceY = min(image.height - 1, y * 2)
                val dstRow = y * outW
                for (x in 0 until outW) {
                    val sourceX = min(image.width - 1, x * 2)
                    val offset = base + sourceY * rowStride + sourceX * pixelStride
                    if (offset >= base && offset + 2 < limit) {
                        val r = buffer.get(offset).toInt() and 255
                        val g = buffer.get(offset + 1).toInt() and 255
                        val b = buffer.get(offset + 2).toInt() and 255
                        out[dstRow + x] = ((r * 3 + g * 6 + b) / 10).toByte()
                    }
                }
            }
            return GrayFrame(outW, outH, out)
        }
    }
}

data class CupPosition(
    val x: Float,
    val y: Float,
    val index: Int,
    val carriesBall: Boolean,
    val confidence: Float,
    val lost: Boolean
)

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

    private var previousX = x
    private var previousY = y
    private var velocityX = 0f
    private var velocityY = 0f
    private var lostFrames = 0

    companion object {
        private const val TW = 32
        private const val TH = 44

        fun create(frame: GrayFrame, screenX: Float, screenY: Float, index: Int): CupTracker? {
            val cx = (screenX / 2f).toInt()
            val cy = (screenY / 2f).toInt()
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

    private data class Match(val x: Int, val y: Int, val score: Float)

    @Synchronized
    fun update(frame: GrayFrame) {
        // Expand the recovery search after a missed match while keeping normal frames fast.
        val predictedX = (x + velocityX).toInt()
        val predictedY = (y + velocityY).toInt()
        val radius = when {
            lostFrames >= 3 -> 240
            lostFrames > 0 -> 170
            else -> 104
        }
        val scanStep = when {
            lostFrames >= 3 -> 6
            lostFrames > 0 -> 5
            else -> 4
        }

        var best = Match(predictedX, predictedY, Float.MAX_VALUE)
        var second = Match(predictedX, predictedY, Float.MAX_VALUE)

        fun consider(cx: Int, cy: Int) {
            if (cx < templateWidth / 2 + 1 || cy < templateHeight / 2 + 1 ||
                cx >= frame.width - templateWidth / 2 - 1 || cy >= frame.height - templateHeight / 2 - 1) return

            var error = 0
            var count = 0
            var ty = 3
            while (ty < templateHeight - 3) {
                var tx = 3
                while (tx < templateWidth - 3) {
                    val a = template[ty * templateWidth + tx].toInt() and 255
                    val b = frame.pixels[(cy + ty - templateHeight / 2) * frame.width + cx + tx - templateWidth / 2].toInt() and 255
                    error += abs(a - b)
                    count++
                    tx += 3
                }
                ty += 3
            }

            val score = error.toFloat() / max(1, count)
            if (score < best.score) {
                if (abs(cx - best.x) > 9 || abs(cy - best.y) > 9) second = best
                best = Match(cx, cy, score)
            } else if ((abs(cx - best.x) > 9 || abs(cy - best.y) > 9) && score < second.score) {
                second = Match(cx, cy, score)
            }
        }

        val left = max(templateWidth / 2 + 1, predictedX - radius)
        val right = min(frame.width - templateWidth / 2 - 2, predictedX + radius)
        val top = max(templateHeight / 2 + 1, predictedY - radius)
        val bottom = min(frame.height - templateHeight / 2 - 2, predictedY + radius)

        var cy = top
        while (cy <= bottom) {
            var cx = left
            while (cx <= right) {
                consider(cx, cy)
                cx += scanStep
            }
            cy += scanStep
        }

        val refineLeft = max(left, best.x - 5)
        val refineRight = min(right, best.x + 5)
        val refineTop = max(top, best.y - 5)
        val refineBottom = min(bottom, best.y + 5)
        cy = refineTop
        while (cy <= refineBottom) {
            var cx = refineLeft
            while (cx <= refineRight) {
                consider(cx, cy)
                cx++
            }
            cy++
        }

        val ambiguous = second.score < Float.MAX_VALUE && (second.score - best.score) < 2.2f
        val acceptable = best.score <= 42f && !ambiguous
        confidence = (1f - best.score / 75f).coerceIn(0f, 1f)
        if (ambiguous) confidence = min(confidence, 0.25f)

        if (acceptable) {
            val oldX = x
            val oldY = y
            previousX = oldX
            previousY = oldY
            x = best.x
            y = best.y
            velocityX = (x - previousX).toFloat().coerceIn(-42f, 42f) * 0.65f
            velocityY = (y - previousY).toFloat().coerceIn(-42f, 42f) * 0.65f
            lost = false
            lostFrames = 0

            // Adapt only after a strong, unambiguous match; never learn from uncertain frames.
            if (best.score < 18f) {
                val current = crop(frame, x, y, templateWidth, templateHeight)
                if (current != null) {
                    for (i in template.indices) {
                        val old = template[i].toInt() and 255
                        val fresh = current[i].toInt() and 255
                        template[i] = (old * 0.94f + fresh * 0.06f).toInt().toByte()
                    }
                }
            }
        } else {
            lost = true
            lostFrames++
            // Keep the last confirmed position instead of jumping to an uncertain candidate.
            velocityX *= 0.5f
            velocityY *= 0.5f
        }
    }

    fun toPosition(): CupPosition = CupPosition(x * 2f, y * 2f, index, carriesBall, confidence, lost)
}

package com.cuptracker.guard

import android.media.Image
import kotlin.math.max
import kotlin.math.min

class GrayFrame private constructor(val width: Int, val height: Int, val pixels: ByteArray) {
    companion object {
        fun from(image: Image): GrayFrame {
            val plane = image.planes.firstOrNull() ?: error("Нет плоскости изображения")
            val buffer = plane.buffer.duplicate()
            val base = buffer.position()
            val limit = buffer.limit()
            val w = max(1, image.width / 2)
            val h = max(1, image.height / 2)
            val out = ByteArray(w * h)
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            require(pixelStride >= 3) { "Неподдерживаемый формат кадра" }
            for (y in 0 until h) {
                val sy = min(image.height - 1, y * 2)
                for (x in 0 until w) {
                    val sx = min(image.width - 1, x * 2)
                    val off = base + sy * rowStride + sx * pixelStride
                    if (off >= base && off + 2 < limit) {
                        val r = buffer.get(off).toInt() and 255
                        val g = buffer.get(off + 1).toInt() and 255
                        val b = buffer.get(off + 2).toInt() and 255
                        out[y * w + x] = ((r * 3 + g * 6 + b) / 10).toByte()
                    }
                }
            }
            return GrayFrame(w, h, out)
        }
    }
}

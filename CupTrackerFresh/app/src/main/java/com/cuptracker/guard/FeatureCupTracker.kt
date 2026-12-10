package com.cuptracker.guard

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class TrackState(val x: Float, val y: Float, val confidence: Float, val lost: Boolean)

class FeatureCupTracker private constructor(
    private var centerX: Float,
    private var centerY: Float,
    private val features: MutableList<Feature>
) {
    private data class Feature(var x: Int, var y: Int, var patch: ByteArray)
    private data class Match(val x: Int, val y: Int, val score: Float)

    private var velocityX = 0f
    private var velocityY = 0f
    private var lostFrames = 0
    private var confidence = 1f
    private var lost = false

    companion object {
        private const val PATCH = 9
        private const val HALF = PATCH / 2

        fun create(frame: GrayFrame, screenX: Float, screenY: Float): FeatureCupTracker? {
            val cx = (screenX / 2f).toInt()
            val cy = (screenY / 2f).toInt()
            if (cx < 65 || cy < 75 || cx >= frame.width - 65 || cy >= frame.height - 75) return null

            // Select distinctive corner/edge points around the single tapped cup.
            val candidates = ArrayList<Pair<Float, Pair<Int, Int>>>()
            for (y in cy - 58..cy + 58 step 2) {
                for (x in cx - 43..cx + 43 step 2) {
                    if (x < HALF + 2 || y < HALF + 2 || x >= frame.width - HALF - 2 || y >= frame.height - HALF - 2) continue
                    val gx = abs(value(frame, x + 2, y) - value(frame, x - 2, y))
                    val gy = abs(value(frame, x, y + 2) - value(frame, x, y - 2))
                    val d1 = abs(value(frame, x + 2, y + 2) - value(frame, x - 2, y - 2))
                    val d2 = abs(value(frame, x + 2, y - 2) - value(frame, x - 2, y + 2))
                    val score = (gx + gy + d1 + d2).toFloat()
                    if (score > 32f) candidates.add(score to (x to y))
                }
            }
            candidates.sortByDescending { it.first }
            val selected = ArrayList<Feature>()
            for (candidate in candidates) {
                val x = candidate.second.first
                val y = candidate.second.second
                if (selected.none { abs(it.x - x) < 9 && abs(it.y - y) < 9 }) {
                    selected.add(Feature(x, y, extract(frame, x, y)))
                    if (selected.size >= 18) break
                }
            }
            if (selected.size < 5) return null
            return FeatureCupTracker(cx.toFloat(), cy.toFloat(), selected)
        }

        private fun value(f: GrayFrame, x: Int, y: Int) = f.pixels[y * f.width + x].toInt() and 255
        private fun extract(f: GrayFrame, x: Int, y: Int): ByteArray {
            val p = ByteArray(PATCH * PATCH)
            var i = 0
            for (dy in -HALF..HALF) for (dx in -HALF..HALF) p[i++] = f.pixels[(y + dy) * f.width + x + dx]
            return p
        }
    }

    @Synchronized
    fun update(frame: GrayFrame): TrackState {
        val predictedX = (centerX + velocityX).toInt()
        val predictedY = (centerY + velocityY).toInt()
        val radius = (22 + lostFrames * 12).coerceAtMost(90)
        val matches = ArrayList<Triple<Feature, Match, Pair<Int, Int>>>()

        for (feature in features) {
            val baseX = feature.x + velocityX.toInt()
            val baseY = feature.y + velocityY.toInt()
            var best = Match(baseX, baseY, Float.MAX_VALUE)
            var second = Float.MAX_VALUE
            var y = max(HALF + 1, baseY - radius)
            val maxY = min(frame.height - HALF - 2, baseY + radius)
            while (y <= maxY) {
                var x = max(HALF + 1, baseX - radius)
                val maxX = min(frame.width - HALF - 2, baseX + radius)
                while (x <= maxX) {
                    var error = 0
                    var count = 0
                    var py = -HALF
                    while (py <= HALF) {
                        var px = -HALF
                        while (px <= HALF) {
                            val a = feature.patch[(py + HALF) * PATCH + px + HALF].toInt() and 255
                            val b = frame.pixels[(y + py) * frame.width + x + px].toInt() and 255
                            error += abs(a - b)
                            count++
                            px += 2
                        }
                        py += 2
                    }
                    val score = error.toFloat() / count
                    if (score < best.score) {
                        second = best.score
                        best = Match(x, y, score)
                    } else if (score < second && (abs(x - best.x) > 3 || abs(y - best.y) > 3)) {
                        second = score
                    }
                    x += 2
                }
                y += 2
            }
            val margin = second - best.score
            if (best.score < 25f && (second == Float.MAX_VALUE || margin > 1.0f)) {
                matches.add(Triple(feature, best, (best.x - feature.x) to (best.y - feature.y)))
            }
        }

        if (matches.size >= 4) {
            val dxs = matches.map { it.third.first }.sorted()
            val dys = matches.map { it.third.second }.sorted()
            val mdx = dxs[dxs.size / 2]
            val mdy = dys[dys.size / 2]
            val inliers = matches.filter {
                abs(it.third.first - mdx) <= 7 && abs(it.third.second - mdy) <= 7
            }
            if (inliers.size >= 4) {
                val dx = inliers.map { it.third.first }.sorted()[inliers.size / 2]
                val dy = inliers.map { it.third.second }.sorted()[inliers.size / 2]
                centerX += dx
                centerY += dy
                velocityX = (velocityX * 0.35f + dx * 0.65f).coerceIn(-55f, 55f)
                velocityY = (velocityY * 0.35f + dy * 0.65f).coerceIn(-55f, 55f)
                for (item in inliers) {
                    item.first.x = item.second.x
                    item.first.y = item.second.y
                    if (item.second.score < 12f) {
                        val fresh = extract(frame, item.second.x, item.second.y)
                        for (i in item.first.patch.indices) {
                            val old = item.first.patch[i].toInt() and 255
                            val now = fresh[i].toInt() and 255
                            item.first.patch[i] = (old * 0.97f + now * 0.03f).toInt().toByte()
                        }
                    }
                }
                confidence = ((inliers.size.toFloat() / features.size) * (1f - inliers.map { it.second.score }.average().toFloat() / 45f)).coerceIn(0f, 1f)
                lost = false
                lostFrames = 0
            } else markLost()
        } else markLost()

        return TrackState(centerX * 2f, centerY * 2f, confidence, lost)
    }

    private fun markLost() {
        lost = true
        lostFrames++
        velocityX *= 0.55f
        velocityY *= 0.55f
        confidence = 0f
    }

    fun current() = TrackState(centerX * 2f, centerY * 2f, confidence, lost)
}

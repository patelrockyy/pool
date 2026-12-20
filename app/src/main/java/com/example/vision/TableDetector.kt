package com.example.vision

import com.example.physics.TableScreenBounds
import kotlin.math.max
import kotlin.math.min

/**
 * HSV felt segmentation + 50% peak projection table detector.
 * Automatically applies the empirically verified outer-rubber -> inner-cushion-nose inset.
 */
class TableDetector {

    private var cachedBounds: TableScreenBounds? = null

    fun clearCache() {
        cachedBounds = null
    }

    fun detectTable(frame: PixelFrame, forceRescan: Boolean = false): TableScreenBounds? {
        val cached = cachedBounds
        if (!forceRescan && cached != null &&
            cached.frameWidthPx == frame.width &&
            cached.frameHeightPx == frame.height &&
            cached.confidence >= 0.45f
        ) {
            return cached
        }

        val w = frame.width
        val h = frame.height
        if (w < 60 || h < 60) return null

        val stride = max(2, min(w, h) / 140)
        val rowCount = IntArray(h)
        val colCount = IntArray(w)
        val hsv = FloatArray(3)
        var feltSamples = 0
        var totalSamples = 0

        var y = 0
        while (y < h) {
            val rowOffset = y * w
            var x = 0
            while (x < w) {
                totalSamples++
                if (ColorMath.isPoolFeltColor(frame.pixels[rowOffset + x], hsv)) {
                    rowCount[y]++
                    colCount[x]++
                    feltSamples++
                }
                x += stride
            }
            y += stride
        }

        if (feltSamples < 12 || totalSamples == 0) return null
        val feltFraction = feltSamples.toFloat() / totalSamples.toFloat()
        if (feltFraction < 0.08f) return null

        val maxRow = rowCount.maxOrNull() ?: 0
        val maxCol = colCount.maxOrNull() ?: 0
        if (maxRow < 4 || maxCol < 4) return null

        val rowThresh = maxRow * 0.50f
        val colThresh = maxCol * 0.50f

        var top = -1
        var bottom = -1
        for (ry in 0 until h) {
            if (rowCount[ry] >= rowThresh) {
                if (top < 0) top = ry
                bottom = ry
            }
        }
        var left = -1
        var right = -1
        for (cx in 0 until w) {
            if (colCount[cx] >= colThresh) {
                if (left < 0) left = cx
                right = cx
            }
        }

        if (left < 0 || right <= left || top < 0 || bottom <= top) return null
        val spanW = (right - left).toFloat()
        var spanH = (bottom - top).toFloat()
        if (spanW < w * 0.28f || spanH < h * 0.28f) return null

        // If a top banner (e.g., foul message) dipped the upper rows, recover any real felt strip above it
        if (spanH / spanW < 1.82f) {
            val expectedTop = (bottom - spanW * 2.02f).toInt().coerceAtLeast(0)
            val peekThresh = maxRow * 0.35f
            for (ry in (top - 1) downTo expectedTop) {
                if (rowCount[ry] >= peekThresh) {
                    top = ry
                }
            }
            spanH = (bottom - top).toFloat()
        }

        val verticalAspect = spanH / spanW
        val aspectScore = if (verticalAspect in 1.65f..2.30f) 1.0f else 0.65f
        val confidence = ((feltFraction * 2.4f).coerceIn(0.25f, 0.98f)) * aspectScore

        val rawOuterBounds = TableScreenBounds(
            leftPx = left.toFloat(),
            topPx = top.toFloat(),
            rightPx = right.toFloat(),
            bottomPx = bottom.toFloat(),
            frameWidthPx = w,
            frameHeightPx = h,
            confidence = confidence
        )
        // Inset from outer green cushion rubber to true inner cushion nose (verified in Batches 1 & 2)
        val innerNoseBounds = rawOuterBounds.insetOuterRubberToInnerNose()

        if (confidence >= 0.45f) {
            cachedBounds = innerNoseBounds
        }
        return innerNoseBounds
    }
}

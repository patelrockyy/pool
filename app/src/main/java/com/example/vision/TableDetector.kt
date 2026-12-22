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

        // 1-pixel edge refinement around coarse stride edges eliminates ±2-3 px frame jitter
        val rLeft = refineOuterEdgeX(frame, left, top, bottom, scanRightward = true, hsv = hsv)
        val rRight = refineOuterEdgeX(frame, right, top, bottom, scanRightward = false, hsv = hsv)
        val rTop = refineOuterEdgeY(frame, top, rLeft, rRight, scanDownward = true, hsv = hsv)
        val rBottom = refineOuterEdgeY(frame, bottom, rLeft, rRight, scanDownward = false, hsv = hsv)

        val rawOuterBounds = TableScreenBounds(
            leftPx = rLeft.toFloat(),
            topPx = rTop.toFloat(),
            rightPx = rRight.toFloat(),
            bottomPx = rBottom.toFloat(),
            frameWidthPx = w,
            frameHeightPx = h,
            confidence = confidence
        )
        // Prefer direct inner cushion bevel highlight peak when visible; otherwise use calibrated inset
        val fallbackNose = rawOuterBounds.insetOuterRubberToInnerNose()
        val innerNoseBounds = refineToBevelHighlightNose(frame, rLeft, rTop, rRight, rBottom, fallbackNose)

        if (confidence >= 0.45f) {
            cachedBounds = innerNoseBounds
        }
        return innerNoseBounds
    }

    private fun refineOuterEdgeX(
        frame: PixelFrame,
        coarseX: Int,
        top: Int,
        bottom: Int,
        scanRightward: Boolean,
        hsv: FloatArray
    ): Int {
        val w = frame.width
        val y0 = (top + (bottom - top) * 0.22f).toInt().coerceIn(0, frame.height - 1)
        val y1 = (bottom - (bottom - top) * 0.22f).toInt().coerceIn(y0 + 1, frame.height - 1)
        val yStep = max(2, (y1 - y0) / 36)
        val xStart = (coarseX - 5).coerceIn(0, w - 1)
        val xEnd = (coarseX + 5).coerceIn(0, w - 1)
        val range = if (scanRightward) xStart..xEnd else xEnd downTo xStart
        for (x in range) {
            var felt = 0
            var total = 0
            var y = y0
            while (y <= y1) {
                total++
                if (ColorMath.isPoolFeltColor(frame.pixels[y * w + x], hsv)) felt++
                y += yStep
            }
            if (total > 0 && felt.toFloat() / total >= 0.55f) return x
        }
        return coarseX
    }

    private fun refineOuterEdgeY(
        frame: PixelFrame,
        coarseY: Int,
        left: Int,
        right: Int,
        scanDownward: Boolean,
        hsv: FloatArray
    ): Int {
        val h = frame.height
        val x0 = (left + (right - left) * 0.22f).toInt().coerceIn(0, frame.width - 1)
        val x1 = (right - (right - left) * 0.22f).toInt().coerceIn(x0 + 1, frame.width - 1)
        val xStep = max(2, (x1 - x0) / 32)
        val yStart = (coarseY - 5).coerceIn(0, h - 1)
        val yEnd = (coarseY + 5).coerceIn(0, h - 1)
        val range = if (scanDownward) yStart..yEnd else yEnd downTo yStart
        for (y in range) {
            var felt = 0
            var total = 0
            var x = x0
            while (x <= x1) {
                total++
                if (ColorMath.isPoolFeltColor(frame.pixels[y * frame.width + x], hsv)) felt++
                x += xStep
            }
            if (total > 0 && felt.toFloat() / total >= 0.55f) return y
        }
        return coarseY
    }

    /**
     * Snaps to Plato Pool's bright inner cushion-nose bevel highlight strip (peak green G minus adjacent shadow)
     * inside a tight window inward of the outer felt edge. Falls back cleanly on flat synthetic frames.
     */
    private fun refineToBevelHighlightNose(
        frame: PixelFrame,
        outerL: Int,
        outerT: Int,
        outerR: Int,
        outerB: Int,
        fallback: TableScreenBounds
    ): TableScreenBounds {
        val w = frame.width
        val h = frame.height
        val spanW = max(1, outerR - outerL)
        val spanH = max(1, outerB - outerT)
        val maxSearchX = max(4, (spanW * 0.042f).toInt())
        val maxSearchY = max(4, (spanH * 0.024f).toInt())

        fun avgGreenAtCol(x: Int): Float {
            if (x !in 0 until w) return 0f
            val y0 = (outerT + spanH * 0.18f).toInt().coerceIn(0, h - 1)
            val y1 = (outerT + spanH * 0.40f).toInt().coerceIn(y0 + 1, h - 1)
            var cleanSum = 0f; var cleanN = 0
            var rawSum = 0f; var rawN = 0
            var y = y0
            while (y <= y1) {
                val px = frame.pixels[y * w + x]
                val g = ColorMath.green(px).toFloat()
                rawSum += g; rawN++
                // Exclude our own cyan-green #26C48E overlay border stroke (B - R >> 0)
                if (ColorMath.blue(px) - ColorMath.red(px) <= 12) {
                    cleanSum += g; cleanN++
                }
                y += 2
            }
            return when {
                cleanN >= max(2, rawN / 3) -> cleanSum / cleanN
                rawN > 0 -> rawSum / rawN
                else -> 0f
            }
        }

        fun avgGreenAtRow(y: Int): Float {
            if (y !in 0 until h) return 0f
            val x0 = (outerL + spanW * 0.25f).toInt().coerceIn(0, w - 1)
            val x1 = (outerL + spanW * 0.75f).toInt().coerceIn(x0 + 1, w - 1)
            var cleanSum = 0f; var cleanN = 0
            var rawSum = 0f; var rawN = 0
            var x = x0
            while (x <= x1) {
                val px = frame.pixels[y * w + x]
                val g = ColorMath.green(px).toFloat()
                rawSum += g; rawN++
                if (ColorMath.blue(px) - ColorMath.red(px) <= 12) {
                    cleanSum += g; cleanN++
                }
                x += 2
            }
            return when {
                cleanN >= max(2, rawN / 3) -> cleanSum / cleanN
                rawN > 0 -> rawSum / rawN
                else -> 0f
            }
        }

        fun findInnerShadowEdge(
            candidates: IntRange,
            sample: (Int) -> Float,
            inwardStep: Int,
            maxValid: Int,
            fallbackVal: Float
        ): Float {
            // 1. Locate bright outer bevel highlight ridge (G > 115 with crisp drop into inner shadow)
            var ridgePos = -1
            var bestContrast = 0f
            val shadowDist = max(2, (spanW * 0.009f).toInt())
            for (c in candidates) {
                val g = sample(c)
                val gShadow = sample((c + inwardStep * shadowDist).coerceIn(0, maxValid))
                val contrast = g - gShadow
                if (g > 115f && contrast > bestContrast) {
                    bestContrast = contrast
                    ridgePos = c
                }
            }
            if (ridgePos < 0 || bestContrast < 18f) return fallbackVal

            // 2. Step INWARD from the bevel ridge to the dark inner shadow trough to measure contrast range,
            //    then compute the exact symmetric 50% bevel-drop crossing (immune to green overlay strokes
            //    and top-left overhead lighting asymmetry between L/T and R/B).
            val maxInward = max(3, (spanW * 0.015f).toInt())
            val ridgeG = sample(ridgePos)
            var minPos = ridgePos
            var minG = ridgeG
            val profile = ArrayList<Pair<Int, Float>>(maxInward + 1)
            profile.add(ridgePos to ridgeG)
            for (k in 1..maxInward) {
                val p = (ridgePos + inwardStep * k).coerceIn(0, maxValid)
                val g = sample(p)
                profile.add(p to g)
                if (g < minG) {
                    minG = g
                    minPos = p
                } else if (g > minG + 10f && k >= 2) {
                    break // climbed back up onto flat green felt
                }
            }
            if (ridgeG - minG < 18f) return fallbackVal
            val halfG = (ridgeG + minG) * 0.5f
            var edgePos = minPos.toFloat()
            for (i in 0 until profile.lastIndex) {
                val (p0, g0) = profile[i]
                val (p1, g1) = profile[i + 1]
                if (g0 >= halfG && g1 <= halfG && g0 > g1) {
                    val frac = (g0 - halfG) / (g0 - g1)
                    edgePos = p0 + (p1 - p0) * frac
                    break
                }
            }
            // Calibrated video offset (273d5778.mp4): inner cushion nose sits 0.0028 * spanW inward of 50% bevel drop.
            // Add +0.5f pixel-center offset so downsampled coordinates map to true full-res centers instead of -1 px left/up.
            val inwardOffsetPx = spanW * 0.0028f
            return (edgePos + 0.5f + inwardStep * inwardOffsetPx).coerceIn(0f, maxValid.toFloat())
        }

        val noseL = findInnerShadowEdge(outerL..(outerL + maxSearchX).coerceAtMost(w - 1), ::avgGreenAtCol, +1, w - 1, fallback.leftPx)
        val noseR = findInnerShadowEdge((outerR - maxSearchX).coerceAtLeast(0)..outerR, ::avgGreenAtCol, -1, w - 1, fallback.rightPx)
        val noseT = findInnerShadowEdge(outerT..(outerT + maxSearchY).coerceAtMost(h - 1), ::avgGreenAtRow, +1, h - 1, fallback.topPx)
        val noseB = findInnerShadowEdge((outerB - maxSearchY).coerceAtLeast(0)..outerB, ::avgGreenAtRow, -1, h - 1, fallback.bottomPx)

        // Sanity check aspect ratio before accepting bevel refinement
        val rW = noseR - noseL
        val rH = noseB - noseT
        return if (rW > spanW * 0.85f && rH > spanH * 0.85f && (rH / rW) in 1.75f..2.18f) {
            fallback.copy(leftPx = noseL, topPx = noseT, rightPx = noseR, bottomPx = noseB)
        } else {
            fallback
        }
    }
}

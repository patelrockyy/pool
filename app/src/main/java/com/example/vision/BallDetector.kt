package com.example.vision

import com.example.physics.BallGroup
import com.example.physics.DetectedBall
import com.example.physics.GameMode
import com.example.physics.PocketId
import com.example.physics.TableGeometry
import com.example.physics.TableScreenBounds
import kotlin.math.max
import kotlin.math.min

/**
 * Connected-component ball detector running 100% locally inside inner-nose table bounds.
 * Includes pocket-cutout shadow rejection and 8-Ball / 9-Ball identity classification.
 */
class BallDetector {

    private data class RawBlob(
        val centerX: Float,
        val centerY: Float,
        val areaPx: Float,
        val whiteRatio: Float,
        val darkRatio: Float,
        val avgVal: Float,
        val dominantColorArgb: Int,
        val dominantHue: Float,
        val dominantSat: Float
    )

    fun detectBalls(
        frame: PixelFrame,
        bounds: TableScreenBounds,
        gameMode: GameMode
    ): List<DetectedBall> {
        val expectedRadiusPx = bounds.ballRadiusPx().coerceAtLeast(3f)
        val step = max(1, (expectedRadiusPx / 3.4f).toInt())

        val startX = bounds.leftPx.toInt().coerceIn(0, frame.width - 1)
        val endX = bounds.rightPx.toInt().coerceIn(startX + 1, frame.width - 1)
        val startY = bounds.topPx.toInt().coerceIn(0, frame.height - 1)
        val endY = bounds.bottomPx.toInt().coerceIn(startY + 1, frame.height - 1)

        val gridW = max(1, ((endX - startX) / step) + 1)
        val gridH = max(1, ((endY - startY) / step) + 1)
        val isFg = BooleanArray(gridW * gridH)
        val visited = BooleanArray(gridW * gridH)
        val hsv = FloatArray(3)

        for (gy in 0 until gridH) {
            val py = (startY + gy * step).coerceAtMost(endY)
            val rowOffset = py * frame.width
            val gRow = gy * gridW
            for (gx in 0 until gridW) {
                val px = (startX + gx * step).coerceAtMost(endX)
                val argb = frame.pixels[rowOffset + px]
                isFg[gRow + gx] = !ColorMath.isPoolFeltColor(argb, hsv)
            }
        }

        val minArea = 0.85f * expectedRadiusPx * expectedRadiusPx
        val maxArea = 9.5f * expectedRadiusPx * expectedRadiusPx
        val queue = IntArray(gridW * gridH)
        val rawBlobs = mutableListOf<RawBlob>()

        for (gy in 0 until gridH) {
            for (gx in 0 until gridW) {
                val seed = gy * gridW + gx
                if (!isFg[seed] || visited[seed]) continue

                var head = 0
                var tail = 0
                queue[tail++] = seed
                visited[seed] = true

                var minGx = gx
                var maxGx = gx
                var minGy = gy
                var maxGy = gy
                var sumX = 0f
                var sumY = 0f
                var whiteCount = 0
                var darkCount = 0
                var valSum = 0f
                var chromCount = 0
                var rSum = 0
                var gSum = 0
                var bSum = 0
                var count = 0

                while (head < tail) {
                    val idx = queue[head++]
                    val cy = idx / gridW
                    val cx = idx - cy * gridW
                    val px = (startX + cx * step).coerceAtMost(endX)
                    val py = (startY + cy * step).coerceAtMost(endY)

                    count++
                    sumX += px
                    sumY += py
                    if (cx < minGx) minGx = cx
                    if (cx > maxGx) maxGx = cx
                    if (cy < minGy) minGy = cy
                    if (cy > maxGy) maxGy = cy

                    val argb = frame.pixels[py * frame.width + px]
                    ColorMath.toHsv(argb, hsv)
                    valSum += hsv[2]
                    if (ColorMath.isWhitePixel(hsv)) whiteCount++
                    if (ColorMath.isDarkPixel(hsv)) darkCount++
                    if (ColorMath.isChromaticPixel(hsv)) {
                        chromCount++
                        rSum += ColorMath.red(argb)
                        gSum += ColorMath.green(argb)
                        bSum += ColorMath.blue(argb)
                    }

                    if (cx > 0 && isFg[idx - 1] && !visited[idx - 1]) {
                        visited[idx - 1] = true; queue[tail++] = idx - 1
                    }
                    if (cx + 1 < gridW && isFg[idx + 1] && !visited[idx + 1]) {
                        visited[idx + 1] = true; queue[tail++] = idx + 1
                    }
                    if (cy > 0 && isFg[idx - gridW] && !visited[idx - gridW]) {
                        visited[idx - gridW] = true; queue[tail++] = idx - gridW
                    }
                    if (cy + 1 < gridH && isFg[idx + gridW] && !visited[idx + gridW]) {
                        visited[idx + gridW] = true; queue[tail++] = idx + gridW
                    }
                }

                if (count < 4) continue
                val boxW = max(1, maxGx - minGx + 1)
                val boxH = max(1, maxGy - minGy + 1)
                val areaPx = (count * step * step).toFloat()
                if (areaPx !in minArea..maxArea) continue

                val aspect = boxW.toFloat() / boxH.toFloat()
                if (aspect !in 0.52f..1.80f) continue

                val fillRatio = count.toFloat() / (boxW * boxH).toFloat()
                if (fillRatio < 0.36f) continue

                val centerX = sumX / count
                val centerY = sumY / count
                val tablePos = bounds.screenToTable(centerX, centerY)
                val whiteRatio = whiteCount.toFloat() / count
                val darkRatio = darkCount.toFloat() / count
                val avgVal = valSum / count

                // Reject dark pocket cutouts near any of the 6 pocket centers
                val nearPocket = PocketId.ALL.any {
                    tablePos.distanceTo(it.center) < TableGeometry.BALL_RADIUS * 1.65f
                }
                if (nearPocket && darkRatio > 0.45f) continue

                val domArgb = if (chromCount > 0) {
                    ColorMath.packArgb(255, rSum / chromCount, gSum / chromCount, bSum / chromCount)
                } else {
                    val gray = (avgVal * 255f).toInt().coerceIn(0, 255)
                    ColorMath.packArgb(255, gray, gray, gray)
                }
                ColorMath.toHsv(domArgb, hsv)

                rawBlobs.add(
                    RawBlob(
                        centerX = centerX,
                        centerY = centerY,
                        areaPx = areaPx,
                        whiteRatio = whiteRatio,
                        darkRatio = darkRatio,
                        avgVal = avgVal,
                        dominantColorArgb = domArgb,
                        dominantHue = hsv[0],
                        dominantSat = hsv[1]
                    )
                )
            }
        }

        if (rawBlobs.isEmpty()) return emptyList()

        // Identify cue ball (id = 0): highest cueScore among whiteRatio >= 0.42
        val cueIdx = rawBlobs.indices
            .filter { rawBlobs[it].whiteRatio >= 0.42f }
            .maxByOrNull { rawBlobs[it].whiteRatio - rawBlobs[it].darkRatio * 0.5f }

        val result = mutableListOf<DetectedBall>()
        val usedIds = mutableSetOf<Int>()

        if (cueIdx != null) {
            val cb = rawBlobs[cueIdx]
            result.add(
                DetectedBall(
                    id = 0,
                    position = bounds.screenToTable(cb.centerX, cb.centerY),
                    group = BallGroup.CUE,
                    colorArgb = 0xFFF8FAFC.toInt(),
                    whiteRatio = cb.whiteRatio,
                    darkRatio = cb.darkRatio
                )
            )
            usedIds.add(0)
        }

        rawBlobs.forEachIndexed { idx, blob ->
            if (idx == cueIdx) return@forEachIndexed
            val pos = bounds.screenToTable(blob.centerX, blob.centerY)
            val isDarkEight = blob.darkRatio > 0.52f || (blob.avgVal < 0.28f && blob.dominantSat < 0.35f)
            val isStripe = !isDarkEight && blob.whiteRatio in 0.19f..0.60f

            val (id, group) = when (gameMode) {
                GameMode.EIGHT_BALL -> {
                    when {
                        isDarkEight && 8 !in usedIds -> 8 to BallGroup.EIGHT
                        isStripe -> {
                            val next = (9..15).firstOrNull { it !in usedIds } ?: (1..15).firstOrNull { it !in usedIds } ?: 15
                            next to BallGroup.STRIPE
                        }
                        else -> {
                            val next = (1..7).firstOrNull { it !in usedIds } ?: (9..15).firstOrNull { it !in usedIds } ?: 1
                            next to BallGroup.SOLID
                        }
                    }
                }
                GameMode.NINE_BALL -> {
                    val guessed = guessNineBallId(blob, isStripe)
                    val finalId = if (guessed !in usedIds) {
                        guessed
                    } else {
                        (9 downTo 1).firstOrNull { it !in usedIds } ?: guessed
                    }
                    finalId to (if (finalId == 9) BallGroup.STRIPE else BallGroup.SOLID)
                }
            }
            usedIds.add(id)
            result.add(
                DetectedBall(
                    id = id,
                    position = pos,
                    group = group,
                    colorArgb = if (group == BallGroup.EIGHT) 0xFF18181B.toInt() else blob.dominantColorArgb,
                    whiteRatio = blob.whiteRatio,
                    darkRatio = blob.darkRatio
                )
            )
        }

        return result.sortedBy { it.id }
    }

    private fun guessNineBallId(blob: RawBlob, isStripe: Boolean): Int {
        if (blob.dominantSat < 0.25f) return 9
        val h = blob.dominantHue
        return when {
            h in 38f..72f -> if (isStripe) 9 else 1
            h in 18f..38f -> 5 // Orange
            h in 72f..170f -> 6 // Green
            h in 170f..255f -> 2 // Blue
            h in 255f..315f -> 4 // Purple
            h >= 315f || h < 18f -> 3 // Red
            else -> 7
        }
    }
}

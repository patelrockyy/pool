package com.example.vision

import com.example.physics.BallGroup
import com.example.physics.DetectedBall
import com.example.physics.GameMode
import com.example.physics.PocketId
import com.example.physics.TableGeometry
import com.example.physics.TableScreenBounds
import kotlin.math.max

/**
 * Connected-component ball detector running 100% locally inside inner-nose table bounds.
 * Applies a 3x3 thick-core filter to sever thin aiming lines & cue shafts from ball discs,
 * samples color ratios from the un-eroded disc pixels, rejects dark pocket cutouts,
 * and separates low-chroma white cue balls from striped 9-balls/solids.
 */
class BallDetector {

    private data class RawBlob(
        val centerX: Float,
        val centerY: Float,
        val areaPx: Float,
        val whiteRatio: Float,
        val darkRatio: Float,
        val chromRatio: Float,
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
        val coreFg = BooleanArray(gridW * gridH)
        val visited = BooleanArray(gridW * gridH)
        val hsv = FloatArray(3)

        // Estimate this table's actual median green felt HSV so dark-rich green balls (#6, #14)
        // stand out cleanly from the lighter, uniform table felt while shadows/lines still sever.
        val feltRef = estimateFeltReference(frame, startX, endX, startY, endY, hsv)

        for (gy in 0 until gridH) {
            val py = (startY + gy * step).coerceAtMost(endY)
            val rowOffset = py * frame.width
            val gRow = gy * gridW
            for (gx in 0 until gridW) {
                val px = (startX + gx * step).coerceAtMost(endX)
                val argb = frame.pixels[rowOffset + px]
                isFg[gRow + gx] = !isEmptyFelt(argb, hsv, feltRef)
            }
        }

        // Sever thin 1-2 cell aiming lines and cue shafts while keeping thick circular ball cores.
        val minNeighbors = when {
            expectedRadiusPx >= 6f -> 6
            expectedRadiusPx >= 3.5f -> 5
            else -> 4
        }
        for (gy in 0 until gridH) {
            val gRow = gy * gridW
            val y0 = max(0, gy - 1)
            val y1 = (gy + 1).coerceAtMost(gridH - 1)
            for (gx in 0 until gridW) {
                val idx = gRow + gx
                if (!isFg[idx]) continue
                val x0 = max(0, gx - 1)
                val x1 = (gx + 1).coerceAtMost(gridW - 1)
                var neighbors = 0
                for (ny in y0..y1) {
                    val nRow = ny * gridW
                    for (nx in x0..x1) {
                        if (isFg[nRow + nx]) neighbors++
                    }
                }
                coreFg[idx] = neighbors >= minNeighbors
            }
        }

        // Core blobs are slightly shrunk compared to full discs, so relax minArea accordingly.
        val minArea = 0.45f * expectedRadiusPx * expectedRadiusPx
        val maxArea = 9.5f * expectedRadiusPx * expectedRadiusPx
        val queue = IntArray(gridW * gridH)
        val rawBlobs = mutableListOf<RawBlob>()

        for (gy in 0 until gridH) {
            for (gx in 0 until gridW) {
                val seed = gy * gridW + gx
                if (!coreFg[seed] || visited[seed]) continue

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

                    if (cx > 0 && coreFg[idx - 1] && !visited[idx - 1]) {
                        visited[idx - 1] = true; queue[tail++] = idx - 1
                    }
                    if (cx + 1 < gridW && coreFg[idx + 1] && !visited[idx + 1]) {
                        visited[idx + 1] = true; queue[tail++] = idx + 1
                    }
                    if (cy > 0 && coreFg[idx - gridW] && !visited[idx - gridW]) {
                        visited[idx - gridW] = true; queue[tail++] = idx - gridW
                    }
                    if (cy + 1 < gridH && coreFg[idx + gridW] && !visited[idx + gridW]) {
                        visited[idx + gridW] = true; queue[tail++] = idx + gridW
                    }
                }

                if (count < 4) continue
                val boxW = max(1, maxGx - minGx + 1)
                val boxH = max(1, maxGy - minGy + 1)
                val areaPx = (count * step * step).toFloat()
                if (areaPx !in minArea..maxArea) continue

                val aspect = boxW.toFloat() / boxH.toFloat()
                if (aspect !in 0.52f..1.85f) continue

                val fillRatio = count.toFloat() / (boxW * boxH).toFloat()
                if (fillRatio < 0.36f) continue

                val coarseCx = sumX / count
                val coarseCy = sumY / count
                // Preliminary un-eroded color sample to tell cue/colored balls apart from dark 8-ball before shadow-free refinement
                val preStats = sampleDiscColors(frame, coarseCx, coarseCy, expectedRadiusPx * 0.85f, hsv, feltRef)
                val preWhiteRatio = if (preStats.total > 0) preStats.white.toFloat() / preStats.total else 0f
                val preChromRatio = if (preStats.total > 0) preStats.chrom.toFloat() / preStats.total else 0f
                val preDarkRatio = if (preStats.total > 0) preStats.dark.toFloat() / preStats.total else 0f
                val isLikelyCue = preWhiteRatio >= 0.42f && preChromRatio <= 0.18f
                val isLikelyDark = preDarkRatio > 0.50f
                val (centerX, centerY) = refineBallCenter(
                    frame = frame,
                    coarseCx = coarseCx,
                    coarseCy = coarseCy,
                    searchRadiusPx = expectedRadiusPx * (if (isLikelyCue) 1.02f else 1.12f),
                    hsv = hsv,
                    isCueCandidate = isLikelyCue,
                    isDarkCandidate = isLikelyDark,
                    feltRef = feltRef
                )
                val tablePos = bounds.screenToTable(centerX, centerY)

                // Sample color ratios directly from un-eroded pixels inside expected ball radius
                val stats = sampleDiscColors(frame, centerX, centerY, expectedRadiusPx * 0.90f, hsv, feltRef)
                if (stats.total == 0) continue

                val whiteRatio = stats.white.toFloat() / stats.total
                val darkRatio = stats.dark.toFloat() / stats.total
                val chromRatio = stats.chrom.toFloat() / stats.total
                val avgVal = stats.valSum / stats.total

                // Reject dark pocket cutouts near any of the 6 pocket centers
                val nearPocket = PocketId.ALL.any {
                    tablePos.distanceTo(it.center) < TableGeometry.BALL_RADIUS * 1.65f
                }
                if (nearPocket && darkRatio > 0.45f) continue

                // Reject Plato's hollow white aiming/cushion circles (empty green felt inside ring)
                if (whiteRatio > 0.12f && chromRatio < 0.35f &&
                    isHollowCircle(frame, centerX, centerY, expectedRadiusPx * 0.48f, hsv, feltRef)
                ) {
                    continue
                }

                val domArgb = if (stats.chrom > 0) {
                    ColorMath.packArgb(255, stats.rSum / stats.chrom, stats.gSum / stats.chrom, stats.bSum / stats.chrom)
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
                        chromRatio = chromRatio,
                        avgVal = avgVal,
                        dominantColorArgb = domArgb,
                        dominantHue = hsv[0],
                        dominantSat = hsv[1]
                    )
                )
            }
        }

        if (rawBlobs.isEmpty()) return emptyList()

        // Identify cue ball (id = 0): strongly penalize chroma so striped balls (#3, #11, #12, #14)
        // never steal id=0 from the pure-white cue ball.
        fun cueScore(b: RawBlob): Float =
            b.whiteRatio - b.darkRatio * 0.75f - b.chromRatio * 2.25f - b.dominantSat * 0.20f

        val cueIdx = rawBlobs.indices
            .filter { rawBlobs[it].whiteRatio >= 0.48f && rawBlobs[it].chromRatio <= 0.16f && rawBlobs[it].darkRatio <= 0.22f }
            .maxByOrNull { cueScore(rawBlobs[it]) }
            ?: rawBlobs.indices
                .filter { rawBlobs[it].whiteRatio >= 0.38f && rawBlobs[it].chromRatio <= 0.26f }
                .maxByOrNull { cueScore(rawBlobs[it]) }
            ?: rawBlobs.indices
                .filter { rawBlobs[it].whiteRatio >= 0.50f && rawBlobs[it].chromRatio <= 0.34f }
                .maxByOrNull { cueScore(rawBlobs[it]) }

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
            val isStripe = !isDarkEight && blob.whiteRatio in 0.19f..0.68f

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

    private data class FeltReference(
        val hue: Float,
        val sat: Float,
        val value: Float
    )

    private fun estimateFeltReference(
        frame: PixelFrame,
        startX: Int,
        endX: Int,
        startY: Int,
        endY: Int,
        hsv: FloatArray
    ): FeltReference? {
        val hList = ArrayList<Float>(160)
        val sList = ArrayList<Float>(160)
        val vList = ArrayList<Float>(160)
        val xStep = max(1, (endX - startX) / 14)
        val yStep = max(1, (endY - startY) / 16)
        var y = startY + yStep
        while (y < endY - yStep) {
            val rowOffset = y * frame.width
            var x = startX + xStep
            while (x < endX - xStep) {
                if (ColorMath.isPoolFeltColor(frame.pixels[rowOffset + x], hsv)) {
                    hList.add(hsv[0])
                    sList.add(hsv[1])
                    vList.add(hsv[2])
                }
                x += xStep
            }
            y += yStep
        }
        if (hList.size < 20) return null
        hList.sort(); sList.sort(); vList.sort()
        val mid = hList.size / 2
        return FeltReference(hList[mid], sList[mid], vList[mid])
    }

    private fun isEmptyFelt(argb: Int, hsv: FloatArray, feltRef: FeltReference?): Boolean {
        if (!ColorMath.isPoolFeltColor(argb, hsv)) return false
        if (feltRef == null) return true
        // Measure distance from this table's actual median green felt color.
        // Solid green (#6) and striped green (#14) are darker, richer, and yellower-shifted
        // (H~100-106 vs felt H~115-118, S~0.70-0.86 vs S~0.55, V~0.31-0.38 vs V~0.58-0.67).
        var dh = kotlin.math.abs(hsv[0] - feltRef.hue)
        if (dh > 180f) dh = 360f - dh
        return dh <= 8.5f &&
            hsv[1] in (feltRef.sat - 0.18f)..(feltRef.sat + 0.10f) &&
            hsv[2] in (feltRef.value * 0.68f)..(feltRef.value * 1.28f)
    }

    private fun refineBallCenter(
        frame: PixelFrame,
        coarseCx: Float,
        coarseCy: Float,
        searchRadiusPx: Float,
        hsv: FloatArray,
        isCueCandidate: Boolean = false,
        isDarkCandidate: Boolean = false,
        feltRef: FeltReference? = null
    ): Pair<Float, Float> {
        val rInt = max(2, searchRadiusPx.toInt())
        val rSq = searchRadiusPx * searchRadiusPx
        val x0 = (coarseCx.toInt() - rInt).coerceIn(0, frame.width - 1)
        val x1 = (coarseCx.toInt() + rInt).coerceIn(0, frame.width - 1)
        val y0 = (coarseCy.toInt() - rInt).coerceIn(0, frame.height - 1)
        val y1 = (coarseCy.toInt() + rInt).coerceIn(0, frame.height - 1)

        var sumX = 0f
        var sumY = 0f
        var count = 0
        var whiteMinX = Int.MAX_VALUE
        var whiteMaxX = Int.MIN_VALUE
        var whiteMinY = Int.MAX_VALUE
        var whiteMaxY = Int.MIN_VALUE
        var whiteCount = 0

        for (y in y0..y1) {
            val dy = y - coarseCy
            val rowOffset = y * frame.width
            for (x in x0..x1) {
                val dx = x - coarseCx
                if (dx * dx + dy * dy <= rSq) {
                    val argb = frame.pixels[rowOffset + x]
                    if (!isEmptyFelt(argb, hsv, feltRef)) {
                        // Exclude dark drop shadows beneath bright/colored balls so centers never shift downward
                        if (!isDarkCandidate && hsv[2] < 0.24f) continue
                        // Exclude warm brown wooden cue stick pixels touching the back of the cue ball
                        if (isCueCandidate && hsv[0] in 15f..52f && hsv[1] >= 0.20f) continue
                        if (isCueCandidate && ColorMath.isWhitePixel(hsv)) {
                            whiteCount++
                            if (x < whiteMinX) whiteMinX = x
                            if (x > whiteMaxX) whiteMaxX = x
                            if (y < whiteMinY) whiteMinY = y
                            if (y > whiteMaxY) whiteMaxY = y
                        }
                        sumX += x
                        sumY += y
                        count++
                    }
                }
            }
        }
        return if (count >= 6) {
            var rx = sumX / count
            var ry = sumY / count
            // For the cue ball, if the white ferrule/stick edge slightly elongates one axis,
            // blend gently with the symmetric white-disc midpoint for better centering.
            if (isCueCandidate && whiteCount >= 8 && whiteMaxX > whiteMinX && whiteMaxY > whiteMinY) {
                val midX = (whiteMinX + whiteMaxX) * 0.5f
                val midY = (whiteMinY + whiteMaxY) * 0.5f
                val wSpan = whiteMaxX - whiteMinX
                val hSpan = whiteMaxY - whiteMinY
                if (wSpan.toFloat() / max(1, hSpan) in 0.72f..1.38f) {
                    rx = rx * 0.35f + midX * 0.65f
                    ry = ry * 0.35f + midY * 0.65f
                }
            }
            // Add +0.5f half-res pixel-center offset so downsampled coordinates match physical screen centers
            val cxFixed = rx + 0.5f
            val cyFixed = ry + 0.5f
            if (kotlin.math.hypot(cxFixed - (coarseCx + 0.5f), cyFixed - (coarseCy + 0.5f)) <= searchRadiusPx * 0.45f) {
                cxFixed to cyFixed
            } else {
                (coarseCx + 0.5f) to (coarseCy + 0.5f)
            }
        } else {
            (coarseCx + 0.5f) to (coarseCy + 0.5f)
        }
    }

    /**
     * Returns true when the interior disc around a candidate blob center is mostly empty
     * green pool felt, distinguishing Plato's hollow white cushion aiming circles from solid
     * or striped balls.
     */
    private fun isHollowCircle(
        frame: PixelFrame,
        cx: Float,
        cy: Float,
        innerRadiusPx: Float,
        hsv: FloatArray,
        feltRef: FeltReference? = null
    ): Boolean {
        val rInt = max(1, innerRadiusPx.toInt())
        val rSq = innerRadiusPx * innerRadiusPx
        val x0 = (cx.toInt() - rInt).coerceIn(0, frame.width - 1)
        val x1 = (cx.toInt() + rInt).coerceIn(0, frame.width - 1)
        val y0 = (cy.toInt() - rInt).coerceIn(0, frame.height - 1)
        val y1 = (cy.toInt() + rInt).coerceIn(0, frame.height - 1)

        var total = 0
        var felt = 0
        for (y in y0..y1) {
            val dy = y - cy
            val rowOffset = y * frame.width
            for (x in x0..x1) {
                val dx = x - cx
                if (dx * dx + dy * dy <= rSq) {
                    total++
                    if (isEmptyFelt(frame.pixels[rowOffset + x], hsv, feltRef)) {
                        felt++
                    }
                }
            }
        }
        return total > 0 && felt.toFloat() / total.toFloat() >= 0.55f
    }

    private data class DiscStats(
        val total: Int,
        val white: Int,
        val dark: Int,
        val chrom: Int,
        val valSum: Float,
        val rSum: Int,
        val gSum: Int,
        val bSum: Int
    )

    private fun sampleDiscColors(
        frame: PixelFrame,
        cx: Float,
        cy: Float,
        radiusPx: Float,
        hsv: FloatArray,
        feltRef: FeltReference? = null
    ): DiscStats {
        val rInt = max(1, radiusPx.toInt())
        val rSq = radiusPx * radiusPx
        val stride = max(1, rInt / 5)
        val x0 = (cx.toInt() - rInt).coerceIn(0, frame.width - 1)
        val x1 = (cx.toInt() + rInt).coerceIn(0, frame.width - 1)
        val y0 = (cy.toInt() - rInt).coerceIn(0, frame.height - 1)
        val y1 = (cy.toInt() + rInt).coerceIn(0, frame.height - 1)

        var total = 0
        var white = 0
        var dark = 0
        var chrom = 0
        var valSum = 0f
        var rSum = 0
        var gSum = 0
        var bSum = 0

        var y = y0
        while (y <= y1) {
            val dy = y - cy
            val rowOffset = y * frame.width
            var x = x0
            while (x <= x1) {
                val dx = x - cx
                if (dx * dx + dy * dy <= rSq) {
                    val argb = frame.pixels[rowOffset + x]
                    if (!isEmptyFelt(argb, hsv, feltRef)) {
                        total++
                        valSum += hsv[2]
                        if (ColorMath.isWhitePixel(hsv)) white++
                        if (ColorMath.isDarkPixel(hsv)) dark++
                        if (ColorMath.isChromaticPixel(hsv)) {
                            chrom++
                            rSum += ColorMath.red(argb)
                            gSum += ColorMath.green(argb)
                            bSum += ColorMath.blue(argb)
                        }
                    }
                }
                x += stride
            }
            y += stride
        }
        return DiscStats(total, white, dark, chrom, valSum, rSum, gSum, bSum)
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

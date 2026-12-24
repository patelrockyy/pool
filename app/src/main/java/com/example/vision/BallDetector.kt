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
        val ringWhiteRatio: Float,
        val ringChromRatio: Float,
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
        val gridSize = gridW * gridH
        val isFg = BooleanArray(gridSize)
        val coreFg = BooleanArray(gridSize)
        val visited = BooleanArray(gridSize)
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

        // 2-pass chamfer distance transform (weights 2 orthogonal, 3 diagonal).
        // Completely severs Plato's white aiming line (even with dark double borders),
        // wooden/white cue sticks, hollow aiming circles, and narrow touching-ball necks,
        // while leaving solid circular cores on every real ball (including cue, #6, and #14).
        val inf = 9999
        val dt = IntArray(gridSize) { idx -> if (isFg[idx]) inf else 0 }
        for (gy in 0 until gridH) {
            val gRow = gy * gridW
            for (gx in 0 until gridW) {
                val idx = gRow + gx
                var m = dt[idx]
                if (m == 0) continue
                if (gx > 0) m = minOf(m, dt[idx - 1] + 2)
                if (gy > 0) m = minOf(m, dt[idx - gridW] + 2)
                if (gx > 0 && gy > 0) m = minOf(m, dt[idx - gridW - 1] + 3)
                if (gx + 1 < gridW && gy > 0) m = minOf(m, dt[idx - gridW + 1] + 3)
                if (gx == 0 || gy == 0) m = minOf(m, 2)
                dt[idx] = m
            }
        }
        for (gy in gridH - 1 downTo 0) {
            val gRow = gy * gridW
            for (gx in gridW - 1 downTo 0) {
                val idx = gRow + gx
                var m = dt[idx]
                if (m == 0) continue
                if (gx + 1 < gridW) m = minOf(m, dt[idx + 1] + 2)
                if (gy + 1 < gridH) m = minOf(m, dt[idx + gridW] + 2)
                if (gx + 1 < gridW && gy + 1 < gridH) m = minOf(m, dt[idx + gridW + 1] + 3)
                if (gx > 0 && gy + 1 < gridH) m = minOf(m, dt[idx + gridW - 1] + 3)
                if (gx + 1 == gridW || gy + 1 == gridH) m = minOf(m, 2)
                dt[idx] = m
            }
        }

        val coreThresh = max(3, kotlin.math.round(expectedRadiusPx * 0.56f * 2.0f / step).toInt())
        for (i in 0 until gridSize) {
            coreFg[i] = dt[i] >= coreThresh
        }

        // Distance-eroded cores have radius ~0.44R (area ~0.61R²), so size bounds target cores cleanly.
        val minArea = 0.20f * expectedRadiusPx * expectedRadiusPx
        val maxArea = 6.5f * expectedRadiusPx * expectedRadiusPx
        val minCoreCells = if (expectedRadiusPx >= 6f) 6 else 4
        val queue = IntArray(gridSize)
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

                if (count < minCoreCells) continue
                val boxW = max(1, maxGx - minGx + 1)
                val boxH = max(1, maxGy - minGy + 1)
                val areaPx = (count * step * step).toFloat()
                if (areaPx !in minArea..maxArea) continue

                val aspect = boxW.toFloat() / boxH.toFloat()
                if (aspect !in 0.50f..1.90f) continue

                val fillRatio = count.toFloat() / (boxW * boxH).toFloat()
                if (fillRatio < 0.36f) continue

                val coarseCx = sumX / count
                val coarseCy = sumY / count
                // Preliminary un-eroded color sample (including outer ring) to tell cue/dark balls apart before refinement
                val preStats = sampleDiscColors(frame, coarseCx, coarseCy, expectedRadiusPx * 0.92f, hsv, feltRef)
                val preWhiteRatio = if (preStats.total > 0) preStats.white.toFloat() / preStats.total else 0f
                val preChromRatio = if (preStats.total > 0) preStats.chrom.toFloat() / preStats.total else 0f
                val preRingChromRatio = if (preStats.ringTotal > 0) preStats.ringChrom.toFloat() / preStats.ringTotal else 0f
                val preDarkRatio = if (preStats.total > 0) preStats.dark.toFloat() / preStats.total else 0f
                val isLikelyCue = preWhiteRatio >= 0.50f && preChromRatio <= 0.18f && preRingChromRatio <= 0.30f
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

                // Sample BOTH full disc (0.92R) and outer ring (0.62R..1.02R) at stride=1 where Plato
                // draws striped balls' colored bands while the white cue ball stays neutral throughout.
                val stats = sampleDiscColors(frame, centerX, centerY, expectedRadiusPx * 1.02f, hsv, feltRef)
                if (stats.total == 0) continue

                val whiteRatio = stats.white.toFloat() / stats.total
                val darkRatio = stats.dark.toFloat() / stats.total
                val chromRatio = stats.chrom.toFloat() / stats.total
                val ringWhiteRatio = if (stats.ringTotal > 0) stats.ringWhite.toFloat() / stats.ringTotal else whiteRatio
                val ringChromRatio = if (stats.ringTotal > 0) stats.ringChrom.toFloat() / stats.ringTotal else chromRatio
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
                        ringWhiteRatio = ringWhiteRatio,
                        ringChromRatio = ringChromRatio,
                        avgVal = avgVal,
                        dominantColorArgb = domArgb,
                        dominantHue = hsv[0],
                        dominantSat = hsv[1]
                    )
                )
            }
        }

        if (rawBlobs.isEmpty()) return emptyList()

        // Identify cue ball (id = 0): strongly reward pure-white OUTER ring & core and penalize
        // outer-ring color so face-on striped balls (#3, #9, #10, #11, #12, #14) never steal id=0.
        fun cueScore(b: RawBlob): Float =
            b.whiteRatio * 0.50f + b.ringWhiteRatio * 0.75f -
                b.ringChromRatio * 2.50f - b.chromRatio * 1.80f -
                b.darkRatio * 0.80f - b.dominantSat * 0.15f

        val cueIdx = rawBlobs.indices
            .filter {
                val b = rawBlobs[it]
                b.whiteRatio >= 0.55f && b.ringWhiteRatio >= 0.42f &&
                    b.chromRatio <= 0.16f && b.ringChromRatio <= 0.28f &&
                    b.darkRatio <= 0.22f
            }
            .maxByOrNull { cueScore(rawBlobs[it]) }
            ?: rawBlobs.indices
                .filter {
                    val b = rawBlobs[it]
                    b.whiteRatio >= 0.44f && b.ringWhiteRatio >= 0.34f &&
                        b.chromRatio <= 0.20f && b.ringChromRatio <= 0.34f &&
                        b.darkRatio <= 0.25f
                }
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
        val ringTotal: Int,
        val ringWhite: Int,
        val ringChrom: Int,
        val valSum: Float,
        val rSum: Int,
        val gSum: Int,
        val bSum: Int
    )

    private fun isRingChromatic(hsv: FloatArray): Boolean = hsv[1] >= 0.25f && hsv[2] >= 0.20f

    private fun sampleDiscColors(
        frame: PixelFrame,
        cx: Float,
        cy: Float,
        radiusPx: Float,
        hsv: FloatArray,
        feltRef: FeltReference? = null
    ): DiscStats {
        val rInt = max(1, kotlin.math.ceil(radiusPx.toDouble()).toInt())
        val outerRSq = radiusPx * radiusPx
        val innerDiscR = radiusPx * 0.90f
        val innerDiscRSq = innerDiscR * innerDiscR
        val ringInnerR = radiusPx * 0.61f
        val ringInnerRSq = ringInnerR * ringInnerR
        // Stride 1 for accurate outer-ring stripe detection (only ~320 pixels per ball)
        val x0 = (cx.toInt() - rInt).coerceIn(0, frame.width - 1)
        val x1 = (cx.toInt() + rInt).coerceIn(0, frame.width - 1)
        val y0 = (cy.toInt() - rInt).coerceIn(0, frame.height - 1)
        val y1 = (cy.toInt() + rInt).coerceIn(0, frame.height - 1)

        var total = 0
        var white = 0
        var dark = 0
        var chrom = 0
        var ringTotal = 0
        var ringWhite = 0
        var ringChrom = 0
        var valSum = 0f
        var rSum = 0
        var gSum = 0
        var bSum = 0

        for (y in y0..y1) {
            val dy = y - cy
            val dySq = dy * dy
            val rowOffset = y * frame.width
            for (x in x0..x1) {
                val dx = x - cx
                val dSq = dx * dx + dySq
                if (dSq <= outerRSq) {
                    val argb = frame.pixels[rowOffset + x]
                    if (!isEmptyFelt(argb, hsv, feltRef)) {
                        val isWhite = ColorMath.isWhitePixel(hsv)
                        val isDark = ColorMath.isDarkPixel(hsv)
                        val isChrom = ColorMath.isChromaticPixel(hsv)
                        if (dSq <= innerDiscRSq) {
                            total++
                            valSum += hsv[2]
                            if (isWhite) white++
                            if (isDark) dark++
                            if (isChrom) {
                                chrom++
                                rSum += ColorMath.red(argb)
                                gSum += ColorMath.green(argb)
                                bSum += ColorMath.blue(argb)
                            }
                        }
                        if (dSq >= ringInnerRSq) {
                            ringTotal++
                            if (isWhite) ringWhite++
                            if (isRingChromatic(hsv)) ringChrom++
                        }
                    }
                }
            }
        }
        return DiscStats(total, white, dark, chrom, ringTotal, ringWhite, ringChrom, valSum, rSum, gSum, bSum)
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

package com.example.vision

import com.example.physics.TableGeometry
import com.example.physics.TableScreenBounds
import com.example.physics.Vec2
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class AlignmentStatus {
    LOCKED,
    CLOSE,
    OFF
}

data class AimAlignmentResult(
    val detectedAngleDeg: Float,
    val targetAngleDeg: Float,
    val deltaDeg: Float, // positive => rotate clockwise (↻) to match app; negative => CCW (↺)
    val lateralErrorBallRadii: Float,
    val lateralErrorPx: Float, // exact perpendicular miss distance at C1/Ghost in physical screen pixels
    val targetAimPointTable: Vec2,
    val detectedRayEndTable: Vec2,
    val status: AlignmentStatus,
    val peakScore: Float
)

data class LastShotAudit(
    val deltaDeg: Float,
    val lateralErrorPx: Float,
    val status: AlignmentStatus,
    val targetLabel: String // e.g. "C1" or "GB"
)

/**
 * Pure-Kotlin detector for Plato Pool's thin white live aiming line radiating from the cue ball.
 * Ignores both the warm brown cue stick (high |R-B|) and our cyan overlay line (blue >> red),
 * so alignment checks run live without hiding overlays or causing screen flicker.
 */
class PlatoAimLineDetector {

    companion object {
        private const val MIN_PEAK_SCORE = 14f
        private const val MIN_PEAK_TO_MEDIAN_RATIO = 4.0f
        private const val MIN_NEAR_CUE_HIT_RATIO = 0.60f
        private const val MIN_OVERALL_HIT_RATIO = 0.45f
        private const val LOCKED_MAX_DEG = 0.45f
        private const val LOCKED_MAX_ERR_R = 0.16f
        private const val CLOSE_MAX_DEG = 1.80f
        private const val CLOSE_MAX_ERR_R = 0.45f
    }

    fun detectAndCompare(
        frame: PixelFrame,
        bounds: TableScreenBounds,
        cuePosTable: Vec2,
        targetAimPointTable: Vec2,
        screenScaleX: Float = 1f
    ): AimAlignmentResult? {
        val cuePx = bounds.tableToScreen(cuePosTable)
        val targetPx = bounds.tableToScreen(targetAimPointTable)
        val ballRadPx = bounds.ballRadiusPx().coerceAtLeast(3f)

        val segLenTable = cuePosTable.distanceTo(targetAimPointTable).coerceAtLeast(TableGeometry.BALL_RADIUS)
        val minX = bounds.leftPx.coerceIn(0f, (frame.width - 1).toFloat())
        val maxX = bounds.rightPx.coerceIn(minX + 1f, (frame.width - 1).toFloat())
        val minY = bounds.topPx.coerceIn(0f, (frame.height - 1).toFloat())
        val maxY = bounds.bottomPx.coerceIn(minY + 1f, (frame.height - 1).toFloat())

        val coarseScores = FloatArray(360)
        var bestDeg = 0
        var bestScore = -1f
        val maxSampleDist = min(ballRadPx * 28f, max(bounds.widthPx, bounds.heightPx) * 0.78f)
        val stepDist = max(1.5f, ballRadPx * 0.35f)
        val nearStartDist = ballRadPx * 1.4f
        val nearEndDist = ballRadPx * 5.5f

        fun whiteLineScore(px: Float, py: Float): Float {
            if (px < minX || px > maxX || py < minY || py > maxY) return -1f
            val argb = frame.pixelAt(px.toInt(), py.toInt())
            val r = ColorMath.red(argb)
            val g = ColorMath.green(argb)
            val b = ColorMath.blue(argb)
            // Reject warm brown cue stick, yellow/red object balls, AND our bright cyan overlay (b - r >> 45)
            if (abs(r - b) > 45) return 0f
            // Excess neutral whiteness over green pool felt (~60, 125, 52)
            val excess = min(r, b) - 90
            if (excess <= 0) return 0f
            // Reject pale-green break line / felt tint (G >> R, B) and magenta artifacts (G << R, B)
            if (g - min(r, b) > 18) return 0f
            if (g < min(r, b) - 18) return 0f
            return min(160f, excess.toFloat())
        }

        fun scoreAngleDeg(deg: Float, allowPerpSlack: Boolean): Float {
            val rad = Math.toRadians(deg.toDouble())
            val dx = cos(rad).toFloat()
            val dy = sin(rad).toFloat()
            var total = 0f
            var count = 0
            var hits = 0
            var nearCount = 0
            var nearHits = 0
            var d = nearStartDist
            while (d <= maxSampleDist) {
                val sx = cuePx.x + dx * d
                val sy = cuePx.y + dy * d
                val s0 = whiteLineScore(sx, sy)
                if (s0 < 0f) break
                var bestLocal = s0
                if (allowPerpSlack) {
                    val sL = whiteLineScore(sx - dy, sy + dx)
                    if (sL > bestLocal) bestLocal = sL
                    val sR = whiteLineScore(sx + dy, sy - dx)
                    if (sR > bestLocal) bestLocal = sR
                }
                val isHit = bestLocal > 0f
                if (isHit) hits++
                if (d <= nearEndDist) {
                    nearCount++
                    if (isHit) nearHits++
                }
                total += bestLocal
                count++
                d += stepDist
            }
            if (count < 5) return 0f
            // Require a real continuous aiming line starting right outside the cue ball
            if (nearCount >= 3 && nearHits.toFloat() / nearCount.toFloat() < MIN_NEAR_CUE_HIT_RATIO) return 0f
            if (hits.toFloat() / count.toFloat() < MIN_OVERALL_HIT_RATIO) return 0f
            return total / count
        }

        for (deg in 0 until 360) {
            val sc = scoreAngleDeg(deg.toFloat(), allowPerpSlack = true)
            coarseScores[deg] = sc
            if (sc > bestScore) {
                bestScore = sc
                bestDeg = deg
            }
        }

        if (bestScore < MIN_PEAK_SCORE) return null

        // Verify strong distinct line peak relative to background felt noise
        val sorted = coarseScores.sortedArray()
        val median = sorted[180].coerceAtLeast(1.0f)
        if (bestScore < median * MIN_PEAK_TO_MEDIAN_RATIO) return null

        // Fine refinement ±2.0° at 0.1° resolution on exact centerline (no ±1px slack -> razor-sharp peak)
        var refinedDeg = bestDeg.toFloat()
        var refinedScore = scoreAngleDeg(refinedDeg, allowPerpSlack = false)
        for (k in -20..20) {
            val cand = bestDeg + k * 0.1f
            val sc = scoreAngleDeg(cand, allowPerpSlack = false)
            if (sc > refinedScore) {
                refinedScore = sc
                refinedDeg = cand
            }
        }
        if (refinedScore < MIN_PEAK_SCORE) return null

        val normalizedDetDeg = wrapAngle180(refinedDeg)
        val targetAngleDeg = Math.toDegrees(
            atan2((targetPx.y - cuePx.y).toDouble(), (targetPx.x - cuePx.x).toDouble())
        ).toFloat()

        // Signed difference: target - detected (positive => rotate CW ↻ to align onto app guide)
        val deltaDeg = wrapAngle180(targetAngleDeg - normalizedDetDeg)
        val lateralErrTable = kotlin.math.abs(sin(Math.toRadians(deltaDeg.toDouble())).toFloat()) * segLenTable
        val lateralErrR = lateralErrTable / TableGeometry.BALL_RADIUS
        val lateralErrPx = lateralErrTable * bounds.widthPx * screenScaleX.coerceAtLeast(0.5f)

        val status = when {
            abs(deltaDeg) <= LOCKED_MAX_DEG && lateralErrR <= LOCKED_MAX_ERR_R -> AlignmentStatus.LOCKED
            abs(deltaDeg) <= CLOSE_MAX_DEG && lateralErrR <= CLOSE_MAX_ERR_R -> AlignmentStatus.CLOSE
            else -> AlignmentStatus.OFF
        }

        val detRad = Math.toRadians(normalizedDetDeg.toDouble())
        val detDir = Vec2(cos(detRad).toFloat(), sin(detRad).toFloat())
        val detEnd = TableGeometry.clipRayToPlayfield(
            origin = cuePosTable,
            dir = detDir,
            minLen = 0.08f,
            maxLen = segLenTable.coerceIn(0.18f, 1.35f)
        )

        return AimAlignmentResult(
            detectedAngleDeg = normalizedDetDeg,
            targetAngleDeg = targetAngleDeg,
            deltaDeg = deltaDeg,
            lateralErrorBallRadii = lateralErrR,
            lateralErrorPx = lateralErrPx,
            targetAimPointTable = targetAimPointTable,
            detectedRayEndTable = detEnd,
            status = status,
            peakScore = refinedScore
        )
    }

    private fun wrapAngle180(deg: Float): Float {
        var a = deg % 360f
        if (a > 180f) a -= 360f
        if (a < -180f) a += 360f
        return a
    }
}

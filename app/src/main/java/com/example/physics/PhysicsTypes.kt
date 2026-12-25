package com.example.physics

import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class Vec2(val x: Float, val y: Float) {
    operator fun plus(other: Vec2) = Vec2(x + other.x, y + other.y)
    operator fun minus(other: Vec2) = Vec2(x - other.x, y - other.y)
    operator fun times(scalar: Float) = Vec2(x * scalar, y * scalar)
    operator fun div(scalar: Float) = Vec2(x / scalar, y / scalar)

    fun dot(other: Vec2): Float = x * other.x + y * other.y
    fun length(): Float = hypot(x, y)
    fun lengthSq(): Float = x * x + y * y

    fun normalized(): Vec2 {
        val len = length()
        return if (len > 1e-6f) Vec2(x / len, y / len) else ZERO
    }

    fun rotate(radians: Float): Vec2 {
        val c = kotlin.math.cos(radians)
        val s = kotlin.math.sin(radians)
        return Vec2(x * c - y * s, x * s + y * c)
    }

    fun distanceTo(other: Vec2): Float = hypot(x - other.x, y - other.y)

    companion object {
        val ZERO = Vec2(0f, 0f)
    }
}

enum class PocketId(
    val shortCode: String,
    val label: String,
    val isCorner: Boolean,
    val center: Vec2,
    val captureRadius: Float,
    val visualHoleRadius: Float
) {
    // Inner-cushion-nose normalized coordinates (W=1.0, H=1.983, R=0.0266)
    // Dark pocket hole centroids measured from vA/vB:
    // TL=(115.25,209.80), TR=(362.77,209.82), ML=(108.27,454.86),
    // MR=(369.66,454.85), BL=(115.16,699.76), BR=(362.78,699.77)
    // relative to inner nose L=116.8, T=212.0, W=244.5, H=484.8
    TOP_LEFT("TL", "Top-Left", true, Vec2(-0.006f, -0.009f), 0.068f, 0.0605f),
    TOP_RIGHT("TR", "Top-Right", true, Vec2(1.006f, -0.009f), 0.068f, 0.0605f),
    MIDDLE_LEFT("ML", "Middle-Left", false, Vec2(-0.035f, 0.994f), 0.060f, 0.0516f),
    MIDDLE_RIGHT("MR", "Middle-Right", false, Vec2(1.035f, 0.994f), 0.060f, 0.0516f),
    BOTTOM_LEFT("BL", "Bottom-Left", true, Vec2(-0.006f, 1.995f), 0.068f, 0.0605f),
    BOTTOM_RIGHT("BR", "Bottom-Right", true, Vec2(1.006f, 1.995f), 0.068f, 0.0605f);

    companion object {
        val ALL: List<PocketId> = entries.toList()
        val LEFT_COLUMN = listOf(TOP_LEFT, MIDDLE_LEFT, BOTTOM_LEFT)
        val RIGHT_COLUMN = listOf(TOP_RIGHT, MIDDLE_RIGHT, BOTTOM_RIGHT)
    }
}

enum class CushionEdge(
    val shortCode: String,
    val label: String,
    val inwardNormal: Vec2
) {
    TOP("T", "Top", Vec2(0f, 1f)),
    BOTTOM("B", "Bottom", Vec2(0f, -1f)),
    LEFT("L", "Left", Vec2(1f, 0f)),
    RIGHT("R", "Right", Vec2(-1f, 0f));

    /**
     * Critical sign basis in screen coordinates (+Y down):
     * t = (-n.y, n.x) ALWAYS points to the player's LEFT when facing the rail.
     * Verified empirically across RIGHT, BOTTOM, and LEFT rails (vB_S8).
     */
    val tangent: Vec2
        get() = Vec2(-inwardNormal.y, inwardNormal.x)

    fun railCoord(radius: Float = TableGeometry.BALL_RADIUS): Float = when (this) {
        TOP -> radius
        BOTTOM -> TableGeometry.HEIGHT - radius
        LEFT -> radius
        RIGHT -> TableGeometry.WIDTH - radius
    }

    fun normalDistance(point: Vec2, radius: Float = TableGeometry.BALL_RADIUS): Float = when (this) {
        TOP -> point.y - radius
        BOTTOM -> (TableGeometry.HEIGHT - radius) - point.y
        LEFT -> point.x - radius
        RIGHT -> (TableGeometry.WIDTH - radius) - point.x
    }

    fun tangentCoord(point: Vec2): Float = when (this) {
        TOP, BOTTOM -> point.x
        LEFT, RIGHT -> point.y
    }

    fun tangentRange(radius: Float = TableGeometry.BALL_RADIUS): ClosedFloatingPointRange<Float> {
        val pad = radius * 1.05f
        return when (this) {
            TOP, BOTTOM -> pad..(TableGeometry.WIDTH - pad)
            LEFT, RIGHT -> pad..(TableGeometry.HEIGHT - pad)
        }
    }

    fun pointAt(tCoord: Float, radius: Float = TableGeometry.BALL_RADIUS): Vec2 = when (this) {
        TOP -> Vec2(tCoord, radius)
        BOTTOM -> Vec2(tCoord, TableGeometry.HEIGHT - radius)
        LEFT -> Vec2(radius, tCoord)
        RIGHT -> Vec2(TableGeometry.WIDTH - radius, tCoord)
    }

    fun isHorizontal(): Boolean = this == TOP || this == BOTTOM
}

/**
 * Plato Pool provides strictly 5 discrete full-strength spin presets.
 * Verified from PRESET popup UI in both recording batches (V1/V2/V3/V4).
 */
enum class SpinPreset(
    val code: String,
    val shortCode: String,
    val label: String,
    val initialSide: Float,
    val initialVertical: Float
) {
    SPIN_NONE("NONE", "N", "No Spin", 0f, 0f),
    SPIN_LEFT("L100", "L", "100% Left", -1f, 0f),
    SPIN_RIGHT("R100", "R", "100% Right", 1f, 0f),
    SPIN_TOP("T100", "T", "100% Top", 0f, 1f),
    SPIN_BACK("B100", "B", "100% Back", 0f, -1f);

    fun toState(): SpinState = SpinState(this, initialSide, initialVertical)
}

data class SpinState(
    val preset: SpinPreset,
    val sideIntensity: Float,
    val verticalIntensity: Float
) {
    /**
     * Single-path cushion spin decay (do NOT also attenuate inside computeRebound).
     * Retains 90% sidespin and 85% vertical spin per bounce (verified across 4 bounces in vB_S3 & vB_S8).
     */
    fun decayAfterCushion(retention: Float = 0.90f): SpinState {
        val vertRetention = (retention - 0.05f).coerceIn(0.60f, 0.92f)
        return copy(
            sideIntensity = sideIntensity * retention,
            verticalIntensity = verticalIntensity * vertRetention
        )
    }

    fun decayForTimeStep(dtSec: Float, decayRatePerSec: Float = 0.10f): SpinState {
        val factor = (1f - decayRatePerSec * dtSec).coerceIn(0f, 1f)
        return copy(
            sideIntensity = sideIntensity * factor,
            verticalIntensity = verticalIntensity * factor
        )
    }

    fun afterBallCollision(): SpinState = copy(verticalIntensity = verticalIntensity * 0.25f)
}

enum class ShotType(val label: String, val shortLabel: String) {
    NORMAL("Normal", "Normal"),
    KICK("Kick Shot", "Kick"),
    KICK_2B("Kick (2-Rail)", "Kick 2B"),
    BANK("Bank Shot", "Bank"),
    EPIC("Epic (3-4 Rail)", "Epic")
}

enum class GameMode(val shortCode: String, val label: String) {
    EIGHT_BALL("8B", "8-Ball"),
    NINE_BALL("9B", "9-Ball")
}

enum class BallGroup {
    CUE,
    SOLID,
    STRIPE,
    EIGHT
}

data class DetectedBall(
    val id: Int,
    val position: Vec2,
    val radius: Float = TableGeometry.BALL_RADIUS,
    val group: BallGroup = if (id == 0) BallGroup.CUE else if (id == 8) BallGroup.EIGHT else if (id > 8) BallGroup.STRIPE else BallGroup.SOLID,
    val colorArgb: Int = 0xFFFFFFFF.toInt(),
    val whiteRatio: Float = 0f,
    val darkRatio: Float = 0f
)

/**
 * Resolution-independent inner-cushion-nose playfield constants.
 * Corrected from raw batch 1 & 2 video measurements:
 * - True inner bevel nose: L=116.8, T=212.0, R=361.3, B=696.8 (244.5 × 484.8 px)
 * - Aspect ratio H/W = 1.9828 (rounded to 1.983f)
 * - Ball radius = 6.50 / 244.5 = 0.0266f (blueprint had 0.0335f, which was 26% too large)
 */
object TableGeometry {
    const val WIDTH: Float = 1.0f
    const val HEIGHT: Float = 1.983f
    const val BALL_RADIUS: Float = 0.0266f
    const val MIN_BALL_SEPARATION: Float = BALL_RADIUS * 2f // 0.0532f
    const val POCKET_EXCLUSION_MULTIPLIER: Float = 1.18f

    /** Measured outer green cushion rubber -> inner shadow playfield edge (16px/692px X, 16px/1357px Y). */
    const val OUTER_FELT_TO_NOSE_INSET_X: Float = 0.023f
    const val OUTER_FELT_TO_NOSE_INSET_Y: Float = 0.012f

    // Measured from vA@12.0s & vA@22.2s (244 px inner table width):
    // Plato aiming line white core ~1.8 px (0.0074 W), dark outer border ~3.6 px (0.0148 W)
    // Plato cushion/ghost hollow ring radius ~6.4 px (0.0262 W ≈ 1.00 * BALL_RADIUS), stroke ~1.35 px (0.0056 W)
    const val PLATO_GUIDE_LINE_WIDTH_RATIO: Float = 0.0074f
    const val PLATO_GUIDE_LINE_BORDER_RATIO: Float = 0.0148f
    // Thinner centerline ratio for the first cue-ball leg so it nests inside Plato's white line
    const val PLATO_CUE_CENTERLINE_RATIO: Float = 0.0030f
    const val PLATO_CUE_BORDER_RATIO: Float = 0.0052f
    const val PLATO_GHOST_RING_STROKE_RATIO: Float = 0.0056f

    // Measured pocket mouth openings relative to inner cushion nose (L=117, R=361, T=212, B=698):
    // Side pocket (MR/ML): y=442..468 (half-opening 13 px = 0.0533 W)
    // Corner pocket (TR): top jaw ~14.5 px (0.059 W), side jaw ~14.5 px (0.059 W)
    const val SIDE_POCKET_HALF_OPENING: Float = 0.0535f
    const val CORNER_POCKET_JAW_OFFSET: Float = 0.060f

    fun pocketJaws(pocket: PocketId): Pair<Vec2, Vec2> = when (pocket) {
        PocketId.TOP_LEFT -> Vec2(CORNER_POCKET_JAW_OFFSET, 0f) to Vec2(0f, CORNER_POCKET_JAW_OFFSET)
        PocketId.TOP_RIGHT -> Vec2(WIDTH - CORNER_POCKET_JAW_OFFSET, 0f) to Vec2(WIDTH, CORNER_POCKET_JAW_OFFSET)
        PocketId.BOTTOM_LEFT -> Vec2(CORNER_POCKET_JAW_OFFSET, HEIGHT) to Vec2(0f, HEIGHT - CORNER_POCKET_JAW_OFFSET)
        PocketId.BOTTOM_RIGHT -> Vec2(WIDTH - CORNER_POCKET_JAW_OFFSET, HEIGHT) to Vec2(WIDTH, HEIGHT - CORNER_POCKET_JAW_OFFSET)
        PocketId.MIDDLE_LEFT -> Vec2(0f, pocket.center.y - SIDE_POCKET_HALF_OPENING) to Vec2(0f, pocket.center.y + SIDE_POCKET_HALF_OPENING)
        PocketId.MIDDLE_RIGHT -> Vec2(WIDTH, pocket.center.y - SIDE_POCKET_HALF_OPENING) to Vec2(WIDTH, pocket.center.y + SIDE_POCKET_HALF_OPENING)
    }

    /**
     * Verifies a moving ball of radius `ballRadius` traveling from `start` toward `pocket`
     * does NOT clip a cushion rail wall or pocket jaw tip before entering the pocket mouth.
     */
    fun isTargetPathClearOfWallsAndJaws(
        start: Vec2,
        pocket: PocketId,
        ballRadius: Float = BALL_RADIUS,
        targetPoint: Vec2 = pocket.center
    ): Boolean {
        val seg = targetPoint - start
        val len = seg.length()
        if (len < 1e-4f) return true
        val dir = seg / len

        val (jawA, jawB) = pocketJaws(pocket)
        if (pocket.isCorner) {
            // Corner pocket mouth plane sits across jawA -> jawB.
            // Check whether the ball center exits [0.9*R, W-0.9*R] x [0.9*R, H-0.9*R] BEFORE entering the corner mouth zone.
            val cornerX = if (pocket == PocketId.TOP_LEFT || pocket == PocketId.BOTTOM_LEFT) 0f else WIDTH
            val cornerY = if (pocket == PocketId.TOP_LEFT || pocket == PocketId.TOP_RIGHT) 0f else HEIGHT
            val samples = 18
            for (i in 1 until samples) {
                val t = i.toFloat() / samples.toFloat()
                val p = start + seg * t
                val distFromCorner = kotlin.math.hypot(p.x - cornerX, p.y - cornerY)
                if (distFromCorner <= CORNER_POCKET_JAW_OFFSET + ballRadius * 1.15f) {
                    break // safely inside corner pocket funnel mouth
                }
                if (p.x < ballRadius * 0.90f || p.x > WIDTH - ballRadius * 0.90f ||
                    p.y < ballRadius * 0.90f || p.y > HEIGHT - ballRadius * 0.90f
                ) {
                    return false // clips cushion wall before reaching corner pocket mouth
                }
            }
            // Reject steep rail-side skims that directly clip either corner jaw tip
            val jawClearance = ballRadius * 0.72f
            val (da, ta) = TableScreenBounds.distanceToSegment(jawA, start, targetPoint)
            if (ta in 0.03f..0.98f && da < jawClearance) return false
            val (db, tb) = TableScreenBounds.distanceToSegment(jawB, start, targetPoint)
            if (tb in 0.03f..0.98f && db < jawClearance) return false
            return true
        } else {
            // Side pocket (ML / MR): must enter from an angle steep enough to clear BOTH jaw tips
            val absNx = kotlin.math.abs(dir.x)
            if (absNx < 0.24f) return false // nearly parallel to side rail -> always hits jaw
            val jawClearance = ballRadius * 0.68f
            val (da, ta) = TableScreenBounds.distanceToSegment(jawA, start, targetPoint)
            if (ta in 0.02f..0.98f && da < jawClearance) return false
            val (db, tb) = TableScreenBounds.distanceToSegment(jawB, start, targetPoint)
            if (tb in 0.02f..0.98f && db < jawClearance) return false
            // Ensure ball doesn't hit top/bottom rail first
            val samples = 14
            for (i in 1 until samples) {
                val p = start + seg * (i.toFloat() / samples.toFloat())
                if (p.y < ballRadius * 0.95f || p.y > HEIGHT - ballRadius * 0.95f) return false
                val outsideMouth = kotlin.math.abs(p.y - pocket.center.y) > SIDE_POCKET_HALF_OPENING - ballRadius * 0.45f
                if (outsideMouth && (p.x < ballRadius * 0.92f || p.x > WIDTH - ballRadius * 0.92f)) {
                    return false
                }
            }
            return true
        }
    }

    /**
     * Adjusts pocket aim target slightly inside the capture mouth when a target ball hugs a
     * cushion rail or approaches a side pocket (ML/MR) at an angle, so legal shots slide cleanly
     * into the pocket instead of being falsely rejected for clipping a jaw edge.
     */
    fun pocketAimTarget(
        start: Vec2,
        pocket: PocketId,
        ballRadius: Float = BALL_RADIUS
    ): Vec2 {
        if (isTargetPathClearOfWallsAndJaws(start, pocket, ballRadius, pocket.center)) return pocket.center

        if (!pocket.isCorner) {
            val isLeft = pocket == PocketId.MIDDLE_LEFT
            val railX = if (isLeft) 0f else WIDTH
            val inwardX = if (isLeft) ballRadius * 0.35f else -ballRadius * 0.35f
            val dyOffsets = listOf(0.012f, -0.012f, 0.020f, -0.020f, 0.026f, -0.026f)
            val candidates = buildList {
                for (dy in dyOffsets) {
                    add(Vec2(pocket.center.x, pocket.center.y + dy))
                }
                for (dy in listOf(0f, 0.012f, -0.012f, 0.020f, -0.020f)) {
                    add(Vec2(railX + inwardX, pocket.center.y + dy))
                }
            }
            for (c in candidates) {
                if (c.distanceTo(pocket.center) <= pocket.captureRadius * 0.90f &&
                    isTargetPathClearOfWallsAndJaws(start, pocket, ballRadius, c)
                ) {
                    return c
                }
            }
            return pocket.center
        }

        val isLeft = pocket == PocketId.TOP_LEFT || pocket == PocketId.BOTTOM_LEFT
        val isTop = pocket == PocketId.TOP_LEFT || pocket == PocketId.TOP_RIGHT
        fun cornerPt(inX: Float, inY: Float) = Vec2(
            x = if (isLeft) inX else WIDTH - inX,
            y = if (isTop) inY else HEIGHT - inY
        )

        val candidates = listOf(
            cornerPt(ballRadius * 0.55f, ballRadius * 0.55f),
            cornerPt(ballRadius * 0.70f, ballRadius * 1.00f),
            cornerPt(ballRadius * 1.00f, ballRadius * 0.70f),
            cornerPt(ballRadius * 1.00f, ballRadius * 1.00f)
        )
        for (c in candidates) {
            if (c.distanceTo(pocket.center) <= pocket.captureRadius * 0.88f &&
                isTargetPathClearOfWallsAndJaws(start, pocket, ballRadius, c)
            ) {
                return c
            }
        }
        return pocket.center
    }

    fun isInsidePocketMouth(
        point: Vec2,
        exclusionMult: Float = POCKET_EXCLUSION_MULTIPLIER
    ): Boolean {
        for (pocket in PocketId.ALL) {
            if (point.distanceTo(pocket.center) < pocket.captureRadius * exclusionMult) {
                return true
            }
        }
        return false
    }

    /**
     * Strict rail-bounce pocket exclusion: rejects cushion contacts inside a pocket opening
     * OR close enough to clip a corner/side pocket jaw and cause a scratch.
     */
    fun isPointTooCloseToAnyPocket(
        point: Vec2,
        ballRadius: Float = BALL_RADIUS,
        extraMargin: Float = 0.008f
    ): Boolean {
        for (pocket in PocketId.ALL) {
            if (pocket.isCorner) {
                val cornerX = if (pocket == PocketId.TOP_LEFT || pocket == PocketId.BOTTOM_LEFT) 0f else WIDTH
                val cornerY = if (pocket == PocketId.TOP_LEFT || pocket == PocketId.TOP_RIGHT) 0f else HEIGHT
                val cornerDist = kotlin.math.hypot(point.x - cornerX, point.y - cornerY)
                if (cornerDist < CORNER_POCKET_JAW_OFFSET + ballRadius + extraMargin) return true
                if (point.distanceTo(pocket.center) < pocket.captureRadius * 1.32f) return true
            } else {
                val sideMargin = extraMargin * 0.5f
                if (point.distanceTo(pocket.center) < SIDE_POCKET_HALF_OPENING + ballRadius + sideMargin) return true
            }
        }
        return false
    }

    /**
     * Checks whether a moving ball segment enters any pocket capture opening along its flight.
     * Pass `excludedPocket` only for the target object ball's final scoring leg.
     */
    fun doesSegmentEnterAnyPocket(
        a: Vec2,
        b: Vec2,
        ballRadius: Float = BALL_RADIUS,
        excludedPocket: PocketId? = null
    ): Boolean {
        for (pocket in PocketId.ALL) {
            if (pocket == excludedPocket) continue
            val (dist, t) = TableScreenBounds.distanceToSegment(pocket.center, a, b)
            val dangerRadius = if (pocket.isCorner) {
                pocket.captureRadius * 1.06f
            } else {
                pocket.captureRadius * 1.02f + ballRadius * 0.15f
            }
            if (t in 0.0f..1.0f && dist < dangerRadius) return true
        }
        return false
    }

    fun capturingPocket(point: Vec2): PocketId? {
        for (pocket in PocketId.ALL) {
            if (point.distanceTo(pocket.center) <= pocket.captureRadius) {
                return pocket
            }
        }
        return null
    }

    fun clampBallCenter(point: Vec2, radius: Float = BALL_RADIUS): Vec2 = Vec2(
        x = point.x.coerceIn(radius, WIDTH - radius),
        y = point.y.coerceIn(radius, HEIGHT - radius)
    )

    fun clipRayToPlayfield(
        origin: Vec2,
        dir: Vec2,
        minLen: Float = 0.05f,
        maxLen: Float = 0.75f,
        radius: Float = BALL_RADIUS
    ): Vec2 {
        val d = dir.normalized()
        var bestT = maxLen
        if (d.x > 1e-5f) bestT = min(bestT, (WIDTH - radius - origin.x) / d.x)
        if (d.x < -1e-5f) bestT = min(bestT, (radius - origin.x) / d.x)
        if (d.y > 1e-5f) bestT = min(bestT, (HEIGHT - radius - origin.y) / d.y)
        if (d.y < -1e-5f) bestT = min(bestT, (radius - origin.y) / d.y)
        val finalT = bestT.coerceIn(minLen, maxLen)
        return origin + d * finalT
    }

    fun angleFromNormalDeg(velocity: Vec2, edge: CushionEdge): Float {
        val vN = kotlin.math.abs(velocity.dot(edge.inwardNormal))
        val vT = kotlin.math.abs(velocity.dot(edge.tangent))
        return Math.toDegrees(atan2(vT.toDouble(), max(vN.toDouble(), 1e-6))).toFloat()
    }
}

/**
 * Detected table bounds in pixel coordinates with mandatory 1:1 scaling support.
 * `leftPx, topPx, rightPx, bottomPx` represent the calibrated INNER cushion nose rectangle.
 */
data class TableScreenBounds(
    val leftPx: Float,
    val topPx: Float,
    val rightPx: Float,
    val bottomPx: Float,
    val frameWidthPx: Int,
    val frameHeightPx: Int,
    val confidence: Float = 1f
) {
    val widthPx: Float get() = max(1f, rightPx - leftPx)
    val heightPx: Float get() = max(1f, bottomPx - topPx)
    val aspectRatio: Float get() = heightPx / widthPx

    fun screenToTable(px: Float, py: Float): Vec2 = Vec2(
        x = ((px - leftPx) / widthPx) * TableGeometry.WIDTH,
        y = ((py - topPx) / heightPx) * TableGeometry.HEIGHT
    )

    fun tableToScreen(tablePoint: Vec2): Vec2 = Vec2(
        x = leftPx + (tablePoint.x / TableGeometry.WIDTH) * widthPx,
        y = topPx + (tablePoint.y / TableGeometry.HEIGHT) * heightPx
    )

    fun ballRadiusPx(): Float = (TableGeometry.BALL_RADIUS / TableGeometry.WIDTH) * widthPx

    /**
     * Mandatory 1:1 physical screen scaling when capture frames are downscaled (e.g., 2x).
     */
    fun scaleToScreen(realWidthPx: Int, realHeightPx: Int): TableScreenBounds {
        val sx = realWidthPx.toFloat() / max(1, frameWidthPx).toFloat()
        val sy = realHeightPx.toFloat() / max(1, frameHeightPx).toFloat()
        return TableScreenBounds(
            leftPx = leftPx * sx,
            topPx = topPx * sy,
            rightPx = rightPx * sx,
            bottomPx = bottomPx * sy,
            frameWidthPx = realWidthPx,
            frameHeightPx = realHeightPx,
            confidence = confidence
        )
    }

    /**
     * Converts an outer green cushion rubber bounding box (from HSV felt projection)
     * inward to the true ball-bouncing inner cushion nose line.
     */
    fun insetOuterRubberToInnerNose(): TableScreenBounds {
        val dx = widthPx * TableGeometry.OUTER_FELT_TO_NOSE_INSET_X
        val dy = heightPx * TableGeometry.OUTER_FELT_TO_NOSE_INSET_Y
        return copy(
            leftPx = leftPx + dx,
            rightPx = rightPx - dx,
            topPx = topPx + dy,
            bottomPx = bottomPx - dy
        )
    }

    companion object {
        fun distanceToSegment(point: Vec2, a: Vec2, b: Vec2): Pair<Float, Float> {
            val ab = b - a
            val abLenSq = ab.lengthSq()
            if (abLenSq < 1e-8f) return point.distanceTo(a) to 0f
            val t = ((point - a).dot(ab) / abLenSq).coerceIn(0f, 1f)
            val proj = a + ab * t
            return point.distanceTo(proj) to t
        }
    }
}

fun sqrtSafe(v: Float): Float = sqrt(max(0f, v))

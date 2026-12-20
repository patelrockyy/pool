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
    BANK("Bank Shot", "Bank"),
    EPIC("Epic (3-Rail)", "Epic")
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

    /** Measured cushion rubber thickness relative to outer felt boundary (5.6px / 250px ~ 0.022W). */
    const val OUTER_FELT_TO_NOSE_INSET_X: Float = 0.014f
    const val OUTER_FELT_TO_NOSE_INSET_Y: Float = 0.009f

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

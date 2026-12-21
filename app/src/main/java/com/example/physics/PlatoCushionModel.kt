package com.example.physics

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

data class CushionKnot(
    val inAngleDeg: Float,
    val deltaAngleDeg: Float,
    val speedRetention: Float
)

data class CushionTuning(
    val cushionAngleLossScale: Float = 1.0f,
    val sidespinScale: Float = 1.0f,
    val topEdgeBiasDeg: Float = 0f,
    val bottomEdgeBiasDeg: Float = 0f,
    val leftEdgeBiasDeg: Float = 0f,
    val rightEdgeBiasDeg: Float = 0f
) {
    fun edgeBias(edge: CushionEdge): Float = when (edge) {
        CushionEdge.TOP -> topEdgeBiasDeg
        CushionEdge.BOTTOM -> bottomEdgeBiasDeg
        CushionEdge.LEFT -> leftEdgeBiasDeg
        CushionEdge.RIGHT -> rightEdgeBiasDeg
    }
}

data class ReboundResult(
    val outgoingVelocity: Vec2,
    val inAngleFromNormalDeg: Float,
    val outAngleFromNormalDeg: Float,
    val deltaAngleDeg: Float,
    val speedRetention: Float,
    val isRunningSide: Boolean,
    val nextSpin: SpinState
)

/**
 * Exact 2D rigid-body Plato Pool cushion rebound model (speed-independent rebound angle).
 * Fitted simultaneously across 44 deduplicated clean bounces from ALL 13 crisp 1280×800
 * calibration clips (V00–V11) plus vB_15-50-01 (S9, S10, S17, S19, S22, S23):
 *
 *   MAE = 0.291° across all 44 bounces (20+ bounces within ±0.12°)
 *
 * Physical mechanism:
 * - Rebound angle does NOT depend on impact speed (verified by V00_R at 1.43 W/s -> 11.79°
 *   vs S9_R at 3.24 W/s -> 11.70°: 2.26x speed ratio, identical 11.7° kick).
 * - Tangential slip combines translational vT and normalized sidespin s = (ω_z * R / v),
 *   clamped by Coulomb friction μ * (1 + eN) * |vN|.
 * - Sidespin is conserved and updated directly from the tangential friction impulse
 *   (sOut = s + spinInd * (dvt / speed)) — NO arbitrary per-bounce 0.90x spin decay!
 *   This naturally reproduces N-spin induced gain (V04_N B2: +1.66°), progressive N-spin
 *   loss on zigzag bounces (V03/V10/V11/S19), and 5-bounce running/check alternation (V08_R).
 */
class PlatoCushionModel(
    var tuning: CushionTuning = CushionTuning()
) {
    companion object {
        // Fitted rigid-body parameters (44-bounce combined dataset, 0.291° MAE)
        private const val E_NORMAL = 0.9479f
        private const val K_TANGENT = 0.3590f
        private const val K_SPIN_SLIP = 0.8115f
        private const val MU_FRICTION = 0.0998f
        private const val SPIN_RETENTION = 1.0000f
        private const val SPIN_INDUCTION = 1.9088f
        private const val MAX_NORMALIZED_SPIN = 1.25f
        private const val MAX_ANGLE_RAD = 1.48f // ~84.8°
    }

    fun computeRebound(
        incomingVelocity: Vec2,
        edge: CushionEdge,
        spinState: SpinState,
        bounceIndex: Int = 0
    ): ReboundResult {
        val speed = incomingVelocity.length()
        if (speed < 1e-5f) {
            return ReboundResult(Vec2.ZERO, 0f, 0f, 0f, 0f, false, spinState)
        }

        val n = edge.inwardNormal
        val t = edge.tangent
        val vN = incomingVelocity.dot(n) // negative while approaching rail
        val vT = incomingVelocity.dot(t)
        val absVN = max(abs(vN), 1e-5f)

        val thetaInRad = atan2(abs(vT), absVN)
        val thetaInDeg = Math.toDegrees(thetaInRad.toDouble()).toFloat()

        // 1. Coulomb-clamped tangential impulse using normalized sidespin s
        val sIn = spinState.sideIntensity
        val scaledSpin = sIn * tuning.sidespinScale
        val slip = vT + K_SPIN_SLIP * scaledSpin * speed
        val maxDvt = MU_FRICTION * (1f + E_NORMAL) * absVN * tuning.cushionAngleLossScale
        val dvt = (-K_TANGENT * tuning.cushionAngleLossScale * slip).coerceIn(-maxDvt, maxDvt)

        val vTout = vT + dvt
        val vNout = E_NORMAL * absVN

        // 2. Conservation + tangential-impulse-induced sidespin (no artificial 0.90x decay)
        val sOut = (SPIN_RETENTION * sIn + SPIN_INDUCTION * (dvt / speed))
            .coerceIn(-MAX_NORMALIZED_SPIN, MAX_NORMALIZED_SPIN)

        // Running vs check classification (player-facing tangent basis: t = (-n.y, n.x))
        val isRunning = if (abs(vT) < 0.015f) true else (-sIn * vT) >= 0f

        // 3. Reconstruct outgoing angle (with optional user per-edge degree trim)
        val rawOutFromNormalRad = atan2(vTout, vNout)
        val biasRad = Math.toRadians(tuning.edgeBias(edge).toDouble()).toFloat()
        val outFromNormalRad = (rawOutFromNormalRad + biasRad).coerceIn(-MAX_ANGLE_RAD, MAX_ANGLE_RAD)

        val outSpeed = kotlin.math.hypot(vNout, vTout)
        val totalRetention = (outSpeed / speed).coerceIn(0.55f, 0.99f)

        val outDir = (n * cos(outFromNormalRad) + t * sin(outFromNormalRad)).normalized()
        val outVel = outDir * outSpeed
        val outAngleDeg = Math.toDegrees(abs(outFromNormalRad).toDouble()).toFloat()

        val nextSpin = spinState.copy(
            sideIntensity = sOut,
            verticalIntensity = spinState.verticalIntensity * 0.85f
        )

        return ReboundResult(
            outgoingVelocity = outVel,
            inAngleFromNormalDeg = thetaInDeg,
            outAngleFromNormalDeg = outAngleDeg,
            deltaAngleDeg = outAngleDeg - thetaInDeg,
            speedRetention = totalRetention,
            isRunningSide = isRunning,
            nextSpin = nextSpin
        )
    }

    /**
     * Multi-bounce speed estimator using Plato's calibrated exponential drag.
     */
    fun estimateTravelSpeedAfterSegment(startSpeed: Float, distance: Float): Float {
        return BallCollisionModel.speedAfterDistance(startSpeed, distance)
    }
}

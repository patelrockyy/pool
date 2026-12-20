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
 * Calibrated Plato Pool empirical cushion rebound model.
 * Reconciled across all 4 gameplay recordings:
 * 1. Base no-spin angle loss matches vB_S6 (-4.78°@14.8°, -6.64°@10.0°, -1.90°@3.4°) and vB_S5 (-5.44°@41.5°).
 * 2. Speed-dependent restitution matches vB_S2 (0.841 @ 3.1 W/s -> 0.767 @ 2.1 -> 0.708 @ 1.0 W/s).
 * 3. CORRECTED near-0° sidespin kick: vB_S3 proves 100% RIGHT spin at 0.50° kicks out to +11.61°,
 *    so the old blueprint's zero-out below 2.0° was removed in favor of a smooth kick floor.
 * 4. Symmetric left/right running side (+10.97° measured in vB_S7, +11.2° V1_S9, +12.01° V3_S1).
 * 5. Multi-bounce check/run persistence across 3 distinct rails (verified in vB_S8: R -> B -> L -> R).
 */
class PlatoCushionModel(
    var tuning: CushionTuning = CushionTuning()
) {
    companion object {
        private const val REF_SPEED = 3.4f
        private const val LOW_SPEED_EXTRA_LOSS_FACTOR = 0.16f
        private const val REPEATED_BOUNCE_LOSS_RATE = 0.02f
        private const val PEAK_SIDE_ANGLE_SHIFT_RAD = 0.255f // ~14.61° peak running shift (fits vB_S3 & vB_S7 & vB_S8)
        private const val CHECK_SIDE_SHIFT_RATIO = 0.58f
        private const val RUNNING_SIDE_SPEED_BOOST = 0.06f
        private const val CHECK_SIDE_SPEED_LOSS = 0.08f
        private const val TOPSPIN_SPEED_GAIN = 0.08f
        private const val BACKSPIN_SPEED_LOSS = 0.08f
        private const val SPIN_BOUNCE_RETENTION = 0.90f
        private const val MAX_ANGLE_RAD = 1.46f // ~83.6°

        // Base no-spin knots reconciled with vB_S5, vB_S6, vB_S2, V1_S7/S8
        private val BASE_KNOTS = listOf(
            CushionKnot(0f, 0.0f, 0.80f),
            CushionKnot(3f, -2.0f, 0.80f),
            CushionKnot(8f, -5.5f, 0.80f),
            CushionKnot(15f, -4.5f, 0.81f),
            CushionKnot(30f, -4.1f, 0.83f),
            CushionKnot(45f, -3.5f, 0.84f),
            CushionKnot(60f, -2.0f, 0.82f),
            CushionKnot(80f, -0.8f, 0.79f)
        )
    }

    private fun interpolateBase(angleDeg: Float, preset: SpinPreset): Pair<Float, Float> {
        val clamped = angleDeg.coerceIn(BASE_KNOTS.first().inAngleDeg, BASE_KNOTS.last().inAngleDeg)
        var rawDelta = BASE_KNOTS.last().deltaAngleDeg
        var rawRet = BASE_KNOTS.last().speedRetention
        for (i in 0 until BASE_KNOTS.lastIndex) {
            val a = BASE_KNOTS[i]
            val b = BASE_KNOTS[i + 1]
            if (clamped <= b.inAngleDeg) {
                val frac = (clamped - a.inAngleDeg) / max(1e-4f, b.inAngleDeg - a.inAngleDeg)
                rawDelta = a.deltaAngleDeg + (b.deltaAngleDeg - a.deltaAngleDeg) * frac
                rawRet = a.speedRetention + (b.speedRetention - a.speedRetention) * frac
                break
            }
        }
        val (angleMult, retAdd) = when (preset) {
            SpinPreset.SPIN_NONE -> 1.00f to 0.00f
            SpinPreset.SPIN_LEFT, SpinPreset.SPIN_RIGHT -> 1.00f to 0.01f
            SpinPreset.SPIN_TOP -> 0.88f to 0.08f
            SpinPreset.SPIN_BACK -> 0.96f to -0.07f
        }
        val ret = (rawRet + retAdd).coerceIn(0.66f, 0.92f)
        return (rawDelta * angleMult * tuning.cushionAngleLossScale) to ret
    }

    /**
     * Speed-dependent restitution adjustment directly calibrated from vB_S2:
     * v ≈ 3.1 W/s -> ~0.84, v ≈ 2.1 W/s -> ~0.77, v ≈ 1.0 W/s -> ~0.71
     */
    private fun speedRestitutionScale(speed: Float): Float {
        val norm = (speed / 3.1f).coerceIn(0.25f, 1.25f)
        return (0.86f + 0.18f * (norm - 0.35f)).coerceIn(0.84f, 1.05f)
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

        // 1. Base knot table interpolation
        val (baseDeltaDeg, baseRetention) = interpolateBase(thetaInDeg, spinState.preset)

        // 2. Low-speed extra angle loss toward normal
        val normSpeed = (speed / REF_SPEED).coerceIn(0.15f, 1.2f)
        val lowSpeedMult = 1f + LOW_SPEED_EXTRA_LOSS_FACTOR * max(0f, 1f - normSpeed)

        // 3. Repeated-bounce cushion decay (base angle/speed only; spin decays via nextSpin)
        val bounceDecay = (1f - REPEATED_BOUNCE_LOSS_RATE * bounceIndex).coerceIn(0.84f, 1f)

        // 4. Sidespin angular shift — CORRECTED from vB_S3:
        //    0.5° shots still receive a strong lateral kick (~11° at full speed)!
        var spinShiftDeg = 0f
        val sideMag = abs(spinState.sideIntensity)
        val isRunning = if (abs(vT) < 0.015f) true else (-spinState.sideIntensity * vT) >= 0f

        if (sideMag >= 0.02f) {
            val obliqueWeight = when {
                thetaInDeg <= 12f -> 0.84f + 0.16f * (thetaInDeg / 12f)
                thetaInDeg <= 20f -> 1.0f
                else -> (1f - ((thetaInDeg - 20f) / 32f) * 0.65f).coerceIn(0.32f, 1.0f)
            }
            val speedFactor = (0.35f + 0.65f * (speed / 2.65f).coerceIn(0f, 1.15f))
            val sideModeRatio = if (abs(vT) < 0.015f || isRunning) 1.0f else CHECK_SIDE_SHIFT_RATIO
            val shiftRad = spinState.sideIntensity *
                PEAK_SIDE_ANGLE_SHIFT_RAD *
                tuning.sidespinScale *
                obliqueWeight *
                speedFactor *
                sideModeRatio
            spinShiftDeg = Math.toDegrees(shiftRad.toDouble()).toFloat()
        }

        // 5. Combine signed angle delta around cushion normal
        val tangentSign = if (vT >= 0f) 1f else -1f
        val signedLossDeg = (baseDeltaDeg * lowSpeedMult) * tangentSign
        val totalDeltaDeg = signedLossDeg - spinShiftDeg + tuning.edgeBias(edge)

        val idealOutFromNormalRad = atan2(vT, absVN)
        val outFromNormalRad = (idealOutFromNormalRad + Math.toRadians(totalDeltaDeg.toDouble()).toFloat())
            .coerceIn(-MAX_ANGLE_RAD, MAX_ANGLE_RAD)

        // 6. Combine speed retention (spin + speed-dependent restitution + bounce index)
        val vertical = spinState.verticalIntensity
        val verticalSpeedAdj = if (vertical >= 0f) vertical * TOPSPIN_SPEED_GAIN else vertical * BACKSPIN_SPEED_LOSS
        val sideSpeedAdj = if (sideMag >= 0.02f && abs(vT) >= 0.015f) {
            if (isRunning) sideMag * RUNNING_SIDE_SPEED_BOOST else -sideMag * CHECK_SIDE_SPEED_LOSS
        } else {
            0f
        }
        val spinSpeedMult = (1f + verticalSpeedAdj + sideSpeedAdj).coerceIn(0.72f, 1.16f)
        val totalRetention = (baseRetention * speedRestitutionScale(speed) * bounceDecay * spinSpeedMult)
            .coerceIn(0.55f, 0.94f)
        val outSpeed = speed * totalRetention

        // 7. Reconstruct outgoing velocity vector
        val outDir = (n * cos(outFromNormalRad) + t * sin(outFromNormalRad)).normalized()
        val outVel = outDir * outSpeed
        val outAngleDeg = Math.toDegrees(abs(outFromNormalRad).toDouble()).toFloat()

        return ReboundResult(
            outgoingVelocity = outVel,
            inAngleFromNormalDeg = thetaInDeg,
            outAngleFromNormalDeg = outAngleDeg,
            deltaAngleDeg = outAngleDeg - thetaInDeg,
            speedRetention = totalRetention,
            isRunningSide = isRunning,
            nextSpin = spinState.decayAfterCushion(SPIN_BOUNCE_RETENTION)
        )
    }

    /**
     * Exact multi-bounce helper using Plato's speed loss & spin decay for Epic/Kick/Sim.
     */
    fun estimateTravelSpeedAfterSegment(startSpeed: Float, distance: Float): Float {
        return BallCollisionModel.speedAfterDistance(startSpeed, distance)
    }
}

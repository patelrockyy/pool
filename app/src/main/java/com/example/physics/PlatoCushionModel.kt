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
 * Re-calibrated Plato Pool empirical cushion rebound model.
 * Fitted directly from 60fps deduplicated sub-pixel tracking of all clean multi-bounce shots
 * in vB_15-50-01 (S9, S10, S17, S19, S22, S23 — 19 bounces, 0.63° MAE) and cross-checked
 * against V3_S1 / V4_S2 (23 combined bounces, 0.86° MAE):
 *
 * Key re-calibration fixes vs. earlier draft:
 * 1. Deeper mid-angle no-spin loss (-5.2° at 15–30°, -4.3° at 45°) matching S17_B0 (-5.65°@41.7°)
 *    and S19_B0/B1 (-4.79°@14.9°, -6.67°@10.1°).
 * 2. Corrected checkSideShiftRatio (0.58 -> 0.42) so check-side bounces in S9/S10/V4_S2 no longer
 *    cross past 0° or over-compress by 2–3°.
 * 3. Lowered speedFactor floor (0.35 -> 0.05) and raised peakSideAngleShift (14.6° -> 16.8°)
 *    with ow(0°)=0.69 so fast 0°/15° kicks AND slow 3rd/4th bounces all agree within ~0.6°.
 */
class PlatoCushionModel(
    var tuning: CushionTuning = CushionTuning()
) {
    companion object {
        private const val REF_SPEED = 3.4f
        private const val LOW_SPEED_EXTRA_LOSS_FACTOR = 0.18f
        private const val REPEATED_BOUNCE_LOSS_RATE = 0.02f
        private const val PEAK_SIDE_ANGLE_SHIFT_RAD = 0.2932f // 16.80° peak running shift at 13–20°, v=3.0 W/s
        private const val CHECK_SIDE_SHIFT_RATIO = 0.42f
        private const val RUNNING_SIDE_SPEED_BOOST = 0.06f
        private const val CHECK_SIDE_SPEED_LOSS = 0.08f
        private const val TOPSPIN_SPEED_GAIN = 0.08f
        private const val BACKSPIN_SPEED_LOSS = 0.08f
        private const val SPIN_BOUNCE_RETENTION = 0.90f
        private const val MAX_ANGLE_RAD = 1.46f // ~83.6°

        // Base no-spin knots fitted across S17, S19, S23, S9/S10 (MAE 0.63° on direct video)
        private val BASE_KNOTS = listOf(
            CushionKnot(0f, 0.0f, 0.80f),
            CushionKnot(3f, -1.6f, 0.80f),
            CushionKnot(8f, -5.5f, 0.80f),
            CushionKnot(15f, -5.2f, 0.81f),
            CushionKnot(30f, -5.2f, 0.83f),
            CushionKnot(45f, -4.3f, 0.84f),
            CushionKnot(60f, -2.4f, 0.82f),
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
     * Speed-dependent restitution adjustment calibrated from vB_S2:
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

        // 4. Sidespin angular shift — fitted simultaneously to S9/S10 (0°–12°), S22/V3_S1 (14°–15°),
        //    S23 (34°–50°), and V4_S2 check-run-check alternation
        var spinShiftDeg = 0f
        val sideMag = abs(spinState.sideIntensity)
        val isRunning = if (abs(vT) < 0.015f) true else (-spinState.sideIntensity * vT) >= 0f

        if (sideMag >= 0.02f) {
            val obliqueWeight = when {
                thetaInDeg <= 13f -> 0.69f + 0.31f * (thetaInDeg / 13f)
                thetaInDeg <= 20f -> 1.0f
                else -> (1f - ((thetaInDeg - 20f) / 36f) * 0.80f).coerceIn(0.25f, 1.0f)
            }
            val speedFactor = (0.05f + 0.95f * (speed / 3.0f).coerceIn(0f, 1.0f))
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
     * Multi-bounce speed estimator using Plato's calibrated exponential drag.
     */
    fun estimateTravelSpeedAfterSegment(startSpeed: Float, distance: Float): Float {
        return BallCollisionModel.speedAfterDistance(startSpeed, distance)
    }
}

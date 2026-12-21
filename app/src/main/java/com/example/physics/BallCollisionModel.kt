package com.example.physics

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

data class CollisionOutcome(
    val cuePostVelocity: Vec2,
    val objectPostVelocity: Vec2,
    val cuePostSpin: SpinState
)

data class SimulationStep(
    val cuePosition: Vec2,
    val objectPosition: Vec2?,
    val cueVelocity: Vec2,
    val objectVelocity: Vec2,
    val cueBounceCount: Int,
    val cueBouncedEdges: List<CushionEdge>,
    val cueHitObject: Boolean,
    val objectPocketed: PocketId?,
    val cuePocketed: PocketId?,
    val elapsedSec: Float
)

/**
 * Reconciled ball drag, table friction, and ball-to-ball collision model.
 * MAJOR CORRECTION from 60fps deduplicated tracking (S9, S10, S17, S19, S23):
 * Plato Pool uses EXPONENTIAL LINEAR DRAG (dv/dt = -0.66 * v - 0.04) rather than
 * constant Coulomb deceleration (0.56 W/s²).
 */
class BallCollisionModel(
    private val cushionModel: PlatoCushionModel = PlatoCushionModel()
) {
    companion object {
        const val MIN_INITIAL_SPEED: Float = 0.65f
        const val MAX_INITIAL_SPEED: Float = 4.25f

        /** Fitted across 6 clean legs (0.10–2.31 W/s) in 1280x800 clips: exponential drag k = 0.87 / s */
        const val LINEAR_DRAG_RATE: Float = 0.87f
        const val COULOMB_FLOOR_DECEL: Float = 0.015f
        const val SLIDING_FRICTION_EXTRA: Float = 0.14f

        const val BALL_RESTITUTION: Float = 0.94f
        const val STOP_SPEED_THRESHOLD: Float = 0.025f
        const val TIME_STEP_SEC: Float = 0.0022f
        const val MAX_SIM_TIME_SEC: Float = 8.0f

        // Approximated — no straight-in full-power follow/draw object-ball clips in Batches 1–2
        const val TOPSPIN_FOLLOW_TRANSFER: Float = 0.48f
        const val BACKSPIN_DRAW_TRANSFER: Float = 0.54f
        const val COLLISION_THROW_RAD: Float = 0.018f

        fun powerToSpeed(power01: Float): Float {
            val p = power01.coerceIn(0f, 1f)
            val curved = 0.25f * p + 0.75f * p * p
            return MIN_INITIAL_SPEED + curved * (MAX_INITIAL_SPEED - MIN_INITIAL_SPEED)
        }

        /**
         * Analytical speed remaining after traveling `distance` normalized units under
         * Plato's exponential drag (dv/dt = -k*v => v(x) = v0 - k*x).
         */
        fun speedAfterDistance(initialSpeed: Float, distance: Float): Float {
            if (initialSpeed <= STOP_SPEED_THRESHOLD) return 0f
            val effectiveDrag = LINEAR_DRAG_RATE + COULOMB_FLOOR_DECEL / max(initialSpeed, 0.25f)
            val remaining = initialSpeed - distance * effectiveDrag
            return if (remaining <= STOP_SPEED_THRESHOLD) 0f else remaining
        }

        /**
         * Minimum cue-ball speed required to traverse `totalDistance` with `bounceCount` rail hits.
         */
        fun requiredLaunchSpeed(
            totalDistance: Float,
            bounceCount: Int,
            spinPreset: SpinPreset = SpinPreset.SPIN_NONE
        ): Float {
            val baseRet = when (spinPreset) {
                SpinPreset.SPIN_TOP -> 0.95f
                SpinPreset.SPIN_BACK -> 0.91f
                else -> 0.94f
            }
            var retPow = 1f
            repeat(bounceCount) { retPow *= baseRet }
            val endFloor = 0.25f
            return ((endFloor / retPow) + totalDistance * (LINEAR_DRAG_RATE * 1.05f))
                .coerceIn(MIN_INITIAL_SPEED, MAX_INITIAL_SPEED)
        }
    }

    fun applyFriction(velocity: Vec2, spin: SpinState, dtSec: Float): Vec2 {
        val speed = velocity.length()
        if (speed <= STOP_SPEED_THRESHOLD) return Vec2.ZERO
        val extraSliding = abs(spin.verticalIntensity) * SLIDING_FRICTION_EXTRA
        val newSpeed = speed * exp(-(LINEAR_DRAG_RATE) * dtSec) - (COULOMB_FLOOR_DECEL + extraSliding) * dtSec
        if (newSpeed <= STOP_SPEED_THRESHOLD) return Vec2.ZERO
        return velocity.normalized() * newSpeed
    }

    fun collideBalls(
        cueVelocityPre: Vec2,
        objectVelocityPre: Vec2,
        cuePos: Vec2,
        objectPos: Vec2,
        cueSpin: SpinState
    ): CollisionOutcome {
        val impactNormal = (objectPos - cuePos).normalized()
        val relVel = cueVelocityPre - objectVelocityPre
        val velAlongNormal = relVel.dot(impactNormal)
        if (velAlongNormal <= 0f) {
            return CollisionOutcome(cueVelocityPre, objectVelocityPre, cueSpin)
        }

        // Equal-mass elastic impulse
        val impulse = (1f + BALL_RESTITUTION) * 0.5f * velAlongNormal
        var cuePost = cueVelocityPre - impactNormal * impulse
        var objPost = objectVelocityPre + impactNormal * impulse

        // Follow / draw transfer along cue pre-impact direction scaled by fullness
        val preSpeed = cueVelocityPre.length()
        if (preSpeed > 1e-4f) {
            val preDir = cueVelocityPre.normalized()
            val fullness = abs(preDir.dot(impactNormal))
            val vert = cueSpin.verticalIntensity
            val followScale = if (vert >= 0f) {
                vert * TOPSPIN_FOLLOW_TRANSFER * fullness
            } else {
                vert * BACKSPIN_DRAW_TRANSFER * fullness
            }
            cuePost += preDir * (preSpeed * followScale)
        }

        // Subtle sidespin collision throw on object ball
        if (abs(cueSpin.sideIntensity) > 0.02f) {
            objPost = objPost.rotate(-cueSpin.sideIntensity * COLLISION_THROW_RAD)
        }

        return CollisionOutcome(
            cuePostVelocity = cuePost,
            objectPostVelocity = objPost,
            cuePostSpin = cueSpin.afterBallCollision()
        )
    }

    /**
     * Sub-stepped forward simulator (455 Hz) used for regression verification
     * and follow/draw trajectory checks.
     */
    fun simulateShot(
        cueStart: Vec2,
        cueLaunchVelocity: Vec2,
        cueSpinStart: SpinState,
        objectStart: Vec2? = null,
        maxTimeSec: Float = MAX_SIM_TIME_SEC
    ): SimulationStep {
        var cuePos = cueStart
        var cueVel = cueLaunchVelocity
        var cueSpin = cueSpinStart
        var objPos = objectStart
        var objVel = Vec2.ZERO
        var objSpin = SpinPreset.SPIN_NONE.toState()
        val bouncedEdges = mutableListOf<CushionEdge>()
        var hitObj = false
        var objPocketed: PocketId? = null
        var cuePocketed: PocketId? = null
        var t = 0f
        var objBounceIdx = 0

        val r = TableGeometry.BALL_RADIUS
        while (t < maxTimeSec) {
            val cueMoving = cueVel.length() > STOP_SPEED_THRESHOLD && cuePocketed == null
            val objMoving = objPos != null && objVel.length() > STOP_SPEED_THRESHOLD && objPocketed == null
            if (!cueMoving && !objMoving) break

            if (cuePocketed == null) {
                cuePos += cueVel * TIME_STEP_SEC
                TableGeometry.capturingPocket(cuePos)?.let {
                    cuePocketed = it
                    cueVel = Vec2.ZERO
                }
            }
            if (objPos != null && objPocketed == null) {
                objPos += objVel * TIME_STEP_SEC
                TableGeometry.capturingPocket(objPos)?.let {
                    objPocketed = it
                    objVel = Vec2.ZERO
                }
            }

            // Ball-to-ball collision
            if (objPos != null && cuePocketed == null && objPocketed == null) {
                val dist = cuePos.distanceTo(objPos)
                if (dist < TableGeometry.MIN_BALL_SEPARATION && dist > 1e-5f) {
                    val outcome = collideBalls(cueVel, objVel, cuePos, objPos, cueSpin)
                    cueVel = outcome.cuePostVelocity
                    objVel = outcome.objectPostVelocity
                    cueSpin = outcome.cuePostSpin
                    hitObj = true
                    val n = (objPos - cuePos).normalized()
                    val overlap = TableGeometry.MIN_BALL_SEPARATION - dist
                    cuePos -= n * (overlap * 0.5f)
                    objPos += n * (overlap * 0.5f)
                }
            }

            // Cue cushion collisions
            if (cuePocketed == null && !TableGeometry.isInsidePocketMouth(cuePos, 1.05f)) {
                val hitEdge = checkRailHit(cuePos, cueVel, r)
                if (hitEdge != null) {
                    val res = cushionModel.computeRebound(cueVel, hitEdge, cueSpin, bouncedEdges.size)
                    cueVel = res.outgoingVelocity
                    cueSpin = res.nextSpin
                    cuePos = clampToRail(cuePos, hitEdge, r)
                    bouncedEdges.add(hitEdge)
                }
            }

            // Object cushion collisions (NO cue sidespin transferred to object ball bank)
            if (objPos != null && objPocketed == null && !TableGeometry.isInsidePocketMouth(objPos, 1.05f)) {
                val hitEdge = checkRailHit(objPos, objVel, r)
                if (hitEdge != null) {
                    val res = cushionModel.computeRebound(objVel, hitEdge, objSpin, objBounceIdx++)
                    objVel = res.outgoingVelocity
                    objSpin = res.nextSpin
                    objPos = clampToRail(objPos, hitEdge, r)
                }
            }

            if (cuePocketed == null) {
                cueVel = applyFriction(cueVel, cueSpin, TIME_STEP_SEC)
                cueSpin = cueSpin.copy(
                    verticalIntensity = cueSpin.verticalIntensity * (1f - 0.10f * TIME_STEP_SEC).coerceIn(0f, 1f)
                )
            }
            if (objPos != null && objPocketed == null) {
                objVel = applyFriction(objVel, objSpin, TIME_STEP_SEC)
            }
            t += TIME_STEP_SEC
        }

        return SimulationStep(
            cuePosition = cuePos,
            objectPosition = objPos,
            cueVelocity = cueVel,
            objectVelocity = objVel,
            cueBounceCount = bouncedEdges.size,
            cueBouncedEdges = bouncedEdges,
            cueHitObject = hitObj,
            objectPocketed = objPocketed,
            cuePocketed = cuePocketed,
            elapsedSec = t
        )
    }

    private fun checkRailHit(pos: Vec2, vel: Vec2, r: Float): CushionEdge? = when {
        pos.x <= r && vel.x < 0f -> CushionEdge.LEFT
        pos.x >= TableGeometry.WIDTH - r && vel.x > 0f -> CushionEdge.RIGHT
        pos.y <= r && vel.y < 0f -> CushionEdge.TOP
        pos.y >= TableGeometry.HEIGHT - r && vel.y > 0f -> CushionEdge.BOTTOM
        else -> null
    }

    private fun clampToRail(pos: Vec2, edge: CushionEdge, r: Float): Vec2 = when (edge) {
        CushionEdge.LEFT -> pos.copy(x = r)
        CushionEdge.RIGHT -> pos.copy(x = TableGeometry.WIDTH - r)
        CushionEdge.TOP -> pos.copy(y = r)
        CushionEdge.BOTTOM -> pos.copy(y = TableGeometry.HEIGHT - r)
    }
}

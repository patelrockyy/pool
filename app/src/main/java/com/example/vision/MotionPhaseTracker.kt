package com.example.vision

import com.example.physics.DetectedBall

enum class MotionPhase {
    STATIONARY,
    IN_PROGRESS
}

/**
 * Tracks ball displacement across captured frames so guidelines stay locked
 * while aiming and do NOT flicker mid-shot.
 * Never auto-selects a target ball.
 */
class MotionPhaseTracker {
    companion object {
        const val MOTION_THRESHOLD: Float = 0.020f
        const val MATCH_MAX_DIST: Float = 0.35f
        const val TARGET_REMATCH_DIST: Float = 0.16f
    }

    private var previousBalls: List<DetectedBall> = emptyList()
    private var stationaryFrames: Int = 0

    fun reset() {
        previousBalls = emptyList()
        stationaryFrames = 0
    }

    fun evaluate(currentBalls: List<DetectedBall>): MotionPhase {
        if (previousBalls.isEmpty() || currentBalls.isEmpty()) {
            previousBalls = currentBalls
            stationaryFrames = 1
            return MotionPhase.STATIONARY
        }

        var maxDisp = 0f
        for (curr in currentBalls) {
            val nearest = previousBalls.minByOrNull { it.position.distanceTo(curr.position) }
            if (nearest != null) {
                val d = nearest.position.distanceTo(curr.position)
                if (d < MATCH_MAX_DIST && d > maxDisp) {
                    maxDisp = d
                }
            }
        }

        previousBalls = currentBalls
        return if (maxDisp > MOTION_THRESHOLD) {
            stationaryFrames = 0
            MotionPhase.IN_PROGRESS
        } else {
            stationaryFrames++
            MotionPhase.STATIONARY
        }
    }

    /**
     * Rematches the user's manually selected ball across stationary frames if its ID shifted slightly.
     */
    fun rematchSelectedTarget(
        previousSelected: DetectedBall?,
        newBalls: List<DetectedBall>
    ): Int? {
        if (previousSelected == null) return null
        // Exact ID match within reasonable radius first
        val sameId = newBalls.firstOrNull {
            it.id == previousSelected.id &&
                it.id != 0 &&
                it.position.distanceTo(previousSelected.position) < TARGET_REMATCH_DIST
        }
        if (sameId != null) return sameId.id

        // Nearest non-cue ball within rematch window
        val nearest = newBalls
            .filter { it.id != 0 }
            .minByOrNull { it.position.distanceTo(previousSelected.position) }
        return if (nearest != null && nearest.position.distanceTo(previousSelected.position) < TARGET_REMATCH_DIST) {
            nearest.id
        } else {
            null
        }
    }
}

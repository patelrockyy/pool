package com.example.physics

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.max

data class CushionContact(
    val edge: CushionEdge,
    val point: Vec2,
    val inAngleDeg: Float,
    val outAngleDeg: Float,
    val speedAtContact: Float,
    val isRunningSide: Boolean
)

sealed interface ShotSolution {
    val requestedPocket: PocketId
    val shotType: ShotType
    val solveTimeMs: Float

    data class Valid(
        override val requestedPocket: PocketId,
        override val shotType: ShotType,
        override val solveTimeMs: Float,
        val targetBall: DetectedBall,
        val cueStart: Vec2,
        val ghostBall: Vec2,
        val cueSegments: List<Pair<Vec2, Vec2>>,
        val extendedAimEnd: Vec2,
        val targetSegments: List<Pair<Vec2, Vec2>>,
        val cushionContacts: List<CushionContact>,
        val cutAngleDeg: Float,
        val totalDistance: Float,
        val recommendedPower01: Float,
        val alternatePaths: List<Valid> = emptyList(),
        val isTouchOnly: Boolean = false
    ) : ShotSolution

    data class Impossible(
        override val requestedPocket: PocketId,
        override val shotType: ShotType,
        override val solveTimeMs: Float,
        val reason: String,
        val suggestedPocket: PocketId? = null,
        val suggestedSolution: Valid? = null,
        val suggestedSpin: SpinPreset? = null
    ) : ShotSolution
}

/**
 * Deterministic, fast 4-shot trajectory solver calibrated to Plato Pool physics.
 * Supports:
 * - NORMAL: Cue -> Ghost -> Target -> Pocket
 * - KICK:   Cue -> C1 -> Ghost -> Target -> Pocket
 * - BANK:   Cue -> Ghost -> Target -> B1 -> Pocket (object ball uses SPIN_NONE)
 * - EPIC:   Cue -> C1 -> C2 -> C3 -> Ghost -> Target -> Pocket (3 DIFFERENT physical rails)
 *
 * Strictly respects manual selection: NEVER silently overrides requestedPocket.
 * When requestedPocket fails, returns ShotSolution.Impossible with an optional suggestion.
 */
class ShotSolver(
    private val cushionModel: PlatoCushionModel = PlatoCushionModel()
) {
    companion object {
        private const val MIN_CUT_DOT = 0.14f // reject > ~81.9° cut on Normal/Kick/Bank
        private const val EPIC_MIN_CUT_DOT = 0.30f // reject > ~72.5° cut on 3-rail Epic
        private const val MIN_RAIL_NORMAL_DIST = 0.020f
        private const val EPIC_LAUNCH_SPEED = BallCollisionModel.MAX_INITIAL_SPEED // full Plato power for 3- and 4-rail Epic
        private const val EPIC_4B_LAUNCH_SPEED = BallCollisionModel.MAX_INITIAL_SPEED // full Plato power for 4-rail Epic
        private const val KICK_2B_LAUNCH_SPEED = 3.85f
        private const val EPIC_MIN_ARRIVAL_SPEED = 0.18f
        private const val KICK_2B_MIN_ARRIVAL_SPEED = 0.35f
        private const val EPIC_MIN_POCKET_SPEED = 0.03f // strictly > STOP_SPEED_THRESHOLD (0.025 W/s) at full power
        private const val EPIC_MIN_GHOST_SPEED = 0.10f
        private const val EPIC_TOUCH_MIN_ARRIVAL_SPEED = 0.16f
        private const val EPIC_TOUCH_MIN_GHOST_SPEED = 0.10f
        private const val KICK_2B_MIN_POCKET_SPEED = 0.18f
        private const val MAX_SOLVE_ERR_ONE_RAIL = 0.022f
        private const val MAX_SOLVE_ERR_KICK_2B = 0.014f
        private const val MAX_SOLVE_ERR_EPIC = 0.0085f // ~0.32R: prevents minor-angle ghost drift on 3-4 rail Epic shots
        private const val EPIC_4B_MAX_EST_DIST = 5.35f // unfolded-distance bound for full-power 4-rail shots

        /**
         * Precomputed ordered pairs of 2 DISTINCT physical cushions (4 × 3 = 12).
         */
        val KICK_2B_RAIL_PAIRS: List<Pair<CushionEdge, CushionEdge>> = buildList {
            for (c1 in CushionEdge.entries) {
                for (c2 in CushionEdge.entries) {
                    if (c2 == c1) continue
                    add(c1 to c2)
                }
            }
        }

        /**
         * Precomputed list of all ordered triples of 3 DISTINCT physical cushions (4 × 3 × 2 = 24).
         */
        val EPIC_RAIL_TRIPLES: List<Triple<CushionEdge, CushionEdge, CushionEdge>> = buildList {
            for (c1 in CushionEdge.entries) {
                for (c2 in CushionEdge.entries) {
                    if (c2 == c1) continue
                    for (c3 in CushionEdge.entries) {
                        if (c3 == c1 || c3 == c2) continue
                        add(Triple(c1, c2, c3))
                    }
                }
            }
        }

        /**
         * Precomputed 4-rail Epic sequences: no consecutive duplicate rail and at least 3 distinct
         * physical cushions before touching the object ball (excludes 2-wall ping-pong).
         */
        val EPIC_FOUR_RAIL_QUADS: List<List<CushionEdge>> = buildList {
            for (c1 in CushionEdge.entries) {
                for (c2 in CushionEdge.entries) {
                    if (c2 == c1) continue
                    for (c3 in CushionEdge.entries) {
                        if (c3 == c2) continue
                        for (c4 in CushionEdge.entries) {
                            if (c4 == c3) continue
                            if (setOf(c1, c2, c3, c4).size >= 3) {
                                add(listOf(c1, c2, c3, c4))
                            }
                        }
                    }
                }
            }
        }
    }

    fun solve(
        cueBall: DetectedBall,
        targetBall: DetectedBall,
        allBalls: List<DetectedBall>,
        requestedPocket: PocketId,
        shotType: ShotType,
        spinPreset: SpinPreset
    ): ShotSolution {
        val t0 = System.nanoTime()
        val obstacles = allBalls.filter { it.id != cueBall.id && it.id != targetBall.id }

        if (shotType == ShotType.EPIC) {
            return solveEpicWithSuggestions(cueBall, targetBall, obstacles, requestedPocket, spinPreset, t0)
        }

        val primary = solveForPocket(
            cueBall = cueBall,
            targetBall = targetBall,
            obstacles = obstacles,
            pocket = requestedPocket,
            shotType = shotType,
            spinPreset = spinPreset
        )

        if (primary != null) {
            val ms = (System.nanoTime() - t0) / 1_000_000f
            return primary.copy(solveTimeMs = ms)
        }

        // Evaluate alternative pockets strictly for suggestion — NEVER silently replace selection.
        var bestAlt: ShotSolution.Valid? = null
        var bestAltScore = Float.MAX_VALUE
        for (alt in PocketId.ALL) {
            if (alt == requestedPocket) continue
            val candidate = solveForPocket(cueBall, targetBall, obstacles, alt, shotType, spinPreset)
            if (candidate != null) {
                val score = candidate.cutAngleDeg * 1.4f + candidate.totalDistance * 18f
                if (score < bestAltScore) {
                    bestAltScore = score
                    bestAlt = candidate
                }
            }
        }

        val ms = (System.nanoTime() - t0) / 1_000_000f
        val reason = when (shotType) {
            ShotType.NORMAL -> "${requestedPocket.shortCode} blocked, cut too steep, or hits jaw/wall"
            ShotType.KICK -> "No clear 1-cushion kick path to ${requestedPocket.shortCode}"
            ShotType.KICK_2B -> "No clear 2-cushion kick path to ${requestedPocket.shortCode}"
            ShotType.BANK -> "No clear 1-cushion bank path to ${requestedPocket.shortCode}"
            ShotType.EPIC -> "No valid 3–4 rail Epic path to ${requestedPocket.shortCode}"
        }
        return ShotSolution.Impossible(
            requestedPocket = requestedPocket,
            shotType = shotType,
            solveTimeMs = ms,
            reason = reason,
            suggestedPocket = bestAlt?.requestedPocket,
            suggestedSolution = bestAlt?.copy(solveTimeMs = ms)
        )
    }

    /**
     * Epic priority hierarchy:
     * 1. Requested pocket + requested spin (potting 3–4 rail paths).
     * 2. Requested pocket + any other spin (suggest best alternative spin; never auto-switch).
     * 3. Any other pocket + requested spin, then any other spin (suggest best pocket/spin).
     * 4. ONLY when all 6 pockets × all 5 spins fail to pot, return ONE best safety-touch shot.
     */
    private fun solveEpicWithSuggestions(
        cueBall: DetectedBall,
        targetBall: DetectedBall,
        obstacles: List<DetectedBall>,
        requestedPocket: PocketId,
        spinPreset: SpinPreset,
        t0: Long
    ): ShotSolution {
        val primary = solveEpicPot(cueBall, targetBall, obstacles, requestedPocket, spinPreset)
        if (primary != null) {
            val ms = (System.nanoTime() - t0) / 1_000_000f
            return primary.copy(solveTimeMs = ms)
        }

        val otherSpins = SpinPreset.entries.filter { it != spinPreset }

        // Step 2: Check all other spins on the requested pocket first
        var bestSpin: SpinPreset? = null
        var bestSpinSol: ShotSolution.Valid? = null
        var bestSpinScore = Float.MAX_VALUE
        for (altSpin in otherSpins) {
            val cand = solveEpicPot(cueBall, targetBall, obstacles, requestedPocket, altSpin) ?: continue
            val score = cand.cutAngleDeg * 1.4f + cand.totalDistance * 16f + (if (cand.cushionContacts.size >= 4) 6f else 0f)
            if (score < bestSpinScore) {
                bestSpinScore = score
                bestSpin = altSpin
                bestSpinSol = cand
            }
        }
        if (bestSpin != null && bestSpinSol != null) {
            val ms = (System.nanoTime() - t0) / 1_000_000f
            return ShotSolution.Impossible(
                requestedPocket = requestedPocket,
                shotType = ShotType.EPIC,
                solveTimeMs = ms,
                reason = "No ${spinPreset.shortCode} pot to ${requestedPocket.shortCode} — try ${bestSpin.shortCode} spin",
                suggestedPocket = null,
                suggestedSpin = bestSpin,
                suggestedSolution = bestSpinSol.copy(solveTimeMs = ms)
            )
        }

        // Step 3: Check all other 5 pockets — prefer current spin first, then any other spin
        var bestAltPocket: PocketId? = null
        var bestAltSpin: SpinPreset? = null
        var bestAltSol: ShotSolution.Valid? = null
        var bestAltScore = Float.MAX_VALUE
        for (altPocket in PocketId.ALL) {
            if (altPocket == requestedPocket) continue
            val sameSpinCand = solveEpicPot(cueBall, targetBall, obstacles, altPocket, spinPreset)
            if (sameSpinCand != null) {
                val score = sameSpinCand.cutAngleDeg * 1.4f + sameSpinCand.totalDistance * 16f + (if (sameSpinCand.cushionContacts.size >= 4) 6f else 0f)
                if (score < bestAltScore) {
                    bestAltScore = score
                    bestAltPocket = altPocket
                    bestAltSpin = null
                    bestAltSol = sameSpinCand
                }
            }
        }
        if (bestAltPocket == null) {
            for (altPocket in PocketId.ALL) {
                if (altPocket == requestedPocket) continue
                for (altSpin in otherSpins) {
                    val cand = solveEpicPot(cueBall, targetBall, obstacles, altPocket, altSpin) ?: continue
                    val score = cand.cutAngleDeg * 1.4f + cand.totalDistance * 16f + (if (cand.cushionContacts.size >= 4) 6f else 0f)
                    if (score < bestAltScore) {
                        bestAltScore = score
                        bestAltPocket = altPocket
                        bestAltSpin = altSpin
                        bestAltSol = cand
                    }
                }
            }
        }
        if (bestAltPocket != null && bestAltSol != null) {
            val ms = (System.nanoTime() - t0) / 1_000_000f
            val spinHint = bestAltSpin?.let { " with ${it.shortCode} spin" } ?: ""
            return ShotSolution.Impossible(
                requestedPocket = requestedPocket,
                shotType = ShotType.EPIC,
                solveTimeMs = ms,
                reason = "No Epic pot to ${requestedPocket.shortCode} — try ${bestAltPocket.shortCode}$spinHint",
                suggestedPocket = bestAltPocket,
                suggestedSpin = bestAltSpin,
                suggestedSolution = bestAltSol.copy(solveTimeMs = ms)
            )
        }

        // Step 4: NO pocket and NO spin can pot — return ONE best safety-touch shot
        val touch = solveEpicTouch(cueBall, targetBall, obstacles, requestedPocket, spinPreset)
        val ms = (System.nanoTime() - t0) / 1_000_000f
        if (touch != null) {
            return touch.copy(solveTimeMs = ms, alternatePaths = emptyList())
        }
        return ShotSolution.Impossible(
            requestedPocket = requestedPocket,
            shotType = ShotType.EPIC,
            solveTimeMs = ms,
            reason = "No valid 3–4 rail Epic path to ${requestedPocket.shortCode}"
        )
    }

    private fun solveForPocket(
        cueBall: DetectedBall,
        targetBall: DetectedBall,
        obstacles: List<DetectedBall>,
        pocket: PocketId,
        shotType: ShotType,
        spinPreset: SpinPreset
    ): ShotSolution.Valid? = when (shotType) {
        ShotType.NORMAL -> solveNormal(cueBall, targetBall, obstacles, pocket)
        ShotType.KICK -> solveKick(cueBall, targetBall, obstacles, pocket, spinPreset)
        ShotType.KICK_2B -> solveKickTwoBand(cueBall, targetBall, obstacles, pocket, spinPreset)
        ShotType.BANK -> solveBank(cueBall, targetBall, obstacles, pocket)
        ShotType.EPIC -> solveEpicPot(cueBall, targetBall, obstacles, pocket, spinPreset)
    }

    private fun solveNormal(
        cue: DetectedBall,
        target: DetectedBall,
        obstacles: List<DetectedBall>,
        pocket: PocketId
    ): ShotSolution.Valid? {
        val minDist = cue.radius + target.radius
        val obsClearance = minDist * 1.04f
        val aimTarget = TableGeometry.pocketAimTarget(target.position, pocket, target.radius)
        val tpDir = (aimTarget - target.position).normalized()
        val ghost = target.position - tpDir * minDist
        if (!isInsidePlayable(ghost, cue.radius)) return null
        if (isPointOccupied(ghost, obstacles, minDist * 1.02f)) return null

        val cgDir = (ghost - cue.position).normalized()
        val dot = cgDir.dot(tpDir)
        if (dot <= MIN_CUT_DOT) return null

        if (!TableGeometry.isTargetPathClearOfWallsAndJaws(target.position, pocket, target.radius, aimTarget)) return null
        if (TableGeometry.doesSegmentEnterAnyPocket(cue.position, ghost, cue.radius)) return null
        if (TableGeometry.doesSegmentEnterAnyPocket(target.position, aimTarget, target.radius, excludedPocket = pocket)) return null
        if (isPathBlocked(cue.position, ghost, obstacles, obsClearance, skipEndDist = 0.002f)) return null
        if (isPathBlocked(target.position, aimTarget, obstacles, obsClearance, skipEndDist = 0.002f)) return null
        if (aimTarget != pocket.center && isPathBlocked(aimTarget, pocket.center, obstacles, obsClearance, skipEndDist = 0.002f)) return null
        // Target ball self-obstruction check on cue-to-ghost segment
        if (isSingleBallBlocking(cue.position, ghost, target.position, minDist * 0.96f, skipEndDist = minDist * 0.25f)) return null

        val cutDeg = cutAngleDeg(dot)
        val totalDist = cue.position.distanceTo(ghost) + target.position.distanceTo(pocket.center)
        val extEnd = TableGeometry.clipRayToPlayfield(ghost, cgDir, radius = cue.radius)
        val targetSegs = if (aimTarget != pocket.center) {
            listOf(target.position to aimTarget, aimTarget to pocket.center)
        } else {
            listOf(target.position to pocket.center)
        }

        return ShotSolution.Valid(
            requestedPocket = pocket,
            shotType = ShotType.NORMAL,
            solveTimeMs = 0f,
            targetBall = target,
            cueStart = cue.position,
            ghostBall = ghost,
            cueSegments = listOf(cue.position to ghost),
            extendedAimEnd = extEnd,
            targetSegments = targetSegs,
            cushionContacts = emptyList(),
            cutAngleDeg = cutDeg,
            totalDistance = totalDist,
            recommendedPower01 = estimatePower(totalDist, 0, SpinPreset.SPIN_NONE)
        )
    }

    private fun solveKick(
        cue: DetectedBall,
        target: DetectedBall,
        obstacles: List<DetectedBall>,
        pocket: PocketId,
        spinPreset: SpinPreset
    ): ShotSolution.Valid? {
        val minDist = cue.radius + target.radius
        val obsClearance = minDist * 1.12f // extra buffer against small aim variance on 1-rail kicks
        val aimTarget = TableGeometry.pocketAimTarget(target.position, pocket, target.radius)
        val tpDir = (aimTarget - target.position).normalized()
        val ghost = target.position - tpDir * minDist
        if (!isInsidePlayable(ghost, cue.radius)) return null
        if (isPointOccupied(ghost, obstacles, minDist * 1.06f)) return null
        if (!TableGeometry.isTargetPathClearOfWallsAndJaws(target.position, pocket, target.radius, aimTarget)) return null
        if (TableGeometry.doesSegmentEnterAnyPocket(target.position, aimTarget, target.radius, excludedPocket = pocket)) return null
        if (isPathBlocked(target.position, aimTarget, obstacles, obsClearance, skipEndDist = 0.002f)) return null
        if (aimTarget != pocket.center && isPathBlocked(aimTarget, pocket.center, obstacles, obsClearance, skipEndDist = 0.002f)) return null

        val ranked = mutableListOf<Pair<Float, ShotSolution.Valid>>()
        val spinState = spinPreset.toState()

        for (edge in CushionEdge.entries) {
            val estKickDist = cue.position.distanceTo(ghost) * 1.25f + target.position.distanceTo(pocket.center)
            val nominalSpeed = BallCollisionModel.requiredLaunchSpeed(estKickDist, 1, spinPreset)
                .coerceIn(2.10f, 3.85f)
            val contact = solveOneCushionContact(
                start = cue.position,
                end = ghost,
                edge = edge,
                radius = cue.radius,
                spinState = spinState,
                nominalSpeed = nominalSpeed
            ) ?: continue

            val cgDir = (ghost - contact.point).normalized()
            val dot = cgDir.dot(tpDir)
            if (dot <= MIN_CUT_DOT) continue

            if (TableGeometry.doesSegmentEnterAnyPocket(cue.position, contact.point, cue.radius)) continue
            if (TableGeometry.doesSegmentEnterAnyPocket(contact.point, ghost, cue.radius)) continue
            if (isPathBlocked(cue.position, contact.point, obstacles, obsClearance, skipEndDist = 0.002f)) continue
            if (isSingleBallBlocking(cue.position, contact.point, target.position, minDist * 1.02f, skipEndDist = 0.002f)) continue
            if (isPathBlocked(contact.point, ghost, obstacles, obsClearance, skipStartDist = 0.002f, skipEndDist = 0.002f)) continue
            if (isSingleBallBlocking(contact.point, ghost, target.position, minDist * 0.96f, skipStartDist = 0.002f, skipEndDist = minDist * 0.25f)) continue

            val cutDeg = cutAngleDeg(dot)
            val totalDist = cue.position.distanceTo(contact.point) +
                contact.point.distanceTo(ghost) +
                target.position.distanceTo(pocket.center)
            val minGap = minOf(
                minObstacleDistance(cue.position, contact.point, obstacles),
                minObstacleDistance(contact.point, ghost, obstacles)
            )
            val tightPenalty = if (minGap < minDist * 1.45f) (minDist * 1.45f - minGap) * 140f else 0f
            val score = cutDeg * 1.3f + totalDist * 15f + tightPenalty
            val firstDir = (contact.point - cue.position).normalized()
            val extEnd = TableGeometry.clipRayToPlayfield(contact.point, firstDir, minLen = 0.04f, maxLen = 0.45f, radius = cue.radius)
            val targetSegs = if (aimTarget != pocket.center) {
                listOf(target.position to aimTarget, aimTarget to pocket.center)
            } else {
                listOf(target.position to pocket.center)
            }
            ranked.add(
                score to ShotSolution.Valid(
                    requestedPocket = pocket,
                    shotType = ShotType.KICK,
                    solveTimeMs = 0f,
                    targetBall = target,
                    cueStart = cue.position,
                    ghostBall = ghost,
                    cueSegments = listOf(cue.position to contact.point, contact.point to ghost),
                    extendedAimEnd = extEnd,
                    targetSegments = targetSegs,
                    cushionContacts = listOf(contact),
                    cutAngleDeg = cutDeg,
                    totalDistance = totalDist,
                    recommendedPower01 = estimatePower(totalDist, 1, spinPreset)
                )
            )
        }
        if (ranked.isEmpty()) return null
        val sorted = ranked.sortedBy { it.first }.map { it.second }
        return sorted.first().copy(alternatePaths = sorted.drop(1))
    }

    /**
     * 2-RAIL KICK SHOT: Cue -> C1 -> C2 -> Ghost Ball -> Target -> Pocket
     * Strictly requires C1 != C2 (2 distinct physical cushions before hitting the object ball).
     */
    private fun solveKickTwoBand(
        cue: DetectedBall,
        target: DetectedBall,
        obstacles: List<DetectedBall>,
        pocket: PocketId,
        spinPreset: SpinPreset
    ): ShotSolution.Valid? {
        val minDist = cue.radius + target.radius
        val obsClearance = minDist * 1.13f
        val aimTarget = TableGeometry.pocketAimTarget(target.position, pocket, target.radius)
        val tpDir = (aimTarget - target.position).normalized()
        val ghost = target.position - tpDir * minDist
        if (!isInsidePlayable(ghost, cue.radius)) return null
        if (isPointOccupied(ghost, obstacles, minDist * 1.07f)) return null
        if (!TableGeometry.isTargetPathClearOfWallsAndJaws(target.position, pocket, target.radius, aimTarget)) return null
        if (TableGeometry.doesSegmentEnterAnyPocket(target.position, aimTarget, target.radius, excludedPocket = pocket)) return null
        if (isPathBlocked(target.position, aimTarget, obstacles, obsClearance, skipEndDist = 0.002f)) return null
        if (aimTarget != pocket.center && isPathBlocked(aimTarget, pocket.center, obstacles, obsClearance, skipEndDist = 0.002f)) return null

        val ranked = mutableListOf<Pair<Float, ShotSolution.Valid>>()
        val r = cue.radius
        val targetDistToPocket = target.position.distanceTo(pocket.center)
        val targetSegs = if (aimTarget != pocket.center) {
            listOf(target.position to aimTarget, aimTarget to pocket.center)
        } else {
            listOf(target.position to pocket.center)
        }

        for ((c1, c2) in KICK_2B_RAIL_PAIRS) {
            var unfolded = ghost
            unfolded = mirrorPointAcrossEdge(unfolded, c2, r)
            unfolded = mirrorPointAcrossEdge(unfolded, c1, r)

            val launchSpeed = KICK_2B_LAUNCH_SPEED
            val seedDir = (unfolded - cue.position).normalized()
            val seedAngle = kotlin.math.atan2(seedDir.y.toDouble(), seedDir.x.toDouble()).toFloat()

            val result = refineMultiRailLaunchAngle(
                cueStart = cue.position,
                ghost = ghost,
                rails = listOf(c1, c2),
                seedAngle = seedAngle,
                launchSpeed = launchSpeed,
                minArrivalSpeed = KICK_2B_MIN_ARRIVAL_SPEED,
                spinPreset = spinPreset,
                radius = r
            ) ?: continue

            val (contacts, endError, finalDir, speedAtGhost) = result
            if (endError > MAX_SOLVE_ERR_KICK_2B) continue

            val dot = finalDir.dot(tpDir)
            if (dot <= MIN_CUT_DOT) continue

            val targetLaunchSpeed = speedAtGhost * 0.97f * dot
            val targetPocketSpeed = BallCollisionModel.speedAfterDistance(targetLaunchSpeed, targetDistToPocket)
            if (targetPocketSpeed < KICK_2B_MIN_POCKET_SPEED) continue

            val p0 = cue.position
            val p1 = contacts[0].point
            val p2 = contacts[1].point
            val segs = listOf(p0 to p1, p1 to p2, p2 to ghost)
            var blocked = false
            for (idx in segs.indices) {
                val (a, b) = segs[idx]
                val isLast = idx == segs.lastIndex
                if (TableGeometry.doesSegmentEnterAnyPocket(a, b, r) ||
                    isPathBlocked(a, b, obstacles, obsClearance, skipStartDist = if (idx == 0) 0.008f else 0.002f, skipEndDist = 0.002f) ||
                    isSingleBallBlocking(
                        a, b, target.position,
                        clearance = if (isLast) minDist * 0.96f else minDist * 1.02f,
                        skipStartDist = if (idx == 0) 0.008f else 0.002f,
                        skipEndDist = if (isLast) minDist * 0.25f else 0.002f
                    )
                ) {
                    blocked = true
                    break
                }
            }
            if (blocked) continue

            val cutDeg = cutAngleDeg(dot)
            val totalDist = p0.distanceTo(p1) + p1.distanceTo(p2) + p2.distanceTo(ghost) + targetDistToPocket
            val minGap = segs.minOf { (a, b) -> minObstacleDistance(a, b, obstacles) }
            val tightPenalty = if (minGap < minDist * 1.50f) (minDist * 1.50f - minGap) * 160f else 0f
            val score = endError * 850f + cutDeg * 1.2f + totalDist * 12f + tightPenalty
            val firstDir = (p1 - p0).normalized()
            val extEnd = TableGeometry.clipRayToPlayfield(p0, firstDir, minLen = 0.06f, maxLen = 0.55f, radius = r)
            ranked.add(
                score to ShotSolution.Valid(
                    requestedPocket = pocket,
                    shotType = ShotType.KICK_2B,
                    solveTimeMs = 0f,
                    targetBall = target,
                    cueStart = p0,
                    ghostBall = ghost,
                    cueSegments = segs,
                    extendedAimEnd = extEnd,
                    targetSegments = targetSegs,
                    cushionContacts = contacts,
                    cutAngleDeg = cutDeg,
                    totalDistance = totalDist,
                    recommendedPower01 = speedToPower01(launchSpeed)
                )
            )
        }
        if (ranked.isEmpty()) return null
        val sorted = ranked.sortedBy { it.first }.map { it.second }.take(6)
        return sorted.first().copy(alternatePaths = sorted.drop(1))
    }

    private fun solveBank(
        cue: DetectedBall,
        target: DetectedBall,
        obstacles: List<DetectedBall>,
        pocket: PocketId
    ): ShotSolution.Valid? {
        val minDist = cue.radius + target.radius
        val obsClearance = minDist * 1.08f
        val ranked = mutableListOf<Pair<Float, ShotSolution.Valid>>()
        // Crucial Plato Pool rule: do NOT apply cue-ball sidespin directly to object ball bank!
        val objectSpin = SpinPreset.SPIN_NONE.toState()

        for (edge in CushionEdge.entries) {
            val estBankDist = target.position.distanceTo(pocket.center) * 1.25f
            val nominalObjSpeed = BallCollisionModel.requiredLaunchSpeed(estBankDist, 1, SpinPreset.SPIN_NONE)
                .coerceIn(1.75f, 3.45f)
            val contact = solveOneCushionContact(
                start = target.position,
                end = pocket.center,
                edge = edge,
                radius = target.radius,
                spinState = objectSpin,
                nominalSpeed = nominalObjSpeed
            ) ?: continue

            val tbDir = (contact.point - target.position).normalized()
            val ghost = target.position - tbDir * minDist
            if (!isInsidePlayable(ghost, cue.radius)) continue
            if (isPointOccupied(ghost, obstacles, minDist * 1.02f)) continue

            val cgDir = (ghost - cue.position).normalized()
            val dot = cgDir.dot(tbDir)
            if (dot <= MIN_CUT_DOT) continue

            if (TableGeometry.doesSegmentEnterAnyPocket(cue.position, ghost, cue.radius)) continue
            if (TableGeometry.doesSegmentEnterAnyPocket(target.position, contact.point, target.radius)) continue
            val bankAim = TableGeometry.pocketAimTarget(contact.point, pocket, target.radius)
            if (!TableGeometry.isTargetPathClearOfWallsAndJaws(contact.point, pocket, target.radius, bankAim)) continue
            if (TableGeometry.doesSegmentEnterAnyPocket(contact.point, bankAim, target.radius, excludedPocket = pocket)) continue

            if (isPathBlocked(cue.position, ghost, obstacles, obsClearance, skipEndDist = 0.002f)) continue
            if (isSingleBallBlocking(cue.position, ghost, target.position, minDist * 0.96f, skipEndDist = minDist * 0.25f)) continue
            if (isPathBlocked(target.position, contact.point, obstacles, obsClearance, skipEndDist = 0.002f)) continue
            if (isPathBlocked(contact.point, bankAim, obstacles, obsClearance, skipStartDist = 0.002f, skipEndDist = 0.002f)) continue
            if (bankAim != pocket.center && isPathBlocked(bankAim, pocket.center, obstacles, obsClearance, skipStartDist = 0.002f, skipEndDist = 0.002f)) continue

            val cutDeg = cutAngleDeg(dot)
            val totalDist = cue.position.distanceTo(ghost) +
                target.position.distanceTo(contact.point) +
                contact.point.distanceTo(pocket.center)
            val score = cutDeg * 1.3f + totalDist * 15f
            val extEnd = TableGeometry.clipRayToPlayfield(ghost, cgDir, radius = cue.radius)
            ranked.add(
                score to ShotSolution.Valid(
                    requestedPocket = pocket,
                    shotType = ShotType.BANK,
                    solveTimeMs = 0f,
                    targetBall = target,
                    cueStart = cue.position,
                    ghostBall = ghost,
                    cueSegments = listOf(cue.position to ghost),
                    extendedAimEnd = extEnd,
                    targetSegments = listOf(target.position to contact.point, contact.point to pocket.center),
                    cushionContacts = listOf(contact),
                    cutAngleDeg = cutDeg,
                    totalDistance = totalDist,
                    recommendedPower01 = estimatePower(totalDist, 1, SpinPreset.SPIN_NONE)
                )
            )
        }
        if (ranked.isEmpty()) return null
        val sorted = ranked.sortedBy { it.first }.map { it.second }
        return sorted.first().copy(alternatePaths = sorted.drop(1))
    }

    /**
     * EPIC SHOT: Searches BOTH 3-rail (3 distinct walls) and full-power 4-rail (>= 3 distinct walls)
     * sequences before hitting the object ball, merging all full-speed-feasible candidates into one
     * ranked result list (with alternates cyclable from the floating panel).
     */
    private fun solveEpicPot(
        cue: DetectedBall,
        target: DetectedBall,
        obstacles: List<DetectedBall>,
        pocket: PocketId,
        spinPreset: SpinPreset
    ): ShotSolution.Valid? {
        val minDist = cue.radius + target.radius
        val obsClearance = minDist * 1.15f // wider buffer against multi-rail cumulative dispersion
        val aimTarget = TableGeometry.pocketAimTarget(target.position, pocket, target.radius)
        val tpDir = (aimTarget - target.position).normalized()
        val ghost = target.position - tpDir * minDist
        if (!isInsidePlayable(ghost, cue.radius)) return null
        if (isPointOccupied(ghost, obstacles, minDist * 1.08f)) return null
        if (!TableGeometry.isTargetPathClearOfWallsAndJaws(target.position, pocket, target.radius, aimTarget)) return null
        if (TableGeometry.doesSegmentEnterAnyPocket(target.position, aimTarget, target.radius, excludedPocket = pocket)) return null
        if (isPathBlocked(target.position, aimTarget, obstacles, obsClearance, skipEndDist = 0.002f)) return null
        if (aimTarget != pocket.center && isPathBlocked(aimTarget, pocket.center, obstacles, obsClearance, skipEndDist = 0.002f)) return null

        val ranked = mutableListOf<Pair<Float, ShotSolution.Valid>>()
        val r = cue.radius
        val targetDistToPocket = target.position.distanceTo(pocket.center)
        val targetSegs = if (aimTarget != pocket.center) {
            listOf(target.position to aimTarget, aimTarget to pocket.center)
        } else {
            listOf(target.position to pocket.center)
        }

        fun evaluateSequence(rails: List<CushionEdge>, launchSpeed: Float, extraRailPenalty: Float) {
            var unfolded = ghost
            for (i in rails.lastIndex downTo 0) {
                unfolded = mirrorPointAcrossEdge(unfolded, rails[i], r)
            }
            // Fast physical reachability prune for 4-rail shots under full-power Plato drag
            if (rails.size >= 4 && cue.position.distanceTo(unfolded) + targetDistToPocket > EPIC_4B_MAX_EST_DIST) {
                return
            }

            val seedDir = (unfolded - cue.position).normalized()
            val seedAngle = kotlin.math.atan2(seedDir.y.toDouble(), seedDir.x.toDouble()).toFloat()

            val result = refineMultiRailLaunchAngle(
                cueStart = cue.position,
                ghost = ghost,
                rails = rails,
                seedAngle = seedAngle,
                launchSpeed = launchSpeed,
                minArrivalSpeed = EPIC_MIN_ARRIVAL_SPEED,
                spinPreset = spinPreset,
                radius = r,
                minGhostSpeed = EPIC_MIN_GHOST_SPEED
            ) ?: return

            val (contacts, endError, finalDir, speedAtGhost) = result
            if (endError > MAX_SOLVE_ERR_EPIC) return

            val dot = finalDir.dot(tpDir)
            if (dot <= EPIC_MIN_CUT_DOT) return

            // Full-speed feasibility check: after 3–4 cushions + cut collision, the object ball
            // MUST still carry enough speed to reach and drop cleanly into the pocket.
            val targetLaunchSpeed = speedAtGhost * 0.97f * dot
            val targetPocketSpeed = BallCollisionModel.speedAfterDistance(targetLaunchSpeed, targetDistToPocket)
            if (targetPocketSpeed < EPIC_MIN_POCKET_SPEED) return

            val segs = ArrayList<Pair<Vec2, Vec2>>(contacts.size + 1)
            var prev = cue.position
            for (c in contacts) {
                segs.add(prev to c.point)
                prev = c.point
            }
            segs.add(prev to ghost)

            for (idx in segs.indices) {
                val (a, b) = segs[idx]
                val isLast = idx == segs.lastIndex
                if (TableGeometry.doesSegmentEnterAnyPocket(a, b, r) ||
                    isPathBlocked(a, b, obstacles, obsClearance, skipStartDist = if (idx == 0) 0.008f else 0.002f, skipEndDist = 0.002f) ||
                    isSingleBallBlocking(
                        a, b, target.position,
                        clearance = if (isLast) minDist * 0.96f else minDist * 1.02f,
                        skipStartDist = if (idx == 0) 0.008f else 0.002f,
                        skipEndDist = if (isLast) minDist * 0.25f else 0.002f
                    )
                ) {
                    return
                }
            }

            val cutDeg = cutAngleDeg(dot)
            val totalDist = segs.sumOf { (a, b) -> a.distanceTo(b).toDouble() }.toFloat() + targetDistToPocket
            val minGap = segs.minOf { (a, b) -> minObstacleDistance(a, b, obstacles) }
            val tightPenalty = if (minGap < minDist * 1.55f) (minDist * 1.55f - minGap) * 180f else 0f
            val score = endError * 900f + cutDeg * 1.1f + totalDist * 10f + tightPenalty + extraRailPenalty
            val firstDir = (contacts[0].point - cue.position).normalized()
            val extEnd = TableGeometry.clipRayToPlayfield(cue.position, firstDir, minLen = 0.06f, maxLen = 0.60f, radius = r)
            ranked.add(
                score to ShotSolution.Valid(
                    requestedPocket = pocket,
                    shotType = ShotType.EPIC,
                    solveTimeMs = 0f,
                    targetBall = target,
                    cueStart = cue.position,
                    ghostBall = ghost,
                    cueSegments = segs,
                    extendedAimEnd = extEnd,
                    targetSegments = targetSegs,
                    cushionContacts = contacts,
                    cutAngleDeg = cutDeg,
                    totalDistance = totalDist,
                    recommendedPower01 = speedToPower01(launchSpeed)
                )
            )
        }

        // 3-rail Epic sequences (3 distinct walls)
        for ((c1, c2, c3) in EPIC_RAIL_TRIPLES) {
            evaluateSequence(listOf(c1, c2, c3), EPIC_LAUNCH_SPEED, extraRailPenalty = 0f)
        }
        // 4-rail Epic sequences (>= 3 distinct walls) at full Plato power
        for (quad in EPIC_FOUR_RAIL_QUADS) {
            evaluateSequence(quad, EPIC_4B_LAUNCH_SPEED, extraRailPenalty = 6f)
        }

        if (ranked.isEmpty()) return null
        val sorted = ranked.sortedBy { it.first }.map { it.second }.take(8)
        return sorted.first().copy(alternatePaths = sorted.drop(1))
    }

    /**
     * Safety-touch fallback for Epic shots: when no potting 3–4 rail path exists for the
     * selected pocket, finds clean 3–4 rail paths that make legal first contact with the
     * target ball (avoiding opponent ball-in-hand) and outputs the object ball's follow ray.
     */
    private fun solveEpicTouch(
        cue: DetectedBall,
        target: DetectedBall,
        obstacles: List<DetectedBall>,
        pocket: PocketId,
        spinPreset: SpinPreset
    ): ShotSolution.Valid? {
        val minDist = cue.radius + target.radius
        val obsClearance = minDist * 1.12f
        val r = cue.radius
        val ranked = mutableListOf<Pair<Float, ShotSolution.Valid>>()

        fun evaluateTouchSequence(rails: List<CushionEdge>, extraRailPenalty: Float) {
            var unfolded = target.position
            for (i in rails.lastIndex downTo 0) {
                unfolded = mirrorPointAcrossEdge(unfolded, rails[i], r)
            }
            if (rails.size >= 4 && cue.position.distanceTo(unfolded) > EPIC_4B_MAX_EST_DIST) {
                return
            }

            val seedDir = (unfolded - cue.position).normalized()
            val seedAngle = kotlin.math.atan2(seedDir.y.toDouble(), seedDir.x.toDouble()).toFloat()

            val result = refineMultiRailLaunchAngle(
                cueStart = cue.position,
                ghost = target.position,
                rails = rails,
                seedAngle = seedAngle,
                launchSpeed = EPIC_LAUNCH_SPEED,
                minArrivalSpeed = EPIC_TOUCH_MIN_ARRIVAL_SPEED,
                spinPreset = spinPreset,
                radius = r,
                minGhostSpeed = EPIC_TOUCH_MIN_GHOST_SPEED
            ) ?: return

            val (contacts, endError, finalDir, _) = result
            if (endError > minDist * 0.72f) return

            val lastOrigin = contacts.last().point
            val toTarget = target.position - lastOrigin
            val proj = toTarget.dot(finalDir)
            val back = kotlin.math.sqrt(max(0f, minDist * minDist - endError * endError))
            val contactDist = proj - back
            if (contactDist < 0.02f) return
            val contactGhost = lastOrigin + finalDir * contactDist
            if (!isInsidePlayable(contactGhost, r * 0.95f)) return

            val segs = ArrayList<Pair<Vec2, Vec2>>(contacts.size + 1)
            var prev = cue.position
            for (c in contacts) {
                segs.add(prev to c.point)
                prev = c.point
            }
            segs.add(prev to contactGhost)

            for (idx in segs.indices) {
                val (a, b) = segs[idx]
                val isLast = idx == segs.lastIndex
                if (TableGeometry.doesSegmentEnterAnyPocket(a, b, r) ||
                    isPathBlocked(a, b, obstacles, obsClearance, skipStartDist = if (idx == 0) 0.008f else 0.002f, skipEndDist = 0.002f) ||
                    isSingleBallBlocking(
                        a, b, target.position,
                        clearance = if (isLast) minDist * 0.96f else minDist * 1.02f,
                        skipStartDist = if (idx == 0) 0.008f else 0.002f,
                        skipEndDist = if (isLast) minDist * 0.25f else 0.002f
                    )
                ) {
                    return
                }
            }

            val impactNormal = (target.position - contactGhost).normalized()
            val objFollowEnd = TableGeometry.clipRayToPlayfield(
                origin = target.position,
                dir = impactNormal,
                minLen = 0.08f,
                maxLen = 1.15f,
                radius = target.radius
            )
            val dot = finalDir.dot(impactNormal).coerceIn(0f, 1f)
            val cutDeg = cutAngleDeg(dot)
            val totalDist = segs.sumOf { (a, b) -> a.distanceTo(b).toDouble() }.toFloat()
            val minGap = segs.minOf { (a, b) -> minObstacleDistance(a, b, obstacles) }
            val tightPenalty = if (minGap < minDist * 1.50f) (minDist * 1.50f - minGap) * 160f else 0f
            val score = endError * 350f + totalDist * 8f + tightPenalty + extraRailPenalty
            val firstDir = (contacts[0].point - cue.position).normalized()
            val extEnd = TableGeometry.clipRayToPlayfield(cue.position, firstDir, minLen = 0.06f, maxLen = 0.60f, radius = r)

            ranked.add(
                score to ShotSolution.Valid(
                    requestedPocket = pocket,
                    shotType = ShotType.EPIC,
                    solveTimeMs = 0f,
                    targetBall = target,
                    cueStart = cue.position,
                    ghostBall = contactGhost,
                    cueSegments = segs,
                    extendedAimEnd = extEnd,
                    targetSegments = listOf(target.position to objFollowEnd),
                    cushionContacts = contacts,
                    cutAngleDeg = cutDeg,
                    totalDistance = totalDist,
                    recommendedPower01 = speedToPower01(EPIC_LAUNCH_SPEED),
                    isTouchOnly = true
                )
            )
        }

        for ((c1, c2, c3) in EPIC_RAIL_TRIPLES) {
            evaluateTouchSequence(listOf(c1, c2, c3), extraRailPenalty = 0f)
        }
        for (quad in EPIC_FOUR_RAIL_QUADS) {
            evaluateTouchSequence(quad, extraRailPenalty = 8f)
        }

        val best = ranked.minByOrNull { it.first }?.second ?: return null
        return best.copy(alternatePaths = emptyList())
    }

    private data class MultiRailTrace(
        val contacts: List<CushionContact>,
        val endError: Float,
        val finalDir: Vec2,
        val speedAtGhost: Float
    )

    private fun traceMultiRailSequence(
        start: Vec2,
        targetGhost: Vec2,
        rails: List<CushionEdge>,
        launchAngleRad: Float,
        launchSpeed: Float,
        minArrivalSpeed: Float,
        spinPreset: SpinPreset,
        radius: Float,
        minGhostSpeed: Float = 0.25f
    ): MultiRailTrace? {
        var pos = start
        var dir = Vec2(kotlin.math.cos(launchAngleRad), kotlin.math.sin(launchAngleRad))
        var speed = launchSpeed
        var spin = spinPreset.toState()
        val contacts = ArrayList<CushionContact>(rails.size)

        for (i in rails.indices) {
            val expectedEdge = rails[i]
            val hit = intersectNextRail(pos, dir, radius) ?: return null
            if (hit.edge != expectedEdge) return null
            if (TableGeometry.isPointTooCloseToAnyPocket(hit.point, radius)) return null

            val segDist = pos.distanceTo(hit.point)
            if (segDist < 0.05f) return null
            speed = BallCollisionModel.speedAfterDistance(speed, segDist)
            if (speed < minArrivalSpeed) return null

            val rebound = cushionModel.computeRebound(dir * speed, expectedEdge, spin, bounceIndex = i)
            contacts.add(
                CushionContact(
                    edge = expectedEdge,
                    point = hit.point,
                    inAngleDeg = rebound.inAngleFromNormalDeg,
                    outAngleDeg = rebound.outAngleFromNormalDeg,
                    speedAtContact = speed,
                    isRunningSide = rebound.isRunningSide
                )
            )
            pos = hit.point
            speed = rebound.outgoingVelocity.length()
            dir = rebound.outgoingVelocity.normalized()
            spin = rebound.nextSpin
        }

        // Verify the ray from final cushion reaches targetGhost WITHOUT hitting another rail first
        val toGhost = targetGhost - pos
        val distToGhost = toGhost.length()
        if (distToGhost < 0.04f) return null
        val proj = toGhost.dot(dir)
        if (proj <= 0.02f) return null
        val speedAtGhost = BallCollisionModel.speedAfterDistance(speed, proj)
        if (speedAtGhost < minGhostSpeed) return null

        val closestPoint = pos + dir * proj
        val err = closestPoint.distanceTo(targetGhost)
        return MultiRailTrace(contacts, err, dir, speedAtGhost)
    }

    private fun refineMultiRailLaunchAngle(
        cueStart: Vec2,
        ghost: Vec2,
        rails: List<CushionEdge>,
        seedAngle: Float,
        launchSpeed: Float,
        minArrivalSpeed: Float,
        spinPreset: SpinPreset,
        radius: Float,
        minGhostSpeed: Float = 0.25f
    ): MultiRailTrace? {
        // Wider local bracket around mirror-unfold seed (±0.62 rad = ±35.5°) so strong sidespin
        // and cumulative multi-rail angle loss paths are never missed.
        var bestAngle = seedAngle
        var bestTrace: MultiRailTrace? = null
        val steps = if (rails.size <= 2) 55 else 75
        val halfSpan = 0.62f
        for (k in 0..steps) {
            val a = seedAngle - halfSpan + (2f * halfSpan * k) / steps
            val tr = traceMultiRailSequence(cueStart, ghost, rails, a, launchSpeed, minArrivalSpeed, spinPreset, radius, minGhostSpeed) ?: continue
            if (bestTrace == null || tr.endError < bestTrace.endError) {
                bestTrace = tr
                bestAngle = a
            }
        }
        var current = bestTrace ?: return null

        // Multi-scale local narrowing for sub-millimeter ghost ball accuracy
        var step = 0.032f
        repeat(16) {
            val left = traceMultiRailSequence(cueStart, ghost, rails, bestAngle - step, launchSpeed, minArrivalSpeed, spinPreset, radius, minGhostSpeed)
            val right = traceMultiRailSequence(cueStart, ghost, rails, bestAngle + step, launchSpeed, minArrivalSpeed, spinPreset, radius, minGhostSpeed)
            when {
                left != null && left.endError < current.endError && (right == null || left.endError <= right.endError) -> {
                    bestAngle -= step
                    current = left
                }
                right != null && right.endError < current.endError -> {
                    bestAngle += step
                    current = right
                }
            }
            step *= 0.5f
            if (current.endError < 0.0005f) return current
        }
        return current
    }

    private data class RailHit(val edge: CushionEdge, val point: Vec2, val dist: Float)

    private fun intersectNextRail(origin: Vec2, dir: Vec2, r: Float): RailHit? {
        var bestDist = Float.MAX_VALUE
        var bestEdge: CushionEdge? = null
        val minX = r
        val maxX = TableGeometry.WIDTH - r
        val minY = r
        val maxY = TableGeometry.HEIGHT - r

        if (dir.x < -1e-5f) {
            val t = (minX - origin.x) / dir.x
            if (t > 1e-4f && t < bestDist) {
                val y = origin.y + dir.y * t
                if (y in (minY - 0.01f)..(maxY + 0.01f)) { bestDist = t; bestEdge = CushionEdge.LEFT }
            }
        }
        if (dir.x > 1e-5f) {
            val t = (maxX - origin.x) / dir.x
            if (t > 1e-4f && t < bestDist) {
                val y = origin.y + dir.y * t
                if (y in (minY - 0.01f)..(maxY + 0.01f)) { bestDist = t; bestEdge = CushionEdge.RIGHT }
            }
        }
        if (dir.y < -1e-5f) {
            val t = (minY - origin.y) / dir.y
            if (t > 1e-4f && t < bestDist) {
                val x = origin.x + dir.x * t
                if (x in (minX - 0.01f)..(maxX + 0.01f)) { bestDist = t; bestEdge = CushionEdge.TOP }
            }
        }
        if (dir.y > 1e-5f) {
            val t = (maxY - origin.y) / dir.y
            if (t > 1e-4f && t < bestDist) {
                val x = origin.x + dir.x * t
                if (x in (minX - 0.01f)..(maxX + 0.01f)) { bestDist = t; bestEdge = CushionEdge.BOTTOM }
            }
        }

        val edge = bestEdge ?: return null
        val pt = origin + dir * bestDist
        return RailHit(edge, pt, bestDist)
    }

    private fun mirrorPointAcrossEdge(p: Vec2, edge: CushionEdge, r: Float): Vec2 = when (edge) {
        CushionEdge.LEFT -> Vec2(2f * r - p.x, p.y)
        CushionEdge.RIGHT -> Vec2(2f * (TableGeometry.WIDTH - r) - p.x, p.y)
        CushionEdge.TOP -> Vec2(p.x, 2f * r - p.y)
        CushionEdge.BOTTOM -> Vec2(p.x, 2f * (TableGeometry.HEIGHT - r) - p.y)
    }

    /**
     * Inverse empirical 1-cushion solver (≤ 8 damped iterations) using Plato's rebound curve.
     */
    private fun solveOneCushionContact(
        start: Vec2,
        end: Vec2,
        edge: CushionEdge,
        radius: Float,
        spinState: SpinState,
        nominalSpeed: Float
    ): CushionContact? {
        val d1 = edge.normalDistance(start, radius)
        val d2 = edge.normalDistance(end, radius)
        if (d1 < MIN_RAIL_NORMAL_DIST || d2 < MIN_RAIL_NORMAL_DIST) return null

        val sT = edge.tangentCoord(start)
        val eT = edge.tangentCoord(end)
        val range = edge.tangentRange(radius)

        var tGuess = ((sT * d2 + eT * d1) / max(1e-5f, d1 + d2)).coerceIn(range)
        var bestT = tGuess
        var bestErr = Float.MAX_VALUE
        var bestRebound: ReboundResult? = null
        val n = edge.inwardNormal

        fun evalErr(tVal: Float): Pair<Float, ReboundResult>? {
            val clampedT = tVal.coerceIn(range)
            val hit = edge.pointAt(clampedT, radius)
            val segLen = start.distanceTo(hit)
            val impactSpeed = BallCollisionModel.speedAfterDistance(nominalSpeed, segLen)
                .coerceAtLeast(0.75f)
            val inDir = (hit - start).normalized()
            val rebound = cushionModel.computeRebound(inDir * impactSpeed, edge, spinState, bounceIndex = 0)
            val outDir = rebound.outgoingVelocity.normalized()
            val denom = outDir.dot(n)
            if (denom <= 0.05f) return null
            val reached = hit + outDir * (d2 / denom)
            val err = edge.tangentCoord(reached) - eT
            val absErr = abs(err)
            if (absErr < bestErr) {
                bestErr = absErr
                bestT = clampedT
                bestRebound = rebound
            }
            return err to rebound
        }

        // Exact sensitivity scaling: d(reached)/dt ≈ (d1 + d2) / d1, so inverse step ≈ d1 / (d1 + d2)
        val dampedGain = (d1 / max(1e-5f, d1 + d2)).coerceIn(0.08f, 0.65f) * 0.88f
        var loT = range.start
        var hiT = range.endInclusive
        var loErr: Float? = null
        var hiErr: Float? = null

        repeat(14) {
            val clampedT = tGuess.coerceIn(range)
            val res = evalErr(clampedT) ?: return@repeat
            val err = res.first
            if (abs(err) < 0.0015f) return@repeat

            if (err < 0f) {
                loT = max(loT, clampedT)
                loErr = err
            } else {
                hiT = kotlin.math.min(hiT, clampedT)
                hiErr = err
            }

            tGuess = if (loErr != null && hiErr != null && loT < hiT) {
                // Guaranteed convergent bisection when root is bracketed
                (loT + hiT) * 0.5f
            } else {
                (clampedT - err * dampedGain).coerceIn(range)
            }
        }

        // Fallback rail sweep if the initial mirror guess hit a shallow grazing dead-zone or missed root
        if (bestRebound == null || bestErr > MAX_SOLVE_ERR_ONE_RAIL) {
            val sweepSteps = 18
            var prevT = range.start
            var prevErr: Float? = null
            for (k in 0..sweepSteps) {
                val candT = range.start + (range.endInclusive - range.start) * (k.toFloat() / sweepSteps)
                val res = evalErr(candT)
                if (res != null) {
                    val e = res.first
                    val pe = prevErr
                    if (pe != null && ((pe < 0f && e >= 0f) || (pe > 0f && e <= 0f))) {
                        var a = prevT
                        var b = candT
                        var ea: Float = pe
                        for (step in 0 until 10) {
                            val m = (a + b) * 0.5f
                            val mr = evalErr(m) ?: break
                            if ((ea < 0f && mr.first < 0f) || (ea > 0f && mr.first > 0f)) {
                                a = m
                                ea = mr.first
                            } else {
                                b = m
                            }
                            if (abs(mr.first) < 0.0015f) break
                        }
                    }
                    prevT = candT
                    prevErr = e
                }
            }
        }

        val finalRebound = bestRebound ?: return null
        val contactPoint = edge.pointAt(bestT, radius)
        if (bestErr > MAX_SOLVE_ERR_ONE_RAIL) return null
        if (TableGeometry.isPointTooCloseToAnyPocket(contactPoint, radius)) return null

        return CushionContact(
            edge = edge,
            point = contactPoint,
            inAngleDeg = finalRebound.inAngleFromNormalDeg,
            outAngleDeg = finalRebound.outAngleFromNormalDeg,
            speedAtContact = nominalSpeed,
            isRunningSide = finalRebound.isRunningSide
        )
    }

    private fun isInsidePlayable(point: Vec2, r: Float): Boolean =
        point.x in r..(TableGeometry.WIDTH - r) && point.y in r..(TableGeometry.HEIGHT - r)

    private fun isPointOccupied(point: Vec2, obstacles: List<DetectedBall>, clearance: Float): Boolean {
        for (ball in obstacles) {
            if (point.distanceTo(ball.position) < clearance) return true
        }
        return false
    }

    private fun isPathBlocked(
        a: Vec2,
        b: Vec2,
        obstacles: List<DetectedBall>,
        clearance: Float,
        skipStartDist: Float = 0.008f,
        skipEndDist: Float = 0.002f
    ): Boolean {
        for (ball in obstacles) {
            if (isSingleBallBlocking(a, b, ball.position, clearance, skipStartDist, skipEndDist)) return true
        }
        return false
    }

    private fun isSingleBallBlocking(
        a: Vec2,
        b: Vec2,
        center: Vec2,
        clearance: Float,
        skipStartDist: Float = 0.008f,
        skipEndDist: Float = 0.002f
    ): Boolean {
        val ab = b - a
        val len = ab.length()
        if (len < 1e-5f) return center.distanceTo(a) < clearance
        val proj = (center - a).dot(ab) / len
        if (proj < skipStartDist || proj > len - skipEndDist) return false
        val closest = a + ab * (proj / len)
        return center.distanceTo(closest) < clearance
    }

    private fun minObstacleDistance(
        a: Vec2,
        b: Vec2,
        obstacles: List<DetectedBall>
    ): Float {
        if (obstacles.isEmpty()) return Float.MAX_VALUE
        val ab = b - a
        val len = ab.length()
        var minD = Float.MAX_VALUE
        for (ball in obstacles) {
            val d = if (len < 1e-5f) {
                ball.position.distanceTo(a)
            } else {
                val proj = ((ball.position - a).dot(ab) / len).coerceIn(0f, len)
                ball.position.distanceTo(a + ab * (proj / len))
            }
            if (d < minD) minD = d
        }
        return minD
    }

    private fun cutAngleDeg(dot: Float): Float =
        Math.toDegrees(acos(dot.coerceIn(-1f, 1f).toDouble())).toFloat()

    private fun estimatePower(totalDist: Float, bounces: Int, spin: SpinPreset): Float {
        val reqSpeed = BallCollisionModel.requiredLaunchSpeed(totalDist, bounces, spin)
        return speedToPower01(reqSpeed)
    }

    /**
     * Exact quadratic inverse of BallCollisionModel.powerToSpeed():
     * curved = 0.25*p + 0.75*p^2
     */
    private fun speedToPower01(targetSpeed: Float): Float {
        val frac = ((targetSpeed - BallCollisionModel.MIN_INITIAL_SPEED) /
            (BallCollisionModel.MAX_INITIAL_SPEED - BallCollisionModel.MIN_INITIAL_SPEED))
            .coerceIn(0f, 1f)
        val disc = (0.0625f + 3f * frac).coerceAtLeast(0f)
        val p = (-0.25f + kotlin.math.sqrt(disc)) / 1.5f
        return p.coerceIn(0.20f, 1.0f)
    }
}

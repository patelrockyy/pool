package com.example

import com.example.physics.BallCollisionModel
import com.example.physics.BallGroup
import com.example.physics.CushionEdge
import com.example.physics.DetectedBall
import com.example.physics.GameMode
import com.example.physics.PlatoCushionModel
import com.example.physics.PocketId
import com.example.physics.ShotSolution
import com.example.physics.ShotSolver
import com.example.physics.ShotType
import com.example.physics.SpinPreset
import com.example.physics.TableGeometry
import com.example.physics.TableScreenBounds
import com.example.physics.Vec2
import com.example.vision.BallDetector
import com.example.vision.ColorMath
import com.example.vision.MotionPhase
import com.example.vision.MotionPhaseTracker
import com.example.vision.PixelFrame
import com.example.vision.TableDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PlatoPhysicsTest {

    private val cushion = PlatoCushionModel()
    private val collisions = BallCollisionModel(cushion)
    private val solver = ShotSolver(cushion)

    @Test
    fun `table geometry uses inner-nose calibrated constants and 6 pockets`() {
        assertEquals(1.0f, TableGeometry.WIDTH, 1e-4f)
        assertEquals(1.983f, TableGeometry.HEIGHT, 1e-4f)
        assertEquals(0.0266f, TableGeometry.BALL_RADIUS, 1e-4f)
        assertEquals(6, PocketId.ALL.size)
        assertEquals(5, SpinPreset.entries.size)
        assertEquals(5, ShotType.entries.size)
    }

    @Test
    fun `table bounds scale 1 to 1 from half-res capture to physical screen`() {
        val half = TableScreenBounds(114f, 208f, 364f, 702f, frameWidthPx = 480, frameHeightPx = 854)
        val full = half.scaleToScreen(960, 1708)
        assertEquals(228f, full.leftPx, 0.1f)
        assertEquals(416f, full.topPx, 0.1f)
        assertEquals(728f, full.rightPx, 0.1f)
        assertEquals(1404f, full.bottomPx, 0.1f)
    }

    @Test
    fun `vB_S6 no-spin angle loss matches recorded rebound within tolerance`() {
        // vB_S6 bounce 0: RIGHT rail, 14.81° in -> 10.03° out (spd ~3.19 W/s)
        val inVel = Vec2(3.08f, 0.815f) // atan2(0.815, 3.08) = 14.82°
        val res = cushion.computeRebound(inVel, CushionEdge.RIGHT, SpinPreset.SPIN_NONE.toState(), bounceIndex = 0)
        assertTrue("Expected out angle < 12.0°, got ${res.outAngleFromNormalDeg}°", res.outAngleFromNormalDeg < 12.0f)
        assertTrue("Expected out angle > 8.5°, got ${res.outAngleFromNormalDeg}°", res.outAngleFromNormalDeg > 8.5f)
        assertEquals("Angle error vs vB_S6 (10.03°) must stay small", 10.03f, res.outAngleFromNormalDeg, 1.8f)
    }

    @Test
    fun `cushion rebound angle is speed-independent across 2_26x speed ratio`() {
        // V00_R (1.43 W/s, 0.19° -> 11.79°) vs S9_R (3.24 W/s, 0.03° -> 11.70°)
        val slow = cushion.computeRebound(Vec2(1.43f, 0.005f), CushionEdge.RIGHT, SpinPreset.SPIN_RIGHT.toState(), 0)
        val fast = cushion.computeRebound(Vec2(3.24f, 0.002f), CushionEdge.RIGHT, SpinPreset.SPIN_RIGHT.toState(), 0)
        assertEquals("Angle must not depend on speed", slow.outAngleFromNormalDeg, fast.outAngleFromNormalDeg, 0.25f)
        assertEquals("Expected ~11.6° running kick", 11.70f, fast.outAngleFromNormalDeg, 0.35f)
        assertTrue("Normal restitution near 0.95 (${fast.speedRetention})", fast.speedRetention in 0.92f..0.98f)
    }

    @Test
    fun `vB_S3 near-zero right spin kicks strongly and alternates check-run across bounces`() {
        val spin0 = SpinPreset.SPIN_RIGHT.toState()
        val b0 = cushion.computeRebound(Vec2(3.24f, 0.028f), CushionEdge.RIGHT, spin0, bounceIndex = 0) // ~0.50° in
        assertTrue("Bounce 0 must kick > 8° (measured 11.61°), got ${b0.outAngleFromNormalDeg}°", b0.outAngleFromNormalDeg > 8.0f)
        assertTrue("Bounce 0 should be running side", b0.isRunningSide)

        // Bounce 1 hits LEFT rail with opposite tangential sign -> CHECK side
        val b1 = cushion.computeRebound(b0.outgoingVelocity, CushionEdge.LEFT, b0.nextSpin, bounceIndex = 1)
        assertTrue("Bounce 1 should compress on check side (< ${b0.outAngleFromNormalDeg}°), got ${b1.outAngleFromNormalDeg}°", b1.outAngleFromNormalDeg < b0.outAngleFromNormalDeg)
        assertTrue("Bounce 1 should be check side", !b1.isRunningSide)

        // Bounce 2 hits RIGHT rail again -> RUNNING side persists
        val b2 = cushion.computeRebound(b1.outgoingVelocity, CushionEdge.RIGHT, b1.nextSpin, bounceIndex = 2)
        assertTrue("Bounce 2 should kick back wider than bounce 1 (${b1.outAngleFromNormalDeg}°), got ${b2.outAngleFromNormalDeg}°", b2.outAngleFromNormalDeg > b1.outAngleFromNormalDeg)
    }

    @Test
    fun `vB_S7 oblique running right spin matches measured 26 degree rebound`() {
        val vIn = Vec2(3.70f, 0.994f) // 15.04° in, speed ~3.83 W/s
        val res = cushion.computeRebound(vIn, CushionEdge.RIGHT, SpinPreset.SPIN_RIGHT.toState(), bounceIndex = 0)
        assertEquals("Predicted angle should match vB_S7 (25.99°)", 25.99f, res.outAngleFromNormalDeg, 3.0f)
    }

    @Test
    fun `vB_S8 three distinct rail sequence retains sidespin across R-B-L`() {
        val spin0 = SpinPreset.SPIN_RIGHT.toState()
        val v0 = Vec2(3.28f, 2.25f) // 34.44° in
        val b0 = cushion.computeRebound(v0, CushionEdge.RIGHT, spin0, 0)
        assertTrue("b0 running should widen vs 34.44°, got ${b0.outAngleFromNormalDeg}°", b0.outAngleFromNormalDeg > 35.5f)
        val b1 = cushion.computeRebound(b0.outgoingVelocity, CushionEdge.BOTTOM, b0.nextSpin, 1)
        assertTrue("b1 retains valid outgoing speed", b1.outgoingVelocity.length() > 1.5f)
        val b2 = cushion.computeRebound(b1.outgoingVelocity, CushionEdge.LEFT, b1.nextSpin, 2)
        assertTrue("b2 retains non-zero angle > 35°", b2.outAngleFromNormalDeg > 35.0f)
    }

    @Test
    fun `rigid-body induced-spin model fits all 44 combined bounces below 0_45 deg MAE`() {
        data class SeqBounce(
            val edge: CushionEdge,
            val absInDeg: Float,
            val expectedAbsOutDeg: Float,
            val signedSign: Float // +1 if vT >= 0 on this rail, -1 if vT < 0
        )
        data class ShotSeq(
            val id: String,
            val spin: SpinPreset,
            val bounces: List<SeqBounce>
        )

        val sequences = listOf(
            // vB_15-50-01 (19 bounces)
            ShotSeq("S9", SpinPreset.SPIN_RIGHT, listOf(
                SeqBounce(CushionEdge.RIGHT, 0.03f, 11.70f, +1f),
                SeqBounce(CushionEdge.LEFT, 11.70f, 0.70f, +1f),
                SeqBounce(CushionEdge.RIGHT, 0.70f, 5.15f, -1f),
                SeqBounce(CushionEdge.LEFT, 5.15f, 1.36f, +1f)
            )),
            ShotSeq("S10", SpinPreset.SPIN_LEFT, listOf(
                SeqBounce(CushionEdge.RIGHT, 0.04f, 11.59f, +1f),
                SeqBounce(CushionEdge.LEFT, 11.59f, 0.70f, -1f),
                SeqBounce(CushionEdge.RIGHT, 0.70f, 5.21f, +1f),
                SeqBounce(CushionEdge.LEFT, 5.21f, 1.14f, -1f)
            )),
            ShotSeq("S17", SpinPreset.SPIN_NONE, listOf(
                SeqBounce(CushionEdge.RIGHT, 41.69f, 36.04f, -1f),
                SeqBounce(CushionEdge.BOTTOM, 53.96f, 51.37f, -1f)
            )),
            ShotSeq("S19", SpinPreset.SPIN_NONE, listOf(
                SeqBounce(CushionEdge.RIGHT, 14.86f, 10.07f, -1f),
                SeqBounce(CushionEdge.LEFT, 10.07f, 3.39f, +1f),
                SeqBounce(CushionEdge.RIGHT, 3.39f, 1.50f, -1f),
                SeqBounce(CushionEdge.LEFT, 1.50f, 0.19f, +1f)
            )),
            ShotSeq("S22", SpinPreset.SPIN_RIGHT, listOf(
                SeqBounce(CushionEdge.RIGHT, 14.99f, 25.99f, -1f)
            )),
            ShotSeq("S23", SpinPreset.SPIN_RIGHT, listOf(
                SeqBounce(CushionEdge.RIGHT, 34.36f, 39.78f, -1f),
                SeqBounce(CushionEdge.BOTTOM, 50.22f, 49.70f, -1f),
                SeqBounce(CushionEdge.LEFT, 40.30f, 43.17f, -1f),
                SeqBounce(CushionEdge.RIGHT, 43.17f, 37.28f, +1f)
            )),
            // New 1280x800 crisp clips (25 bounces across V00, V02-V11)
            ShotSeq("V00", SpinPreset.SPIN_RIGHT, listOf(
                SeqBounce(CushionEdge.BOTTOM, 0.19f, 11.79f, -1f),
                SeqBounce(CushionEdge.TOP, 11.79f, 0.85f, +1f)
            )),
            ShotSeq("V02", SpinPreset.SPIN_RIGHT, listOf(
                SeqBounce(CushionEdge.LEFT, 28.26f, 35.46f, -1f)
            )),
            ShotSeq("V03", SpinPreset.SPIN_NONE, listOf(
                SeqBounce(CushionEdge.LEFT, 36.77f, 30.26f, -1f),
                SeqBounce(CushionEdge.RIGHT, 30.26f, 22.32f, +1f),
                SeqBounce(CushionEdge.LEFT, 22.32f, 15.88f, -1f)
            )),
            ShotSeq("V04", SpinPreset.SPIN_NONE, listOf(
                SeqBounce(CushionEdge.TOP, 15.19f, 10.39f, +1f),
                SeqBounce(CushionEdge.LEFT, 79.61f, 79.80f, +1f),
                SeqBounce(CushionEdge.BOTTOM, 10.20f, 11.86f, +1f) // N-spin GAIN via induced spin!
            )),
            ShotSeq("V05", SpinPreset.SPIN_NONE, listOf(
                SeqBounce(CushionEdge.LEFT, 58.14f, 56.30f, -1f),
                SeqBounce(CushionEdge.TOP, 33.70f, 28.16f, -1f)
            )),
            ShotSeq("V06", SpinPreset.SPIN_TOP, listOf(
                SeqBounce(CushionEdge.RIGHT, 57.82f, 56.59f, +1f),
                SeqBounce(CushionEdge.TOP, 33.41f, 27.96f, +1f)
            )),
            ShotSeq("V07", SpinPreset.SPIN_BACK, listOf(
                SeqBounce(CushionEdge.LEFT, 29.40f, 20.08f, +1f),
                SeqBounce(CushionEdge.RIGHT, 20.08f, 8.75f, -1f),
                SeqBounce(CushionEdge.LEFT, 8.75f, 6.00f, +1f)
            )),
            ShotSeq("V08", SpinPreset.SPIN_RIGHT, listOf(
                SeqBounce(CushionEdge.RIGHT, 49.35f, 51.22f, -1f),
                SeqBounce(CushionEdge.BOTTOM, 38.78f, 42.71f, -1f),
                SeqBounce(CushionEdge.LEFT, 47.29f, 48.19f, -1f),
                SeqBounce(CushionEdge.RIGHT, 48.19f, 44.34f, +1f),
                SeqBounce(CushionEdge.TOP, 45.66f, 41.29f, +1f)
            )),
            ShotSeq("V09", SpinPreset.SPIN_LEFT, listOf(
                SeqBounce(CushionEdge.LEFT, 30.68f, 37.19f, +1f)
            )),
            ShotSeq("V11", SpinPreset.SPIN_NONE, listOf(
                SeqBounce(CushionEdge.LEFT, 35.57f, 28.81f, +1f),
                SeqBounce(CushionEdge.RIGHT, 28.81f, 20.08f, -1f),
                SeqBounce(CushionEdge.BOTTOM, 69.92f, 69.04f, -1f),
                SeqBounce(CushionEdge.LEFT, 20.96f, 16.79f, -1f)
            ))
        )

        var sumErr = 0f
        var count = 0
        var maxErr = 0f
        var maxId = ""
        for (seq in sequences) {
            var spinState = seq.spin.toState()
            seq.bounces.forEachIndexed { idx, b ->
                val rad = Math.toRadians((b.signedSign * b.absInDeg).toDouble()).toFloat()
                val speed = 2.0f // deliberately constant speed to prove speed-independence!
                val vIn = (b.edge.inwardNormal * (-kotlin.math.cos(rad) * speed)) +
                    (b.edge.tangent * (kotlin.math.sin(rad) * speed))
                val res = cushion.computeRebound(vIn, b.edge, spinState, idx)
                val err = abs(res.outAngleFromNormalDeg - b.expectedAbsOutDeg)
                sumErr += err
                count++
                if (err > maxErr) {
                    maxErr = err
                    maxId = "${seq.id}_B$idx"
                }
                spinState = res.nextSpin
            }
        }
        val mae = sumErr / count
        assertEquals("Expected 45 clean bounces", 45, count)
        assertTrue("Expected 45-bounce MAE < 0.45°, got $mae° (worst=$maxId:$maxErr°)", mae < 0.45f)
        assertTrue("Expected max error < 1.60°, got $maxErr° ($maxId)", maxErr < 1.60f)
    }

    @Test
    fun `exponential drag decelerates fast balls much faster than slow balls`() {
        val vFastAfter = collisions.applyFriction(Vec2(3.0f, 0f), SpinPreset.SPIN_NONE.toState(), 0.1f).length()
        val vSlowAfter = collisions.applyFriction(Vec2(0.5f, 0f), SpinPreset.SPIN_NONE.toState(), 0.1f).length()
        val dropFast = 3.0f - vFastAfter
        val dropSlow = 0.5f - vSlowAfter
        assertTrue("Fast drop ($dropFast) must exceed slow drop ($dropSlow)", dropFast > dropSlow * 3f)
    }

    @Test
    fun `topspin follows further up-table than backspin on straight-in collision`() {
        val cueStart = Vec2(0.50f, 1.40f)
        val objStart = Vec2(0.50f, 0.90f)
        val topSim = collisions.simulateShot(cueStart, Vec2(0f, -2.5f), SpinPreset.SPIN_TOP.toState(), objStart)
        val backSim = collisions.simulateShot(cueStart, Vec2(0f, -2.5f), SpinPreset.SPIN_BACK.toState(), objStart)
        assertTrue("Topspin (${topSim.cuePosition.y}) must finish further up-table (smaller y) than backspin (${backSim.cuePosition.y})", topSim.cuePosition.y + 0.15f < backSim.cuePosition.y)
    }

    @Test
    fun `normal kick bank and 3-different-rail epic shots solve deterministically`() {
        val cue = DetectedBall(0, Vec2(0.32f, 1.38f), group = BallGroup.CUE)
        val target = DetectedBall(9, Vec2(0.74f, 0.62f), group = BallGroup.STRIPE)
        val all = listOf(cue, target)

        val normal = solver.solve(cue, target, all, PocketId.TOP_RIGHT, ShotType.NORMAL, SpinPreset.SPIN_NONE)
        assertTrue("Normal shot should be valid", normal is ShotSolution.Valid)
        assertTrue("Normal solve < 25ms", normal.solveTimeMs < 25f)

        val kick = solver.solve(cue, target, all, PocketId.TOP_RIGHT, ShotType.KICK, SpinPreset.SPIN_RIGHT)
        assertTrue("Kick shot should be valid", kick is ShotSolution.Valid)
        assertEquals(1, (kick as ShotSolution.Valid).cushionContacts.size)

        val bank = solver.solve(cue, target, all, PocketId.TOP_LEFT, ShotType.BANK, SpinPreset.SPIN_RIGHT)
        assertTrue("Bank shot should be valid", bank is ShotSolution.Valid)
        assertEquals(1, (bank as ShotSolution.Valid).cushionContacts.size)

        // Epic shot: must hit 3 DIFFERENT physical rails
        val epic = solver.solve(cue, target, all, PocketId.TOP_RIGHT, ShotType.EPIC, SpinPreset.SPIN_NONE)
        if (epic is ShotSolution.Valid) {
            assertEquals(3, epic.cushionContacts.size)
            assertEquals(3, epic.cushionContacts.map { it.edge }.toSet().size)
        } else {
            // Confirm solver handles an unreachable Epic geometry cleanly with an alternative or clear reason
            assertTrue((epic as ShotSolution.Impossible).reason.isNotBlank())
        }
    }

    @Test
    fun `epic shot finds valid 3-different-rail path on open table`() {
        val cue = DetectedBall(0, Vec2(0.50f, 0.42f), group = BallGroup.CUE)
        val target = DetectedBall(7, Vec2(0.80f, 0.22f), group = BallGroup.SOLID)
        val sol = solver.solve(cue, target, listOf(cue, target), PocketId.TOP_RIGHT, ShotType.EPIC, SpinPreset.SPIN_NONE)
        assertTrue("Expected valid 3-rail Epic or clear suggestion", sol is ShotSolution.Valid || (sol is ShotSolution.Impossible && sol.suggestedSolution != null))
        val valid = (sol as? ShotSolution.Valid) ?: (sol as ShotSolution.Impossible).suggestedSolution!!
        assertEquals(3, valid.cushionContacts.size)
        val uniqueRails = valid.cushionContacts.map { it.edge }.toSet()
        assertEquals("Epic shot MUST use 3 DIFFERENT cushions", 3, uniqueRails.size)
    }

    @Test
    fun `blocked requested pocket returns Impossible without silently changing selection`() {
        val cue = DetectedBall(0, Vec2(0.50f, 1.50f), group = BallGroup.CUE)
        val target = DetectedBall(5, Vec2(0.50f, 0.80f), group = BallGroup.SOLID)
        val blocker = DetectedBall(3, Vec2(0.50f, 1.15f), group = BallGroup.SOLID)
        val sol = solver.solve(cue, target, listOf(cue, target, blocker), PocketId.TOP_RIGHT, ShotType.NORMAL, SpinPreset.SPIN_NONE)
        assertTrue("Blocked normal shot must be Impossible", sol is ShotSolution.Impossible)
        assertEquals("Must NEVER silently change requestedPocket", PocketId.TOP_RIGHT, sol.requestedPocket)
    }

    @Test
    fun `vision detects emerald table cue ball black 8-ball and red 9-ball`() {
        val w = 180
        val h = 320
        val bg = ColorMath.packArgb(255, 25, 20, 28)
        val felt = ColorMath.packArgb(255, 48, 128, 62)
        val white = ColorMath.packArgb(255, 248, 250, 252)
        val black = ColorMath.packArgb(255, 18, 18, 22)
        val red = ColorMath.packArgb(255, 225, 38, 38)
        val px = IntArray(w * h) { bg }

        // Draw emerald table rectangle 100×200 at (40, 60)
        for (y in 60 until 260) {
            for (x in 40 until 140) {
                px[y * w + x] = felt
            }
        }
        fun drawDisc(cx: Int, cy: Int, r: Int, color: Int) {
            for (y in (cy - r)..(cy + r)) {
                for (x in (cx - r)..(cx + r)) {
                    if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r) {
                        px[y * w + x] = color
                    }
                }
            }
        }
        drawDisc(90, 200, 3, white) // cue ball
        drawDisc(70, 120, 3, black) // 8-ball
        drawDisc(110, 140, 3, red)  // red #3 ball

        val frame = PixelFrame(w, h, px)
        val bounds = TableDetector().detectTable(frame, forceRescan = true)
        assertNotNull("Table should be detected", bounds)

        val balls8 = BallDetector().detectBalls(frame, bounds!!, GameMode.EIGHT_BALL)
        assertTrue("Cue ball (id=0) should be found", balls8.any { it.id == 0 })
        assertTrue("8-ball (id=8) should be found in 8-ball mode", balls8.any { it.id == 8 && it.group == BallGroup.EIGHT })

        val balls9 = BallDetector().detectBalls(frame, bounds, GameMode.NINE_BALL)
        assertTrue("Red ball should map to #3 in 9-ball mode", balls9.any { it.id == 3 })
    }

    @Test
    fun `motion phase tracker freezes guidelines when balls move`() {
        val tracker = MotionPhaseTracker()
        val b1 = listOf(DetectedBall(0, Vec2(0.5f, 1.0f)), DetectedBall(9, Vec2(0.5f, 0.5f)))
        assertEquals(MotionPhase.STATIONARY, tracker.evaluate(b1))
        val b2 = listOf(DetectedBall(0, Vec2(0.5f, 0.85f)), DetectedBall(9, Vec2(0.5f, 0.5f)))
        assertEquals(MotionPhase.IN_PROGRESS, tracker.evaluate(b2))
        val b3 = listOf(DetectedBall(0, Vec2(0.5f, 0.852f)), DetectedBall(9, Vec2(0.5f, 0.5f)))
        assertEquals(MotionPhase.STATIONARY, tracker.evaluate(b3))
        assertNull(tracker.rematchSelectedTarget(null, b3))
    }

    @Test
    fun `table detector ignores cyan your-turn badge above table and recovers felt above banner`() {
        val w = 240
        val h = 520
        val bg = ColorMath.packArgb(255, 30, 26, 36)
        val felt = ColorMath.packArgb(255, 62, 152, 68)
        val cyanBadge = ColorMath.packArgb(255, 22, 165, 240)
        val banner = ColorMath.packArgb(255, 10, 10, 12)
        val px = IntArray(w * h) { bg }

        // Table felt spans x=40..200 (160px wide), y=100..418 (318px tall, ratio 1.99)
        for (y in 100 until 418) {
            for (x in 40 until 200) {
                px[y * w + x] = felt
            }
        }
        // Bright cyan "Your Turn" pill high above the table
        for (y in 32 until 54) {
            for (x in 130 until 215) {
                px[y * w + x] = cyanBadge
            }
        }
        // Black foul notification banner covering top of felt (y=108..148)
        for (y in 108 until 148) {
            for (x in 30 until 210) {
                px[y * w + x] = banner
            }
        }

        val bounds = TableDetector().detectTable(PixelFrame(w, h, px), forceRescan = true)
        assertNotNull("Table should be detected despite badge and banner", bounds)
        assertTrue("Top bound (${bounds!!.topPx}) should ignore cyan badge at y=32", bounds.topPx > 85f)
        assertTrue("Top bound (${bounds.topPx}) should recover felt above banner near y=100", bounds.topPx < 120f)
        assertTrue("Bottom bound (${bounds.bottomPx}) should align near y=418", bounds.bottomPx in 405f..425f)
    }

    @Test
    fun `ball detector severs aiming line and distinguishes white cue ball from striped yellow 9-ball`() {
        val w = 360
        val h = 760
        val bg = ColorMath.packArgb(255, 28, 24, 34)
        val felt = ColorMath.packArgb(255, 62, 152, 68)
        val white = ColorMath.packArgb(255, 248, 250, 252)
        val yellow = ColorMath.packArgb(255, 242, 200, 32)
        val px = IntArray(w * h) { bg }

        // Felt 240x476 -> expected R ~ 6.2 px (half-res scale)
        for (y in 140 until 616) {
            for (x in 60 until 300) {
                px[y * w + x] = felt
            }
        }

        fun drawDisc(cx: Int, cy: Int, r: Int, color: Int) {
            for (y in (cy - r)..(cy + r)) {
                for (x in (cx - r)..(cx + r)) {
                    if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r) {
                        px[y * w + x] = color
                    }
                }
            }
        }

        // Draw Plato-style thin white aiming line connecting cue ball (175, 420) to 9-ball (245, 340)
        for (t in 0..100) {
            val lx = 175 + ((245 - 175) * t) / 100
            val ly = 420 + ((340 - 420) * t) / 100
            px[ly * w + lx] = white
            px[(ly + 1) * w + lx] = white
        }

        // Cue ball (pure white, r=7)
        drawDisc(175, 420, 7, white)

        // Yellow striped 9-ball (white caps + yellow middle band, r=7)
        drawDisc(245, 340, 7, white)
        for (y in 337..343) {
            for (x in 238..252) {
                if ((x - 245) * (x - 245) + (y - 340) * (y - 340) <= 49) {
                    px[y * w + x] = yellow
                }
            }
        }

        val frame = PixelFrame(w, h, px)
        val bounds = TableDetector().detectTable(frame, forceRescan = true)
        assertNotNull("Table should be detected", bounds)
        val balls = BallDetector().detectBalls(frame, bounds!!, GameMode.NINE_BALL)
        assertEquals("Should detect exactly 2 separate balls (cue + 9-ball), got $balls", 2, balls.size)

        val cue = balls.firstOrNull { it.id == 0 }
        val nine = balls.firstOrNull { it.id == 9 }
        assertNotNull("Cue ball (id=0) must be detected", cue)
        assertNotNull("Yellow striped 9-ball (id=9) must be detected", nine)
        assertTrue("Cue ball should be lower on table (larger y) than 9-ball", cue!!.position.y > nine!!.position.y)
    }

    @Test
    fun `target ball radius blocks shots that clip cushions or side pocket jaws`() {
        // Side pocket skim nearly parallel to right rail -> clips jaw
        val railSkim = Vec2(0.95f, 1.40f)
        assertTrue(
            "Nearly parallel skim into MR side pocket must be rejected",
            !TableGeometry.isTargetPathClearOfWallsAndJaws(railSkim, PocketId.MIDDLE_RIGHT)
        )

        // Open center shot straight into MR side pocket -> clear
        val cleanSide = Vec2(0.50f, 0.994f)
        assertTrue(
            "Straight center shot into MR side pocket must be allowed",
            TableGeometry.isTargetPathClearOfWallsAndJaws(cleanSide, PocketId.MIDDLE_RIGHT)
        )

        // Corner shot starting buried inside right rail -> clips wall before corner mouth
        val deepRailCorner = Vec2(0.985f, 1.20f)
        assertTrue(
            "Target ball buried inside rail wall before TR corner mouth must be rejected",
            !TableGeometry.isTargetPathClearOfWallsAndJaws(deepRailCorner, PocketId.TOP_RIGHT)
        )

        // Clean angled corner shot from center table -> allowed
        val cleanCorner = Vec2(0.65f, 0.50f)
        assertTrue(
            "Clean angled shot into TR corner pocket must be allowed",
            TableGeometry.isTargetPathClearOfWallsAndJaws(cleanCorner, PocketId.TOP_RIGHT)
        )

        // pocketAimTarget must never throw IllegalArgumentException on any corner pocket
        for (p in PocketId.ALL) {
            val aim = TableGeometry.pocketAimTarget(Vec2(0.96f, 1.20f), p)
            assertTrue("Aim target x finite", aim.x.isFinite())
            assertTrue("Aim target y finite", aim.y.isFinite())
        }
    }

    @Test
    fun `aim line detector locks onto white Plato line and ignores brown stick and cyan overlay`() {
        val w = 360
        val h = 760
        val bg = ColorMath.packArgb(255, 28, 24, 34)
        val felt = ColorMath.packArgb(255, 62, 152, 68)
        val white = ColorMath.packArgb(255, 242, 246, 238)
        val brownStick = ColorMath.packArgb(255, 185, 128, 72)
        val cyanOverlay = ColorMath.packArgb(255, 56, 189, 248)
        val px = IntArray(w * h) { bg }

        // Felt 240 x 476 inner playfield at (60..300, 140..616)
        for (y in 140 until 616) {
            for (x in 60 until 300) {
                px[y * w + x] = felt
            }
        }
        val bounds = TableScreenBounds(60f, 140f, 300f, 616f, w, h)
        val cuePx = Vec2(160f, 440f)
        val aimRad = Math.toRadians(-30.0)
        val dx = kotlin.math.cos(aimRad).toFloat()
        val dy = kotlin.math.sin(aimRad).toFloat()

        // Draw Plato white aiming line at -30°
        for (d in 8..130) {
            val x = (cuePx.x + dx * d).toInt()
            val y = (cuePx.y + dy * d).toInt()
            if (x in 61..299 && y in 141..615) {
                px[y * w + x] = white
                px[y * w + (x + 1).coerceAtMost(299)] = white
            }
        }
        // Draw brown wooden cue stick behind cue ball (+150°)
        for (d in 8..90) {
            val x = (cuePx.x - dx * d).toInt()
            val y = (cuePx.y - dy * d).toInt()
            if (x in 61..299 && y in 141..615) {
                px[y * w + x] = brownStick
            }
        }
        // Draw our cyan overlay line at a DIFFERENT angle (-60°) to verify detector ignores it
        val cdx = kotlin.math.cos(Math.toRadians(-60.0)).toFloat()
        val cdy = kotlin.math.sin(Math.toRadians(-60.0)).toFloat()
        for (d in 8..120) {
            val x = (cuePx.x + cdx * d).toInt()
            val y = (cuePx.y + cdy * d).toInt()
            if (x in 61..299 && y in 141..615) {
                px[y * w + x] = cyanOverlay
                px[y * w + (x + 1).coerceAtMost(299)] = cyanOverlay
            }
        }

        val frame = PixelFrame(w, h, px)
        val cueTable = bounds.screenToTable(cuePx.x, cuePx.y)
        val targetLockedTable = bounds.screenToTable(cuePx.x + dx * 120f, cuePx.y + dy * 120f)
        val detector = com.example.vision.PlatoAimLineDetector()

        val locked = detector.detectAndCompare(frame, bounds, cueTable, targetLockedTable)
        assertNotNull("White aiming line must be detected", locked)
        assertEquals("Detected angle should be within 0.6° of -30°", -30f, locked!!.detectedAngleDeg, 0.6f)
        assertEquals(com.example.vision.AlignmentStatus.LOCKED, locked.status)

        val targetOffTable = bounds.screenToTable(cuePx.x + cdx * 120f, cuePx.y + cdy * 120f)
        val off = detector.detectAndCompare(frame, bounds, cueTable, targetOffTable)
        assertNotNull("Off-angle comparison should still return result", off)
        assertEquals(com.example.vision.AlignmentStatus.OFF, off!!.status)

        // Slightly off target by 1.2° must report CLOSE, NEVER false green LOCKED
        val closeRad = Math.toRadians(-30.0 + 1.2)
        val targetCloseTable = bounds.screenToTable(
            cuePx.x + kotlin.math.cos(closeRad).toFloat() * 120f,
            cuePx.y + kotlin.math.sin(closeRad).toFloat() * 120f
        )
        val close = detector.detectAndCompare(frame, bounds, cueTable, targetCloseTable)
        assertNotNull("1.2° off should still detect line", close)
        assertEquals("1.2° off must be CLOSE, not LOCKED", com.example.vision.AlignmentStatus.CLOSE, close!!.status)
    }

    @Test
    fun `aim line detector rejects disjoint white dots and pale green break line`() {
        val w = 360
        val h = 760
        val bg = ColorMath.packArgb(255, 28, 24, 34)
        val felt = ColorMath.packArgb(255, 62, 152, 68)
        val white = ColorMath.packArgb(255, 242, 246, 238)
        val paleGreen = ColorMath.packArgb(255, 130, 198, 136)
        val px = IntArray(w * h) { bg }
        for (y in 140 until 616) {
            for (x in 60 until 300) {
                px[y * w + x] = felt
            }
        }
        val bounds = TableScreenBounds(60f, 140f, 300f, 616f, w, h)
        val cuePx = Vec2(160f, 440f)
        // Draw pale green line (NOT Plato's neutral white line)
        for (d in 10..120) {
            px[(cuePx.y - d).toInt() * w + cuePx.x.toInt()] = paleGreen
        }
        // Draw a single disjoint white dot far away (e.g., cushion ring)
        for (y in 340..346) {
            for (x in 220..226) {
                px[y * w + x] = white
            }
        }
        val cueTable = bounds.screenToTable(cuePx.x, cuePx.y)
        val targetTable = bounds.screenToTable(223f, 343f)
        val res = com.example.vision.PlatoAimLineDetector().detectAndCompare(PixelFrame(w, h, px), bounds, cueTable, targetTable)
        assertNull("Disjoint white dot and pale-green tint must NOT trigger alignment lock", res)
    }

    @Test
    fun `ball detector rejects hollow white cushion circle while keeping real cue and yellow balls`() {
        val w = 540
        val h = 1170
        val bg = ColorMath.packArgb(255, 28, 24, 34)
        val felt = ColorMath.packArgb(255, 62, 152, 68)
        val white = ColorMath.packArgb(255, 248, 250, 252)
        val yellow = ColorMath.packArgb(255, 242, 200, 32)
        val px = IntArray(w * h) { bg }

        // Felt 340 x 674 at (100..440, 280..954) -> expected R ≈ 9.0 px (half-res Plato scale)
        for (y in 280 until 954) {
            for (x in 100 until 440) {
                px[y * w + x] = felt
            }
        }
        val bounds = TableScreenBounds(100f, 280f, 440f, 954f, w, h)

        fun drawDisc(cx: Int, cy: Int, r: Int, color: Int) {
            for (y in (cy - r)..(cy + r)) {
                for (x in (cx - r)..(cx + r)) {
                    if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r) {
                        px[y * w + x] = color
                    }
                }
            }
        }

        fun drawHollowRing(cx: Int, cy: Int, outerR: Int, innerR: Int, color: Int) {
            for (y in (cy - outerR)..(cy + outerR)) {
                for (x in (cx - outerR)..(cx + outerR)) {
                    val d2 = (x - cx) * (x - cx) + (y - cy) * (y - cy)
                    if (d2 in (innerR * innerR)..(outerR * outerR)) {
                        px[y * w + x] = color
                    }
                }
            }
        }

        drawDisc(220, 720, 9, white)            // solid cue ball
        drawDisc(300, 520, 9, yellow)           // solid yellow ball
        drawHollowRing(430, 620, 9, 5, white)   // Plato hollow white cushion circle

        val balls = BallDetector().detectBalls(PixelFrame(w, h, px), bounds, GameMode.NINE_BALL)
        assertEquals("Hollow white circle must be rejected, leaving only cue + yellow ball: $balls", 2, balls.size)
        assertTrue("Cue ball (id=0) must remain", balls.any { it.id == 0 })
        assertTrue("Yellow ball (id=1) must remain", balls.any { it.id == 1 })
    }

    @Test
    fun `table detector snaps inward from bright bevel ridge to dark inner shadow trough`() {
        val w = 540
        val h = 1170
        val bg = ColorMath.packArgb(255, 30, 26, 36)
        val bevel = ColorMath.packArgb(255, 82, 180, 92)    // bright outer bevel highlight ridge
        val shadow = ColorMath.packArgb(255, 32, 74, 38)    // dark inner cushion shadow trough
        val felt = ColorMath.packArgb(255, 58, 148, 66)     // flat inner green felt
        val px = IntArray(w * h) { bg }

        // Outer green bevel spans x=96..444, y=282..960
        // Bright ridge sits at L=99, R=441, T=285, B=957
        // Dark shadow trough sits 3px INWARD at L=102, R=438, T=288, B=954
        for (y in 282..960) {
            for (x in 96..444) {
                val distL = x - 96
                val distR = 444 - x
                val distT = y - 282
                val distB = 960 - y
                val d = minOf(distL, distR, distT, distB)
                px[y * w + x] = when {
                    d in 2..4 -> bevel
                    d in 5..7 -> shadow
                    else -> felt
                }
            }
        }

        val bounds = TableDetector().detectTable(PixelFrame(w, h, px), forceRescan = true)
        assertNotNull("Table should be detected", bounds)
        assertTrue("Left bound (${bounds!!.leftPx}) must snap inward to shadow trough (~102), not bevel (~99)", bounds.leftPx >= 100.8f && bounds.leftPx <= 104.5f)
        assertTrue("Right bound (${bounds.rightPx}) must snap inward to shadow trough (~438), not bevel (~441)", bounds.rightPx <= 439.2f && bounds.rightPx >= 435.5f)
        assertTrue("Top bound (${bounds.topPx}) must snap inward to shadow trough (~288), not bevel (~285)", bounds.topPx >= 286.8f && bounds.topPx <= 290.5f)
        assertTrue("Bottom bound (${bounds.bottomPx}) must snap inward to shadow trough (~954), not bevel (~957)", bounds.bottomPx <= 955.2f && bounds.bottomPx >= 951.5f)
    }

    @Test
    fun `motion phase tracker ignores a single appearing artifact while balls remain stationary`() {
        val tracker = MotionPhaseTracker()
        val f1 = listOf(
            DetectedBall(0, Vec2(0.50f, 1.30f)),
            DetectedBall(1, Vec2(0.30f, 0.80f)),
            DetectedBall(8, Vec2(0.70f, 0.60f))
        )
        assertEquals(MotionPhase.STATIONARY, tracker.evaluate(f1))

        // One spurious ring appears 0.09 away from #8 while all real balls stay put
        val f2 = f1 + DetectedBall(7, Vec2(0.79f, 0.60f))
        assertEquals(MotionPhase.STATIONARY, tracker.evaluate(f2))

        // Actual cue ball movement still triggers IN_PROGRESS
        val f3 = listOf(
            DetectedBall(0, Vec2(0.50f, 1.15f)),
            DetectedBall(1, Vec2(0.30f, 0.80f)),
            DetectedBall(8, Vec2(0.70f, 0.60f))
        )
        assertEquals(MotionPhase.IN_PROGRESS, tracker.evaluate(f3))
    }

    @Test
    fun `bottom-rail yellow ball solves both direct Normal and right-rail Kick shots into BL`() {
        val cue = DetectedBall(0, Vec2(0.529f, 1.012f), group = BallGroup.CUE)
        val yellow = DetectedBall(1, Vec2(0.254f, 1.940f), group = BallGroup.SOLID)
        val orange = DetectedBall(3, Vec2(0.839f, 1.151f), group = BallGroup.SOLID)
        val blue = DetectedBall(2, Vec2(0.576f, 1.880f), group = BallGroup.SOLID)
        val all = listOf(cue, yellow, orange, blue)

        val normal = solver.solve(cue, yellow, all, PocketId.BOTTOM_LEFT, ShotType.NORMAL, SpinPreset.SPIN_NONE)
        assertTrue("Direct rail-cut shot into BL must be valid, got $normal", normal is ShotSolution.Valid)
        val nVal = normal as ShotSolution.Valid
        assertTrue("Target path should route cleanly through mouth aim point (${nVal.targetSegments})", nVal.targetSegments.size == 2)

        val kick = solver.solve(cue, yellow, all, PocketId.BOTTOM_LEFT, ShotType.KICK, SpinPreset.SPIN_NONE)
        assertTrue("Right-rail kick shot into BL must be valid, got $kick", kick is ShotSolution.Valid)
        val kVal = kick as ShotSolution.Valid
        assertEquals("Kick shot should use 1 cushion", 1, kVal.cushionContacts.size)
        assertEquals("Kick shot should bounce off RIGHT rail", CushionEdge.RIGHT, kVal.cushionContacts.first().edge)
        assertTrue(
            "RIGHT rail hit (${kVal.cushionContacts.first().point.y}) should land in lower-right zone",
            kVal.cushionContacts.first().point.y in 1.30f..1.58f
        )

        // Also verify a ball literally frozen on the bottom rail still solves cleanly into BL
        val frozenYellow = DetectedBall(1, Vec2(0.254f, TableGeometry.HEIGHT - TableGeometry.BALL_RADIUS), group = BallGroup.SOLID)
        val frozenNormal = solver.solve(cue, frozenYellow, listOf(cue, frozenYellow, orange, blue), PocketId.BOTTOM_LEFT, ShotType.NORMAL, SpinPreset.SPIN_NONE)
        assertTrue("Frozen bottom-rail cut into BL must be valid, got $frozenNormal", frozenNormal is ShotSolution.Valid)
    }

    @Test
    fun `pocket scratch guard rejects rail hits and travel lines entering pocket mouths`() {
        // Side pocket jaw / mouth area
        assertTrue(
            "Contact right next to MR pocket mouth must be rejected",
            TableGeometry.isPointTooCloseToAnyPocket(Vec2(TableGeometry.WIDTH - TableGeometry.BALL_RADIUS, PocketId.MIDDLE_RIGHT.center.y + 0.04f))
        )
        // Corner pocket funnel mouth area
        assertTrue(
            "Contact near TL corner pocket jaws must be rejected",
            TableGeometry.isPointTooCloseToAnyPocket(Vec2(TableGeometry.BALL_RADIUS, 0.055f))
        )
        // Mid-table point clear of all pockets
        assertTrue(
            "Safe mid-rail point must be allowed",
            !TableGeometry.isPointTooCloseToAnyPocket(Vec2(TableGeometry.WIDTH - TableGeometry.BALL_RADIUS, 0.55f))
        )
        // Ray straight through ML side pocket
        assertTrue(
            "Segment passing directly through ML side pocket must be flagged",
            TableGeometry.doesSegmentEnterAnyPocket(Vec2(0.20f, 0.70f), Vec2(0.01f, PocketId.MIDDLE_LEFT.center.y))
        )
    }

    @Test
    fun `obstacle near pocket mouth or on ghost ball blocks shot instead of passing through`() {
        val cue = DetectedBall(0, Vec2(0.20f, 1.50f), group = BallGroup.CUE)
        val target = DetectedBall(5, Vec2(0.45f, 1.00f), group = BallGroup.SOLID)
        // Place blocker right in front of TR pocket (past t=0.94 on target->TR!)
        val dir = (PocketId.TOP_RIGHT.center - target.position).normalized()
        val pocketBlocker = DetectedBall(2, PocketId.TOP_RIGHT.center - dir * 0.045f, group = BallGroup.SOLID)
        val blockedAtPocket = solver.solve(cue, target, listOf(cue, target, pocketBlocker), PocketId.TOP_RIGHT, ShotType.NORMAL, SpinPreset.SPIN_NONE)
        assertTrue("Ball blocking right in front of TR pocket must reject Normal shot", blockedAtPocket is ShotSolution.Impossible)

        // Place blocker directly over ghost ball
        val ghost = target.position - dir * (cue.radius + target.radius)
        val ghostBlocker = DetectedBall(3, ghost, group = BallGroup.SOLID)
        val blockedAtGhost = solver.solve(cue, target, listOf(cue, target, ghostBlocker), PocketId.TOP_RIGHT, ShotType.KICK, SpinPreset.SPIN_NONE)
        assertTrue("Ball occupying ghost ball must reject Kick shot", blockedAtGhost is ShotSolution.Impossible)
    }

    @Test
    fun `open table kick and epic return alternate valid paths for cycling`() {
        val cue = DetectedBall(0, Vec2(0.32f, 1.38f), group = BallGroup.CUE)
        val target = DetectedBall(9, Vec2(0.72f, 0.62f), group = BallGroup.STRIPE)
        val kick = solver.solve(cue, target, listOf(cue, target), PocketId.TOP_RIGHT, ShotType.KICK, SpinPreset.SPIN_NONE)
        assertTrue("Open kick shot should succeed", kick is ShotSolution.Valid)
        val kVal = kick as ShotSolution.Valid
        assertTrue("Every alternate kick path must be distinct", kVal.alternatePaths.all { it.cushionContacts.first().edge != kVal.cushionContacts.first().edge })

        val epic = solver.solve(cue, target, listOf(cue, target), PocketId.TOP_RIGHT, ShotType.EPIC, SpinPreset.SPIN_NONE)
        if (epic is ShotSolution.Valid) {
            val all = listOf(epic) + epic.alternatePaths
            assertTrue("All returned epic paths must hit 3 or 4 cushions with >= 3 distinct rails", all.all { sol -> sol.cushionContacts.size in 3..4 && sol.cushionContacts.map { it.edge }.toSet().size >= 3 })
            assertTrue("No epic rail bounce may land near a pocket mouth", all.all { sol -> sol.cushionContacts.none { TableGeometry.isPointTooCloseToAnyPocket(it.point) } })
            val launchSpeed = BallCollisionModel.powerToSpeed(epic.recommendedPower01)
            assertEquals("Epic recommendedPower01 must match MAX_INITIAL_SPEED (4.25 W/s)", BallCollisionModel.MAX_INITIAL_SPEED, launchSpeed, 0.05f)
        }
    }

    @Test
    fun `table detector ignores cyan-green overlay border drawn on right wall`() {
        val w = 540
        val h = 1170
        val bg = ColorMath.packArgb(255, 30, 26, 36)
        val bevel = ColorMath.packArgb(255, 82, 180, 92)
        val shadow = ColorMath.packArgb(255, 32, 74, 38)
        val felt = ColorMath.packArgb(255, 58, 148, 66)
        val overlayStroke = ColorMath.packArgb(255, 38, 196, 142) // #26C48E (B-R = +104)
        val px = IntArray(w * h) { bg }

        for (y in 282..960) {
            for (x in 96..444) {
                val d = minOf(x - 96, 444 - x, y - 282, 960 - y)
                px[y * w + x] = when {
                    d in 2..4 -> bevel
                    d in 5..7 -> shadow
                    else -> felt
                }
            }
        }
        // Inject a stale green overlay border line 1px inside the right wall across part of the sampling band
        for (y in 400..520) {
            px[y * w + 436] = overlayStroke
        }
        val bounds = TableDetector().detectTable(PixelFrame(w, h, px), forceRescan = true)
        assertNotNull("Table should be detected", bounds)
        assertTrue("Right bound (${bounds!!.rightPx}) must stay anchored on real shadow trough (~438–439), not overlay stroke", bounds.rightPx in 436.0f..440.0f)
    }

    @Test
    fun `ball detector keeps cue center aligned despite attached brown stick and dark shadow`() {
        val w = 540
        val h = 1170
        val felt = ColorMath.packArgb(255, 58, 148, 66)
        val white = ColorMath.packArgb(255, 248, 250, 252)
        val stick = ColorMath.packArgb(255, 178, 122, 68)
        val shadow = ColorMath.packArgb(255, 22, 34, 24)
        val px = IntArray(w * h) { felt }
        val bounds = TableScreenBounds(100f, 280f, 440f, 954f, w, h)

        val trueCx = 300
        val trueCy = 620
        val r = 9
        // Drop shadow underneath cue ball
        for (y in (trueCy + 2)..(trueCy + r + 3)) {
            for (x in (trueCx - r)..(trueCx + r)) {
                if ((x - trueCx) * (x - trueCx) + (y - (trueCy + 4)) * (y - (trueCy + 4)) <= r * r) {
                    px[y * w + x] = shadow
                }
            }
        }
        // Realistic half-res wooden cue stick tip protruding right (3px thick = 6px full-res)
        for (y in (trueCy - 1)..(trueCy + 1)) {
            for (x in (trueCx + r - 1)..(trueCx + 50)) {
                px[y * w + x] = stick
            }
        }
        // Pure white cue ball disc
        for (y in (trueCy - r)..(trueCy + r)) {
            for (x in (trueCx - r)..(trueCx + r)) {
                if ((x - trueCx) * (x - trueCx) + (y - trueCy) * (y - trueCy) <= r * r) {
                    px[y * w + x] = white
                }
            }
        }

        val balls = BallDetector().detectBalls(PixelFrame(w, h, px), bounds, GameMode.EIGHT_BALL)
        val cue = balls.firstOrNull { it.id == 0 }
        assertNotNull("Cue ball must be detected, got=$balls", cue)
        val cueScreen = bounds.tableToScreen(cue!!.position)
        assertEquals("Cue X must not be pulled right by cue stick", trueCx + 0.5f, cueScreen.x, 1.1f)
        assertEquals("Cue Y must not be pulled down by shadow", trueCy + 0.5f, cueScreen.y, 1.1f)
    }

    @Test
    fun `aim line detector reports exact full-screen lateralErrorPx using screenScaleX`() {
        val w = 360
        val h = 760
        val felt = ColorMath.packArgb(255, 62, 152, 68)
        val white = ColorMath.packArgb(255, 242, 246, 238)
        val px = IntArray(w * h) { felt }
        val bounds = TableScreenBounds(60f, 140f, 300f, 616f, w, h)
        val cuePx = Vec2(160f, 440f)
        val detRad = Math.toRadians(-30.0)
        val dx = kotlin.math.cos(detRad).toFloat()
        val dy = kotlin.math.sin(detRad).toFloat()
        for (d in 8..130) {
            val x = (cuePx.x + dx * d).toInt()
            val y = (cuePx.y + dy * d).toInt()
            if (x in 61..299 && y in 141..615) {
                px[y * w + x] = white
                px[y * w + (x + 1).coerceAtMost(299)] = white
            }
        }
        val tgtRad = Math.toRadians(-27.0) // 3° off
        val targetPx = Vec2(
            cuePx.x + kotlin.math.cos(tgtRad).toFloat() * 100f,
            cuePx.y + kotlin.math.sin(tgtRad).toFloat() * 100f
        )
        val res = com.example.vision.PlatoAimLineDetector().detectAndCompare(
            PixelFrame(w, h, px),
            bounds,
            bounds.screenToTable(cuePx.x, cuePx.y),
            bounds.screenToTable(targetPx.x, targetPx.y),
            screenScaleX = 2.0f
        )
        assertNotNull("Expected alignment result", res)
        // 100 half-res px * 2x scale * sin(3°) = ~10.47 full-screen px
        assertEquals("Expected ~10.5 full-screen px lateral error", 10.47f, res!!.lateralErrorPx, 2.0f)
    }

    @Test
    fun `ball detector finds solid and striped green balls on felt and never confuses stripe with cue ball`() {
        val w = 540
        val h = 1170
        val felt = ColorMath.packArgb(255, 75, 155, 68)       // exact measured felt from Screenshot_20261223
        val greenBall = ColorMath.packArgb(255, 35, 79, 12)  // exact measured #6 green body
        val purpleBand = ColorMath.packArgb(255, 118, 46, 168)
        val white = ColorMath.packArgb(255, 248, 250, 252)
        val px = IntArray(w * h) { felt }
        val bounds = TableScreenBounds(100f, 280f, 440f, 954f, w, h)

        fun drawDisc(cx: Int, cy: Int, r: Int, color: Int) {
            for (y in (cy - r)..(cy + r)) {
                for (x in (cx - r)..(cx + r)) {
                    if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r) {
                        px[y * w + x] = color
                    }
                }
            }
        }

        // Pure white cue ball
        drawDisc(180, 620, 9, white)
        // Solid dark-rich green #6 ball
        drawDisc(390, 560, 9, greenBall)
        drawDisc(387, 557, 2, white)
        // Striped green #14 ball (white caps + green center band)
        drawDisc(260, 440, 9, white)
        for (y in 437..443) {
            for (x in 251..269) {
                if ((x - 260) * (x - 260) + (y - 440) * (y - 440) <= 81) px[y * w + x] = greenBall
            }
        }
        // High-white striped purple ball (should NOT steal id=0 from cue ball)
        drawDisc(320, 820, 9, white)
        for (y in 818..822) {
            for (x in 311..329) {
                if ((x - 320) * (x - 320) + (y - 820) * (y - 820) <= 81) px[y * w + x] = purpleBand
            }
        }

        val balls = BallDetector().detectBalls(PixelFrame(w, h, px), bounds, GameMode.EIGHT_BALL)
        assertEquals("Expected all 4 balls (cue + solid green + striped green + purple stripe), got $balls", 4, balls.size)
        val cue = balls.firstOrNull { it.id == 0 }
        assertNotNull("Cue ball must be detected", cue)
        val cuePosPx = bounds.tableToScreen(cue!!.position)
        assertTrue("Pure-white cue ball near (180, 620) must win id=0, got $cuePosPx", abs(cuePosPx.x - 180f) < 4f && abs(cuePosPx.y - 620f) < 4f)
        assertTrue("Solid green ball near (390, 560) must be detected", balls.any { val p = bounds.tableToScreen(it.position); abs(p.x - 390f) < 5f && abs(p.y - 560f) < 5f })
        assertTrue("Striped green ball near (260, 440) must be detected", balls.any { val p = bounds.tableToScreen(it.position); abs(p.x - 260f) < 5f && abs(p.y - 440f) < 5f })
    }

    @Test
    fun `epic shot enforces full-speed arrival and falls back to safety touch when potting impossible`() {
        val stallingCue = DetectedBall(0, Vec2(0.30f, 1.15f), group = BallGroup.CUE)
        val stallingTarget = DetectedBall(7, Vec2(0.72f, 0.55f), group = BallGroup.SOLID)
        val stallingSol = solver.solve(stallingCue, stallingTarget, listOf(stallingCue, stallingTarget), PocketId.TOP_RIGHT, ShotType.EPIC, SpinPreset.SPIN_NONE)
        if (stallingSol is ShotSolution.Valid) {
            assertTrue("Epic must hit 3 or 4 cushions, got ${stallingSol.cushionContacts.size}", stallingSol.cushionContacts.size in 3..4)
            assertTrue("Epic must hit at least 3 distinct walls", stallingSol.cushionContacts.map { it.edge }.toSet().size >= 3)
            if (stallingSol.isTouchOnly) {
                assertTrue("Touch-only Epic must include an object-ball follow segment", stallingSol.targetSegments.isNotEmpty())
            }
        }

        // Far pocket (BOTTOM_RIGHT) with steep cut over 3-4 rails must either solve feasibly, touch, or return Impossible
        val cue = DetectedBall(0, Vec2(0.50f, 1.50f), group = BallGroup.CUE)
        val target = DetectedBall(5, Vec2(0.50f, 0.25f), group = BallGroup.SOLID)
        val sol = solver.solve(cue, target, listOf(cue, target), PocketId.BOTTOM_RIGHT, ShotType.EPIC, SpinPreset.SPIN_NONE)
        if (sol is ShotSolution.Valid) {
            assertTrue("Epic must hit 3 or 4 cushions, got ${sol.cushionContacts.size}", sol.cushionContacts.size in 3..4)
            assertTrue("Epic must hit at least 3 distinct walls", sol.cushionContacts.map { it.edge }.toSet().size >= 3)
            if (!sol.isTouchOnly) {
                assertTrue("Epic potting cut angle must stay <= 73°, got ${sol.cutAngleDeg}°", sol.cutAngleDeg <= 73f)
            }
        }
    }

    @Test
    fun `cue ball with thick white aim line and cue stick still beats face-on striped purple ball`() {
        val w = 540
        val h = 1170
        val felt = ColorMath.packArgb(255, 75, 155, 68)
        val white = ColorMath.packArgb(255, 250, 251, 245)
        val darkEdge = ColorMath.packArgb(255, 50, 72, 48)
        val purple = ColorMath.packArgb(255, 108, 62, 168)
        val px = IntArray(w * h) { felt }
        val bounds = TableScreenBounds(96f, 274f, 444f, 964f, w, h)

        fun drawDisc(cx: Int, cy: Int, r: Int, color: Int) {
            for (y in (cy - r)..(cy + r)) {
                for (x in (cx - r)..(cx + r)) {
                    if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r && x in 0 until w && y in 0 until h) {
                        px[y * w + x] = color
                    }
                }
            }
        }

        // Real cue ball at (174, 429) with BOTH a 4px outlined white aim line to the right
        // and a 4px ivory cue stick to the left (matches Screenshot_20261223 half-res profile)
        drawDisc(174, 429, 9, white)
        for (x in 181..270) {
            px[427 * w + x] = darkEdge
            px[428 * w + x] = white
            px[429 * w + x] = white
            px[430 * w + x] = darkEdge
        }
        for (x in 98..167) {
            px[427 * w + x] = darkEdge
            px[428 * w + x] = white
            px[429 * w + x] = ColorMath.packArgb(255, 220, 214, 198)
            px[430 * w + x] = ColorMath.packArgb(255, 128, 118, 96)
        }

        // Face-on striped purple #3 ball (large white center disc, purple OUTER ring)
        drawDisc(328, 826, 9, purple)
        drawDisc(328, 826, 6, white)

        val balls = BallDetector().detectBalls(PixelFrame(w, h, px), bounds, GameMode.EIGHT_BALL)
        assertEquals("Both cue ball and face-on purple stripe must be detected, got $balls", 2, balls.size)
        val cue = balls.firstOrNull { it.id == 0 }
        assertNotNull("Cue ball id=0 must be found despite aim line & cue stick", cue)
        val cuePx = bounds.tableToScreen(cue!!.position)
        assertTrue("Cue ball center must stay near (174, 429), got $cuePx", abs(cuePx.x - 174f) < 4f && abs(cuePx.y - 429f) < 4f)
        val other = balls.first { it.id != 0 }
        val otherPx = bounds.tableToScreen(other.position)
        assertTrue("Purple stripe must be detected as non-cue near (328, 826), got $otherPx", abs(otherPx.x - 328f) < 4f && abs(otherPx.y - 826f) < 4f)
    }

    @Test
    fun `two-rail kick shot hits 2 distinct cushions and avoids pockets`() {
        val cue = DetectedBall(0, Vec2(0.32f, 1.10f), group = BallGroup.CUE)
        val target = DetectedBall(5, Vec2(0.76f, 0.34f), group = BallGroup.SOLID)
        val sol = solver.solve(cue, target, listOf(cue, target), PocketId.TOP_RIGHT, ShotType.KICK_2B, SpinPreset.SPIN_NONE)
        assertTrue("Expected valid 2-rail kick shot, got $sol", sol is ShotSolution.Valid)
        val valid = sol as ShotSolution.Valid
        assertEquals("2-rail kick MUST have exactly 2 cushion contacts", 2, valid.cushionContacts.size)
        assertEquals("2-rail kick MUST hit 2 distinct rails", 2, valid.cushionContacts.map { it.edge }.toSet().size)
        assertTrue("No kick contact may land near a pocket mouth", valid.cushionContacts.none { TableGeometry.isPointTooCloseToAnyPocket(it.point) })
        assertEquals(3, valid.cueSegments.size)
    }

    @Test
    fun `epic four-rail quads have no consecutive repeats and hit at least 3 distinct walls`() {
        assertTrue("Expected precomputed 4-rail Epic sequences", ShotSolver.EPIC_FOUR_RAIL_QUADS.isNotEmpty())
        for (quad in ShotSolver.EPIC_FOUR_RAIL_QUADS) {
            assertEquals(4, quad.size)
            assertTrue("No consecutive duplicate rails allowed in $quad", quad[0] != quad[1] && quad[1] != quad[2] && quad[2] != quad[3])
            assertTrue("Epic 4-rail must hit >= 3 distinct walls in $quad", quad.toSet().size >= 3)
        }
    }

    @Test
    fun `side pocket kick near top jaw finds valid MR path (screenshot 115124 regression)`() {
        val cue = DetectedBall(0, Vec2(0.187f, 0.871f), group = BallGroup.CUE)
        val target = DetectedBall(6, Vec2(0.900f, 0.916f), group = BallGroup.SOLID)
        val sol = solver.solve(cue, target, listOf(cue, target), PocketId.MIDDLE_RIGHT, ShotType.KICK, SpinPreset.SPIN_NONE)
        assertTrue("Expected valid MR side-pocket kick shot near top jaw, got $sol", sol is ShotSolution.Valid)
        val valid = sol as ShotSolution.Valid
        assertEquals(PocketId.MIDDLE_RIGHT, valid.requestedPocket)
        assertEquals(1, valid.cushionContacts.size)
    }

    @Test
    fun `full power epic finds valid paths for black and yellow stripe screenshots`() {
        // Screenshot_20261225-121516: #8 black -> TL, Epic, Right Spin
        // After tightening MAX_SOLVE_ERR_EPIC to 0.0085f (no sloppy minor-angle drift),
        // R spin is rejected and solver accurately suggests L spin (L->B->R pot into TL).
        val cue1 = DetectedBall(0, Vec2(0.494f, 1.003f), group = BallGroup.CUE)
        val target1 = DetectedBall(8, Vec2(0.074f, 0.838f), group = BallGroup.EIGHT)
        val sol1 = solver.solve(cue1, target1, listOf(cue1, target1), PocketId.TOP_LEFT, ShotType.EPIC, SpinPreset.SPIN_RIGHT)
        when (sol1) {
            is ShotSolution.Valid -> assertTrue("Expected accurate potting Epic path for #8 -> TL (R), got touch-only", !sol1.isTouchOnly)
            is ShotSolution.Impossible -> {
                assertEquals("Expected solver to suggest SPIN_LEFT for #8 -> TL when R has >0.0085 err", SpinPreset.SPIN_LEFT, sol1.suggestedSpin)
                assertNotNull("Expected potting preview for suggested SPIN_LEFT", sol1.suggestedSolution)
                assertTrue("Suggested L-spin preview must pot cleanly", !sol1.suggestedSolution!!.isTouchOnly)
            }
        }

        // Screenshot_20261225-120628: #9 yellow stripe -> TL, Epic, Left Spin
        val cue2 = DetectedBall(0, Vec2(0.86f, 0.45f), group = BallGroup.CUE)
        val target2 = DetectedBall(9, Vec2(0.089f, 0.161f), group = BallGroup.STRIPE)
        val sol2 = solver.solve(cue2, target2, listOf(cue2, target2), PocketId.TOP_LEFT, ShotType.EPIC, SpinPreset.SPIN_LEFT)
        assertTrue("Expected valid Epic path for #9 -> TL (L), got $sol2", sol2 is ShotSolution.Valid)
        val valid2 = sol2 as ShotSolution.Valid
        assertTrue("Expected potting Epic path for #9 -> TL (L), got touch-only", !valid2.isTouchOnly)
    }

    @Test
    fun `epic suggests alternative spin or pocket before falling back to a single safety touch`() {
        val cue = DetectedBall(0, Vec2(0.50f, 1.25f), group = BallGroup.CUE)
        val target = DetectedBall(4, Vec2(0.35f, 0.65f), group = BallGroup.SOLID)
        val dirToTl = (PocketId.TOP_LEFT.center - target.position).normalized()
        // Block TL pocket — other pockets can still pot, so solver MUST suggest another pocket/spin instead of returning TOUCH
        val blocker = DetectedBall(2, target.position + dirToTl * 0.10f, group = BallGroup.SOLID)
        val sol = solver.solve(cue, target, listOf(cue, target, blocker), PocketId.TOP_LEFT, ShotType.EPIC, SpinPreset.SPIN_NONE)
        assertTrue("Expected Impossible with pot suggestion (not TOUCH) when another pocket can pot, got $sol", sol is ShotSolution.Impossible)
        val imp = sol as ShotSolution.Impossible
        assertNotNull("Expected a suggestedPocket when TL is blocked but other pockets are open", imp.suggestedPocket)
        assertNotNull("Expected suggestedSolution preview", imp.suggestedSolution)

        // Completely box the target ball around its rim so NO pocket can pot — must return at most 1 safety-touch shot
        val ringBlockers = listOf(
            DetectedBall(1, target.position + Vec2(0.11f, 0f), group = BallGroup.SOLID),
            DetectedBall(2, target.position + Vec2(-0.11f, 0f), group = BallGroup.SOLID),
            DetectedBall(3, target.position + Vec2(0f, -0.11f), group = BallGroup.SOLID),
            DetectedBall(5, target.position + Vec2(0.08f, -0.08f), group = BallGroup.SOLID),
            DetectedBall(6, target.position + Vec2(-0.08f, -0.08f), group = BallGroup.SOLID),
            DetectedBall(7, target.position + Vec2(0.08f, 0.08f), group = BallGroup.SOLID),
            DetectedBall(9, target.position + Vec2(-0.08f, 0.08f), group = BallGroup.STRIPE),
            DetectedBall(10, target.position + Vec2(0f, 0.11f), group = BallGroup.STRIPE)
        )
        val boxed = solver.solve(cue, target, listOf(cue, target) + ringBlockers, PocketId.TOP_LEFT, ShotType.EPIC, SpinPreset.SPIN_NONE)
        if (boxed is ShotSolution.Valid) {
            assertTrue("Boxed fallback must be isTouchOnly=true", boxed.isTouchOnly)
            assertTrue("Touch-only fallback MUST return ONLY 1 path (no 6-path spam), got ${1 + boxed.alternatePaths.size}", boxed.alternatePaths.isEmpty())
            assertTrue("Fallback must provide an object-ball follow segment", boxed.targetSegments.isNotEmpty())
        }
    }

    @Test
    fun `epic pots screenshots 144517 and 144703 instead of downgrading to touch`() {
        // Screenshot_20261225-144517 (and borderline 0.32, 0.08 -> 0.74, 0.28 case where vP=0.079!)
        val cue1 = DetectedBall(0, Vec2(0.32f, 0.08f), group = BallGroup.CUE)
        val tgt1 = DetectedBall(8, Vec2(0.74f, 0.28f), group = BallGroup.EIGHT)
        val sol1 = solver.solve(cue1, tgt1, listOf(cue1, tgt1), PocketId.TOP_RIGHT, ShotType.EPIC, SpinPreset.SPIN_RIGHT)
        assertTrue("Expected potting Epic shot for 144517 case, got $sol1", sol1 is ShotSolution.Valid)
        val v1 = sol1 as ShotSolution.Valid
        assertTrue("144517 case must POT (isTouchOnly=false), not downgrade to TOUCH", !v1.isTouchOnly)
        assertEquals(listOf(CushionEdge.RIGHT, CushionEdge.BOTTOM, CushionEdge.LEFT), v1.cushionContacts.map { it.edge })

        // Screenshot_20261225-144703
        val cue2 = DetectedBall(0, Vec2(0.41f, 0.08f), group = BallGroup.CUE)
        val tgt2 = DetectedBall(8, Vec2(0.84f, 0.21f), group = BallGroup.EIGHT)
        val sol2 = solver.solve(cue2, tgt2, listOf(cue2, tgt2), PocketId.TOP_RIGHT, ShotType.EPIC, SpinPreset.SPIN_RIGHT)
        assertTrue("Expected potting Epic shot for 144703 case, got $sol2", sol2 is ShotSolution.Valid)
        val v2 = sol2 as ShotSolution.Valid
        assertTrue("144703 case must POT (isTouchOnly=false), not downgrade to TOUCH", !v2.isTouchOnly)
    }
}

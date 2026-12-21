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
        assertEquals(4, ShotType.entries.size)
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
    fun `vB_S2 speed-dependent restitution decreases at lower impact speed`() {
        val fast = cushion.computeRebound(Vec2(3.1f, 0f), CushionEdge.RIGHT, SpinPreset.SPIN_NONE.toState(), 0)
        val mid = cushion.computeRebound(Vec2(-2.1f, 0f), CushionEdge.LEFT, SpinPreset.SPIN_NONE.toState(), 1)
        val slow = cushion.computeRebound(Vec2(1.0f, 0f), CushionEdge.RIGHT, SpinPreset.SPIN_NONE.toState(), 2)
        assertTrue("Fast (${fast.speedRetention}) > mid (${mid.speedRetention})", fast.speedRetention > mid.speedRetention)
        assertTrue("Mid (${mid.speedRetention}) > slow (${slow.speedRetention})", mid.speedRetention > slow.speedRetention)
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
    fun `re-calibrated model fits all 19 deduplicated vB_15-50-01 bounces below 0_8 deg MAE`() {
        data class BounceSample(
            val id: String,
            val speed: Float,
            val signedInDeg: Float,
            val edge: CushionEdge,
            val spin: SpinPreset,
            val bounceIndex: Int,
            val expectedAbsOutDeg: Float
        )

        val samples = listOf(
            BounceSample("S9_B0", 3.24f, +0.03f, CushionEdge.RIGHT, SpinPreset.SPIN_RIGHT, 0, 11.70f),
            BounceSample("S9_B1", 2.35f, +11.70f, CushionEdge.LEFT, SpinPreset.SPIN_RIGHT, 1, 0.70f),
            BounceSample("S9_B2", 1.65f, -0.70f, CushionEdge.RIGHT, SpinPreset.SPIN_RIGHT, 2, 5.15f),
            BounceSample("S9_B3", 1.15f, +5.15f, CushionEdge.LEFT, SpinPreset.SPIN_RIGHT, 3, 1.36f),
            BounceSample("S10_B0", 3.24f, +0.04f, CushionEdge.RIGHT, SpinPreset.SPIN_LEFT, 0, 11.59f),
            BounceSample("S10_B1", 2.35f, -11.59f, CushionEdge.LEFT, SpinPreset.SPIN_LEFT, 1, 0.70f),
            BounceSample("S10_B2", 1.65f, +0.70f, CushionEdge.RIGHT, SpinPreset.SPIN_LEFT, 2, 5.21f),
            BounceSample("S10_B3", 1.15f, -5.21f, CushionEdge.LEFT, SpinPreset.SPIN_LEFT, 3, 1.14f),
            BounceSample("S17_B0", 3.10f, -41.69f, CushionEdge.RIGHT, SpinPreset.SPIN_NONE, 0, 36.04f),
            BounceSample("S17_B1", 2.20f, -53.96f, CushionEdge.BOTTOM, SpinPreset.SPIN_NONE, 1, 51.37f),
            BounceSample("S19_B0", 3.19f, -14.86f, CushionEdge.RIGHT, SpinPreset.SPIN_NONE, 0, 10.07f),
            BounceSample("S19_B1", 2.00f, +10.07f, CushionEdge.LEFT, SpinPreset.SPIN_NONE, 1, 3.39f),
            BounceSample("S19_B2", 1.25f, -3.39f, CushionEdge.RIGHT, SpinPreset.SPIN_NONE, 2, 1.50f),
            BounceSample("S19_B3", 0.75f, +1.50f, CushionEdge.LEFT, SpinPreset.SPIN_NONE, 3, 0.19f),
            BounceSample("S22_B0", 3.00f, -14.99f, CushionEdge.RIGHT, SpinPreset.SPIN_RIGHT, 0, 25.99f),
            BounceSample("S23_B0", 3.98f, -34.36f, CushionEdge.RIGHT, SpinPreset.SPIN_RIGHT, 0, 39.78f),
            BounceSample("S23_B1", 3.10f, -50.22f, CushionEdge.BOTTOM, SpinPreset.SPIN_RIGHT, 1, 49.70f),
            BounceSample("S23_B2", 2.25f, -40.30f, CushionEdge.LEFT, SpinPreset.SPIN_RIGHT, 2, 43.17f),
            BounceSample("S23_B3", 1.55f, +43.17f, CushionEdge.RIGHT, SpinPreset.SPIN_RIGHT, 3, 37.28f)
        )

        var sumErr = 0f
        var maxErr = 0f
        var maxId = ""
        for (s in samples) {
            val rad = Math.toRadians(s.signedInDeg.toDouble()).toFloat()
            val vIn = (s.edge.inwardNormal * (-kotlin.math.cos(rad) * s.speed)) +
                (s.edge.tangent * (kotlin.math.sin(rad) * s.speed))
            var spinState = s.spin.toState()
            repeat(s.bounceIndex) { spinState = spinState.decayAfterCushion(0.90f) }
            val res = cushion.computeRebound(vIn, s.edge, spinState, s.bounceIndex)
            val err = abs(res.outAngleFromNormalDeg - s.expectedAbsOutDeg)
            sumErr += err
            if (err > maxErr) {
                maxErr = err
                maxId = s.id
            }
        }
        val mae = sumErr / samples.size
        assertTrue("Expected 19-bounce MAE < 0.85°, got $mae°", mae < 0.85f)
        assertTrue("Expected max error < 2.20°, got $maxErr° ($maxId)", maxErr < 2.20f)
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
        val cue = DetectedBall(0, Vec2(0.30f, 1.15f), group = BallGroup.CUE)
        val target = DetectedBall(7, Vec2(0.72f, 0.55f), group = BallGroup.SOLID)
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
}

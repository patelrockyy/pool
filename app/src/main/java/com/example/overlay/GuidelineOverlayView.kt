package com.example.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import com.example.physics.DetectedBall
import com.example.physics.PocketId
import com.example.physics.ShotSolution
import com.example.physics.ShotType
import com.example.physics.TableGeometry
import com.example.physics.TableScreenBounds
import com.example.physics.Vec2
import com.example.vision.AimAlignmentResult
import com.example.vision.AlignmentStatus
import com.example.vision.LastShotAudit
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Fullscreen touch-passthrough overlay view drawing guidelines in 1:1 raw physical screen coordinates.
 * Subtracts getLocationOnScreen() inside onDraw() to eliminate status bar / display cutout shifts.
 * Line widths and cushion/ghost contact circles are scaled directly to Plato Pool's measured proportions.
 */
class GuidelineOverlayView(context: Context) : View(context) {

    var tableBounds: TableScreenBounds? = null
        set(value) { field = value; invalidate() }

    var detectedBalls: List<DetectedBall> = emptyList()
        set(value) { field = value; invalidate() }

    var selectedTargetBallId: Int? = null
        set(value) { field = value; invalidate() }

    var requestedPocket: PocketId = PocketId.TOP_RIGHT
        set(value) { field = value; invalidate() }

    var solution: ShotSolution? = null
        set(value) { field = value; invalidate() }

    var alignmentResult: AimAlignmentResult? = null
        set(value) { field = value; invalidate() }

    var lastShotAudit: LastShotAudit? = null
        set(value) { field = value; invalidate() }

    var showGuidelines: Boolean = true
        set(value) { field = value; invalidate() }

    var extendedGuidelines: Boolean = true
        set(value) { field = value; invalidate() }

    var showBallIds: Boolean = true
        set(value) { field = value; invalidate() }

    var showPocketRings: Boolean = true
        set(value) { field = value; invalidate() }

    var overlayOpacity: Float = 0.90f
        set(value) { field = value.coerceIn(0.2f, 1f); invalidate() }

    private val screenLoc = IntArray(2)
    private val rectF = RectF()
    private val loupeClipPath = Path()

    private val loupeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(232, 12, 16, 26)
    }

    private val loupeRailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
        color = Color.argb(220, 38, 196, 142)
    }

    private val loupeCrossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
        color = Color.argb(130, 226, 232, 240)
    }

    private val loupeErrorBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.0f
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(255, 250, 204, 21)
    }

    private val tableFramePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.0f
        color = Color.argb(115, 38, 196, 142)
    }

    private val cueBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(150, 8, 12, 20)
    }

    private val cueLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(240, 56, 189, 248) // Bright Cyan (distinct from Plato white line)
    }

    private val lockedLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(255, 34, 197, 94) // Neon Emerald when Plato's white line matches
    }

    private val detectedRayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(155, 251, 146, 60)
        pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
    }

    private val epicHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(155, 8, 12, 20)
        pathEffect = DashPathEffect(floatArrayOf(16f, 9f), 0f)
    }

    private val epicLegPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(250, 192, 132, 252) // Brighter Violet for multi-cushion Epic legs
        pathEffect = DashPathEffect(floatArrayOf(16f, 9f), 0f)
    }

    private val extendedHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(165, 8, 12, 20)
        pathEffect = DashPathEffect(floatArrayOf(12f, 9f), 0f)
    }

    private val extendedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(248, 56, 226, 255) // High-contrast bright cyan dashed guideline
        pathEffect = DashPathEffect(floatArrayOf(12f, 9f), 0f)
    }

    private val targetLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(240, 250, 204, 21) // Bright Gold
    }

    private val bankReboundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(240, 34, 197, 94) // Emerald dashed post-rail bank path
        pathEffect = DashPathEffect(floatArrayOf(16f, 9f), 0f)
    }

    private val ringHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(165, 8, 12, 20)
    }

    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(250, 56, 189, 248) // Hollow ring matching Plato's exact ball-radius circle
    }

    private val ghostDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(240, 255, 255, 255)
    }

    private val bounceRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(250, 251, 113, 133) // Coral hollow circle matching Plato cushion circle size
    }

    private val selectedBallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
        color = Color.argb(250, 250, 204, 21)
    }

    private val activePocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5.0f
        color = Color.argb(240, 34, 197, 94) // Emerald
    }

    private val suggestedPocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.0f
        color = Color.argb(230, 251, 146, 60) // Amber dashed suggestion
        pathEffect = DashPathEffect(floatArrayOf(10f, 7f), 0f)
    }

    private val idlePocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f
        color = Color.argb(95, 255, 255, 255)
    }

    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 20f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(185, 11, 18, 28)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bounds = tableBounds ?: return
        if (!showGuidelines) return

        val alphaScale = (overlayOpacity * 255f).toInt().coerceIn(40, 255)
        getLocationOnScreen(screenLoc)

        canvas.save()
        canvas.translate(-screenLoc[0].toFloat(), -screenLoc[1].toFloat())

        // Plato-matched exact stroke widths scaled 1:1 with detected inner table width
        val ballRadPx = bounds.ballRadiusPx()
        val lineWidthPx = (bounds.widthPx * TableGeometry.PLATO_GUIDE_LINE_WIDTH_RATIO).coerceAtLeast(2.0f)
        val borderWidthPx = (bounds.widthPx * TableGeometry.PLATO_GUIDE_LINE_BORDER_RATIO).coerceAtLeast(4.0f)
        val ringStrokePx = (bounds.widthPx * TableGeometry.PLATO_GHOST_RING_STROKE_RATIO).coerceAtLeast(1.6f)

        cueLinePaint.strokeWidth = lineWidthPx
        lockedLinePaint.strokeWidth = lineWidthPx * 1.1f
        cueBorderPaint.strokeWidth = borderWidthPx
        detectedRayPaint.strokeWidth = (lineWidthPx * 0.85f).coerceAtLeast(1.6f)
        epicHaloPaint.strokeWidth = (lineWidthPx * 1.65f).coerceAtLeast(3.4f)
        epicLegPaint.strokeWidth = lineWidthPx * 1.05f
        extendedHaloPaint.strokeWidth = (lineWidthPx * 1.55f).coerceAtLeast(3.0f)
        extendedPaint.strokeWidth = (lineWidthPx * 0.98f).coerceAtLeast(2.0f)
        targetLinePaint.strokeWidth = lineWidthPx * 1.05f
        bankReboundPaint.strokeWidth = lineWidthPx * 1.05f
        ghostPaint.strokeWidth = ringStrokePx
        bounceRingPaint.strokeWidth = ringStrokePx
        ringHaloPaint.strokeWidth = ringStrokePx * 1.95f

        // 1. Subtle detected inner-nose table rectangle
        tableFramePaint.alpha = (alphaScale * 0.45f).toInt()
        rectF.set(bounds.leftPx, bounds.topPx, bounds.rightPx, bounds.bottomPx)
        canvas.drawRect(rectF, tableFramePaint)

        val sol = solution

        // 2. Pocket capture rings
        if (showPocketRings) {
            val suggested = (sol as? ShotSolution.Impossible)?.suggestedPocket
            for (pocket in PocketId.ALL) {
                val pt = bounds.tableToScreen(pocket.center)
                val r = pocket.captureRadius * bounds.widthPx * 1.12f
                val paint = when {
                    pocket == requestedPocket -> activePocketPaint.apply { alpha = alphaScale }
                    pocket == suggested -> suggestedPocketPaint.apply { alpha = alphaScale }
                    else -> idlePocketPaint.apply { alpha = (alphaScale * 0.42f).toInt() }
                }
                canvas.drawCircle(pt.x, pt.y, r, paint)
            }
        }

        // 3. Ball markers & IDs (crisp outlined text, thin rings around balls)
        val isLocked = alignmentResult?.status == AlignmentStatus.LOCKED
        for (ball in detectedBalls) {
            val pt = bounds.tableToScreen(ball.position)
            when {
                ball.id == selectedTargetBallId && ball.id != 0 -> {
                    selectedBallPaint.alpha = alphaScale
                    canvas.drawCircle(pt.x, pt.y, ballRadPx * 1.42f, selectedBallPaint)
                }
                ball.id == 0 -> {
                    val cueRingPaint = if (isLocked) lockedLinePaint else cueLinePaint
                    cueRingPaint.alpha = (alphaScale * (if (isLocked) 0.95f else 0.72f)).toInt()
                    cueRingPaint.strokeWidth = ringStrokePx * (if (isLocked) 1.5f else 1.0f)
                    canvas.drawCircle(pt.x, pt.y, ballRadPx * (if (isLocked) 1.38f else 1.22f), cueRingPaint)
                    cueLinePaint.strokeWidth = lineWidthPx
                    lockedLinePaint.strokeWidth = lineWidthPx * 1.1f
                }
                selectedTargetBallId == null -> {
                    idlePocketPaint.alpha = (alphaScale * 0.85f).toInt()
                    canvas.drawCircle(pt.x, pt.y, ballRadPx * 1.24f, idlePocketPaint)
                }
            }
            if (showBallIds && ball.id != 0) {
                val textY = pt.y - ballRadPx * 1.35f
                labelTextPaint.textSize = 20f
                labelTextPaint.style = Paint.Style.STROKE
                labelTextPaint.strokeWidth = 4.2f
                labelTextPaint.color = Color.argb((alphaScale * 0.9f).toInt(), 8, 12, 20)
                canvas.drawText(ball.id.toString(), pt.x, textY, labelTextPaint)
                labelTextPaint.style = Paint.Style.FILL
                labelTextPaint.color = Color.argb(alphaScale, 255, 255, 255)
                canvas.drawText(ball.id.toString(), pt.x, textY, labelTextPaint)
            }
        }

        // 4. Active shot solution trajectories
        if (sol is ShotSolution.Valid) {
            drawValidSolution(canvas, bounds, sol, ballRadPx, alphaScale)
        } else if (sol is ShotSolution.Impossible && sol.suggestedSolution != null) {
            val alt = sol.suggestedSolution
            suggestedPocketPaint.alpha = (alphaScale * 0.62f).toInt()
            for ((a, b) in alt.cueSegments) {
                val pa = bounds.tableToScreen(a)
                val pb = bounds.tableToScreen(b)
                canvas.drawLine(pa.x, pa.y, pb.x, pb.y, suggestedPocketPaint)
            }
            for ((a, b) in alt.targetSegments) {
                val pa = bounds.tableToScreen(a)
                val pb = bounds.tableToScreen(b)
                canvas.drawLine(pa.x, pa.y, pb.x, pb.y, suggestedPocketPaint)
            }
            val gp = bounds.tableToScreen(alt.ghostBall)
            canvas.drawCircle(gp.x, gp.y, ballRadPx, suggestedPocketPaint)
        }

        canvas.restore()
    }

    private fun drawValidSolution(
        canvas: Canvas,
        bounds: TableScreenBounds,
        sol: ShotSolution.Valid,
        ballRadPx: Float,
        alphaScale: Int
    ) {
        val align = alignmentResult
        val isLocked = align?.status == AlignmentStatus.LOCKED

        // Extended aiming line (drawn behind primary paths)
        if (extendedGuidelines) {
            val extOrigin = if (sol.shotType == ShotType.EPIC || sol.shotType == ShotType.KICK) {
                sol.cueStart
            } else {
                sol.ghostBall
            }
            val pExtA = bounds.tableToScreen(extOrigin)
            val pExtB = bounds.tableToScreen(sol.extendedAimEnd)
            extendedHaloPaint.alpha = (alphaScale * 0.65f).toInt()
            extendedPaint.alpha = (alphaScale * 0.96f).toInt()
            canvas.drawLine(pExtA.x, pExtA.y, pExtB.x, pExtB.y, extendedHaloPaint)
            canvas.drawLine(pExtA.x, pExtA.y, pExtB.x, pExtB.y, extendedPaint)
        }

        // Trial alignment overlay: subtle dashed amber/coral line showing Plato's detected white ray
        if (align != null && !isLocked) {
            val pCue = bounds.tableToScreen(sol.cueStart)
            val pDet = bounds.tableToScreen(align.detectedRayEndTable)
            detectedRayPaint.color = if (align.status == AlignmentStatus.CLOSE) {
                Color.argb((alphaScale * 0.72f).toInt(), 251, 191, 36)
            } else {
                Color.argb((alphaScale * 0.72f).toInt(), 251, 113, 133)
            }
            canvas.drawLine(pCue.x, pCue.y, pDet.x, pDet.y, detectedRayPaint)
        }

        // Cue segments — first leg from cue ball is intentionally THINNER than Plato's white aiming line
        // with a super subtle halo so both edges of Plato's white line stay visible around our centerline.
        val activeCuePaint = if (isLocked) lockedLinePaint else cueLinePaint
        val cueCenterWidthPx = (bounds.widthPx * TableGeometry.PLATO_CUE_CENTERLINE_RATIO).coerceAtLeast(1.4f)
        val cueCenterBorderPx = (bounds.widthPx * TableGeometry.PLATO_CUE_BORDER_RATIO).coerceAtLeast(2.4f)
        sol.cueSegments.forEachIndexed { idx, (a, b) ->
            val pa = bounds.tableToScreen(a)
            val pb = bounds.tableToScreen(b)
            if (sol.shotType == ShotType.EPIC && idx > 0) {
                epicHaloPaint.alpha = (alphaScale * 0.62f).toInt()
                epicLegPaint.alpha = alphaScale
                canvas.drawLine(pa.x, pa.y, pb.x, pb.y, epicHaloPaint)
                canvas.drawLine(pa.x, pa.y, pb.x, pb.y, epicLegPaint)
            } else if (idx == 0) {
                val prevBorder = cueBorderPaint.strokeWidth
                val prevCue = activeCuePaint.strokeWidth
                cueBorderPaint.strokeWidth = cueCenterBorderPx
                cueBorderPaint.alpha = (alphaScale * 0.28f).toInt()
                canvas.drawLine(pa.x, pa.y, pb.x, pb.y, cueBorderPaint)
                activeCuePaint.strokeWidth = cueCenterWidthPx
                activeCuePaint.alpha = alphaScale
                canvas.drawLine(pa.x, pa.y, pb.x, pb.y, activeCuePaint)
                cueBorderPaint.strokeWidth = prevBorder
                activeCuePaint.strokeWidth = prevCue
            } else {
                cueBorderPaint.alpha = (alphaScale * 0.50f).toInt()
                canvas.drawLine(pa.x, pa.y, pb.x, pb.y, cueBorderPaint)
                activeCuePaint.alpha = alphaScale
                canvas.drawLine(pa.x, pa.y, pb.x, pb.y, activeCuePaint)
            }
        }

        // Target segments
        sol.targetSegments.forEachIndexed { idx, (a, b) ->
            val pa = bounds.tableToScreen(a)
            val pb = bounds.tableToScreen(b)
            val paint = if (sol.shotType == ShotType.BANK && idx > 0) {
                bankReboundPaint.apply { alpha = alphaScale }
            } else {
                targetLinePaint.apply { alpha = alphaScale }
            }
            cueBorderPaint.alpha = (alphaScale * 0.45f).toInt()
            canvas.drawLine(pa.x, pa.y, pb.x, pb.y, cueBorderPaint)
            canvas.drawLine(pa.x, pa.y, pb.x, pb.y, paint)
        }

        // Hollow ghost ball circle — exact Plato size (1.00 * BALL_RADIUS)
        val ghostPt = bounds.tableToScreen(sol.ghostBall)
        ringHaloPaint.alpha = (alphaScale * 0.65f).toInt()
        ghostPaint.color = if (isLocked && sol.shotType != ShotType.KICK && sol.shotType != ShotType.EPIC) {
            Color.argb(alphaScale, 34, 197, 94)
        } else {
            Color.argb(alphaScale, 56, 189, 248)
        }
        canvas.drawCircle(ghostPt.x, ghostPt.y, ballRadPx, ringHaloPaint)
        canvas.drawCircle(ghostPt.x, ghostPt.y, ballRadPx, ghostPaint)
        ghostDotPaint.alpha = (alphaScale * 0.85f).toInt()
        canvas.drawCircle(ghostPt.x, ghostPt.y, (ballRadPx * 0.16f).coerceAtLeast(2.0f), ghostDotPaint)

        // Hollow cushion contact circles — exact Plato cushion circle size (1.00 * BALL_RADIUS)!
        val prefix = if (sol.shotType == ShotType.BANK) "B" else "C"
        sol.cushionContacts.forEachIndexed { idx, contact ->
            val pt = bounds.tableToScreen(contact.point)
            val isFirstLocked = isLocked && idx == 0 && (sol.shotType == ShotType.KICK || sol.shotType == ShotType.EPIC)
            ringHaloPaint.alpha = (alphaScale * 0.72f).toInt()
            bounceRingPaint.color = if (isFirstLocked) {
                Color.argb(alphaScale, 34, 197, 94)
            } else {
                Color.argb(alphaScale, 251, 113, 133)
            }
            canvas.drawCircle(pt.x, pt.y, ballRadPx, ringHaloPaint)
            canvas.drawCircle(pt.x, pt.y, ballRadPx, bounceRingPaint)
            // Tiny center tick dot so exact center aligns cleanly over Plato's cushion circle center
            ghostDotPaint.alpha = (alphaScale * 0.8f).toInt()
            canvas.drawCircle(pt.x, pt.y, (ballRadPx * 0.14f).coerceAtLeast(1.8f), ghostDotPaint)

            // Offset badge inward from cushion rail so the circle itself stays 100% visible
            val inward = contact.edge.inwardNormal
            val labelX = pt.x + inward.x * (ballRadPx * 2.15f + 16f)
            val labelY = pt.y + inward.y * (ballRadPx * 2.15f + 12f)
            val label = "$prefix${idx + 1}"
            badgeBgPaint.alpha = (alphaScale * 0.82f).toInt()
            canvas.drawRoundRect(labelX - 18f, labelY - 12f, labelX + 18f, labelY + 10f, 6f, 6f, badgeBgPaint)
            labelTextPaint.alpha = alphaScale
            labelTextPaint.style = Paint.Style.FILL
            labelTextPaint.color = Color.WHITE
            labelTextPaint.textSize = 16f
            canvas.drawText(label, labelX, labelY + 5f, labelTextPaint)
        }

        // 5. Read-only 3.5x zoomed Alignment Loupe centered on C1 (Kick/Epic) or Ghost Ball (Normal/Bank)
        if (align != null) {
            drawAlignmentLoupe(canvas, bounds, sol, align, ballRadPx, alphaScale)
        }
    }

    /**
     * Renders a crisp read-only magnifying loupe in an open side of the table away from the target
     * contact circle, showing the app's exact target ring, rail line, Plato's live detected ray,
     * perpendicular error bar, exact °/px error, and last pre-shot release audit.
     */
    private fun drawAlignmentLoupe(
        canvas: Canvas,
        bounds: TableScreenBounds,
        sol: ShotSolution.Valid,
        align: AimAlignmentResult,
        ballRadPx: Float,
        alphaScale: Int
    ) {
        val isCushionShot = sol.shotType == ShotType.KICK || sol.shotType == ShotType.EPIC
        val targetPtTable = align.targetAimPointTable
        val targetPt = bounds.tableToScreen(targetPtTable)
        val cuePt = bounds.tableToScreen(sol.cueStart)
        val label = if (isCushionShot) "C1" else "GB"
        val cushionEdge = if (isCushionShot) sol.cushionContacts.firstOrNull()?.edge else null

        val loupeR = (bounds.widthPx * 0.145f).coerceIn(58f, 98f)
        val zoom = 3.4f
        val margin = loupeR + 14f

        // Choose open horizontal side opposite target point so the loupe never covers C1 or cue ball
        val tableMidX = (bounds.leftPx + bounds.rightPx) * 0.5f
        val tableMidY = (bounds.topPx + bounds.bottomPx) * 0.5f
        val cx = if (targetPt.x < tableMidX) {
            (bounds.rightPx - margin).coerceAtLeast(tableMidX + loupeR * 0.4f)
        } else {
            (bounds.leftPx + margin).coerceAtMost(tableMidX - loupeR * 0.4f)
        }
        val cy = if (targetPt.y < tableMidY) {
            (bounds.bottomPx - loupeR - 58f).coerceAtLeast(tableMidY + loupeR * 0.5f)
        } else {
            (bounds.topPx + loupeR + 26f).coerceAtMost(tableMidY - loupeR * 0.5f)
        }

        val statusColor = when (align.status) {
            AlignmentStatus.LOCKED -> Color.argb(alphaScale, 34, 197, 94)
            AlignmentStatus.CLOSE -> Color.argb(alphaScale, 251, 191, 36)
            AlignmentStatus.OFF -> Color.argb(alphaScale, 251, 113, 133)
        }

        // Background disc
        loupeBgPaint.alpha = (alphaScale * 0.90f).toInt()
        canvas.drawCircle(cx, cy, loupeR, loupeBgPaint)

        // Clip interior of magnifying loupe
        loupeClipPath.reset()
        loupeClipPath.addCircle(cx, cy, loupeR - 2f, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(loupeClipPath)

        // Subtle center crosshair over exact target center
        loupeCrossPaint.alpha = (alphaScale * 0.45f).toInt()
        canvas.drawLine(cx - loupeR, cy, cx + loupeR, cy, loupeCrossPaint)
        canvas.drawLine(cx, cy - loupeR, cx, cy + loupeR, loupeCrossPaint)

        // Draw magnified rail cushion wall line if zoomed onto C1
        if (cushionEdge != null) {
            val zoomedBallR = ballRadPx * zoom
            val nx = cushionEdge.inwardNormal.x
            val ny = cushionEdge.inwardNormal.y
            val tx = -ny
            val ty = nx
            // Wall sits 1 zoomed ball radius outward from C1 center
            val wx = cx - nx * zoomedBallR
            val wy = cy - ny * zoomedBallR
            loupeRailPaint.alpha = alphaScale
            canvas.drawLine(wx - tx * loupeR * 1.4f, wy - ty * loupeR * 1.4f, wx + tx * loupeR * 1.4f, wy + ty * loupeR * 1.4f, loupeRailPaint)
        }

        // Draw app target ray (cyan) passing straight through center (cx, cy)
        val tRad = Math.toRadians(align.targetAngleDeg.toDouble())
        val tdx = cos(tRad).toFloat()
        val tdy = sin(tRad).toFloat()
        val prevCueW = cueLinePaint.strokeWidth
        cueLinePaint.strokeWidth = 2.6f
        cueLinePaint.alpha = (alphaScale * 0.92f).toInt()
        canvas.drawLine(cx - tdx * loupeR * 1.2f, cy - tdy * loupeR * 1.2f, cx + tdx * loupeR * 1.2f, cy + tdy * loupeR * 1.2f, cueLinePaint)
        cueLinePaint.strokeWidth = prevCueW

        // Draw Plato's live detected ray relative to (cx, cy) at real zoomed perpendicular offset
        val dRad = Math.toRadians(align.detectedAngleDeg.toDouble())
        val ddx = cos(dRad).toFloat()
        val ddy = sin(dRad).toFloat()
        val segLenScreenPx = hypot(targetPt.x - cuePt.x, targetPt.y - cuePt.y)
        val dStartX = cx + (cuePt.x - targetPt.x) * zoom
        val dStartY = cy + (cuePt.y - targetPt.y) * zoom
        // Closest point on detected ray to target center (cx, cy)
        val perpX = -ddy
        val perpY = ddx
        val signedOffPx = ((cx - dStartX) * perpX + (cy - dStartY) * perpY)
        val closestX = cx - perpX * signedOffPx
        val closestY = cy - perpY * signedOffPx

        val detRayPaint = loupeErrorBarPaint
        detRayPaint.color = statusColor
        detRayPaint.strokeWidth = 3.2f
        canvas.drawLine(
            closestX - ddx * loupeR * 1.4f, closestY - ddy * loupeR * 1.4f,
            closestX + ddx * loupeR * 1.4f, closestY + ddy * loupeR * 1.4f,
            detRayPaint
        )

        // Draw perpendicular error gap bar between target center and Plato's live ray
        if (segLenScreenPx > 4f && abs(signedOffPx) > 2f) {
            detRayPaint.color = Color.argb(alphaScale, 250, 204, 21)
            detRayPaint.strokeWidth = 2.6f
            canvas.drawLine(cx, cy, closestX, closestY, detRayPaint)
            ghostDotPaint.alpha = alphaScale
            canvas.drawCircle(closestX, closestY, 4.0f, ghostDotPaint)
        }

        // Draw zoomed target circle (C1 or Ghost Ball) ring centered at (cx, cy)
        val ringColor = if (isCushionShot) Color.argb(alphaScale, 251, 113, 133) else Color.argb(alphaScale, 56, 189, 248)
        val prevGhostColor = ghostPaint.color
        val prevGhostW = ghostPaint.strokeWidth
        ghostPaint.color = ringColor
        ghostPaint.strokeWidth = 2.8f
        canvas.drawCircle(cx, cy, ballRadPx * zoom, ghostPaint)
        ghostPaint.color = prevGhostColor
        ghostPaint.strokeWidth = prevGhostW

        ghostDotPaint.alpha = alphaScale
        canvas.drawCircle(cx, cy, 4.2f, ghostDotPaint)
        canvas.restore()

        // Outer status-colored bezel ring
        val prevBorderW = ghostPaint.strokeWidth
        val prevBorderC = ghostPaint.color
        ghostPaint.color = statusColor
        ghostPaint.strokeWidth = 4.2f
        canvas.drawCircle(cx, cy, loupeR, ghostPaint)
        ghostPaint.strokeWidth = prevBorderW
        ghostPaint.color = prevBorderC

        // Tiny top label pill ("C1 3.4×" or "GB 3.4×")
        val topBadge = "$label 3.4×"
        badgeBgPaint.alpha = (alphaScale * 0.90f).toInt()
        canvas.drawRoundRect(cx - 38f, cy - loupeR - 14f, cx + 38f, cy - loupeR + 8f, 8f, 8f, badgeBgPaint)
        labelTextPaint.style = Paint.Style.FILL
        labelTextPaint.color = Color.argb(alphaScale, 226, 232, 240)
        labelTextPaint.textSize = 15f
        canvas.drawText(topBadge, cx, cy - loupeR + 2f, labelTextPaint)

        // Exact error pill directly below loupe
        val dirSym = if (align.deltaDeg >= 0f) "↻" else "↺"
        val errLine = if (align.status == AlignmentStatus.LOCKED) {
            "LOCK ${"%.1f".format(abs(align.deltaDeg))}° • ${"%.1f".format(align.lateralErrorPx)}px"
        } else {
            "$dirSym ${"%.1f".format(abs(align.deltaDeg))}° • ${"%.1f".format(align.lateralErrorPx)}px"
        }
        val pillY = cy + loupeR + 6f
        val pillHalfW = 74f
        canvas.drawRoundRect(cx - pillHalfW, pillY, cx + pillHalfW, pillY + 24f, 8f, 8f, badgeBgPaint)
        labelTextPaint.color = statusColor
        labelTextPaint.textSize = 15.5f
        canvas.drawText(errLine, cx, pillY + 17f, labelTextPaint)

        // Optional saved pre-shot audit directly underneath
        val audit = lastShotAudit
        if (audit != null) {
            val aDir = if (audit.deltaDeg >= 0f) "↻" else "↺"
            val aText = "LAST $aDir${"%.1f".format(abs(audit.deltaDeg))}°/${"%.1f".format(audit.lateralErrorPx)}px"
            val aY = pillY + 27f
            canvas.drawRoundRect(cx - pillHalfW, aY, cx + pillHalfW, aY + 21f, 7f, 7f, badgeBgPaint)
            labelTextPaint.color = when (audit.status) {
                AlignmentStatus.LOCKED -> Color.argb(alphaScale, 34, 197, 94)
                AlignmentStatus.CLOSE -> Color.argb(alphaScale, 251, 191, 36)
                AlignmentStatus.OFF -> Color.argb(alphaScale, 251, 113, 133)
            }
            labelTextPaint.textSize = 13.5f
            canvas.drawText(aText, cx, aY + 15f, labelTextPaint)
        }
    }
}

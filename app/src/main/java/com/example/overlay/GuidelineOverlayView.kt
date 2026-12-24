package com.example.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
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
            val extOrigin = if (sol.shotType == ShotType.EPIC || sol.shotType == ShotType.KICK || sol.shotType == ShotType.KICK_2B) {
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
            if ((sol.shotType == ShotType.EPIC || sol.shotType == ShotType.KICK_2B) && idx > 0) {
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
        ghostPaint.color = if (isLocked && sol.shotType != ShotType.KICK && sol.shotType != ShotType.KICK_2B && sol.shotType != ShotType.EPIC) {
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
            val isFirstLocked = isLocked && idx == 0 && (sol.shotType == ShotType.KICK || sol.shotType == ShotType.KICK_2B || sol.shotType == ShotType.EPIC)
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
    }
}

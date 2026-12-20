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
import com.example.physics.TableScreenBounds
import com.example.physics.Vec2

/**
 * Fullscreen touch-passthrough overlay view drawing guidelines in 1:1 raw physical screen coordinates.
 * Subtracts getLocationOnScreen() inside onDraw() to eliminate status bar / display cutout shifts.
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
        strokeWidth = 2.8f
        color = Color.argb(130, 38, 196, 142)
    }

    private val cueLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 7f
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(245, 56, 189, 248) // Bright Cyan
    }

    private val epicLegPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(240, 168, 85, 247) // Distinct Violet for multi-cushion Epic legs
        pathEffect = DashPathEffect(floatArrayOf(18f, 10f), 0f)
    }

    private val extendedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(150, 56, 189, 248)
        pathEffect = DashPathEffect(floatArrayOf(12f, 12f), 0f)
    }

    private val targetLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6.5f
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(245, 250, 204, 21) // Bright Gold
    }

    private val bankReboundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6.5f
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(245, 34, 197, 94) // Emerald dashed post-rail bank path
        pathEffect = DashPathEffect(floatArrayOf(18f, 10f), 0f)
    }

    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.2f
        color = Color.argb(245, 255, 255, 255)
        pathEffect = DashPathEffect(floatArrayOf(10f, 7f), 0f)
    }

    private val ghostDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(245, 255, 255, 255)
    }

    private val bounceDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(250, 251, 113, 133) // Coral
    }

    private val bounceStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.WHITE
    }

    private val selectedBallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        color = Color.argb(250, 250, 204, 21)
    }

    private val activePocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6.5f
        color = Color.argb(245, 34, 197, 94) // Emerald
    }

    private val suggestedPocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        color = Color.argb(235, 251, 146, 60) // Amber dashed suggestion
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }

    private val idlePocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        color = Color.argb(95, 255, 255, 255)
    }

    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 24f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(190, 11, 27, 24)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bounds = tableBounds ?: return
        if (!showGuidelines) return

        val alphaScale = (overlayOpacity * 255f).toInt().coerceIn(40, 255)
        getLocationOnScreen(screenLoc)

        canvas.save()
        canvas.translate(-screenLoc[0].toFloat(), -screenLoc[1].toFloat())

        // 1. Subtle detected inner-nose table rectangle
        tableFramePaint.alpha = (alphaScale * 0.55f).toInt()
        rectF.set(bounds.leftPx, bounds.topPx, bounds.rightPx, bounds.bottomPx)
        canvas.drawRect(rectF, tableFramePaint)

        val ballRadPx = bounds.ballRadiusPx()
        val sol = solution

        // 2. Pocket capture rings
        if (showPocketRings) {
            val suggested = (sol as? ShotSolution.Impossible)?.suggestedPocket
            for (pocket in PocketId.ALL) {
                val pt = bounds.tableToScreen(pocket.center)
                val r = pocket.captureRadius * bounds.widthPx * 1.15f
                val paint = when {
                    pocket == requestedPocket -> activePocketPaint.apply { alpha = alphaScale }
                    pocket == suggested -> suggestedPocketPaint.apply { alpha = alphaScale }
                    else -> idlePocketPaint.apply { alpha = (alphaScale * 0.45f).toInt() }
                }
                canvas.drawCircle(pt.x, pt.y, r, paint)
            }
        }

        // 3. Ball markers & IDs (outlined text instead of dark disc so auto-polls stay clean)
        for (ball in detectedBalls) {
            val pt = bounds.tableToScreen(ball.position)
            when {
                ball.id == selectedTargetBallId && ball.id != 0 -> {
                    selectedBallPaint.alpha = alphaScale
                    canvas.drawCircle(pt.x, pt.y, ballRadPx * 1.50f, selectedBallPaint)
                }
                ball.id == 0 -> {
                    cueLinePaint.alpha = (alphaScale * 0.72f).toInt()
                    cueLinePaint.strokeWidth = 3.2f
                    canvas.drawCircle(pt.x, pt.y, ballRadPx * 1.25f, cueLinePaint)
                    cueLinePaint.strokeWidth = 7f
                }
                selectedTargetBallId == null -> {
                    idlePocketPaint.alpha = (alphaScale * 0.85f).toInt()
                    canvas.drawCircle(pt.x, pt.y, ballRadPx * 1.28f, idlePocketPaint)
                }
            }
            if (showBallIds && ball.id != 0) {
                val textY = pt.y - ballRadPx * 1.38f
                labelTextPaint.textSize = 21f
                labelTextPaint.style = Paint.Style.STROKE
                labelTextPaint.strokeWidth = 4.5f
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
            // Subtle preview of full suggested alternative without overriding user's requested pocket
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
        // Extended aiming line (drawn behind primary paths)
        if (extendedGuidelines) {
            val extOrigin = if (sol.shotType == ShotType.EPIC || sol.shotType == ShotType.KICK) {
                sol.cueStart
            } else {
                sol.ghostBall
            }
            val pExtA = bounds.tableToScreen(extOrigin)
            val pExtB = bounds.tableToScreen(sol.extendedAimEnd)
            extendedPaint.alpha = (alphaScale * 0.65f).toInt()
            canvas.drawLine(pExtA.x, pExtA.y, pExtB.x, pExtB.y, extendedPaint)
        }

        // Cue segments
        sol.cueSegments.forEachIndexed { idx, (a, b) ->
            val pa = bounds.tableToScreen(a)
            val pb = bounds.tableToScreen(b)
            val paint = if (sol.shotType == ShotType.EPIC && idx > 0) {
                epicLegPaint.apply { alpha = alphaScale }
            } else {
                cueLinePaint.apply { alpha = alphaScale }
            }
            canvas.drawLine(pa.x, pa.y, pb.x, pb.y, paint)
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
            canvas.drawLine(pa.x, pa.y, pb.x, pb.y, paint)
        }

        // Ghost ball impact circle
        val ghostPt = bounds.tableToScreen(sol.ghostBall)
        ghostPaint.alpha = alphaScale
        ghostDotPaint.alpha = alphaScale
        canvas.drawCircle(ghostPt.x, ghostPt.y, ballRadPx, ghostPaint)
        canvas.drawCircle(ghostPt.x, ghostPt.y, 4.5f, ghostDotPaint)

        // Cushion contact markers (C1/C2/C3 for Kick/Epic, B1 for Bank)
        val prefix = if (sol.shotType == ShotType.BANK) "B" else "C"
        sol.cushionContacts.forEachIndexed { idx, contact ->
            val pt = bounds.tableToScreen(contact.point)
            bounceDotPaint.alpha = alphaScale
            bounceStrokePaint.alpha = alphaScale
            canvas.drawCircle(pt.x, pt.y, 12f, bounceDotPaint)
            canvas.drawCircle(pt.x, pt.y, 12f, bounceStrokePaint)

            val label = "$prefix${idx + 1}"
            badgeBgPaint.alpha = alphaScale
            canvas.drawRoundRect(pt.x - 22f, pt.y - 42f, pt.x + 22f, pt.y - 16f, 8f, 8f, badgeBgPaint)
            labelTextPaint.alpha = alphaScale
            labelTextPaint.textSize = 18f
            canvas.drawText(label, pt.x, pt.y - 23f, labelTextPaint)
        }
    }

    private fun Vec2.toScreen(bounds: TableScreenBounds): Vec2 = bounds.tableToScreen(this)
}

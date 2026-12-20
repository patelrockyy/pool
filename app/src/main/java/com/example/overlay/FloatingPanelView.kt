package com.example.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.example.data.HelperSettings
import com.example.physics.DetectedBall
import com.example.physics.PocketId
import com.example.physics.ShotSolution
import com.example.physics.ShotType
import com.example.physics.SpinPreset

interface FloatingPanelCallbacks {
    fun onDragBy(dxPx: Int, dyPx: Int)
    fun onScanClicked()
    fun onMinimizeClicked()
    fun onStopClicked()
    fun onTargetBallSelected(ballId: Int)
    fun onPocketSelected(pocket: PocketId)
    fun onShotTypeSelected(shotType: ShotType)
    fun onSpinSelected(spin: SpinPreset)
    fun onToggleGuidelines()
    fun onToggleAutoDetect()
    fun onResizeDelta(deltaDp: Int)
    fun onOpacityChanged(opacity: Float)
}

/**
 * Compact draggable, resizable floating control panel displayed directly over Plato Pool.
 * Enforces manual target ball selection and manual pocket selection with clear impossible alerts.
 */
@SuppressLint("ViewConstructor")
class FloatingPanelView(
    context: Context,
    private val callbacks: FloatingPanelCallbacks
) : LinearLayout(context) {

    private val headerTitle: TextView
    private val statusBanner: TextView
    private val ballRow: LinearLayout
    private val pocketButtons = mutableMapOf<PocketId, TextView>()
    private val shotButtons = mutableMapOf<ShotType, TextView>()
    private val spinButtons = mutableMapOf<SpinPreset, TextView>()
    private val btnShowHide: TextView
    private val btnAuto: TextView
    private val opacityBar: SeekBar

    private var dragStartX = 0f
    private var dragStartY = 0f

    private val cBg = Color.argb(232, 8, 20, 18)
    private val cBorder = Color.argb(210, 38, 196, 142)
    private val cSurface = Color.argb(255, 19, 41, 36)
    private val cAccent = Color.argb(255, 56, 189, 248)
    private val cEmerald = Color.argb(255, 34, 197, 94)
    private val cGold = Color.argb(255, 250, 204, 21)
    private val cCoral = Color.argb(255, 251, 113, 133)
    private val cAmber = Color.argb(255, 251, 146, 60)

    init {
        orientation = VERTICAL
        setPadding(dp(10), dp(8), dp(10), dp(10))
        background = roundedBg(cBg, dp(14).toFloat(), cBorder, dp(1))

        // 1. Draggable header bar
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(6))
        }
        headerTitle = TextView(context).apply {
            text = "8B • 0 balls"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(headerTitle)
        header.addView(makeActionChip("Scan", cEmerald) { callbacks.onScanClicked() })
        header.addView(makeSpacer(4))
        header.addView(makeActionChip("–", cSurface) { callbacks.onMinimizeClicked() })
        header.addView(makeSpacer(4))
        header.addView(makeActionChip("✕", cCoral) { callbacks.onStopClicked() })
        header.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartX = ev.rawX
                    dragStartY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - dragStartX).toInt()
                    val dy = (ev.rawY - dragStartY).toInt()
                    if (dx != 0 || dy != 0) {
                        callbacks.onDragBy(dx, dy)
                        dragStartX = ev.rawX
                        dragStartY = ev.rawY
                    }
                    true
                }
                else -> false
            }
        }
        addView(header)

        // 2. Status banner
        statusBanner = TextView(context).apply {
            text = "Tap a target ball & pocket"
            setTextColor(Color.argb(230, 226, 232, 240))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(5), dp(6), dp(5))
            background = roundedBg(cSurface, dp(8).toFloat(), Color.TRANSPARENT, 0)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        }
        addView(statusBanner)

        // 3. Target ball row (horizontal scroll)
        addView(makeSectionLabel("TARGET BALL (MANUAL)"))
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        }
        ballRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        scroll.addView(ballRow)
        addView(scroll)

        // 4. Pocket 2×3 grid
        addView(makeSectionLabel("POCKET"))
        val pGrid = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        }
        val row1 = LinearLayout(context).apply { orientation = HORIZONTAL }
        val row2 = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            }
        }
        listOf(PocketId.TOP_LEFT, PocketId.MIDDLE_LEFT, PocketId.BOTTOM_LEFT).forEachIndexed { i, p ->
            if (i > 0) row1.addView(makeSpacer(4))
            val btn = makeGridButton(p.shortCode) { callbacks.onPocketSelected(p) }
            pocketButtons[p] = btn
            row1.addView(btn)
        }
        listOf(PocketId.TOP_RIGHT, PocketId.MIDDLE_RIGHT, PocketId.BOTTOM_RIGHT).forEachIndexed { i, p ->
            if (i > 0) row2.addView(makeSpacer(4))
            val btn = makeGridButton(p.shortCode) { callbacks.onPocketSelected(p) }
            pocketButtons[p] = btn
            row2.addView(btn)
        }
        pGrid.addView(row1)
        pGrid.addView(row2)
        addView(pGrid)

        // 5. Shot Type row (4 buttons: Normal, Kick, Bank, Epic)
        addView(makeSectionLabel("SHOT TYPE"))
        val sRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        }
        ShotType.entries.forEachIndexed { i, st ->
            if (i > 0) sRow.addView(makeSpacer(3))
            val btn = makeGridButton(st.shortLabel) { callbacks.onShotTypeSelected(st) }
            shotButtons[st] = btn
            sRow.addView(btn)
        }
        addView(sRow)

        // 6. Spin row (5 discrete presets)
        addView(makeSectionLabel("SPIN PRESET"))
        val spRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        }
        SpinPreset.entries.forEachIndexed { i, sp ->
            if (i > 0) spRow.addView(makeSpacer(3))
            val btn = makeGridButton(sp.shortCode) { callbacks.onSpinSelected(sp) }
            spinButtons[sp] = btn
            spRow.addView(btn)
        }
        addView(spRow)

        // 7. Utility row: Show/Hide, Auto, S-, S+
        val utilRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(4)
            }
        }
        btnShowHide = makeGridButton("Lines: ON") { callbacks.onToggleGuidelines() }
        btnAuto = makeGridButton("Auto: ON") { callbacks.onToggleAutoDetect() }
        utilRow.addView(btnShowHide)
        utilRow.addView(makeSpacer(4))
        utilRow.addView(btnAuto)
        utilRow.addView(makeSpacer(4))
        utilRow.addView(makeActionChip("S-", cSurface) { callbacks.onResizeDelta(-22) })
        utilRow.addView(makeSpacer(3))
        utilRow.addView(makeActionChip("S+", cSurface) { callbacks.onResizeDelta(+22) })
        addView(utilRow)

        // 8. Opacity SeekBar
        val opRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        opRow.addView(TextView(context).apply {
            text = "Opacity"
            setTextColor(Color.argb(180, 203, 213, 225))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        })
        opacityBar = SeekBar(context).apply {
            max = 65 // maps 0..65 -> 0.35..1.00
            progress = 55
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) callbacks.onOpacityChanged(0.35f + progress / 100f)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        opRow.addView(opacityBar)
        addView(opRow)
    }

    fun render(
        settings: HelperSettings,
        balls: List<DetectedBall>,
        selectedTargetBallId: Int?,
        requestedPocket: PocketId,
        solution: ShotSolution?,
        motionInProgress: Boolean
    ) {
        val objectBalls = balls.filter { it.id != 0 }
        headerTitle.text = buildString {
            append("${settings.gameMode.shortCode} • ${objectBalls.size} balls")
            if (motionInProgress) append(" • LIVE")
        }

        when {
            motionInProgress -> {
                statusBanner.text = "Ball moving — guidelines frozen"
                statusBanner.setTextColor(cAmber)
            }
            balls.isEmpty() -> {
                statusBanner.text = "No table detected — tap Scan"
                statusBanner.setTextColor(Color.argb(220, 203, 213, 225))
            }
            selectedTargetBallId == null -> {
                statusBanner.text = "Select a target ball above"
                statusBanner.setTextColor(cGold)
            }
            solution is ShotSolution.Valid -> {
                val railText = if (solution.cushionContacts.isNotEmpty()) {
                    " [${solution.cushionContacts.joinToString("→") { it.edge.shortCode }}]"
                } else ""
                statusBanner.text = "#${solution.targetBall.id} → ${solution.requestedPocket.shortCode}$railText • ${"%.0f".format(solution.cutAngleDeg)}° (${"%.1f".format(solution.solveTimeMs)}ms)"
                statusBanner.setTextColor(cEmerald)
            }
            solution is ShotSolution.Impossible -> {
                val altText = solution.suggestedPocket?.let { " • Try ${it.shortCode}" } ?: ""
                statusBanner.text = "IMPOSSIBLE: ${solution.requestedPocket.shortCode}$altText"
                statusBanner.setTextColor(cCoral)
            }
            else -> {
                statusBanner.text = "Ready"
                statusBanner.setTextColor(Color.WHITE)
            }
        }

        // Rebuild target ball chips cleanly
        ballRow.removeAllViews()
        if (objectBalls.isEmpty()) {
            ballRow.addView(TextView(context).apply {
                text = "Waiting for scan…"
                setTextColor(Color.argb(140, 203, 213, 225))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(dp(4), dp(6), dp(4), dp(6))
            })
        } else {
            objectBalls.forEachIndexed { idx, ball ->
                if (idx > 0) ballRow.addView(makeSpacer(4))
                val selected = ball.id == selectedTargetBallId
                val chip = TextView(context).apply {
                    text = "#${ball.id}"
                    setTextColor(if (selected) Color.BLACK else Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setPadding(dp(10), dp(7), dp(10), dp(7))
                    background = roundedBg(
                        if (selected) cGold else ball.colorArgb,
                        dp(999).toFloat(),
                        if (selected) Color.WHITE else Color.argb(140, 255, 255, 255),
                        if (selected) dp(2) else dp(1)
                    )
                    setOnClickListener { callbacks.onTargetBallSelected(ball.id) }
                }
                ballRow.addView(chip)
            }
        }

        // Update Pocket buttons
        pocketButtons.forEach { (p, tv) ->
            val sel = p == requestedPocket
            val isAlt = solution is ShotSolution.Impossible && solution.suggestedPocket == p
            tv.background = roundedBg(
                when {
                    sel -> cEmerald
                    isAlt -> Color.argb(110, 251, 146, 60)
                    else -> cSurface
                },
                dp(8).toFloat(),
                if (isAlt) cAmber else Color.TRANSPARENT,
                if (isAlt) dp(1) else 0
            )
            tv.setTextColor(if (sel) Color.BLACK else Color.WHITE)
        }

        // Update Shot Type buttons
        shotButtons.forEach { (st, tv) ->
            val sel = st == settings.selectedShotType
            tv.background = roundedBg(
                if (sel) cAccent else cSurface,
                dp(8).toFloat(),
                Color.TRANSPARENT,
                0
            )
            tv.setTextColor(if (sel) Color.BLACK else Color.WHITE)
        }

        // Update Spin buttons
        spinButtons.forEach { (sp, tv) ->
            val sel = sp == settings.selectedSpin
            tv.background = roundedBg(
                if (sel) cGold else cSurface,
                dp(8).toFloat(),
                Color.TRANSPARENT,
                0
            )
            tv.setTextColor(if (sel) Color.BLACK else Color.WHITE)
        }

        btnShowHide.text = if (settings.showGuidelines) "Lines: ON" else "Lines: OFF"
        btnShowHide.background = roundedBg(if (settings.showGuidelines) cEmerald else cSurface, dp(8).toFloat(), Color.TRANSPARENT, 0)
        btnShowHide.setTextColor(if (settings.showGuidelines) Color.BLACK else Color.WHITE)

        btnAuto.text = if (settings.autoDetectTable) "Auto: ON" else "Auto: OFF"
        btnAuto.background = roundedBg(if (settings.autoDetectTable) cAccent else cSurface, dp(8).toFloat(), Color.TRANSPARENT, 0)
        btnAuto.setTextColor(if (settings.autoDetectTable) Color.BLACK else Color.WHITE)

        val expectedProg = ((settings.overlayOpacity - 0.35f) * 100f).toInt().coerceIn(0, 65)
        if (opacityBar.progress != expectedProg) {
            opacityBar.progress = expectedProg
        }
    }

    private fun makeSectionLabel(title: String): TextView = TextView(context).apply {
        text = title
        setTextColor(Color.argb(170, 148, 163, 184))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(2), 0, 0, dp(3))
    }

    private fun makeGridButton(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(4), dp(8), dp(4), dp(8))
        background = roundedBg(cSurface, dp(8).toFloat(), Color.TRANSPARENT, 0)
        layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        setOnClickListener { onClick() }
    }

    private fun makeActionChip(label: String, bgColor: Int, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        setTextColor(if (bgColor == cEmerald || bgColor == cCoral) Color.BLACK else Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(9), dp(6), dp(9), dp(6))
        background = roundedBg(bgColor, dp(8).toFloat(), Color.TRANSPARENT, 0)
        setOnClickListener { onClick() }
    }

    private fun makeSpacer(widthDp: Int): View = View(context).apply {
        layoutParams = LayoutParams(dp(widthDp), 1)
    }

    private fun roundedBg(fill: Int, radiusPx: Float, stroke: Int, strokeWidth: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fill)
        if (strokeWidth > 0) setStroke(strokeWidth, stroke)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}

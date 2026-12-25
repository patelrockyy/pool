package com.example.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import com.example.data.HelperSettings
import com.example.physics.DetectedBall
import com.example.physics.PocketId
import com.example.physics.ShotSolution
import com.example.physics.ShotType
import com.example.physics.SpinPreset
import com.example.vision.AimAlignmentResult
import com.example.vision.AlignmentStatus
import com.example.vision.LastShotAudit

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
    fun onToggleAlignCheck()
    fun onCyclePathClicked()
}

/**
 * Ultra-compact draggable top floating control strip designed to fit entirely in the
 * upper non-table header area of Plato Pool (~100dp tall collapsed, zero table obstruction).
 * Optional toggles (Lines, Auto, Chk) live inside the collapsible ⚙ drawer; game mode,
 * width, and opacity are configured in the main app settings screen.
 */
@SuppressLint("ViewConstructor")
class FloatingPanelView(
    context: Context,
    private val callbacks: FloatingPanelCallbacks
) : LinearLayout(context) {

    private val statusLabel: TextView
    private val pathChip: TextView
    private val tryAltChip: TextView
    private val ballRow: LinearLayout
    private val pocketButtons = mutableMapOf<PocketId, TextView>()
    private val btnShotDropdown: TextView
    private val spinButtons = mutableMapOf<SpinPreset, TextView>()
    private val optionsDrawer: LinearLayout
    private val btnOptions: TextView
    private val btnShowHide: TextView
    private val btnAuto: TextView
    private val btnAlign: TextView

    private var optionsExpanded = false
    private var activeDropdown: PopupWindow? = null
    private var lastBallRowKey: String = ""
    private var suggestedPocket: PocketId? = null
    private var suggestedSpin: SpinPreset? = null
    private var suggestNormalFallback: Boolean = false
    private var dragStartX = 0f
    private var dragStartY = 0f

    // Dark slate palette so panel chrome does NOT resemble green pool felt during auto-polls
    private val cBg = Color.argb(236, 15, 18, 28)
    private val cBorder = Color.argb(190, 56, 189, 248)
    private val cSurface = Color.argb(255, 30, 36, 52)
    private val cAccent = Color.argb(255, 56, 189, 248)
    private val cEmerald = Color.argb(255, 34, 197, 94)
    private val cGold = Color.argb(255, 250, 204, 21)
    private val cCoral = Color.argb(255, 251, 113, 133)
    private val cAmber = Color.argb(255, 251, 146, 60)

    init {
        orientation = VERTICAL
        setPadding(dp(6), dp(4), dp(6), dp(4))
        background = roundedBg(cBg, dp(10).toFloat(), cBorder, dp(1))

        // Row 1 (24dp): Draggable header bar — ✕ separated on LEFT, grip + status + TRY + Scan + ⚙ + – on RIGHT
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(24)).apply {
                bottomMargin = dp(2)
            }
        }
        header.addView(makeMiniAction("✕", cCoral, Color.BLACK) { callbacks.onStopClicked() })
        header.addView(makeSpacer(4))

        val grip = TextView(context).apply {
            text = "⋮⋮"
            setTextColor(Color.argb(170, 148, 163, 184))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            setPadding(dp(2), 0, dp(4), 0)
        }
        header.addView(grip)

        statusLabel = TextView(context).apply {
            text = "Tap Scan / AIM"
            setTextColor(Color.argb(235, 226, 232, 240))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(statusLabel)

        pathChip = makeMiniAction("1/2▸", Color.argb(255, 168, 85, 247), Color.WHITE) {
            callbacks.onCyclePathClicked()
        }.apply {
            visibility = View.GONE
        }
        header.addView(pathChip)
        header.addView(makeSpacer(2))

        tryAltChip = makeMiniAction("TRY", cAmber, Color.BLACK) {
            when {
                suggestedPocket != null || suggestedSpin != null -> {
                    suggestedPocket?.let { callbacks.onPocketSelected(it) }
                    suggestedSpin?.let { callbacks.onSpinSelected(it) }
                }
                suggestNormalFallback -> {
                    callbacks.onShotTypeSelected(ShotType.NORMAL)
                }
            }
        }.apply {
            visibility = View.GONE
        }
        header.addView(tryAltChip)
        header.addView(makeSpacer(3))

        header.addView(makeMiniAction("Scan", cAccent, Color.BLACK) { callbacks.onScanClicked() })
        header.addView(makeSpacer(3))

        btnOptions = makeMiniAction("⚙", cSurface, Color.WHITE) {
            optionsExpanded = !optionsExpanded
            optionsDrawer.visibility = if (optionsExpanded) View.VISIBLE else View.GONE
            btnOptions.background = roundedBg(
                if (optionsExpanded) cAccent else cSurface,
                dp(6).toFloat(),
                Color.TRANSPARENT,
                0
            )
            btnOptions.setTextColor(if (optionsExpanded) Color.BLACK else Color.WHITE)
        }
        header.addView(btnOptions)
        header.addView(makeSpacer(3))

        header.addView(makeMiniAction("–", cSurface, Color.WHITE) { callbacks.onMinimizeClicked() })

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

        // Row 2 (23dp): Full-width horizontal scrollable manual target ball chips
        val ballScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(23)).apply {
                bottomMargin = dp(2)
            }
        }
        ballRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        ballScroll.addView(ballRow)
        addView(ballScroll)

        // Row 3 (22dp): 6 Pocket buttons in a single slim strip
        val pRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(22)).apply {
                bottomMargin = dp(2)
            }
        }
        val orderedPockets = listOf(
            PocketId.TOP_LEFT,
            PocketId.MIDDLE_LEFT,
            PocketId.BOTTOM_LEFT,
            PocketId.TOP_RIGHT,
            PocketId.MIDDLE_RIGHT,
            PocketId.BOTTOM_RIGHT
        )
        orderedPockets.forEachIndexed { i, p ->
            if (i > 0) pRow.addView(makeSpacer(2))
            val btn = makeGridButton(p.shortCode, weight = 1f) { callbacks.onPocketSelected(p) }
            pocketButtons[p] = btn
            pRow.addView(btn)
        }
        addView(pRow)

        // Row 4 (22dp): Shot dropdown on left + inline 5 discrete spin buttons (N/L/R/T/B) on right
        val ssRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(22))
        }
        btnShotDropdown = makeGridButton("Shot: Normal ▾", weight = 2.6f) {
            showShotTypeDropdown()
        }
        ssRow.addView(btnShotDropdown)
        ssRow.addView(View(context).apply {
            setBackgroundColor(Color.argb(90, 148, 163, 184))
            layoutParams = LayoutParams(dp(1), dp(14)).apply {
                leftMargin = dp(4)
                rightMargin = dp(4)
            }
        })
        SpinPreset.entries.forEachIndexed { i, sp ->
            if (i > 0) ssRow.addView(makeSpacer(2))
            val btn = makeGridButton(sp.shortCode, weight = 0.85f) { callbacks.onSpinSelected(sp) }
            spinButtons[sp] = btn
            ssRow.addView(btn)
        }
        addView(ssRow)

        // Collapsible Row 5 (hidden by default so panel stays ~99dp tall!)
        optionsDrawer = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = View.GONE
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            }
        }
        val utilRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(24)).apply {
                bottomMargin = dp(3)
            }
        }
        btnShowHide = makeGridButton("Lines: ON", weight = 1f) { callbacks.onToggleGuidelines() }
        btnAuto = makeGridButton("Auto: ON", weight = 1f) { callbacks.onToggleAutoDetect() }
        btnAlign = makeGridButton("Chk: ON", weight = 1f) { callbacks.onToggleAlignCheck() }
        utilRow.addView(btnShowHide)
        utilRow.addView(makeSpacer(3))
        utilRow.addView(btnAuto)
        utilRow.addView(makeSpacer(3))
        utilRow.addView(btnAlign)
        optionsDrawer.addView(utilRow)
        addView(optionsDrawer)
    }

    fun render(
        settings: HelperSettings,
        tableDetected: Boolean,
        balls: List<DetectedBall>,
        selectedTargetBallId: Int?,
        requestedPocket: PocketId,
        solution: ShotSolution?,
        motionInProgress: Boolean,
        alignmentResult: AimAlignmentResult? = null,
        alignCheckEnabled: Boolean = true,
        normalFallbackAvailable: Boolean = false,
        pathIndex: Int = 0,
        totalPaths: Int = 1,
        lastShotAudit: LastShotAudit? = null
    ) {
        val objectBalls = balls.filter { it.id != 0 }
        val hasCue = balls.any { it.id == 0 }
        val mode = settings.gameMode.shortCode

        if (solution is ShotSolution.Valid && totalPaths > 1) {
            pathChip.text = "${(pathIndex % totalPaths) + 1}/${totalPaths}▸"
            pathChip.visibility = View.VISIBLE
        } else {
            pathChip.visibility = View.GONE
        }

        val imp = solution as? ShotSolution.Impossible
        suggestedPocket = imp?.suggestedPocket
        suggestedSpin = imp?.suggestedSpin
        suggestNormalFallback = imp != null &&
            settings.selectedShotType != ShotType.NORMAL &&
            normalFallbackAvailable
        when {
            imp != null && suggestedSpin != null && suggestedPocket == null -> {
                tryAltChip.text = "→${suggestedSpin!!.shortCode}"
                tryAltChip.background = roundedBg(cGold, dp(6).toFloat(), Color.TRANSPARENT, 0)
                tryAltChip.setTextColor(Color.BLACK)
                tryAltChip.visibility = View.VISIBLE
            }
            imp != null && suggestedPocket != null -> {
                val spinTag = suggestedSpin?.let { "·${it.shortCode}" } ?: ""
                tryAltChip.text = "→${suggestedPocket!!.shortCode}$spinTag"
                tryAltChip.background = roundedBg(cAmber, dp(6).toFloat(), Color.TRANSPARENT, 0)
                tryAltChip.setTextColor(Color.BLACK)
                tryAltChip.visibility = View.VISIBLE
            }
            suggestNormalFallback -> {
                tryAltChip.text = "→Nrm"
                tryAltChip.background = roundedBg(cAccent, dp(6).toFloat(), Color.TRANSPARENT, 0)
                tryAltChip.setTextColor(Color.BLACK)
                tryAltChip.visibility = View.VISIBLE
            }
            else -> {
                tryAltChip.visibility = View.GONE
            }
        }

        when {
            motionInProgress -> {
                if (lastShotAudit != null) {
                    val absDeg = kotlin.math.abs(lastShotAudit.deltaDeg)
                    val dir = if (lastShotAudit.deltaDeg >= 0f) "↻" else "↺"
                    statusLabel.typeface = Typeface.MONOSPACE
                    statusLabel.text = "LAST $dir${"%.1f".format(absDeg)}°/${"%.1f".format(lastShotAudit.lateralErrorPx)}px (${lastShotAudit.targetLabel})"
                    statusLabel.setTextColor(if (absDeg < 1.0f) cEmerald else cAmber)
                } else {
                    statusLabel.typeface = Typeface.DEFAULT_BOLD
                    statusLabel.text = "$mode • Moving (frozen)"
                    statusLabel.setTextColor(cAmber)
                }
            }
            !tableDetected -> {
                statusLabel.typeface = Typeface.DEFAULT_BOLD
                statusLabel.text = "$mode • No table — tap AIM"
                statusLabel.setTextColor(cCoral)
            }
            !hasCue && objectBalls.isEmpty() -> {
                statusLabel.typeface = Typeface.DEFAULT_BOLD
                statusLabel.text = "$mode • Table OK • 0 balls"
                statusLabel.setTextColor(cAmber)
            }
            !hasCue -> {
                statusLabel.typeface = Typeface.DEFAULT_BOLD
                statusLabel.text = "$mode • No cue (${objectBalls.size}b) — AIM"
                statusLabel.setTextColor(cAmber)
            }
            selectedTargetBallId == null -> {
                statusLabel.typeface = Typeface.DEFAULT_BOLD
                statusLabel.text = "$mode • Tap #ball (${objectBalls.size})"
                statusLabel.setTextColor(cGold)
            }
            solution is ShotSolution.Valid -> {
                val railText = if (solution.cushionContacts.isNotEmpty()) {
                    " [${solution.cushionContacts.joinToString("→") { it.edge.shortCode }}]"
                } else ""
                val pwrText = if (solution.cushionContacts.isNotEmpty()) {
                    " P${(solution.recommendedPower01 * 100f).toInt()}%"
                } else ""
                val labelTarget = if (solution.isTouchOnly) {
                    "TOUCH #${solution.targetBall.id}"
                } else {
                    "#${solution.targetBall.id}→${solution.requestedPocket.shortCode}"
                }
                if (alignmentResult != null) {
                    val absDeg = kotlin.math.abs(alignmentResult.deltaDeg)
                    val dir = if (alignmentResult.deltaDeg >= 0f) "↻" else "↺"
                    val pxStr = "%.1f".format(alignmentResult.lateralErrorPx)
                    statusLabel.typeface = Typeface.MONOSPACE
                    statusLabel.text = "$dir${"%.1f".format(absDeg)}° (${pxStr}px) • $labelTarget$pwrText"
                    statusLabel.setTextColor(if (absDeg < 1.0f) cEmerald else cAmber)
                } else {
                    statusLabel.typeface = Typeface.DEFAULT_BOLD
                    statusLabel.text = "$labelTarget$railText ${"%.0f".format(solution.cutAngleDeg)}°$pwrText"
                    statusLabel.setTextColor(if (solution.isTouchOnly) cAmber else cEmerald)
                }
            }
            solution is ShotSolution.Impossible -> {
                when {
                    solution.suggestedSpin != null && solution.suggestedPocket == null -> {
                        statusLabel.text = "TRY ${solution.suggestedSpin.shortCode}→${solution.requestedPocket.shortCode}"
                        statusLabel.setTextColor(cGold)
                    }
                    solution.suggestedPocket != null -> {
                        val spinTag = solution.suggestedSpin?.let { " ${it.shortCode}" } ?: ""
                        statusLabel.text = "NO ${solution.requestedPocket.shortCode} • TRY ${solution.suggestedPocket.shortCode}$spinTag"
                        statusLabel.setTextColor(cAmber)
                    }
                    settings.selectedShotType == ShotType.NORMAL -> {
                        statusLabel.text = "NO ${solution.requestedPocket.shortCode}"
                        statusLabel.setTextColor(cCoral)
                    }
                    else -> {
                        statusLabel.text = "NO ${solution.requestedPocket.shortCode} (${settings.selectedShotType.shortLabel})"
                        statusLabel.setTextColor(cCoral)
                    }
                }
            }
            else -> {
                statusLabel.text = "$mode • Ready (${objectBalls.size}b)"
                statusLabel.setTextColor(Color.WHITE)
            }
        }

        // Rebuild compact ball selector chips ONLY when the ball list, table state, or selection changes
        val newBallRowKey = "$tableDetected|$selectedTargetBallId|${objectBalls.joinToString(",") { "${it.id}:${it.colorArgb}" }}"
        if (newBallRowKey != lastBallRowKey) {
            lastBallRowKey = newBallRowKey
            ballRow.removeAllViews()
            if (objectBalls.isEmpty()) {
                ballRow.addView(TextView(context).apply {
                    text = if (!tableDetected) "Park panel above table & tap AIM" else "No object balls found — tap AIM"
                    setTextColor(Color.argb(160, 203, 213, 225))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                    includeFontPadding = false
                    setPadding(dp(2), 0, dp(2), 0)
                })
            } else {
                objectBalls.forEachIndexed { idx, ball ->
                    if (idx > 0) ballRow.addView(makeSpacer(4))
                    val selected = ball.id == selectedTargetBallId
                    val chip = TextView(context).apply {
                        text = "#${ball.id}"
                        setTextColor(if (selected) Color.BLACK else Color.WHITE)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                        typeface = Typeface.DEFAULT_BOLD
                        includeFontPadding = false
                        gravity = Gravity.CENTER
                        setPadding(dp(8), 0, dp(8), 0)
                        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(20))
                        background = roundedBg(
                            if (selected) cGold else ball.colorArgb,
                            dp(999).toFloat(),
                            if (selected) Color.WHITE else Color.argb(150, 255, 255, 255),
                            if (selected) dp(2) else dp(1)
                        )
                        setOnClickListener { callbacks.onTargetBallSelected(ball.id) }
                    }
                    ballRow.addView(chip)
                }
            }
        }

        // Update Pocket pills
        pocketButtons.forEach { (p, tv) ->
            val sel = p == requestedPocket
            val isAlt = solution is ShotSolution.Impossible && solution.suggestedPocket == p
            tv.background = roundedBg(
                when {
                    sel -> cEmerald
                    isAlt -> Color.argb(115, 251, 146, 60)
                    else -> cSurface
                },
                dp(6).toFloat(),
                if (isAlt) cAmber else Color.TRANSPARENT,
                if (isAlt) dp(1) else 0
            )
            tv.setTextColor(if (sel) Color.BLACK else Color.WHITE)
        }

        // Update Shot Type dropdown pill
        lastShotType = settings.selectedShotType
        val nonNormalShot = settings.selectedShotType != ShotType.NORMAL
        btnShotDropdown.text = "Shot: ${settings.selectedShotType.shortLabel} ▾"
        btnShotDropdown.background = roundedBg(
            if (nonNormalShot) cAccent else cSurface,
            dp(6).toFloat(),
            if (nonNormalShot) Color.TRANSPARENT else Color.argb(110, 56, 189, 248),
            if (nonNormalShot) 0 else dp(1)
        )
        btnShotDropdown.setTextColor(if (nonNormalShot) Color.BLACK else Color.WHITE)

        // Update inline Spin pills (highlight suggested alternative spin when available)
        spinButtons.forEach { (sp, tv) ->
            val sel = sp == settings.selectedSpin
            val isAlt = solution is ShotSolution.Impossible && solution.suggestedSpin == sp
            tv.background = roundedBg(
                when {
                    sel -> cGold
                    isAlt -> Color.argb(120, 250, 204, 21)
                    else -> cSurface
                },
                dp(6).toFloat(),
                if (isAlt) cGold else Color.TRANSPARENT,
                if (isAlt) dp(1) else 0
            )
            tv.setTextColor(if (sel) Color.BLACK else Color.WHITE)
        }

        btnShowHide.text = if (settings.showGuidelines) "Lines: ON" else "Lines: OFF"
        btnShowHide.background = roundedBg(if (settings.showGuidelines) cEmerald else cSurface, dp(6).toFloat(), Color.TRANSPARENT, 0)
        btnShowHide.setTextColor(if (settings.showGuidelines) Color.BLACK else Color.WHITE)

        btnAuto.text = if (settings.autoDetectTable) "Auto: ON" else "Auto: OFF"
        btnAuto.background = roundedBg(if (settings.autoDetectTable) cAccent else cSurface, dp(6).toFloat(), Color.TRANSPARENT, 0)
        btnAuto.setTextColor(if (settings.autoDetectTable) Color.BLACK else Color.WHITE)

        btnAlign.text = if (alignCheckEnabled) "Chk: ON" else "Chk: OFF"
        btnAlign.background = roundedBg(if (alignCheckEnabled) cEmerald else cSurface, dp(6).toFloat(), Color.TRANSPARENT, 0)
        btnAlign.setTextColor(if (alignCheckEnabled) Color.BLACK else Color.WHITE)
    }

    private fun makeGridButton(label: String, weight: Float, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        maxLines = 1
        gravity = Gravity.CENTER
        setPadding(dp(2), 0, dp(2), 0)
        background = roundedBg(cSurface, dp(6).toFloat(), Color.TRANSPARENT, 0)
        layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, weight)
        setOnClickListener { onClick() }
    }

    private fun makeMiniAction(label: String, bgColor: Int, fgColor: Int, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        setTextColor(fgColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        gravity = Gravity.CENTER
        setPadding(dp(6), 0, dp(6), 0)
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(20))
        background = roundedBg(bgColor, dp(6).toFloat(), Color.TRANSPARENT, 0)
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

    private var lastShotType: ShotType = ShotType.NORMAL

    private fun showShotTypeDropdown() {
        val items = ShotType.entries.map { it.label }
        showDarkDropdown(
            anchor = btnShotDropdown,
            items = items,
            selectedIndex = ShotType.entries.indexOf(lastShotType),
            accentColor = cAccent
        ) { idx ->
            ShotType.entries.getOrNull(idx)?.let { callbacks.onShotTypeSelected(it) }
        }
    }

    private fun showDarkDropdown(
        anchor: View,
        items: List<String>,
        selectedIndex: Int,
        accentColor: Int,
        onSelect: (Int) -> Unit
    ) {
        activeDropdown?.dismiss()
        val container = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = roundedBg(cBg, dp(8).toFloat(), accentColor, dp(1))
        }
        val popup = PopupWindow(
            container,
            maxOf(anchor.width, dp(128)),
            LayoutParams.WRAP_CONTENT,
            true
        ).apply {
            isOutsideTouchable = true
            elevation = dp(8).toFloat()
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        }
        items.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            val row = TextView(context).apply {
                text = if (selected) "✓ $label" else label
                setTextColor(if (selected) Color.BLACK else Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                includeFontPadding = false
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(7), dp(10), dp(7))
                background = roundedBg(
                    if (selected) accentColor else Color.TRANSPARENT,
                    dp(5).toFloat(),
                    Color.TRANSPARENT,
                    0
                )
                setOnClickListener {
                    popup.dismiss()
                    onSelect(idx)
                }
            }
            container.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        activeDropdown = popup
        popup.setOnDismissListener { if (activeDropdown === popup) activeDropdown = null }
        popup.showAsDropDown(anchor, 0, dp(3))
    }

    override fun onDetachedFromWindow() {
        activeDropdown?.dismiss()
        activeDropdown = null
        super.onDetachedFromWindow()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}

package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.physics.PocketId
import com.example.physics.ShotSolution
import com.example.physics.ShotType
import com.example.physics.SpinPreset
import com.example.physics.TableGeometry
import com.example.physics.Vec2
import com.example.ui.SandboxState
import com.example.ui.theme.BounceCoral
import com.example.ui.theme.CueCyan
import com.example.ui.theme.DeepSlate
import com.example.ui.theme.EpicViolet
import com.example.ui.theme.FeltBorder
import com.example.ui.theme.FeltCard
import com.example.ui.theme.PocketEmerald
import com.example.ui.theme.SuggestAmber
import com.example.ui.theme.TableFeltDark
import com.example.ui.theme.TableFeltGreen
import com.example.ui.theme.TableWood
import com.example.ui.theme.TargetGold

private enum class DragTarget { CUE, TARGET, BLOCKER }

@Composable
fun SandboxScreen(
    state: SandboxState,
    onShotType: (ShotType) -> Unit,
    onPocket: (PocketId) -> Unit,
    onSpin: (SpinPreset) -> Unit,
    onToggleBlocker: () -> Unit,
    onMoveCue: (Vec2) -> Unit,
    onMoveTarget: (Vec2) -> Unit,
    onMoveBlocker: (Vec2) -> Unit
) {
    var activeDrag by remember { mutableStateOf<DragTarget?>(null) }
    val scroll = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DeepSlate)
            .verticalScroll(scroll)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Solve status banner
        val sol = state.solution
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = FeltCard),
            border = BorderStroke(
                1.dp,
                when (sol) {
                    is ShotSolution.Valid -> if (sol.isTouchOnly) SuggestAmber else PocketEmerald
                    is ShotSolution.Impossible -> BounceCoral
                    null -> FeltBorder
                }
            ),
            shape = RoundedCornerShape(14.dp)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                when (sol) {
                    is ShotSolution.Valid -> {
                        val railChain = if (sol.cushionContacts.isEmpty()) "Direct" else sol.cushionContacts.joinToString(" → ") {
                            "${it.edge.shortCode}(${"%.0f".format(it.inAngleDeg)}°→${"%.0f".format(it.outAngleDeg)}°)"
                        }
                        val header = if (sol.isTouchOnly) {
                            "${sol.shotType.label} TOUCH • #${sol.targetBall.id} (safety)"
                        } else {
                            "${sol.shotType.label} • #${sol.targetBall.id} → ${sol.requestedPocket.shortCode}"
                        }
                        Text(
                            text = "$header • Cut ${"%.1f".format(sol.cutAngleDeg)}° • ${"%.2f".format(sol.solveTimeMs)} ms",
                            style = MaterialTheme.typography.titleSmall,
                            color = if (sol.isTouchOnly) SuggestAmber else PocketEmerald
                        )
                        Text(
                            text = "Rails: $railChain • Suggested power: ${(sol.recommendedPower01 * 100).toInt()}%",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    is ShotSolution.Impossible -> {
                        Text(
                            text = "IMPOSSIBLE — ${sol.reason}",
                            style = MaterialTheme.typography.titleSmall,
                            color = BounceCoral
                        )
                        val hint = when {
                            sol.suggestedPocket == null && sol.suggestedSpin != null ->
                                "Try spin: ${sol.suggestedSpin.label} (${sol.suggestedSpin.shortCode}) — not auto-switched"
                            sol.suggestedPocket != null && sol.suggestedSpin != null ->
                                "Alternative available: ${sol.suggestedPocket.shortCode} with ${sol.suggestedSpin.shortCode} spin (not auto-switched)"
                            sol.suggestedPocket != null ->
                                "Alternative available: ${sol.suggestedPocket.shortCode} (not auto-switched)"
                            else -> "All 6 pockets and 5 spins are blocked or unreachable"
                        }
                        Text(
                            text = hint,
                            style = MaterialTheme.typography.bodySmall,
                            color = SuggestAmber
                        )
                    }
                    null -> Text("Drag balls to solve", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        // Interactive calibrated 1 : 1.983 Plato Table Canvas
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            val aspect = TableGeometry.WIDTH / TableGeometry.HEIGHT
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspect)
                    .testTag("sandbox_table_canvas")
                    .pointerInput(state.includeBlocker) {
                        detectDragGestures(
                            onDragStart = { offset ->
                                val pad = size.width * 0.06f
                                val playW = size.width - pad * 2f
                                val playH = size.height - pad * 2f
                                val pt = Vec2(
                                    ((offset.x - pad) / playW) * TableGeometry.WIDTH,
                                    ((offset.y - pad) / playH) * TableGeometry.HEIGHT
                                )
                                val dCue = pt.distanceTo(state.cueBall.position)
                                val dTgt = pt.distanceTo(state.targetBall.position)
                                val dBlk = if (state.includeBlocker) pt.distanceTo(state.blockerBall.position) else 99f
                                activeDrag = when {
                                    dCue <= dTgt && dCue <= dBlk && dCue < 0.28f -> DragTarget.CUE
                                    dTgt <= dBlk && dTgt < 0.28f -> DragTarget.TARGET
                                    state.includeBlocker && dBlk < 0.28f -> DragTarget.BLOCKER
                                    else -> null
                                }
                            },
                            onDragEnd = { activeDrag = null },
                            onDragCancel = { activeDrag = null },
                            onDrag = { change, _ ->
                                val target = activeDrag ?: return@detectDragGestures
                                change.consume()
                                val pad = size.width * 0.06f
                                val playW = size.width - pad * 2f
                                val playH = size.height - pad * 2f
                                val pt = Vec2(
                                    ((change.position.x - pad) / playW) * TableGeometry.WIDTH,
                                    ((change.position.y - pad) / playH) * TableGeometry.HEIGHT
                                )
                                when (target) {
                                    DragTarget.CUE -> onMoveCue(pt)
                                    DragTarget.TARGET -> onMoveTarget(pt)
                                    DragTarget.BLOCKER -> onMoveBlocker(pt)
                                }
                            }
                        )
                    }
            ) {
                val pad = size.width * 0.06f
                val playW = size.width - pad * 2f
                val playH = size.height - pad * 2f
                fun toPx(p: Vec2) = Offset(
                    pad + (p.x / TableGeometry.WIDTH) * playW,
                    pad + (p.y / TableGeometry.HEIGHT) * playH
                )
                val ballRadPx = (TableGeometry.BALL_RADIUS / TableGeometry.WIDTH) * playW

                // Outer wooden frame
                drawRoundRect(
                    color = TableWood,
                    cornerRadius = CornerRadius(24f, 24f)
                )
                // Inner playing bed (1 : 1.983)
                drawRect(
                    color = TableFeltGreen,
                    topLeft = Offset(pad, pad),
                    size = Size(playW, playH)
                )
                drawRect(
                    color = TableFeltDark,
                    topLeft = Offset(pad, pad),
                    size = Size(playW, playH),
                    style = Stroke(width = 6f)
                )
                // Baulk line
                val baulkY = pad + playH * 0.75f
                drawLine(
                    color = Color.White.copy(alpha = 0.22f),
                    start = Offset(pad, baulkY),
                    end = Offset(pad + playW, baulkY),
                    strokeWidth = 2f
                )

                // Pockets
                val suggestedPocket = (sol as? ShotSolution.Impossible)?.suggestedPocket
                for (pocket in PocketId.ALL) {
                    val pc = toPx(pocket.center)
                    val holeR = pocket.visualHoleRadius * playW
                    drawCircle(color = Color.Black, radius = holeR, center = pc)
                    if (pocket == state.selectedPocket) {
                        drawCircle(color = PocketEmerald, radius = holeR * 1.25f, center = pc, style = Stroke(width = 6f))
                    } else if (pocket == suggestedPocket) {
                        drawCircle(
                            color = SuggestAmber,
                            radius = holeR * 1.25f,
                            center = pc,
                            style = Stroke(width = 5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))
                        )
                    }
                }

                // Active solution trajectories
                if (sol is ShotSolution.Valid) {
                    // Extended line
                    val extA = toPx(if (sol.shotType == ShotType.EPIC || sol.shotType == ShotType.KICK || sol.shotType == ShotType.KICK_2B) sol.cueStart else sol.ghostBall)
                    val extB = toPx(sol.extendedAimEnd)
                    drawLine(
                        color = CueCyan.copy(alpha = 0.55f),
                        start = extA,
                        end = extB,
                        strokeWidth = 3f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f))
                    )
                    // Cue segments
                    sol.cueSegments.forEachIndexed { idx, (a, b) ->
                        val isEpicBounce = (sol.shotType == ShotType.EPIC || sol.shotType == ShotType.KICK_2B) && idx > 0
                        drawLine(
                            color = if (isEpicBounce) EpicViolet else CueCyan,
                            start = toPx(a),
                            end = toPx(b),
                            strokeWidth = if (isEpicBounce) 5.5f else 6.5f,
                            cap = StrokeCap.Round,
                            pathEffect = if (isEpicBounce) PathEffect.dashPathEffect(floatArrayOf(16f, 10f)) else null
                        )
                    }
                    // Target segments
                    sol.targetSegments.forEachIndexed { idx, (a, b) ->
                        val isBankRebound = sol.shotType == ShotType.BANK && idx > 0
                        val segColor = when {
                            sol.isTouchOnly -> SuggestAmber
                            isBankRebound -> PocketEmerald
                            else -> TargetGold
                        }
                        drawLine(
                            color = segColor,
                            start = toPx(a),
                            end = toPx(b),
                            strokeWidth = 6f,
                            cap = StrokeCap.Round,
                            pathEffect = if (isBankRebound || sol.isTouchOnly) PathEffect.dashPathEffect(floatArrayOf(16f, 10f)) else null
                        )
                    }
                    // Ghost ball
                    val gPx = toPx(sol.ghostBall)
                    drawCircle(
                        color = Color.White,
                        radius = ballRadPx,
                        center = gPx,
                        style = Stroke(width = 3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)))
                    )
                    drawCircle(color = Color.White, radius = 4f, center = gPx)
                    // Cushion contacts
                    sol.cushionContacts.forEach { contact ->
                        val cp = toPx(contact.point)
                        drawCircle(color = BounceCoral, radius = 10f, center = cp)
                        drawCircle(color = Color.White, radius = 10f, center = cp, style = Stroke(width = 2.5f))
                    }
                }

                // Blocker ball
                if (state.includeBlocker) {
                    val bp = toPx(state.blockerBall.position)
                    drawCircle(color = Color(state.blockerBall.colorArgb), radius = ballRadPx, center = bp)
                    drawCircle(color = Color.White, radius = ballRadPx, center = bp, style = Stroke(width = 2.5f))
                }
                // Target 9-ball
                val tp = toPx(state.targetBall.position)
                drawCircle(color = TargetGold.copy(alpha = 0.35f), radius = ballRadPx * 1.45f, center = tp, style = Stroke(width = 4f))
                drawCircle(color = Color(state.targetBall.colorArgb), radius = ballRadPx, center = tp)
                drawCircle(color = Color.White, radius = ballRadPx, center = tp, style = Stroke(width = 2.5f))
                // Cue ball
                val cp = toPx(state.cueBall.position)
                drawCircle(color = Color(0xFFF8FAFC), radius = ballRadPx, center = cp)
                drawCircle(color = CueCyan, radius = ballRadPx, center = cp, style = Stroke(width = 2.5f))
            }
        }

        // Shot Type Selector
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = FeltCard),
            border = BorderStroke(1.dp, FeltBorder),
            shape = RoundedCornerShape(14.dp)
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Shot Type (5 Modes)", style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ShotType.entries.forEach { st ->
                        FilterChip(
                            selected = state.shotType == st,
                            onClick = { onShotType(st) },
                            label = { Text(st.shortLabel, maxLines = 1) },
                            modifier = Modifier.testTag("sandbox_shot_${st.shortLabel.lowercase().replace(' ', '_')}")
                        )
                    }
                }

                Text("Pocket (Manual)", style = MaterialTheme.typography.titleSmall)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PocketId.LEFT_COLUMN.forEach { p ->
                        FilterChip(
                            selected = state.selectedPocket == p,
                            onClick = { onPocket(p) },
                            label = { Text(p.shortCode) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PocketId.RIGHT_COLUMN.forEach { p ->
                        FilterChip(
                            selected = state.selectedPocket == p,
                            onClick = { onPocket(p) },
                            label = { Text(p.shortCode) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Text("Spin Preset (5 Discrete)", style = MaterialTheme.typography.titleSmall)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SpinPreset.entries.forEach { sp ->
                        FilterChip(
                            selected = state.spinPreset == sp,
                            onClick = { onSpin(sp) },
                            label = { Text(sp.shortCode) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Place red obstacle ball (#3)", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = state.includeBlocker, onCheckedChange = { onToggleBlocker() })
                }
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
    }
}

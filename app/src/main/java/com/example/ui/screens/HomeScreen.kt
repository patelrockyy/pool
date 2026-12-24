package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ScreenShare
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.capture.LiveServiceStatus
import com.example.data.HelperSettings
import com.example.physics.GameMode
import com.example.physics.ShotType
import com.example.physics.SpinPreset
import com.example.ui.theme.CueCyan
import com.example.ui.theme.DeepSlate
import com.example.ui.theme.FeltBorder
import com.example.ui.theme.FeltCard
import com.example.ui.theme.PocketEmerald
import com.example.ui.theme.SuggestAmber

@Composable
fun HomeScreen(
    settings: HelperSettings,
    status: LiveServiceStatus,
    hasOverlayPermission: Boolean,
    hasNotificationPermission: Boolean,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onStartHelper: () -> Unit,
    onStopHelper: () -> Unit,
    onUpdateSettings: ((HelperSettings) -> HelperSettings) -> Unit
) {
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(DeepSlate, MaterialTheme.colorScheme.surface)
                )
            )
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Hero Header Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = FeltCard),
            border = BorderStroke(1.dp, if (status.isRunning) PocketEmerald else FeltBorder),
            shape = RoundedCornerShape(18.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(if (status.isRunning) PocketEmerald else SuggestAmber)
                    )
                    Text(
                        text = if (status.isRunning) "Live Overlay Active" else "Ready for Plato Pool",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = status.statusMessage + " • Calibrated across 4 recordings (1:1.983 inner nose, R=0.0266)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = if (status.isRunning) onStopHelper else onStartHelper,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("start_stop_helper_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (status.isRunning) MaterialTheme.colorScheme.error else PocketEmerald
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            imageVector = if (status.isRunning) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (status.isRunning) "Stop Helper" else "Start Live Helper")
                    }
                }
            }
        }

        // Permissions Checklist
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = FeltCard),
            border = BorderStroke(1.dp, FeltBorder),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Required Permissions", style = MaterialTheme.typography.titleSmall)
                PermissionRow(
                    icon = Icons.Filled.Layers,
                    title = "Display over other apps",
                    subtitle = "Draws guidelines & control panel over Plato Pool",
                    granted = hasOverlayPermission,
                    actionLabel = "Grant",
                    testTag = "grant_overlay_button",
                    onAction = onRequestOverlayPermission
                )
                PermissionRow(
                    icon = Icons.Filled.Notifications,
                    title = "Notifications (Android 13+)",
                    subtitle = "Keeps live capture service active in foreground",
                    granted = hasNotificationPermission,
                    actionLabel = "Allow",
                    testTag = "grant_notif_button",
                    onAction = onRequestNotificationPermission
                )
                PermissionRow(
                    icon = Icons.Filled.ScreenShare,
                    title = "Local screen capture",
                    subtitle = "Requested via MediaProjection each time you start",
                    granted = status.isRunning,
                    actionLabel = if (status.isRunning) "Active" else "Start",
                    testTag = "start_capture_row_button",
                    onAction = onStartHelper
                )
            }
        }

        // Game Mode & Default Shot Settings
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = FeltCard),
            border = BorderStroke(1.dp, FeltBorder),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Default Live Configuration", style = MaterialTheme.typography.titleSmall)

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GameMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.gameMode == mode,
                            onClick = { onUpdateSettings { it.copy(gameMode = mode) } },
                            label = { Text(mode.label) },
                            modifier = Modifier.testTag("mode_chip_${mode.shortCode.lowercase()}")
                        )
                    }
                }

                Text("Shot Type", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ShotType.entries.forEach { st ->
                        FilterChip(
                            selected = settings.selectedShotType == st,
                            onClick = { onUpdateSettings { it.copy(selectedShotType = st) } },
                            label = { Text(st.shortLabel, maxLines = 1) },
                            modifier = Modifier.testTag("home_shot_${st.shortLabel.lowercase().replace(' ', '_')}")
                        )
                    }
                }

                Text("Spin Preset (5 Discrete)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SpinPreset.entries.forEach { sp ->
                        FilterChip(
                            selected = settings.selectedSpin == sp,
                            onClick = { onUpdateSettings { it.copy(selectedSpin = sp) } },
                            label = { Text(sp.shortCode) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_spin_${sp.shortCode.lowercase()}")
                        )
                    }
                }
            }
        }

        // Overlay & Physics Tuning
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = FeltCard),
            border = BorderStroke(1.dp, FeltBorder),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("Overlay & Physics Calibration", style = MaterialTheme.typography.titleSmall)

                SettingSwitch("Auto-detect table & balls", settings.autoDetectTable) { v ->
                    onUpdateSettings { it.copy(autoDetectTable = v) }
                }
                SettingSwitch("Extended aiming guideline", settings.extendedGuidelines) { v ->
                    onUpdateSettings { it.copy(extendedGuidelines = v) }
                }
                SettingSwitch("Show detected ball IDs", settings.showBallIds) { v ->
                    onUpdateSettings { it.copy(showBallIds = v) }
                }
                SettingSwitch("Show pocket capture rings", settings.showPocketRings) { v ->
                    onUpdateSettings { it.copy(showPocketRings = v) }
                }

                Spacer(modifier = Modifier.height(4.dp))
                Text("Overlay opacity: ${(settings.overlayOpacity * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = settings.overlayOpacity,
                    onValueChange = { v -> onUpdateSettings { it.copy(overlayOpacity = v) } },
                    valueRange = 0.35f..1.00f
                )

                Text("Floating top bar width: ${settings.floatingPanelWidthDp} dp", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = settings.floatingPanelWidthDp.toFloat(),
                    onValueChange = { v -> onUpdateSettings { it.copy(floatingPanelWidthDp = v.toInt()) } },
                    valueRange = 240f..380f
                )

                Text("Cushion angle-loss trim: ${"%.2f".format(settings.cushionAngleLossScale)}×", style = MaterialTheme.typography.bodySmall, color = CueCyan)
                Slider(
                    value = settings.cushionAngleLossScale,
                    onValueChange = { v -> onUpdateSettings { it.copy(cushionAngleLossScale = v) } },
                    valueRange = 0.50f..1.50f
                )

                Text("Sidespin scale trim: ${"%.2f".format(settings.sidespinScale)}×", style = MaterialTheme.typography.bodySmall, color = CueCyan)
                Slider(
                    value = settings.sidespinScale,
                    onValueChange = { v -> onUpdateSettings { it.copy(sidespinScale = v) } },
                    valueRange = 0.50f..1.50f
                )
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun PermissionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    testTag: String,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(icon, contentDescription = null, tint = if (granted) PocketEmerald else CueCyan, modifier = Modifier.size(22.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (granted) {
            Icon(Icons.Filled.CheckCircle, contentDescription = "Granted", tint = PocketEmerald, modifier = Modifier.size(24.dp))
        } else {
            OutlinedButton(
                onClick = onAction,
                modifier = Modifier.testTag(testTag)
            ) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

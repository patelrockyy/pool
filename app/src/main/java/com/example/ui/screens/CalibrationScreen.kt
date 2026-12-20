package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.physics.CalibrationDataset
import com.example.physics.VerificationStatus
import com.example.ui.theme.CueCyan
import com.example.ui.theme.DeepSlate
import com.example.ui.theme.FeltBorder
import com.example.ui.theme.FeltCard
import com.example.ui.theme.PocketEmerald
import com.example.ui.theme.SuggestAmber
import com.example.ui.theme.TargetGold

@Composable
fun CalibrationScreen() {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(DeepSlate)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = FeltCard),
                border = BorderStroke(1.dp, FeltBorder),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text("Plato Pool Physics Audit", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Reconciled across all 4 recordings (Batch 1 disk MP4 sub-pixel measurements + Batch 2 Dec 20 clips) vs PLATO_POOL_PHYSICS_AND_BLUEPRINT.md.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item {
            Text(
                "Parameters (${CalibrationDataset.parameters.size})",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        items(CalibrationDataset.parameters) { param ->
            val badgeColor = when (param.status) {
                VerificationStatus.VERIFIED -> PocketEmerald
                VerificationStatus.CORRECTED -> CueCyan
                VerificationStatus.APPROXIMATED -> SuggestAmber
                VerificationStatus.UNVERIFIED -> TargetGold
            }
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = FeltCard),
                border = BorderStroke(1.dp, FeltBorder),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(param.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Surface(
                            color = badgeColor.copy(alpha = 0.2f),
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Text(
                                text = param.status.name,
                                style = MaterialTheme.typography.labelMedium,
                                color = badgeColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    Text("Blueprint: ${param.blueprintValue}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Final: ${param.finalValue} (${param.confidence} conf.)", style = MaterialTheme.typography.bodySmall, color = badgeColor)
                    Text(param.evidence, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        item {
            Text(
                "Recorded Shot Anchors (${CalibrationDataset.shotAnchors.size})",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 8.dp)
            )
        }

        items(CalibrationDataset.shotAnchors) { anchor ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = FeltCard),
                border = BorderStroke(1.dp, FeltBorder),
                shape = RoundedCornerShape(12.dp)
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("${anchor.id} • ${anchor.railSequence}", style = MaterialTheme.typography.titleSmall)
                        Text(anchor.spin.shortCode, style = MaterialTheme.typography.labelMedium, color = TargetGold)
                    }
                    val spdText = anchor.speedRatio?.let { " • e=${"%.3f".format(it)}" } ?: ""
                    Text(
                        "${"%.2f".format(anchor.measuredInDeg)}° → ${"%.2f".format(anchor.measuredOutDeg)}°$spdText • ${anchor.sourceVideo}",
                        style = MaterialTheme.typography.bodySmall,
                        color = CueCyan
                    )
                    Text(anchor.notes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        item { Spacer(modifier = Modifier.height(12.dp)) }
    }
}

package com.example.physics

enum class VerificationStatus {
    VERIFIED,
    CORRECTED,
    APPROXIMATED,
    UNVERIFIED
}

data class CalibrationParameter(
    val name: String,
    val blueprintValue: String,
    val finalValue: String,
    val status: VerificationStatus,
    val confidence: String,
    val evidence: String
)

data class RecordedShotAnchor(
    val id: String,
    val sourceVideo: String,
    val railSequence: String,
    val spin: SpinPreset,
    val measuredInDeg: Float,
    val measuredOutDeg: Float,
    val speedRatio: Float?,
    val notes: String
)

/**
 * Reconciled empirical dataset from all 4 Plato Pool recordings (Batches 1 & 2).
 */
object CalibrationDataset {

    val parameters: List<CalibrationParameter> = listOf(
        CalibrationParameter(
            name = "Table inner-nose aspect (H/W)",
            blueprintValue = "1.976–1.984 (outer felt 250×494 px)",
            finalValue = "1.983 (inner nose 244.5×484.8 px)",
            status = VerificationStatus.CORRECTED,
            confidence = "High",
            evidence = "RGB bevel profile + bounce-line intersections: L=116.8, T=212.0, R=361.3, B=696.8"
        ),
        CalibrationParameter(
            name = "Ball radius (R / W)",
            blueprintValue = "0.0335 W",
            finalValue = "0.0266 W (13.0 px diameter)",
            status = VerificationStatus.CORRECTED,
            confidence = "High",
            evidence = "vA@20.5s cue=6.50px, 9-ball=6.45px; confirmed by L=123.3 / R=354.8 bounce span (231.5 px)"
        ),
        CalibrationParameter(
            name = "Pocket capture holes",
            blueprintValue = "rC=0.072, rS=0.066 (outer-box coords)",
            finalValue = "rC=0.068 (hole 0.0605), rS=0.060 (hole 0.0516)",
            status = VerificationStatus.CORRECTED,
            confidence = "High",
            evidence = "Dark pocket hole centroids measured relative to inner cushion nose in vA@20.5s"
        ),
        CalibrationParameter(
            name = "Rolling friction / drag",
            blueprintValue = "Constant 0.56 W/s²",
            finalValue = "Exponential drag k=0.55 /s + floor 0.04 W/s²",
            status = VerificationStatus.CORRECTED,
            confidence = "High",
            evidence = "vB_S6 quadratic OLS fits: decel/v = 0.545, 0.545, 0.571, 0.700 /s across 4 segments"
        ),
        CalibrationParameter(
            name = "Cushion restitution (no-spin)",
            blueprintValue = "0.78–0.83",
            finalValue = "Speed-dependent: 0.84 (fast) → 0.71 (slow)",
            status = VerificationStatus.VERIFIED,
            confidence = "High",
            evidence = "vB_S2: e0=0.841 (3.1 W/s), e1=0.767 (2.1 W/s), e2=0.708 (1.0 W/s); vB_S1 TOP e=0.767"
        ),
        CalibrationParameter(
            name = "No-spin angle loss curve",
            blueprintValue = "-2.0°@3°, -5.5°@8°, -4.3°@15°, -3.2°@45°",
            finalValue = "-2.0°@3°, -5.5°@8°, -4.5°@15°, -3.5°@45°",
            status = VerificationStatus.VERIFIED,
            confidence = "High",
            evidence = "vB_S6 (-4.78°@14.8°, -6.64°@10.0°, -1.90°@3.4°) & vB_S5 (-5.44°@41.5°, -3.35°@54.0°)"
        ),
        CalibrationParameter(
            name = "Near-0° sidespin kick",
            blueprintValue = "Zeroed out below 2.0° incidence",
            finalValue = "Active kick even at 0.5° (0.84× oblique weight)",
            status = VerificationStatus.CORRECTED,
            confidence = "High",
            evidence = "vB_S3 (SPIN_RIGHT): 0.50° → +11.61° → 0.63° → +5.16° → 1.32° (4-bounce zigzag)"
        ),
        CalibrationParameter(
            name = "Oblique running sidespin",
            blueprintValue = "+11.2° to +12.0° at 14–15°",
            finalValue = "+10.97° measured at 15.0° (symmetric L/R)",
            status = VerificationStatus.VERIFIED,
            confidence = "High",
            evidence = "vB_S7 (SPIN_RIGHT): 15.02° → 25.99° (+10.97°); matches V1_S9 (+11.2°) & V3_S1 (+12.01°)"
        ),
        CalibrationParameter(
            name = "3-different-rail persistence (Epic)",
            blueprintValue = "Not modeled in 3-shot blueprint",
            finalValue = "90% spin retention/bounce across R → B → L → R",
            status = VerificationStatus.VERIFIED,
            confidence = "High",
            evidence = "vB_S5 (SPIN_NONE, R→B→L) & vB_S8 (SPIN_RIGHT, R→B→L→R: +5.31° → -0.24° → +3.20° → -0.54°)"
        ),
        CalibrationParameter(
            name = "5 discrete spin presets",
            blueprintValue = "NONE, LEFT, RIGHT, TOP, BACK",
            finalValue = "NONE, LEFT, RIGHT, TOP, BACK (L, T, N, B, R UI)",
            status = VerificationStatus.VERIFIED,
            confidence = "High",
            evidence = "Confirmed in Batch 1 (vB 00:56) & Batch 2 (V3 00:16, V4 00:11/00:29/00:46) PRESET popup"
        ),
        CalibrationParameter(
            name = "Follow/draw transfer & throw",
            blueprintValue = "follow=0.48, draw=0.54, throw=0.018 rad",
            finalValue = "follow=0.48, draw=0.54, throw=0.018 rad (tunable)",
            status = VerificationStatus.APPROXIMATED,
            confidence = "Low",
            evidence = "No straight-in full-power Top/Back object-ball clips in Batches 1–2"
        )
    )

    val shotAnchors: List<RecordedShotAnchor> = listOf(
        RecordedShotAnchor("vB_S1_B0", "Batch 1 • 15-50-01", "TOP (perp)", SpinPreset.SPIN_NONE, 0.08f, 0.00f, 0.767f, "Head-on top rail no-spin"),
        RecordedShotAnchor("vB_S2_B0", "Batch 1 • 15-50-01", "RIGHT (perp)", SpinPreset.SPIN_NONE, 0.43f, 0.01f, 0.841f, "Fast perpendicular restitution"),
        RecordedShotAnchor("vB_S2_B1", "Batch 1 • 15-50-01", "LEFT (perp)", SpinPreset.SPIN_NONE, 0.01f, 0.00f, 0.767f, "Mid-speed perpendicular restitution"),
        RecordedShotAnchor("vB_S2_B2", "Batch 1 • 15-50-01", "RIGHT (perp)", SpinPreset.SPIN_NONE, 0.00f, 0.00f, 0.708f, "Low-speed perpendicular restitution"),
        RecordedShotAnchor("vB_S3_B0", "Batch 1 • 15-50-01", "RIGHT (kick)", SpinPreset.SPIN_RIGHT, 0.50f, 11.61f, null, "Proves sidespin kicks near 0.5°"),
        RecordedShotAnchor("vB_S3_B1", "Batch 1 • 15-50-01", "LEFT (check)", SpinPreset.SPIN_RIGHT, 11.61f, 0.63f, null, "Bounce 1 check-side reversal"),
        RecordedShotAnchor("vB_S3_B2", "Batch 1 • 15-50-01", "RIGHT (run)", SpinPreset.SPIN_RIGHT, 0.63f, 5.16f, null, "Bounce 2 running-side persistence"),
        RecordedShotAnchor("vB_S5_B0", "Batch 1 • 15-50-01", "R→B→L (B0)", SpinPreset.SPIN_NONE, 41.45f, 36.01f, 0.821f, "3-rail no-spin angle loss"),
        RecordedShotAnchor("vB_S5_B1", "Batch 1 • 15-50-01", "R→B→L (B1)", SpinPreset.SPIN_NONE, 53.99f, 50.64f, 0.707f, "Bottom rail steep angle loss"),
        RecordedShotAnchor("vB_S6_B0", "Batch 1 • 15-50-01", "RIGHT (oblique)", SpinPreset.SPIN_NONE, 14.81f, 10.03f, 0.715f, "Matches -4.5° loss knot"),
        RecordedShotAnchor("vB_S6_B1", "Batch 1 • 15-50-01", "LEFT (oblique)", SpinPreset.SPIN_NONE, 10.03f, 3.39f, 0.695f, "Low-speed extra angle loss"),
        RecordedShotAnchor("vB_S6_B2", "Batch 1 • 15-50-01", "RIGHT (oblique)", SpinPreset.SPIN_NONE, 3.39f, 1.48f, null, "Matches -2.0° @ 3° knot"),
        RecordedShotAnchor("vB_S7_B0", "Batch 1 • 15-50-01", "RIGHT (running)", SpinPreset.SPIN_RIGHT, 15.02f, 25.99f, 0.772f, "Exact match to V1_S9 (+10.97°)"),
        RecordedShotAnchor("vB_S8_B0", "Batch 1 • 15-50-01", "R→B→L→R (B0)", SpinPreset.SPIN_RIGHT, 34.44f, 39.76f, 0.865f, "3-rail running-side B0"),
        RecordedShotAnchor("vB_S8_B1", "Batch 1 • 15-50-01", "R→B→L→R (B1)", SpinPreset.SPIN_RIGHT, 50.24f, 50.01f, null, "Bottom rail spin cancels loss"),
        RecordedShotAnchor("vB_S8_B2", "Batch 1 • 15-50-01", "R→B→L→R (B2)", SpinPreset.SPIN_RIGHT, 39.99f, 43.19f, null, "Left rail retains running spin"),
        RecordedShotAnchor("V4_B2_S1", "Batch 2 • Dec 20 V4", "RIGHT→LEFT", SpinPreset.SPIN_RIGHT, 15f, 9f, null, "Batch 2 right-spin cross-check"),
        RecordedShotAnchor("V4_B2_S3", "Batch 2 • Dec 20 V4", "RIGHT→LEFT", SpinPreset.SPIN_NONE, 14f, 10f, null, "Batch 2 no-spin cross-check")
    )
}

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
            finalValue = "Exponential drag k=0.66 /s + floor 0.04 W/s²",
            status = VerificationStatus.CORRECTED,
            confidence = "High",
            evidence = "60fps deduplicated vB_15-50-01 segments (S9, S10, S17, S19, S23): effective drag ≈ 0.750 /s with 0.04/v floor"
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
            finalValue = "-1.6°@3°, -5.5°@8°, -5.2°@15–30°, -4.3°@45°, -2.4°@60°",
            status = VerificationStatus.CORRECTED,
            confidence = "High",
            evidence = "vB_15-50-01 S17 (-5.65°@41.7°, -2.59°@54.0°) & S19 (-4.79°@14.9°, -6.67°@10.1°, -1.89°@3.4°)"
        ),
        CalibrationParameter(
            name = "Near-0° sidespin kick & check ratio",
            blueprintValue = "Zeroed <2.0°; check ratio 0.58",
            finalValue = "ow(0°)=0.69, peak=16.8°, check ratio=0.42, speed floor=0.05",
            status = VerificationStatus.CORRECTED,
            confidence = "High",
            evidence = "Re-fit across 19 deduplicated vB_15-50-01 bounces (S9, S10, S17, S19, S22, S23): MAE 1.34° → 0.63° (MAX 1.98°)"
        ),
        CalibrationParameter(
            name = "Oblique running sidespin",
            blueprintValue = "+11.2° to +12.0° at 14–15°",
            finalValue = "+11.00° measured at 15.0° (symmetric L/R)",
            status = VerificationStatus.VERIFIED,
            confidence = "High",
            evidence = "vB_S22 (SPIN_RIGHT): 14.99° → 25.99° (+11.00°); cross-checked against V3_S1 (+12.01° in blueprint)"
        ),
        CalibrationParameter(
            name = "3-different-rail persistence (Epic)",
            blueprintValue = "Not modeled in 3-shot blueprint",
            finalValue = "90% spin retention/bounce across R → B → L → R",
            status = VerificationStatus.VERIFIED,
            confidence = "High",
            evidence = "vB_S23 (SPIN_RIGHT, R→B→L→R): +5.42° → -0.52° → +2.87° → -5.89°; V4_S2 cross-check (ALL-23 MAE 0.86°)"
        ),
        CalibrationParameter(
            name = "5 discrete spin presets",
            blueprintValue = "NONE, LEFT, RIGHT, TOP, BACK",
            finalValue = "NONE, LEFT, RIGHT, TOP, BACK (L, T, N, B, R UI)",
            status = VerificationStatus.VERIFIED,
            confidence = "High",
            evidence = "Confirmed in vB_15-50-01 frames (red spin dot visually verified on S9, S10, S17, S19, S22, S23)"
        ),
        CalibrationParameter(
            name = "Follow/draw transfer & throw",
            blueprintValue = "follow=0.48, draw=0.54, throw=0.018 rad",
            finalValue = "follow=0.48, draw=0.54, throw=0.018 rad (tunable)",
            status = VerificationStatus.APPROXIMATED,
            confidence = "Low",
            evidence = "No straight-in full-power Top/Back object-ball clips in available local MP4s"
        )
    )

    val shotAnchors: List<RecordedShotAnchor> = listOf(
        RecordedShotAnchor("vB_S9_B0", "15-50-01 (60fps)", "RIGHT (kick)", SpinPreset.SPIN_RIGHT, 0.03f, 11.70f, null, "Verified right spin, near-0° kick"),
        RecordedShotAnchor("vB_S9_B1", "15-50-01 (60fps)", "LEFT (check)", SpinPreset.SPIN_RIGHT, 11.70f, 0.70f, null, "Bounce 1 check-side compression"),
        RecordedShotAnchor("vB_S9_B2", "15-50-01 (60fps)", "RIGHT (run)", SpinPreset.SPIN_RIGHT, 0.70f, 5.15f, null, "Bounce 2 running-side persistence"),
        RecordedShotAnchor("vB_S9_B3", "15-50-01 (60fps)", "LEFT (check)", SpinPreset.SPIN_RIGHT, 5.15f, 1.36f, null, "Bounce 3 slow check-side"),
        RecordedShotAnchor("vB_S10_B0", "15-50-01 (60fps)", "RIGHT (kick)", SpinPreset.SPIN_LEFT, 0.04f, 11.59f, null, "Symmetric left-spin near-0° kick"),
        RecordedShotAnchor("vB_S10_B1", "15-50-01 (60fps)", "LEFT (check)", SpinPreset.SPIN_LEFT, 11.59f, 0.70f, null, "Bounce 1 check-side compression"),
        RecordedShotAnchor("vB_S10_B2", "15-50-01 (60fps)", "RIGHT (run)", SpinPreset.SPIN_LEFT, 0.70f, 5.21f, null, "Bounce 2 running-side persistence"),
        RecordedShotAnchor("vB_S10_B3", "15-50-01 (60fps)", "LEFT (check)", SpinPreset.SPIN_LEFT, 5.21f, 1.14f, null, "Bounce 3 slow check-side"),
        RecordedShotAnchor("vB_S17_B0", "15-50-01 (60fps)", "R→B (B0)", SpinPreset.SPIN_NONE, 41.69f, 36.04f, null, "No-spin mid-high angle loss (-5.65°)"),
        RecordedShotAnchor("vB_S17_B1", "15-50-01 (60fps)", "R→B (B1)", SpinPreset.SPIN_NONE, 53.96f, 51.37f, null, "Bottom rail steep angle loss (-2.59°)"),
        RecordedShotAnchor("vB_S19_B0", "15-50-01 (60fps)", "R→L→R→L (B0)", SpinPreset.SPIN_NONE, 14.86f, 10.07f, null, "No-spin 15° loss (-4.79°)"),
        RecordedShotAnchor("vB_S19_B1", "15-50-01 (60fps)", "R→L→R→L (B1)", SpinPreset.SPIN_NONE, 10.07f, 3.39f, null, "Low-speed extra loss (-6.67°)"),
        RecordedShotAnchor("vB_S19_B2", "15-50-01 (60fps)", "R→L→R→L (B2)", SpinPreset.SPIN_NONE, 3.39f, 1.50f, null, "3° loss knot (-1.89°)"),
        RecordedShotAnchor("vB_S19_B3", "15-50-01 (60fps)", "R→L→R→L (B3)", SpinPreset.SPIN_NONE, 1.50f, 0.19f, null, "Final slow bounce (-1.31°)"),
        RecordedShotAnchor("vB_S22_B0", "15-50-01 (60fps)", "RIGHT (running)", SpinPreset.SPIN_RIGHT, 14.99f, 25.99f, null, "Oblique running spin (+11.00°)"),
        RecordedShotAnchor("vB_S23_B0", "15-50-01 (60fps)", "R→B→L→R (B0)", SpinPreset.SPIN_RIGHT, 34.36f, 39.78f, null, "4-rail running-side B0 (+5.42°)"),
        RecordedShotAnchor("vB_S23_B1", "15-50-01 (60fps)", "R→B→L→R (B1)", SpinPreset.SPIN_RIGHT, 50.22f, 49.70f, null, "Bottom rail check vs loss (-0.52°)"),
        RecordedShotAnchor("vB_S23_B2", "15-50-01 (60fps)", "R→B→L→R (B2)", SpinPreset.SPIN_RIGHT, 40.30f, 43.17f, null, "Left rail retains running spin (+2.87°)"),
        RecordedShotAnchor("vB_S23_B3", "15-50-01 (60fps)", "R→B→L→R (B3)", SpinPreset.SPIN_RIGHT, 43.17f, 37.28f, null, "4th bounce loss (-5.89°)"),
        RecordedShotAnchor("V3_S1_XCHK", "Blueprint cross-check", "RIGHT (running)", SpinPreset.SPIN_RIGHT, 14.0f, 26.0f, null, "Cross-check (MP4 not on disk)"),
        RecordedShotAnchor("V4_S2_XCHK", "Blueprint cross-check", "R→L→R (check)", SpinPreset.SPIN_RIGHT, 15.0f, 9.0f, null, "Cross-check (MP4 not on disk)")
    )
}

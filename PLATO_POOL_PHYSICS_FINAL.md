# Plato Pool Helper — Final Verified Physics Specification

Re-calibrated from direct **60fps deduplicated sub-pixel tracking** of the local raw MP4 recordings (`15-50-01` & `16-08-08`), cross-checked against `PLATO_POOL_PHYSICS_AND_BLUEPRINT.md` (`V3_S1`, `V4_S2` — note Batch 2 raw MP4s are not stored on disk).

## Major Corrections Found vs. Original Blueprint & Initial Draft

1. **Inner Cushion Nose vs. Outer Rubber Box (`TableGeometry`)**
   - Old blueprint reported `L=114, T=208, R=364, B=702` (`250×494 px`, `H/W=1.976`), which included ~5.5 px of outer beveled cushion rubber on every side.
   - Measured bounce-line intersections and bevel highlight profiles locate the true inner cushion nose at **`L=117.0, T=212.5, R=361.0, B=697.5` (`244.0×485.0 px`, `H/W = 1.988`)**; `TableDetector` automatically applies `insetOuterRubberToInnerNose()`.

2. **Ball Radius (`R = 0.0266 W`, NOT `0.0335 W`)**
   - Direct shadow-free RGB cross-section (`vA@20.5s`): cue ball = `13.0 px` (`r=6.50 px`), 9-ball = `12.9 px` (`r=6.45 px`).

3. **Exponential Linear Drag (`k = 0.66 /s`, updated from `0.55 /s`)**
   - After filtering out duplicate VFR frames from `ffmpeg` sampling, weighted fits across clean segments (`S9_seg4, S10_seg4, S17_seg3, S19_seg3/4, S23_seg3/4`) yield effective drag `≈ 0.750 /s`, corresponding to **exponential drag `k = 0.66 /s`** + Coulomb floor **`0.04 W/s²`**.

4. **Deeper No-Spin Angle Loss Curve (`BASE_KNOTS`)**
   - Re-fitted knots: `0°→0.0°, 3°→-1.6°, 8°→-5.5°, 15°→-5.2°, 30°→-5.2°, 45°→-4.3°, 60°→-2.4°, 80°→-0.8°`, `LOW_SPEED_EXTRA_LOSS_FACTOR = 0.18`.
   - Earlier draft (`-4.1°@30°`, `-3.5°@45°`) aimed ~1–2° too shallow on mid-angle rail shots.

5. **Check-Side Ratio, Peak Shift & Speed-Dependent Spin Decay**
   - `PEAK_SIDE_ANGLE_SHIFT_RAD = 0.2932` (`16.80°` at `13–20°`, `v=3.0 W/s`).
   - `CHECK_SIDE_SHIFT_RATIO = 0.42` (down from `0.58`, eliminating over-compression on check-side bounces in `S9/S10/V4_S2`).
   - `obliqueWeight(0°) = 0.69` (ramping to `1.0` at `13–20°`, tapering to `0.25` at `56°+`).
   - `speedFactor = 0.05 + 0.95 * (speed / 3.0)` (floor lowered from `0.35` so slower 2nd–4th bounces match cleanly).
   - **Accuracy:** Across **19 deduplicated direct `vB_15-50-01` bounces (`S9, S10, S17, S19, S22, S23`)**, MAE dropped from **`1.34°` (MAX `3.16°`) → `0.63°` (MAX `1.98°`)**. Across all **23 combined anchors** (adding blueprint cross-checks `V3_S1`, `V4_S2`), MAE dropped from **`1.43°` → `0.86°`**.

6. **Distance-Calibrated Cushion Solver & Power Readout**
   - `ShotSolver` now computes `recommendedPower01` / launch speed from actual shot distance and bounce count (`BallCollisionModel.requiredLaunchSpeed`) instead of fixed nominal speeds, tightened one-rail tolerance (`0.032 → 0.022`) and refinement (`14` iterations, `0.0015`), and `FloatingPanelView` displays `P<pct>%` on valid cushion shots.

## Remaining Approximated Parameters
- **Follow/draw collision transfer & throw (`0.48`, `0.54`, `0.018 rad`)**: No straight-in full-power Top/Back object-ball clips exist in the local MP4s. Marked `APPROXIMATED` in the in-app Calibration tab.

# Plato Pool Helper — Final Verified Physics Specification

Reconciled across **4 Plato Pool gameplay recordings** (Batch 1 local MP4 sub-pixel measurements `15-50-01` & `16-08-08` + Batch 2 Dec 20 recordings `V3` & `V4`) and audited against `PLATO_POOL_PHYSICS_AND_BLUEPRINT.md`.

## Major Corrections Found vs. Original Blueprint

1. **Inner Cushion Nose vs. Outer Rubber Box (`TableGeometry`)**
   - Old blueprint reported `L=114, T=208, R=364, B=702` (`250×494 px`, `H/W=1.976`), which included ~5.5 px of outer beveled cushion rubber on every side.
   - Measured bounce-line intersections (`L=123.3 px`, `R=354.8 px`, `B=690.3 px`) and bevel highlight profiles locate the true inner cushion nose at **`L=116.8, T=212.0, R=361.3, B=696.8` (`244.5×484.8 px`, `H/W = 1.983`)**.
   - `TableDetector` now applies `insetOuterRubberToInnerNose()` automatically.

2. **Ball Radius (`R = 0.0266 W`, NOT `0.0335 W`)**
   - Direct shadow-free RGB cross-section (`vA@20.5s`): cue ball = `13.0 px` (`r=6.50 px`), 9-ball = `12.9 px` (`r=6.45 px`).
   - `6.50 / 244.5 = 0.0266 W`. Confirmed independently by `R_bounce - L_bounce = 231.5 px`, `+ 13.0 px = 244.5 px`.

3. **Exponential Linear Drag (NOT Constant Coulomb Friction)**
   - Old blueprint assumed constant `0.56 W/s²`.
   - Quadratic OLS fits across `vB_S6` give `decel / v = 0.545, 0.545, 0.571, 0.700 /s`.
   - Plato Pool uses **exponential drag `k = 0.55 /s`** + small Coulomb floor **`0.04 W/s²`**.

4. **Near-0° Sidespin Kick (`vB_S3`)**
   - Old blueprint zeroed out sidespin below `2.0°` incidence.
   - Direct sub-pixel tracking of `vB_S3` (`SPIN_RIGHT`) shows `0.50° in → +11.61° out → 0.63° (check) → +5.16° (run) → 1.32° (check)`.
   - Corrected `obliqueWeight` retains a strong `0.84×` lateral kick at near-perpendicular incidence.

5. **Speed-Dependent Cushion Restitution (`vB_S2`)**
   - Measured cleanly on straight perpendicular bounces: `e0 = 0.841` (`v≈3.1 W/s`), `e1 = 0.767` (`v≈2.1 W/s`), `e2 = 0.708` (`v≈1.0 W/s`).

6. **3-Different-Cushion Epic Shot (`vB_S5` & `vB_S8`)**
   - Verified 3-rail chains (`R → B → L` with `SPIN_NONE` in `vB_S5`, `R → B → L → R` with `SPIN_RIGHT` in `vB_S8`) validate 90% sidespin retention per bounce and consistent `t = (-n.y, n.x)` running/check alternation across all 4 walls.
   - `ShotSolver` now supports **4 shot types**: `NORMAL`, `KICK`, `BANK` (`SPIN_NONE` on object ball), and `EPIC` (3 strictly different physical rails).

## Remaining Approximated Parameters
- **Follow/draw collision transfer & throw (`0.48`, `0.54`, `0.018 rad`)**: No straight-in full-power Top/Back object-ball clips were recorded in Batches 1–2. Marked `APPROXIMATED` in the in-app Calibration tab.

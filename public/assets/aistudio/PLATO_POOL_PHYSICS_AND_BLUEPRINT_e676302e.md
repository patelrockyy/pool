# Plato Pool Physics Reference & Guideline App Blueprint

> A complete, self-contained technical specification derived from **4 real Plato Pool gameplay recordings (16 shots, 23+ cushion bounces, 1.22° MAE)**. Any developer reading this document can reproduce the Plato-specific physics engine, computer-vision pipeline, 3-shot guideline solver, and 1:1 Android live overlay from scratch—without needing the original videos or source code.

---

## Table of Contents

1. [Executive Summary: How Plato Pool Differs from Generic / Miniclip Physics](#1-executive-summary-how-plato-pool-differs-from-generic--miniclip-physics)
2. [Analyzed Video Corpus & Empirical Anchor Observations](#2-analyzed-video-corpus--empirical-anchor-observations)
3. [Normalized Coordinate System & Table Geometry](#3-normalized-coordinate-system--table-geometry)
4. [Discrete 5-Spin System & UI Mapping](#4-discrete-5-spin-system--ui-mapping)
5. [Empirical Cushion Rebound Model (Exact Equations & Knots)](#5-empirical-cushion-rebound-model-exact-equations--knots)
6. [Ball-to-Ball Collision, Spin Transfer & Table Friction Model](#6-ball-to-ball-collision-spin-transfer--table-friction-model)
7. [Fast Analytical + Empirical 3-Shot Solver (Normal, Kickshot, Bank)](#7-fast-analytical--empirical-3-shot-solver-normal-kickshot-bank)
8. [Computer Vision Pipeline (Table, Pockets, Balls, 8-Ball & 9-Ball)](#8-computer-vision-pipeline-table-pockets-balls-8-ball--9-ball)
9. [Android Live Screen Capture & 1:1 Floating Overlay Architecture](#9-android-live-screen-capture--11-floating-overlay-architecture)
10. [Floating Control Panel UX & Persistent Settings](#10-floating-control-panel-ux--persistent-settings)
11. [Critical Bugs & Pitfalls Already Solved](#11-critical-bugs--pitfalls-already-solved)
12. [Reference Implementation Checklist & Verification Tests](#12-reference-implementation-checklist--verification-tests)

---

## 1. Executive Summary: How Plato Pool Differs from Generic / Miniclip Physics

Do **not** assume ideal elastic reflection ($\theta_{\text{out}} = \theta_{\text{in}}$) or reuse Miniclip 8 Ball Pool parameters. Plato Pool has distinct geometry and rebound physics:

| Property | Plato Pool (Measured) | Why Generic/Ideal Models Fail |
| :--- | :--- | :--- |
| **Table orientation & ratio** | Portrait **1 : 2** vertical (`H/W = 1.976–1.984`) with side pockets on Left & Right long rails | Most pool engines assume horizontal 2 : 1 landscape tables |
| **Spin controls** | **5 discrete full-strength presets only**: `NONE`, `LEFT (100%)`, `RIGHT (100%)`, `TOP (100%)`, `BACK (100%)` | Continuous/partial percentages (e.g., 20%, 40%) do not match Plato's preset buttons |
| **No-spin cushion rebound** | Loses angle **toward the normal** (peaking at **−5.5° at 8°** incidence, **−4.3° at 15°**, **−3.2° at 45°**) | Pure mirror reflection misses long kickshots and banks by several ball widths |
| **Low-speed cushion loss** | Slower rebounds lose **more** angle toward the normal (`lowSpeedExtraLossFactor = 0.16`) | Speed-independent bounce tables drift on soft/medium shots |
| **0° head-on sidespin** | **~0° lateral deflection** on perpendicular rail impact | Linear-additive spin models kick straight shots sideways |
| **Oblique sidespin symmetry** | `LEFT` and `RIGHT` are symmetric: **+11.2° to +12.0°** running-side shift at ~14°–15° incidence | Asymmetric or wrong-sign models invert the kick direction |
| **Multi-bounce check/run persistence** | Sidespin retains **90% per bounce** and alternates **check** (`46%` shift, −8% speed) vs **running** (`100%` shift, +6% speed) across 3–4 rails | Resetting spin on bounce 1 fails zigzag kickshots |
| **Top / Back spin on cushions** | Share the same angle-loss shape as No-Spin, diverging mainly in **speed retention** (`+0.08` Top vs `−0.07` Back) | Using different angle curves for top/back overfits noise |

---

## 2. Analyzed Video Corpus & Empirical Anchor Observations

All calibration constants in this specification were fitted and validated against **4 real Plato Pool screen recordings** (totaling **16 shots** and **23+ distinct cushion bounces**), achieving **1.22° mean absolute angle error (MAE)**.

### Analyzed Recordings

| # | Recording Filename | Format / Geometry Notes |
| :---: | :--- | :--- |
| 1 | `screen-recorder-unlimited-2026-12-18-15-50-01_2__e7150b13.mp4` | Portrait gameplay recording; verified 720×1280 table ratio (`373×740 px`, cue ball radius `~12.5 px` → `0.0335 W`) |
| 2 | `screen-recorder-unlimited-2026-12-18-16-08-08_1__69281098.mp4` | Portrait gameplay recording; cross-checked table geometry, no-spin rebounds, and pocket proportions |
| 3 | `screen-recorder-unlimited-2026-12-20-13-16-31-edited_38ac6ffb.mp4` | `480×854` portrait @ 50 fps; table playfield `L=114, T=208, R=364, B=702` (`250×494 px`, `H/W = 1.976`) |
| 4 | `screen-recorder-unlimited-2026-12-20-13-19-10-edited_660f63b1.mp4` | `480×854` portrait @ 50 fps; table playfield `L=114, T=208, R=364, B=702` (`250×494 px`, `H/W = 1.976`) |

> **Ignored video content during analysis:** Notification shades, transitions between clips, loading screens, menus, chat messages, pauses between shots, and unrelated UI animations.

### Key Empirical Anchor Shots

These recorded anchor shots directly lock the physics parameters and double as regression tests:

| Shot ID | Rail & Spin Preset | Measured Behavior (Angles from Cushion Normal) | What It Locks in the Model |
| :--- | :--- | :--- | :--- |
| **V1_S6** | `TOP` rail, `100% Left Spin` | `0°` perpendicular in → **~0° lateral deflection** out | Oblique ramp MUST drop to `0.0` below `2°` incidence |
| **V1_S7 vs V1_S8** | `RIGHT` rail, `No Spin` (medium vs max power) | `~15°` in → slower shot bends **closer to normal** than max-power shot | `lowSpeedExtraLossFactor = 0.16` normalized against speed `3.4` |
| **V1_S9** | `RIGHT` rail, `100% Right Spin` (running side) | `+15.0°` in → **`+26.2°` out** (`+11.2°` past ideal) | Running-side shift peak & sign convention |
| **V3_S1** | `RIGHT` rail, `100% Left Spin` (running side, traveling up-table) | `−13.78°` in → **`+25.79°` out** (`+12.01°` past ideal) | Confirms **Left/Right sidespin symmetry** (`peakSideAngleShiftRad = 0.270 rad ≈ 15.5°`) |
| **V4_S1** | Multi-bounce `100% Top Spin` (fast, 4 bounces) | `12.46° → 8.81° → 3.34° → 1.58° → 0.75°` | Top Spin preserves speed longest (`+0.08` retention) with slightly reduced angle loss (`0.88×`) |
| **V4_S2** | Multi-bounce `100% Left Spin` (check → run → check zigzag) | `17.71° → 7.68° (check) → 16.93° (run) → 6.67° (check) → 4.99°` | `checkSideShiftRatio = 0.46`, `sideRetention = 0.90/bounce`, running boosts speed (`+6%`), check scrubs speed (`−8%`) |
| **V4_S3** | Multi-bounce `100% Backspin` (slow, 3 bounces) | `12.82° → 8.72° → 2.94° → 0.78°` | Backspin scrubs speed fastest (`−0.07` retention) with near-neutral angle loss (`0.96×`) |

### Unmodeled / Optional Future Data

- **Object-ball collision follow/draw precision:** Straight-in 9-ball impacts with `100% Top` and `100% Backspin` are currently parameterized (`topspinFollowTransfer = 0.48`, `backspinDrawTransfer = 0.54`, `collisionThrowRad = 0.018 rad`). Recording dedicated straight-in follow/draw clips can refine those three constants if post-impact cue-ball positioning is later added.

---

## 3. Normalized Coordinate System & Table Geometry

All physics and solver math run in a **resolution-independent portrait coordinate system**:

- Origin `(0, 0)` = **top-left inner cushion nose**
- `+X` = right (`[0.0 .. 1.0]`)
- `+Y` = down (`[0.0 .. 2.0]`)

```
(0, 0) [TL] -------- TOP (n=(0, +1)) -------- [TR] (1, 0)
  |                                                  |
  |                                                  |
 LEFT                                              RIGHT
n=(+1, 0)                                        n=(-1, 0)
  |                                                  |
  [ML] (-0.012, 1.0)                     (1.012, 1.0) [MR]
  |                                                  |
  |                                                  |
  |                                                  |
(0, 2) [BL] ------- BOTTOM (n=(0, -1)) ------ [BR] (1, 2)
```

### Exact Table & Ball Constants

| Parameter | Value (Normalized) | Reference Derivation |
| :--- | :---: | :--- |
| `width` (`W`) | `1.0` | Normalized table width |
| `height` (`H`) | `2.0` | `H/W = 1.976–1.984` in Plato recordings |
| `ballRadius` (`R`) | **`0.0335`** | Measured `~12.5 px / 373 px` table width |
| `cornerPocketRadius` | `0.072` | Corner capture radius |
| `sidePocketRadius` | `0.066` | Side capture radius |
| Pocket mouth exclusion | `captureRadius × 1.18` | Prevents balls entering a pocket mouth from bouncing off a cushion |

### Exact 6 Pocket Coordinates

| Pocket ID | Short Code | Label | Center `(x, y)` | Capture Radius | Corner? |
| :--- | :---: | :--- | :---: | :---: | :---: |
| `TOP_LEFT` | `TL` | Top-Left | `(0.015, 0.015)` | `0.072` | Yes |
| `TOP_RIGHT` | `TR` | Top-Right | `(0.985, 0.015)` | `0.072` | Yes |
| `MIDDLE_LEFT` | `ML` | Middle-Left | `(-0.012, 1.000)` | `0.066` | No |
| `MIDDLE_RIGHT` | `MR` | Middle-Right | `(1.012, 1.000)` | `0.066` | No |
| `BOTTOM_LEFT` | `BL` | Bottom-Left | `(0.015, 1.985)` | `0.072` | Yes |
| `BOTTOM_RIGHT` | `BR` | Bottom-Right | `(0.985, 1.985)` | `0.072` | Yes |

### Cushion Edges & Local Frame (CRITICAL Sign Basis)

| Edge | Short Code | Playable Ball-Center Rail Coordinate | Inward Normal `n` | Tangent `t = (-n.y, n.x)` |
| :--- | :---: | :---: | :---: | :---: |
| `TOP` | `T` | `y = R` | `(0, +1)` | `(-1, 0)` |
| `BOTTOM` | `B` | `y = H - R` | `(0, -1)` | `(+1, 0)` |
| `LEFT` | `L` | `x = R` | `(+1, 0)` | `(0, +1)` |
| `RIGHT` | `R` | `x = W - R` | `(-1, 0)` | `(0, -1)` |

> **Why `t = (-n.y, n.x)` matters:** In screen coordinates (`+Y` down), `t` **always points to the player's LEFT when facing the cushion wall**. This keeps the running-side vs. check-side formula identical for all 4 rails with zero per-wall special cases!

### Screen ↔ Table Mapping

Given detected full-screen table bounds `[leftPx, topPx, rightPx, bottomPx]`:

```text
widthPx  = max(1, rightPx - leftPx)
heightPx = max(1, bottomPx - topPx)

screenToTable(px, py):
    x = ((px - leftPx) / widthPx)  * W
    y = ((py - topPx)  / heightPx) * H

tableToScreen(x, y):
    px = leftPx + (x / W) * widthPx
    py = topPx  + (y / H) * heightPx
```

---

## 4. Discrete 5-Spin System & UI Mapping

Plato Pool uses **5 discrete full-strength spin presets**. Do not expose partial percentages (`20%`, `40%`, etc.).

Verified Plato UI mapping order:
- **Center** = `SPIN_NONE`
- **Top** = `SPIN_TOP`
- **Bottom** = `SPIN_BACK`
- **Left** = `SPIN_LEFT`
- **Right** = `SPIN_RIGHT`

| Enum | Code | UI Label | Initial `sideIntensity` | Initial `verticalIntensity` |
| :--- | :---: | :--- | :---: | :---: |
| `SPIN_NONE` | `NONE` (`N`) | No Spin | `0.0` | `0.0` |
| `SPIN_LEFT` | `L100` (`L`) | 100% Left Spin | **`-1.0`** | `0.0` |
| `SPIN_RIGHT` | `R100` (`R`) | 100% Right Spin | **`+1.0`** | `0.0` |
| `SPIN_TOP` | `T100` (`T`) | 100% Top Spin | `0.0` | **`+1.0`** |
| `SPIN_BACK` | `B100` (`B`) | 100% Backspin | `0.0` | **`-1.0`** |

### Spin Decay Equations

1. **After each cushion bounce** (`retention = 0.90`):
   ```text
   sideIntensity     *= 0.90
   verticalIntensity *= clamp(0.90 - 0.05, 0.60, 0.92)   // = 0.85
   ```
2. **Per simulation time step `dt`** (`decayRate = 0.10 / sec`):
   ```text
   factor = clamp(1.0 - 0.10 * dt, 0.0, 1.0)
   sideIntensity     *= factor
   verticalIntensity *= factor
   ```
3. **After ball-to-ball collision:**
   ```text
   verticalIntensity *= 0.25   // transfer impulse already applied at impact
   ```

---

## 5. Empirical Cushion Rebound Model (Exact Equations & Knots)

Core equation:

$$\theta_{\text{out}} = \theta_{\text{ideal}} + \Delta\theta(\theta_{\text{in}}, v, \text{spin}, \text{edge}, \text{bounceIndex})$$

### Base Calibration Knots (`No Spin`, Piecewise Linear Interpolation)

| Incoming Angle from Normal `θ_in` (°) | Angle Delta `Δθ` (°) | Speed Retention |
| :---: | :---: | :---: |
| `0°` | `0.0°` | `0.78` |
| `3°` | `−2.0°` | `0.79` |
| `8°` | **`−5.5°`** | `0.80` |
| `15°` | **`−4.3°`** | `0.80` |
| `30°` | `−3.9°` | `0.82` |
| `45°` | `−3.2°` | `0.83` |
| `60°` | `−1.8°` | `0.82` |
| `80°` | `−0.8°` | `0.79` |

*(Negative `Δθ` means the ball rebounds **closer to the cushion normal** than an ideal mirror reflection.)*

### Per-Spin Knot Modifiers

| Spin | `deltaAngleDeg` Multiplier | `speedRetention` Adjustment |
| :--- | :---: | :---: |
| `SPIN_NONE` | `1.00×` | `+0.00` |
| `SPIN_LEFT` | `1.00×` | `+0.01` *(plus running/check speed factor below)* |
| `SPIN_RIGHT` | `1.00×` | `+0.01` *(plus running/check speed factor below)* |
| `SPIN_TOP` | `0.88×` | `+0.08` (clamped `≤ 0.92`) |
| `SPIN_BACK` | `0.96×` | `−0.07` (clamped `≥ 0.68`) |

### Global Cushion Parameters

| Parameter | Default Value | Adjustable? |
| :--- | :---: | :--- |
| `baseRestitution` | `0.80` | Fallback only |
| `lowSpeedExtraLossFactor` | `0.16` | Reference speed `3.4` |
| `repeatedBounceLossRate` | `0.02` | Clamped decay `[0.84 .. 1.0]` |
| `edgeBiasDeg` | `0.0°` (all 4 rails) | Optional per-rail trim |
| `peakSideAngleShiftRad` | `0.270 rad` (`≈ 15.47°`) | **Yes** (`sidespinScale` slider, `1.0×` default) |
| `checkSideShiftRatio` | `0.46` | Check-side angle shift fraction vs. running side |
| `runningSideSpeedBoost` | `+0.06` | +6% speed retention on running side |
| `checkSideSpeedLoss` | `0.08` | −8% speed retention on check side |
| `topspinCushionSpeedGain` | `+0.08` | Scales by `verticalIntensity` |
| `backspinCushionSpeedLoss` | `0.08` | Scales by `verticalIntensity` |
| `cushionAngleLossScale` | `1.00×` | **Yes** (Settings slider scales every knot's `deltaAngleDeg`) |

### Step-by-Step Rebound Algorithm (Pseudocode)

```text
function computeRebound(v_in, edge, spinState, bounceIndex):
    speed = length(v_in)
    if speed < 1e-5: return ZERO

    n = edge.inwardNormal
    t = Vector2(-n.y, n.x)          // ALWAYS player's left when facing wall
    vN = dot(v_in, n)               // negative when approaching rail
    vT = dot(v_in, t)

    theta_in_rad = atan2(abs(vT), max(abs(vN), 1e-5))
    theta_in_deg = degrees(theta_in_rad)

    // 1. Interpolate no-spin/spin knot table
    (baseDeltaDeg, baseRetention) = interpolateKnot(knots[spinState.type], theta_in_deg)

    // 2. Low-speed extra angle loss (V1_S7 vs V1_S8)
    normSpeed = clamp(speed / 3.4, 0.15, 1.2)
    lowSpeedMult = 1.0 + 0.16 * max(0.0, 1.0 - normSpeed)

    // 3. Repeated-bounce decay
    bounceDecay = clamp(1.0 - 0.02 * bounceIndex, 0.84, 1.0)

    // 4. Sidespin angular shift (running vs check)
    spinShiftRad = 0.0
    if abs(spinState.sideIntensity) >= 0.02:
        obliqueWeight =
            if theta_in_deg < 2.0:       0.0
            else if theta_in_deg < 7.0:  (theta_in_deg - 2.0) / 5.0
            else if theta_in_deg <= 20:  1.0
            else:                        clamp(1.0 - ((theta_in_deg - 20.0) / 28.0) * 0.65, 0.28, 1.0)

        speedFactor = 0.35 + 0.65 * clamp(speed / 2.6, 0.0, 1.15)
        isRunning = (-spinState.sideIntensity * vT) >= 0.0
        sideModeRatio = if (abs(vT) < 0.02 or isRunning) 1.0 else 0.46
        spinShiftRad = spinState.sideIntensity * peakSideAngleShiftRad
                       * obliqueWeight * speedFactor * sideModeRatio

    spinShiftDeg = degrees(spinShiftRad)

    // 5. Combine signed angle delta
    tangentSign = if vT >= 0.0 then +1.0 else -1.0
    signedLossDeg = (baseDeltaDeg * lowSpeedMult) * tangentSign
    totalDeltaDeg = signedLossDeg - spinShiftDeg + edgeBiasDeg[edge]

    idealOutFromNormalRad = atan2(vT, max(abs(vN), 1e-5))
    outFromNormalRad = clamp(idealOutFromNormalRad + radians(totalDeltaDeg), -1.46, 1.46)

    // 6. Combine speed retention
    spinSpeedMult = 1.0
        + (if vertical > 0 then vertical * 0.08 else vertical * 0.08)
        + (if sideMag >= 0.02 and abs(vT) >= 0.02:
               if isRunning then +sideMag * 0.06 else -sideMag * 0.08
           else 0.0)
    spinSpeedMult = clamp(spinSpeedMult, 0.72, 1.16)
    outSpeed = speed * clamp(baseRetention * bounceDecay * spinSpeedMult, 0.55, 0.94)

    // 7. Reconstruct outgoing velocity
    outDir = normalize(n * cos(outFromNormalRad) + t * sin(outFromNormalRad))
    return outDir * outSpeed
```

> **Sign Sanity Check (Right Rail, `n = (-1, 0)`, `t = (0, -1)`):**
> - Ball going **down-right** (`v = (+2.4, +0.64)`, `θ_in ≈ 14.9°`): `vT = -0.64 < 0`. With `SPIN_RIGHT` (`sideIntensity = +1`), `-sideIntensity * vT = +0.64 > 0` (**running**!). `signedLossDeg = +4.47°`, `spinShiftDeg ≈ +15.0°`, `totalDeltaDeg ≈ -10.5°`, pushing `outFromNormalRad` further negative (steeper downward along `+Y`).
> - Ball going **up-right** (`v = (+3.10, -0.76)`, `θ_in ≈ 13.78°`): `vT = +0.76 > 0`. With `SPIN_LEFT` (`sideIntensity = -1`), `-sideIntensity * vT = +0.76 > 0` (**running**!). Rebound widens symmetrically to **`~25°–26°`**.
> - Ball hitting **down-right** (`v = (+3.2, +1.02)`, `θ_in ≈ 17.7°`) with `SPIN_LEFT` (`sideIntensity = -1`): `-sideIntensity * vT = -1.02 < 0` (**check** on bounce 0 → compresses to `~7°–8°`). After bouncing off `RIGHT`, `v` flips to go **left-down** into `LEFT` rail where `t = (0, +1)` and `vT > 0` — now `-sideIntensity * vT > 0` (**running** on bounce 1 → widens back up to `~17°`!). That automatically produces Plato's observed V4_S2 check–run–check zigzag with zero hardcoding!

---

## 6. Ball-to-Ball Collision, Spin Transfer & Table Friction Model

For full time-stepped physics simulation (used for testing follow/draw and validating trajectories):

| Constant | Value | Notes |
| :--- | :---: | :--- |
| `maxInitialSpeed` | `4.25` | Normalized units/sec at 100% power |
| `minInitialSpeed` | `0.65` | Normalized units/sec at minimum power |
| Power-to-speed curve | `min + (0.25p + 0.75p²) × (max − min)` | Non-linear Plato high-power feel |
| `rollingDeceleration` | `0.56` | Units/sec² baseline friction |
| `slidingFrictionExtra` | `0.16` | Extra decel scaled by `|verticalIntensity|` |
| `ballRestitution` | `0.94` | Ball-to-ball elasticity |
| `stopSpeedThreshold` | `0.025` | Snap velocity to zero below this |
| `timeStepSec` (`dt`) | `0.0022 s` | Sub-stepped integration (~455 Hz) |
| `maxSimTimeSec` | `8.0 s` | Safety cutoff |
| `topspinFollowTransfer` | `0.48` | Follow impulse along cue pre-impact dir × fullness |
| `backspinDrawTransfer` | `0.54` | Draw impulse along cue pre-impact dir × fullness |
| `collisionThrowRad` | `0.018 rad` (`≈ 1.03°`) | `-sideIntensity × 0.018` rotated on object ball |

### Collision Follow / Draw Equation

```text
fullness = abs(dot(normalize(v_cue_pre), impactNormal))
scale = if verticalIntensity > 0:
            verticalIntensity * 0.48 * fullness
        else:
            verticalIntensity * 0.54 * fullness
v_cue_post += normalize(v_cue_pre) * (length(v_cue_pre) * scale)
v_obj_post = rotate(v_obj_post, -sideIntensity * 0.018)
```

---

## 7. Fast Analytical + Empirical 3-Shot Solver (Normal, Kickshot, Bank)

For Plato Pool's **30-second shot clock**, the live overlay uses a deterministic solver (`< 2 ms` typical, zero random search) covering strictly three shot types:

1. **Normal Shot (`NORMAL`):** Cue → Ghost Ball → Target → Pocket
2. **Kickshot (`KICKSHOT`):** Cue → 1 Cushion (`C1`) → Ghost Ball → Target → Pocket
3. **Bank Shot (`BANK`):** Cue → Ghost Ball → Target → 1 Cushion (`B1`) → Pocket

### Ghost-Ball & Cut-Angle Geometry

```text
minDist = cue.radius + target.radius      // = 2 * 0.0335 = 0.067
tpDir   = normalize(pocketCenter - target.position)
ghost   = target.position - tpDir * minDist
cgDir   = normalize(ghost - cue.position)

dot     = dot(cgDir, tpDir)
if dot <= 0.14: reject                    // impossible or > ~82° cut
cutDeg  = degrees(acos(clamp(dot, -1, 1)))
```

### Inverse Empirical Cushion Solver (≤ 8 Iterations)

Given a start point `start`, destination `end`, cushion `edge`, ball radius `r`, and `spinState`:

1. Set the interior ball-center rail coordinate:
   - `LEFT`: `r`, `RIGHT`: `W - r`, `TOP`: `r`, `BOTTOM`: `H - r`.
2. Ensure both `start` and `end` lie on the interior side of the rail, with normal distances `d1 ≥ 0.025` and `d2 ≥ 0.025`.
3. Initialize tangential coordinate using ideal mirror reflection:
   ```text
   tGuess = (sT * d2 + eT * d1) / (d1 + d2)
   ```
4. Repeat up to **8 iterations**:
   - Form `hit` on the rail at `tGuess` clamped to `[r * 1.05, span - r * 1.05]`.
   - Call Plato's `computeRebound(normalize(hit - start) * approxSpeed, edge, spinState, bounceIndex = 0)`.
     - Use `approxSpeed = 2.65` and the **user's selected cue spin** for **Kickshots**.
     - Use `approxSpeed = 2.20` and **`SPIN_NONE`** for **Bank Shots** (object ball does not carry cue sidespin in Plato banks).
   - Project the outgoing ray onto `end`'s normal plane: `reached = hit + outDir * (d2 / dot(outDir, n))`.
   - Compute error `err = reachedT - eT`. Track best `t`. Stop early if `|err| < 0.004`.
   - Damped update: `tGuess = clamp(clampedT - err * 0.58, minT, maxT)`.
5. Accept only if `bestErr ≤ 0.032` AND `hit` is **not** inside any pocket mouth (`captureRadius × 1.18`).

### Line-of-Sight Obstruction Check

For every segment `A → B` checked against obstacle balls:
- Skip endpoint touch zone (`t < 0.06` or `t > 0.94`).
- Reject if closest distance from obstacle center to segment is `< clearance` (`2 * R = 0.067`, or `0.90–0.92 * minDist` when checking target self-obstruction).

### Candidate Selection & Pocket Fallback Rule (Strict Order)

1. Always evaluate the user's **manually requested pocket** first.
   - For Kickshot / Bank, test all 4 cushion edges and choose the valid one minimizing `cutAngleDeg * 1.3 + totalLength * 15`.
2. If the requested pocket is blocked or impossible, search the **remaining 5 pockets** and pick the cleanest valid alternative minimizing `cutAngleDeg * 1.4 + totalLength * 18`.
   - Set `switchedFromRequestedPocket = true`.
   - Highlight the alternate pocket **Amber** (instead of Emerald) and show a notice banner: e.g. `TL blocked → Using MR`.
3. If **all 6 pockets** fail, return `Impossible` and display a clear **`IMPOSSIBLE`** warning on the panel.

### Extended Cue Guideline Clipping

Clip the dashed cyan extension ray `ghost + cgDir * t` against the inner playfield boundaries (`[R, W-R] × [R, H-R]`), clamping length `t` to `[0.05, 0.70]`.

---

## 8. Computer Vision Pipeline (Table, Pockets, Balls, 8-Ball & 9-Ball)

Runs 100% locally on-device with zero cloud/network dependencies.

### Stage 1: Table Detection (HSV Felt Segmentation + Projection)

1. Sample the captured frame with stride `max(2, min(width, height) / 140)`.
2. Match Plato felt colors (emerald, classic green, tournament teal/blue) using HSV:
   ```text
   H in [105°, 215°]   AND   S >= 0.28   AND   V in [0.16, 0.78]
   ```
3. Require total felt fraction `≥ 0.08` and at least `12` felt samples.
4. Build row and column felt-count histograms; find bounding edges where counts meet **`50%`** of row/column peaks.
5. Reject bounds smaller than `28%` of frame width or height.
6. Score portrait aspect ratio `verticalAspect = spanH / spanW`:
   - `1.0` if `verticalAspect in [1.70, 2.28]`
   - `0.65` otherwise
   - `confidence = clamp(feltFraction * 2.4, 0.25, 0.98) * aspectScore`
7. Cache bounds across frames when `confidence ≥ 0.45` and frame size hasn't changed; force re-detect when user taps **Scan**.

### Stage 2: Mandatory 1:1 Screen Scaling

Because capture frames are downscaled by **2×** for speed (`captureWidth = realWidthPx / 2`), **always scale detected bounds back to real physical screen pixels before rendering**:

```text
sx = realWidthPx  / frameWidth
sy = realHeightPx / frameHeight
scaled = (leftPx * sx, topPx * sy, rightPx * sx, bottomPx * sy, realWidthPx, realHeightPx)
```

### Stage 3: Ball Detection (Non-Felt Connected Components)

1. Sample inside table bounds on a grid with step `max(1, (expectedRadiusPx / 3.4).toInt())` where `expectedRadiusPx = bounds.widthPx * 0.0335`.
2. Mark pixels where `!isPoolFeltColor(pixel)` as foreground.
3. Run 4-neighbor BFS flood-fill to extract blobs. Filter blobs by:
   - Area: `[0.95 * r², 9.5 * r²]`
   - Aspect ratio `boxW / boxH`: `[0.55, 1.75]`
   - Rectangular fill ratio `area / (boxW * boxH)`: `≥ 0.36`
   - Minimum pixel samples: `≥ 4`
   *(This rejects Plato's thin aiming lines, cue stick, and rail shadows.)*
4. **Pocket cutout shadow rejection:** Skip any blob within `1.45 * ballRadius` of any of the 6 pocket centers whose `darkRatio > 0.45`.
5. Compute per-blob features:
   - `whiteRatio`: fraction of pixels with `S < 0.24 && V > 0.72`
   - `darkRatio`: fraction of pixels with `V < 0.24`
   - `dominantColorArgb`: average RGB of chromatic pixels (`S ≥ 0.30 && V ≥ 0.22`)
   - `cueScore = whiteRatio - darkRatio * 0.5`
6. **Cue ball identification (`id = 0`):** Among blobs with `whiteRatio ≥ 0.42`, pick the highest `cueScore`.
7. **Object ball classification:**
   - **8-Ball detection:** `darkRatio > 0.52` OR (`avgVal < 0.28 && dominantSat < 0.35`) → `id = 8`, `group = EIGHT`.
   - **Stripe detection:** `!isDarkEight && whiteRatio in [0.19, 0.60]`.
   - **8-Ball mode:** Solids get unused IDs `1..7` (skipping `8`), stripes get unused IDs `9..15`.
   - **9-Ball mode:** Hue + stripe mapping:
     | Condition | Guessed Ball # |
     | :--- | :---: |
     | `sat < 0.25` | `9` |
     | `H in [38°, 72°]` | `9` if stripe, else `1` |
     | `H in [18°, 38°]` | `5` (orange) |
     | `H in [72°, 170°]` | `6` (green) |
     | `H in [170°, 255°]` | `2` (blue) |
     | `H in [255°, 315°]` | `4` (purple) |
     | `H in [315°, 360°] ∪ [0°, 18°]` | `3` (red) |
     | Fallback | `7` (then first unused `9..1`) |

### Stage 4: Motion Phase & Target Locking

- Track `maxBallDisplacement` across frames (matching nearest neighbor within `< 0.35` normalized units).
- While `maxDisp > 0.020` → `IN_PROGRESS` (**do not overwrite guidelines mid-shot**).
- **Never auto-select a target ball.** Only update `selectedTargetBallId` when the user taps a ball chip.
- Across stationary frames, if the selected ball's ID shifts slightly, rematch it via nearest neighbor within `< 0.16` normalized units.

---

## 9. Android Live Screen Capture & 1:1 Floating Overlay Architecture

### Required Manifest Permissions & Service Type

```xml
<uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />

<service
    android:name=".capture.AssistantForegroundService"
    android:enabled="true"
    android:exported="false"
    android:foregroundServiceType="mediaProjection" />
```

### Runtime Permission Flow

1. Check `Settings.canDrawOverlays(context)` → if false, launch `Settings.ACTION_MANAGE_OVERLAY_PERMISSION`.
2. On Android 13+ (`API 33+`), request `POST_NOTIFICATIONS` if not granted.
3. Launch `MediaProjectionManager.createScreenCaptureIntent()`.
4. Store `(resultCode, resultData)` in an in-memory holder and start the foreground service.

### Capture Setup (`ScreenCaptureManager`)

- Query true display size using `wm.defaultDisplay.getRealMetrics(metrics)` → `(realWidthPx, realHeightPx)`.
- Capture at **half resolution** (`captureWidth = max(360, realWidthPx / 2)`, `captureHeight = max(360, realHeightPx / 2)`) with `PixelFormat.RGBA_8888`, `maxImages = 2`.
- On each frame, account for `rowStride` padding (`rowPadding = rowStride - pixelStride * image.width`) before cropping to exact `image.width × image.height`.
- Poll every **`750 ms`** (with `300 ms` initial delay) when auto-detect is enabled; recycle every bitmap immediately in `finally`.

### Fullscreen 1:1 Passthrough Overlay (`WindowManager.LayoutParams`)

Create **three separate overlay windows** of type `TYPE_APPLICATION_OVERLAY` (API 26+):

1. **Guideline Canvas (fullscreen, touch-passthrough):**
   ```kotlin
   MATCH_PARENT, MATCH_PARENT,
   FLAG_NOT_TOUCHABLE or
       FLAG_NOT_FOCUSABLE or
       FLAG_LAYOUT_IN_SCREEN or
       FLAG_LAYOUT_NO_LIMITS,
   PixelFormat.TRANSLUCENT
   // On API 28+ (P):
   layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
   ```
   **Mandatory offset subtraction inside `onDraw(canvas)`:**
   ```kotlin
   getLocationOnScreen(screenLoc)
   canvas.save()
   canvas.translate(-screenLoc[0].toFloat(), -screenLoc[1].toFloat())
   // Draw all bounds, pockets, balls, and trajectories in raw real-screen coordinates
   canvas.restore()
   ```
2. **Draggable `AIM` Puck (`52 dp × 52 dp`, `FLAG_NOT_FOCUSABLE`):**
   - Tap = immediate table re-scan
   - Long-press = toggle control panel visibility
3. **Control Panel (`WRAP_CONTENT` height, configurable width default `276 dp`, `FLAG_NOT_FOCUSABLE`):**
   - Draggable by header bar
   - Resizable (`S-` / `S+`) and opacity-adjustable (`SeekBar`)

### Visual Color Coding on the Real Table

| Overlay Element | Visual Style | RGB / Color |
| :--- | :--- | :--- |
| Detected table frame | Subtle solid rectangle (`2.5 px`) | Emerald `rgba(38, 196, 142, 0.47)` |
| Cue trajectory (to ghost / `C1`→ghost) | Solid rounded line (`7 px`) | Bright Cyan `rgba(56, 189, 248, 0.96)` |
| Extended cue aim past ghost | Dashed line (`12/12 px`, `3.5 px` stroke) | Cyan `rgba(56, 189, 248, 0.59)` |
| Target path (Normal/Kick, or Bank pre-rail) | Solid rounded line (`6.5 px`) | Bright Gold `rgba(250, 204, 21, 0.96)` |
| Bank rebound path (`B1` → pocket) | Dashed line (`18/10 px`, `6.5 px` stroke) | Emerald `rgba(34, 197, 94, 0.96)` |
| Ghost-ball impact ring | Dashed circle (`10/7 px`, radius `R`) + center dot | White `rgba(255, 255, 255, 0.96)` |
| Cushion bounce marker (`C1` / `B1`) | Filled dot (`12 px`) + white border | Coral `rgba(251, 113, 133, 0.98)` |
| Selected target ball ring | Solid ring (`6 px`, radius `1.45× R`) | Gold `rgba(250, 204, 21, 0.98)` |
| Active requested pocket ring | Solid ring (`6.5 px`, radius `1.85× R`) | Emerald `rgba(34, 197, 94, 0.96)` |
| Auto-switched fallback pocket ring | Solid ring (`6.5 px`, radius `1.85× R`) | Amber `rgba(251, 146, 60, 0.96)` |

---

## 10. Floating Control Panel UX & Persistent Settings

### Compact Floating Panel Layout

1. **Header bar (draggable):** Mode badge + ball count (e.g. `8B • 7 balls`), `Scan`, `–` (minimize), `✕` (stop service).
2. **Status banner:** Solve summary (`#9 → TR • 14° (0.4ms)`), amber fallback notice (`TL blocked → Using MR`), or coral **`IMPOSSIBLE`** alert.
3. **Target Ball Row (horizontal scroll):** One chip per detected colored ball (color dot, stripe ring indicator if striped, ball ID). Tapping immediately recalculates.
4. **Pocket Grid (2 rows × 3 cols):** `TL`, `ML`, `BL` and `TR`, `MR`, `BR`.
5. **Shot Type Row (3 buttons):** `Normal`, `Kick`, `Bank`.
6. **Spin Row (5 discrete buttons):** `N`, `L`, `R`, `T`, `B`.
7. **Size & Opacity Row:** `S-` / `S+` buttons + transparency `SeekBar`.

### Persisted Settings (`DataStore Preferences`)

| Setting | Default | Valid Range (Repository Clamp) |
| :--- | :---: | :---: |
| `gameMode` | `EIGHT_BALL` | `EIGHT_BALL`, `NINE_BALL` |
| `selectedShotType` | `NORMAL` | `NORMAL`, `KICKSHOT`, `BANK` |
| `selectedSpin` | `SPIN_NONE` | `SPIN_NONE`, `SPIN_LEFT`, `SPIN_RIGHT`, `SPIN_TOP`, `SPIN_BACK` |
| `autoDetectTable` | `true` | `Boolean` |
| `extendedGuidelines` | `true` | `Boolean` |
| `showBallIds` | `true` | `Boolean` |
| `showPocketRings` | `true` | `Boolean` |
| `floatingPanelTransparency` | `0.88f` | `0.45f .. 1.00f` *(UI slider `0.35..1.0`)* |
| `floatingPanelWidthDp` | `276` | `228 .. 360 dp` *(UI slider `220..340`)* |
| `cushionAngleLossScale` | `1.00f` | `0.00f .. 1.80f` *(UI slider `0.50..1.50`)* |
| `sidespinScale` | `1.00f` | `0.00f .. 1.80f` *(UI slider `0.50..1.50`)* |

---

## 11. Critical Bugs & Pitfalls Already Solved

Keep these lessons front-of-mind when building or modifying a guideline app:

1. **Half-size / shifted overlay bug:** `MediaProjection` captures at half screen resolution for speed. Drawing raw CV coordinates directly on a `MATCH_PARENT` overlay places the table at **50% scale in the top-left corner**. **Fix:** always call `scaleToScreen(realWidthPx, realHeightPx)`.
2. **Status bar & display-cutout shift:** Standard overlay windows are offset below the status bar/notch. **Fix:** combine `FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS` + `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES` AND subtract `getLocationOnScreen(screenLoc)` inside `onDraw`.
3. **Sidespin sign inversion:** Because `t = (-n.y, n.x)` points **left** when facing any wall, running side is `(-sideIntensity * vT) >= 0`, and `totalDeltaDeg = signedLossDeg - spinShiftDeg + edgeBias`. Flipping either sign makes running side behave like check side.
4. **Double multi-bounce attenuation:** Do **not** apply both `SpinState.decayAfterCushion(0.90)` *and* a separate `multiBounceAttenuation` inside `computeRebound`—that kills multi-bounce zigzag persistence seen in V4_S2. Keep `decayAfterCushion(0.90)` as the single spin-decay mechanism and `repeatedBounceLossRate = 0.02` purely on base angle/speed.
5. **Pocket cutout false balls:** Dark corner/side pocket holes get flagged as black 8-balls if unfiltered. **Fix:** drop blobs within `1.45 * ballRadius` of any pocket center when `darkRatio > 0.45`.
6. **Android `Color.argb()` crash in JVM unit tests:** Using `android.graphics.Color.argb` inside pure-Kotlin vision code throws `Method argb not mocked` in local JUnit tests. **Fix:** pack ARGB with pure bit math: `((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)`.
7. **GitHub Actions / Robolectric compatibility:** Robolectric `4.16.1` with `@Config(sdk = [36])` requires **JDK 21** (fails on JDK 17 with `UnsupportedOperationException`). Also avoid `android-actions/setup-android@v3` when it tries to install the deprecated `tools` package—accept licenses directly via the runner's preinstalled `$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager --licenses`.

---

## 12. Reference Implementation Checklist & Verification Tests

To verify a fresh implementation matches Plato Pool physics accurately, make sure every test below passes:

- [ ] **Table Geometry:** `W = 1.0`, `H = 2.0`, `R = 0.0335`, 6 pockets (`TL`, `TR`, `ML`, `MR`, `BL`, `BR`) with side pockets on Left/Right rails.
- [ ] **5 Discrete Spins Only:** Enum contains strictly `SPIN_NONE`, `SPIN_LEFT`, `SPIN_RIGHT`, `SPIN_TOP`, `SPIN_BACK`.
- [ ] **1:1 Scaling:** `TableScreenBounds(114, 208, 364, 702, frame=480×854).scaleToScreen(960, 1708)` produces `(228, 416, 728, 1404)`.
- [ ] **No-Spin Angle Loss (V1_S8):** `15°` incoming into `RIGHT` rail rebounds strictly `< 14.5°` from normal.
- [ ] **0° Head-On Sidespin (V1_S6):** `(0, -2.5)` into `TOP` rail with `SPIN_LEFT` yields `|v_out.x| < 0.08`.
- [ ] **Symmetric Running Side (V1_S9 & V3_S1):**
  - `(+2.4, +0.64)` into `RIGHT` with `SPIN_RIGHT` kicks steeper downward than No-Spin (`v_out.y > noSpin.y + 0.35`).
  - `(+3.10, -0.76)` into `RIGHT` with `SPIN_LEFT` rebounds in **`[21.5° .. 29.0°]`**.
- [ ] **Multi-Bounce Check → Run Zigzag (V4_S2):**
  - Bounce 0: `(+3.2, +1.02)` into `RIGHT` with `SPIN_LEFT` compresses to **`[3.5° .. 11.5°]`**.
  - Bounce 1: feeding `b0.outgoingVelocity` and `spin0.decayAfterCushion()` into `LEFT` widens to **`> b0.outAngle + 3.0°`**.
- [ ] **Top vs Back Collision:** Straight-in collision with `SPIN_TOP` finishes at least `0.15` further up-table than `SPIN_BACK`.
- [ ] **3-Shot Solver & Performance:** Solves `NORMAL`, `KICKSHOT`, and `BANK` in **`< 25 ms`** (typical `< 2 ms`), switches to a valid alternate pocket with `switchedFromRequestedPocket = true` when the requested pocket is blocked, and returns `Impossible` when all 6 pockets are blocked.
- [ ] **Computer Vision:** Detects a synthetic `100×200` emerald rectangle on a `180×320` frame, finds cue ball (`id=0`), separates the black `8`-ball in `8-Ball` mode, and maps a red ball to `#3` in `9-Ball` mode.

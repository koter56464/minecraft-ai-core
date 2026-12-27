# EXPERIMENTS.md — Complete Experimental Program Log (Stages A–F)

All experiments below were executed on `research/fundamental-core-architecture` on the workstation (`Intel Core i5-14600KF`, `32 GB RAM`, `NVIDIA RTX 5070 12 GB`) in isolated directories with zero cross-worker interference. Failed runs are **never** excluded.

---

## Stage A — Baseline Sync & Forensic Diagnosis (`31d7ce8`)
- **Action:** Merged `dev/controller-observer` (`ee36f13`) cleanly onto `maintenance/core-reliability` (`b50c24a`).
- **Verification:** Fresh JAR SHA-256 `d8d77455eb92c386e16c585e255225166b6e278f98ffa5523d5bd4955a180da3` matched `reliability/mcaicore-0.4.0-dev.jar` byte-for-byte.
- **Baseline Natural Survival control (`b50c24a`):** `0/8` diamond pickaxe runs across 6 seeds; `DiamondPickaxeFurnaceGameTest` failed in `13-check/worker-0`.

---

## Stage B — Quantitative Architectural Prototypes (`456736f`)
Implemented and benchmarked in `StageBArchitectureExperimentsTest` and `PostBlastCraterPerformanceExperimentTest`:
- **`EXP-B1` (Loop-Erased Trail):** 8.1 m near-HOME excursion with foraging loops: `A0 = 310 m (15 wp)` vs `A3 = 17 m (1 wp)` (`0 m` inside 6 m).
- **`EXP-B2` (Lyapunov Excavation):**
  - 82-leg deep diamond staircase: `A0 (Cap 56) = FAIL (aborts leg 56)` vs `A3 (Lyapunov) = PASS (82 legs)`.
  - Dead-end bedrock obstacle: `A1 (Cap 200) = 190 wasted legs` vs `A3 (Lyapunov) = 5 wasted legs`.
- **`EXP-B3` (Preemption Clock & Causal Chain):** 550t retreat + 1950t active forage: `A0 = false timeout & primary cause lost` vs `A3 = no false timeout & FRONTIER_EXHAUSTED:CALC_FAILED [PRIMARY=PICKUP_FALL_TOO_DEEP_4(drop=(16,-60,0))]`.
- **`EXP-B4` (Expedition Logistics):** Verified portable crafting-table reclamation trigger before deep ore descent and local cobblestone quarry trigger when exposed stone $>20$ m from `HOME`.
- **`EXP-B5` (M3 `PostBlastCraterWorld` Optimization):** Crater-bounds-first check cut `isBlastResistant` calls by **98.19%** (`3,750 -> 68`); M3 two-creeper chain `p50 = 0.393 ms`, `p95 = 0.575 ms`, `p99 = 0.701 ms`.

---

## Stage C & Stage D — Execution Core Reconstruction & Independent Execution-Layer Validation (`403ffe2`)
- **Run:** `stage-d-exec-403ffe2` (`C:\Users\user\.gemini\antigravity\brain\66b23e48-c506-497d-8808-c08e2664ec40\scratch\runs\stage-d-exec-403ffe2`)
- **Result:** **12 / 12 PASS** in `160.8 s` across 4 parallel JVMs (`peakCombinedRSS = 5,702 MB`):
  `DiamondPickaxeFurnaceGameTest` *(previously FAILED on `b50c24a`!)*, `CanopyHomeGameTest`, `CraftingWorkstationGameTest`, `LowCeilingPickupGameTest`, `TerracePickupGameTest`, `PickupReplacementGameTest`, `CreeperEscapeGameTest`, `GuardMiningRecoveryGameTest`, `FoodAcquisitionGameTest`, `LateFoodRecoveryGameTest`, `BuriedResourceReturnGameTest`, `HumanControlGameTest`.

---

## Stage E — Full Integration Matrix (`--preset fast`, 31 GameTests)
1. **Run E1 (`stage-e-fast-403ffe2`, HEAD `403ffe2`):**
   - `worker-0` (8 tests): PASS (`255.5s`); `worker-1` (7 tests): PASS (`291.6s`);
   - `worker-2` (8 tests): **Upstream Fabric pre-START exit** (`exit=0, startedInLog=[], logBytes=8553`, flagged `verified=false` by runner);
   - `worker-3` (8 tests): `MixedBoundaryGameTest` **FAILED** (`PICKUP_RETRY_EXHAUSTED`, `1/3 raw_iron`) -> uncovered RC-09 (`GoalBlock(playerCell)` no-op in 1-high recess).
2. **Fix (`2c55086`) & Targeted Verification (`stage-e-pickup-fix`):**
   - `MixedBoundaryGameTest`, `LowCeilingPickupGameTest`, `TerracePickupGameTest`, `PickupReplacementGameTest`: **4 / 4 PASS** in `70.8 s`.
3. **Run E2 (`stage-e-fast-2c55086`, HEAD `2c55086`, `--stagger 4.0`):**
   - `worker-1` (7/7), `worker-2` (8/8), `worker-3` (8/8, including `MixedBoundaryGameTest` & `DiamondPickaxeFurnaceGameTest`): **23 / 23 PASS**.
   - `worker-0`: `SpawnHomeRegressionGameTest` failed on pre-mission fixture precondition (`Expected unassigned canopy spawn with empty inventory`) before any `mcaicore` command ran (non-deterministic random-spawn item pickup under `setUseConsistentSettings(false)`).
4. **Run E3 (`stage-e-w0-recheck-2c55086`, `worker-0` 8 tests):** **8 / 8 PASS** in `239.6 s` -> all **31 / 31 `--preset fast` tests verified PASS** on `2c55086`.

---

## Stage F — Natural Survival Validation (Iterative Engineering Across Known + Unseen Seeds & Diverse Goals)

### Wave F1 (`stage-f-wave1-2c55086`, HEAD `2c55086`, 4 known problematic seeds, `ordinary=true`)
| Worker | Test (Seed) | Outcome | Elapsed | Root Cause Discovered |
|---|---|---|---:|---|
| worker-0 | `NaturalForestSeedStress` (`2026121401`) | FAIL (`2/3 raw_iron`) | `3424t` (`197.3s`) | RC-05 (stalled vein collapsed step with 3,220 hints left) + RC-13 (`DRIFTED_DURING_SETTLE` table ban) |
| worker-1 | `NaturalHillStress` (`3241517`) | FAIL (`3 iron_ingot` smelted) | `3787t` (`221.5s`) | RC-12 (`PROVEN_TRAPPED_PLAYER_POCKET` rejected all 291 surface `oak_log`s) |
| worker-2 | `NaturalOrdinaryStress` (`5567601237584859178`) | FAIL (`3 cobblestone`) | `828t` (`80.6s`) | RC-12 (`PROVEN_TRAPPED_PLAYER_POCKET` rejected crafting table + 322 logs from ravine) |
| worker-3 | `NaturalSecondSeedStress` (`4242424242`) | FAIL (`start=(7,120,7)`) | `20t` (`43.9s`) | RC-14 (`findInitialHomeBounded` skipped `Blocks.SNOW` mountain layers) |

### Wave F2 (`stage-f-diverse-9e6cdb9`, HEAD `9e6cdb9`, Canopy + Workstation + 2 Unseen Diverse Missions)
| Worker | Test (Seed, Goal) | Outcome | Wall Time | Notes |
|---|---|---|---:|---|
| worker-0 | `CanopyHomeGameTest` | **PASS** | `32.9s` | Zero-fall-damage invariant preserved |
| worker-1 | `NaturalUnseenFurnace` (`1357924680`, `furnace`, `ordinary=true`) | FAIL (`1721t`) | `114.7s` | Caught bug: `gather_pocket_escape` fired on surface without pickaxe |
| worker-2 | **`NaturalUnseenIronPickaxe` (`9182736451`, `iron_pickaxe`, `ordinary=true`)** | **PASS** | **`152.8s`** | **First unseen full `ordinary=true` iron-pickaxe + smelt + return HOME PASS!** |
| worker-3 | `CraftingWorkstationGameTest` | FAIL | `36.5s` | Caught NPE when `source == null` in `startExcavation` log |

### Wave F3 (`stage-f-known-a-5be158a`, HEAD `5be158a`, 4 known problematic seeds, `ordinary=true`)
| Worker | Test (Seed) | Outcome | Progress Reached | Root Cause Discovered |
|---|---|---|---:|---|
| worker-0 | `NaturalForestSeedStress` (`2026121401`) | FAIL (`3884t`) | Smelted 3 `iron_ingot` (`Y=45`) | `tryGatherPocketEscape` missing from `failedLocalRoutes >= MAX_FAILED_APPROACHES` branch |
| worker-1 | `NaturalHillStress` (`3241517`) | FAIL (`6506t`) | Mined 3 cobblestone in quarry | RC-07 (`tickExcavation` omitted `drops.mining()` -> `TARGET_POSSESSION_WITHOUT_ACQUISITION_PROOF`) |
| worker-2 | `NaturalOrdinaryStress` (`5567601237584859178`) | FAIL (`20t`) | `start=(7,84,8)` on `oak_leaves` | RC-14 (isolated high canopy spawn >3-block drop) |
| worker-3 | `NaturalSecondSeedStress` (`4242424242`) | FAIL (`9534t`) | **Crafted `iron_pickaxe`, started `Gather 3x diamond`!** | RC-03 (**37-cycle `SurvivalGuard(LOW_HEALTH) <-> FoodSurvivalCoordinator` livelock**, `epoch=126`!) |

### Wave F4 (`stage-f-batch2a-0da0c1f`, HEAD `0da0c1f`, Workstation + Unseen Furnace + 2 Remaining Known Seeds)
| Worker | Test (Seed, Goal) | Outcome | Wall Time | Notes |
|---|---|---|---:|---|
| worker-0 | `NaturalMesaStress` (`82719051`, `diamond_pickaxe`) | FAIL (`20t`) | `29.1s` | High `birch_leaves` canopy spawn (`NO_NEARBY_SAFE_HOME`) |
| worker-1 | **`NaturalUnseenFurnace` (`1357924680`, `furnace`, `ordinary=true`)** | **PASS** | **`115.4s`** | **1678t, `COMPLETED_CONFIRMED` at HOME (`CALC_FAILED=6`, `STALLED=0`)** |
| worker-2 | `NaturalValleyStress` (`7771402`, `diamond_pickaxe`) | FAIL (`3466t`) | `211.6s` | Smelted 3 `iron_ingot`, climbed out via 6 `pocket_escape` legs; failed `PICKUP_REPLACEMENT_LIMIT` on surface leaf log drops |
| worker-3 | **`CraftingWorkstationGameTest`** | **PASS** | **`77.2s`** | All 3 workstation recovery scenarios verified |

### Wave F5 (`stage-f-batch2b-0da0c1f`, HEAD `0da0c1f`, 3 Known + 1 Unseen Diamond Seeds, `ordinary=true`)
| Worker | Test (Seed) | Outcome | Progress Reached | Root Cause Discovered |
|---|---|---|---:|---|
| worker-0 | `NaturalForestSeedStress` (`2026121401`) | FAIL (`11651t`) | **Mined `2/3` diamonds at `Y=2`, broke 3rd diamond!** | RC-09 (degenerate `[playerCell]` `GOAL_PICKUP` on 3rd diamond -> `PICKUP_RETRY_EXHAUSTED`) |
| worker-1 | `NaturalHillStress` (`3241517`) | FAIL (`4444t`) | Smelted 3 `iron_ingot` (22 `pocket_escape` legs) | Surface `oak_log` `FRONTIER_EXHAUSTED:CALC_FAILED` |
| worker-2 | `NaturalSecondSeedStress` (`4242424242`) | FAIL (`1519t`) | 3 `raw_iron` gathered | `FOREIGN_GOAL_DETECTED` race during pickup leg |
| worker-3 | `NaturalUnseenDiamondA` (`2468013579`) | FAIL (`16528t`) | **Mined `3/3` diamonds (`[Diamonds!]`) at `Y=-4`!** | RC-08 (`GOAL_RECLAIM_TABLE` contained `playerCell` -> dropped table abandoned before descent -> forced night surface trip -> mob death) |

### Wave F6 — Final Control Diamond Wave (`stage-f-final-diamond-63b2d02`, HEAD `63b2d02`)
| Worker | Test (Seed, Mode) | Outcome | Elapsed Ticks (Wall) | Key Telemetry |
|---|---|---|---:|---|
| worker-0 | **`NaturalDiamondPickaxeGameTest` (`5567601237584859178`, consistent)** | **PASS** | **`11,169t` (`589.1s`)** | `ironPicks=1, diamondPicks=1, food=16, CALC_FAILED=12, reclaim=2, excLegs=220, tick p99=0.277 ms` |
| worker-1 | `NaturalForestSeedStress` (`2026121401`, `ordinary=true`) | FAIL | `5,993t` (`337.9s`) | Smelted 3 `iron_ingot`; `FRONTIER_EXHAUSTED:CALC_FAILED` climbing at `Y=59` (`pocket_escape=59`) |
| worker-2 | **`NaturalUnseenDiamondA` (`2468013579`, `ordinary=true`)** | **PASS** | **`10,960t` (`593.7s`)** | **Full `ordinary=true` natural Survival PASS! `ironPicks=1, diamondPicks=1, food=15, CALC_FAILED=9, STALLED=0, reclaim=1, food_start=1, excLegs=214, tick p99=0.320 ms`** |
| worker-3 | `NaturalUnseenDiamondB` (`8642097531`, `ordinary=true`) | FAIL | `13,687t` (`842.1s`) | Crafted `iron_pickaxe`, 244 excavation legs, 3 food cycles -> cumulative 2400t `ENVIRONMENTAL_RECOVERY_TIMEOUT` |

---

## Infrastructure Stress Test — 5 Parallel Minecraft Instances (`exp-5workers-63b2d02`, Section 12)
- **Setup:** 5 isolated JVMs (`Xmx=2G`, `--stagger 4.0s`) running `CanopyHomeGameTest`, `LowCeilingPickupGameTest`, `TerracePickupGameTest`, `HumanControlGameTest`, `CreeperEscapeGameTest`.
- **Result:** **5 / 5 PASS** in `85.9 s`, `peakCombinedRSS = 5,251 MB` (~16% of 32 GB RAM).
- **Recommendation:** 5 workers are safe and fast for deterministic/fast suites (with `stagger >= 4.0s`); keep **4 workers** as the default for long natural Survival suites where combined RSS reaches `7,952 MB` and CPU saturation is high.

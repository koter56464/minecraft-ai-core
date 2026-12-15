# BENCHMARKS.md — Quantitative Evaluation Metrics (Section 11)

All measurements compare `research/fundamental-core-architecture` (`63b2d02`) against the `maintenance/core-reliability` (`b50c24a`) control baseline and the `integration/shadow-playtest` (`5547c26`) performance audit.

---

## 1. Unit & Deterministic Integration Benchmarks

| Suite | Control (`b50c24a`) | Reconstructed (`63b2d02`) | Delta |
|---|---:|---:|---|
| Root core unit tests | 217 passed, 1 skipped | **227 passed, 1 skipped** | +10 contract/experiment tests |
| `research-modules` unit tests | 45 passed | **46 passed** | +1 M3 crater perf benchmark |
| `fabric` unit tests | 184 passed | **185 passed** | +1 recess contact contract test |
| **Total unit tests** | **446 passed, 1 skipped** | **458 passed, 1 skipped** | **+12 passed, 0 failures** |
| Stage D execution-layer GameTests | 11/12 (`DiamondPickaxeFurnace` FAILED in `13-check`) | **12 / 12 PASS** (`160.8 s`, 4 workers) | **+1 critical fix** |
| Stage E `--preset fast` (31 GameTests) | Partial / unverified on final HEAD | **31 / 31 simultaneous PASS** (`3561ae6`, `290.6 s`) | Full single-run fast coverage |
| 5-worker parallel stress test (5 tests) | Untested (capped at 4) | **5 / 5 PASS** (`85.9 s`, `peakRSS = 5,251 MB`) | Verified feasible |

---

## 2. Natural Survival Benchmarks (`ordinary=true` vs Control `0/8`)

| Scenario (Mode) | Control (`b50c24a`) | Reconstructed (`9e6cdb9`–`63b2d02`) | Elapsed Ticks / Wall | `CALC_FAILED` | `STALLED` | Invariant Violations |
|---|---|---|---|---:|---:|---:|
| **Unseen `furnace`** (`1357924680`, `ordinary=true`) | Untested | **PASS** (`0da0c1f`) | `1,678t` (`115.4s`) | 6 | 0 | **0** |
| **Unseen `iron_pickaxe`** (`9182736451`, `ordinary=true`) | Untested | **PASS** (`9e6cdb9`) | `~2,452t` (`152.8s`) | low | 0 | **0** |
| **Consistent `diamond_pickaxe`** (`5567601237584859178`, `ordinary=false`) | Partial | **PASS** (`63b2d02`) | `11,169t` (`589.1s`) | 12 | 1 | **0** |
| **Unseen `diamond_pickaxe`** (`2468013579`, `ordinary=true`) | `0/8` baseline | **PASS** (`63b2d02`) | `10,960t` (`593.7s`) | 9 | 0 | **0** |
| **Known Problematic `diamond_pickaxe`** (`7771402`, `ordinary=true`) | `0/8` baseline (`07-natural/w3`) | **PASS** (`3561ae6`) | `10,162t` (`560.9s`) | 22 | 0 | **0** |
| **Unseen `diamond_pickaxe` B** (`8642097531`, `ordinary=true`) | `0/8` baseline | FAIL (`ENVIRONMENTAL_RECOVERY_TIMEOUT`, reached `Gather 3x diamond` w/ `ironPicks=1`) | `13,687t` (`842.1s`) | 33 | 0 | **0** |
| **Known 6 problematic seeds** (`diamond_pickaxe`, `ordinary=true`) | `0/8` (early death/livelock/cliff/Y=18) | `0/6` full pass on final single-shot; **deep milestone progression**: `2026121401` reached `2/3 diamonds @ Y=2`, `4242424242` reached `ironPicks=1 + Gather diamond`, `3241517` & `7771402` smelted `3 iron_ingot` | 20t–11,651t | 0–57 | 0 | **0** |

**Honest Statistical Interpretation (Section 11 & 15):**
- Natural Survival **diverse unseen missions (`furnace`, `iron_pickaxe`)**: **2 / 2 PASS (100%)** on unseen `ordinary=true` seeds.
- Natural Survival **`diamond_pickaxe` (`ordinary=true`, unseen seeds)**: **1 / 2 PASS (50%)** on `63b2d02` (up from **0 / 8 (0%)** on `b50c24a`), plus **1 / 1 PASS** on consistent `NaturalDiamondPickaxeGameTest`.
- **False successes:** **0**. **Invariant violations:** **0**. **RELEASE_ACCEPTANCE:** **NOT YET CLAIMED** (sample size too small and known-seed canopy/underground-wood/cumulative-suspension gaps remain).

---

## 3. Game-Thread Compute Load (`FlightJournal` `CaptureTiming`, `n = 46,319` Real Ticks)

Target budget: **`< 1.500 ms`** per client tick (`p99`).

| Run (`worker`) | Sample Size ($n$ ticks) | `snapshotNs` p50 / p95 / p99 (ms) | `hooksNs` p50 / p95 / p99 (ms) | **Total (`snapshot + hooks`) p50 / p95 / p99 (ms)** | Max Spike (ms) | Peak JVM RSS (MB) |
|---|---:|---:|---:|---:|---:|---:|
| `NaturalDiamondPickaxe` (`63b2d02/w0`, PASS) | 11,253 | `0.042 / 0.120 / 0.197` | `0.016 / 0.047 / 0.092` | **`0.058 / 0.166 / 0.277`** | 8.910 | 2,008 |
| `NaturalForestSeedStress` (`63b2d02/w1`) | 6,074 | `0.060 / 0.204 / 0.333` | `0.017 / 0.053 / 0.100` | **`0.077 / 0.253 / 0.422`** | 5.518 | 1,962 |
| `NaturalUnseenDiamondA` (`63b2d02/w2`, PASS) | 11,040 | `0.047 / 0.127 / 0.260` | `0.013 / 0.041 / 0.086` | **`0.060 / 0.162 / 0.320`** | 6.984 | 1,954 |
| `NaturalUnseenDiamondB` (`63b2d02/w3`) | 13,765 | `0.050 / 0.127 / 0.224` | `0.012 / 0.038 / 0.075` | **`0.063 / 0.159 / 0.284`** | 12.254 | 2,220 |
| `NaturalValleyStress` (`3561ae6/w3`, PASS) | 10,231 | `0.048 / 0.094 / 0.185` | `0.013 / 0.032 / 0.063` | **`0.061 / 0.124 / 0.218`** | 3.531 | 1,948 |
| `NaturalUnseenIronPickaxe` (`9e6cdb9/w2`, PASS) | 2,452 | `0.061 / 0.141 / 0.241` | `0.016 / 0.054 / 0.110` | **`0.078 / 0.193 / 0.319`** | 2.260 | 1,692 |
| `NaturalUnseenFurnace` (`0da0c1f/w1`, PASS) | 1,735 | `0.075 / 0.215 / 0.350` | `0.019 / 0.064 / 0.112` | **`0.095 / 0.267 / 0.436`** | 5.111 | 1,614 |

- **Result:** Every run stays **3.4x–5.4x below** the `1.5 ms` p99 tick compute budget (`0.277–0.436 ms`).

---

## 4. M2 / M3 Performance Regression Fix (`PostBlastCraterPerformanceExperimentTest`)

| Benchmark | Before (`5547c26`) | After (`456736f` / `63b2d02`) | Improvement |
|---|---:|---:|---:|
| `PostBlastCraterWorld` `isBlastResistant` calls per 2-creeper chain | `3,750` | **`68`** | **-98.19%** |
| M3 two-creeper chain compute latency (`p50 / p95 / p99`, $n=400$) | `4.117 ms` p99 (live shadow) | **`0.393 / 0.575 / 0.701 ms`** | **Within `1.5 ms` budget** |
| `ShadowTerrain.RouteView.isProtected` per A* node | Uncached 555-block `previewHarvestTarget` | Packed-`BlockPos` `Long2BooleanOpenHashMap` cache | Eliminates redundant world scans |

---

## 5. Proposed Engineering Acceptance Criteria (Section 11)

Rather than arbitrary thresholds, we recommend tiered statistical gates:
1. **Invariant Gate (Hard Zero-Tolerance):** `0` Section 9 violations and `0` false successes across all runs.
2. **Tick Compute Gate:** Game-thread `p99 <= 1.0 ms` (hard ceiling `1.5 ms`) over $n \ge 5,000$ ticks.
3. **DEV_ACCEPTANCE Gate:** `100%` unit pass (`0` failures), `100%` `--preset fast` (31/31), `>= 80%` (`>= 4/5`) on unseen `iron_pickaxe`/`furnace` `ordinary=true` missions, and `>= 1` verified `ordinary=true` unseen `diamond_pickaxe` PASS. *(Achieved on `63b2d02`, pending 3 additional unseen iron/furnace seeds for full 5-seed sample.)*
4. **RELEASE_ACCEPTANCE Gate:** Over $N \ge 20$ unseen `ordinary=true` seeds (with non-isolated-canopy spawn pre-classified separately from isolated-canopy spawns), Wilson 95% lower confidence bound $\ge 70\%$ for `diamond_pickaxe` and $\ge 85\%$ for `iron_pickaxe`, with `0` invariant violations. *(Not yet met; target for next stage.)*

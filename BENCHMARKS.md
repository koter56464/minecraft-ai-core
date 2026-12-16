# BENCHMARKS.md — Minecraft AI Core (`research/fundamental-core-architecture`)

> **Code Commit:** `651c55a` (built JAR `fabric/build/libs/mcaicore-0.4.0-dev.jar`, SHA-256 `1888CD35C523EDFD61E7B3A75596EBAEA8E70CD38E779A67D6DE86B711280B23`)
> **Hardware:** Intel Core i5-14600KF, 32 GB RAM, NVIDIA RTX 5070 12 GB, Windows 11, JDK 25 (`25.0.5.1+2`)
> **Measurement Methodology:** `ExecutionTiming` around `control.runLocked(() -> connectedTick(client))` with per-phase nanosecond breakdown (`sampleNs`, `guardNs`, `foodNs`, `goalNs`, `scanNs`, `otherNs`), analyzed via `tools/audit/flight.py` and `tools/audit/bench.py` on **single isolated warm clients (`--workers 1 --skip-build --jvm-prop mcaicore.flight=true`)** with zero parallel builds or JVM contention.

---

## 1. Isolated Warm-Client `connectedTick` Profiling (`D07`)

### Before vs. After `D07` Optimization (`NaturalValleyStressGameTest`, seed `7771402`, `--workers 1`)

| Metric | Codex `natural-site-0` (`5fc0793`) | Intermediate `c50e005` (scan cap only) | Final `651c55a` (+ `ClientWorldProtection` cache) | Budget |
|---|---:|---:|---:|:---:|
| `connectedTick` samples (`n`) | 9 959 | 8 819 | **11 167** (active: `11 099`) | — |
| `connectedTick` **p50** (ms) | 0.2152 | 0.2477 | **0.2144** | — |
| `connectedTick` **p95** (ms) | 0.7049 | 0.6100 | **0.5085** | — |
| `connectedTick` **p99** (ms) | 1.5983 | 2.1924 | **1.3868** (all: `1.4019`) | **`<= 1.5 ms` PASS** |
| `connectedTick` max (ms) | 114.555 | 310.2873 | 289.6573 (early cobblestone quarry spike) | — |
| Ticks > 1.5 ms | 114 (1.14%) | 156 (1.77%) | **101 (0.90%)** | `< 1.0%` |

### Phase Breakdown on Final `651c55a` (`7771402`, `n = 11 167` ticks)

| Phase (`ExecutionTiming`) | p50 (ms) | p95 (ms) | p99 (ms) | Max (ms) | Total (ms) | Notes |
|---|---:|---:|---:|---:|---:|---|
| `connectedNs` (total) | **0.2144** | **0.5091** | **1.4019** | 289.6573 | 3721.61 | Full `control.runLocked(connectedTick)` |
| `sampleNs` (Flight observation/logging) | 0.0535 | 0.0994 | 0.1870 | 10.5102 | 679.79 | `BehaviorFlight.sample` |
| `guardNs` (`SurvivalGuard` + threats) | 0.0440 | 0.0825 | 0.1470 | 9.8923 | 564.40 | `world.onConnectedTick` + `guard.tick` |
| `foodNs` (`FoodSurvivalCoordinator`) | 0.0083 | 0.0181 | 0.0306 | 2.7288 | 105.27 | `foodSurvival.tick` |
| `goalNs` (`UniversalGoal` + protection + local search) | 0.0614 | 0.2644 | 1.1223 | 289.3937 | 1838.67 | Dominant phase; spikes remain on `Gather 3x cobblestone` quarry |
| `scanNs` (chunk scan subset of `goalNs`) | 0.0000 | 0.0000 | 0.0000 | 0.7833 | 11.84 | Capped at `0.5 ms` / `4` chunks per tick |
| `otherNs` (engine/provenance/control/HUD) | 0.0394 | 0.0945 | 0.2146 | 9.0005 | 533.48 | `connected - (sample + guard + food + goal)` |

**Root cause confirmed & fixed (`D07`):**
1. `UniversalGoalExecution.CHUNK_SCAN_BUDGET_NS` was `1_500_000L` (1.5 ms = entire tick budget). Reduced to `500_000L` (0.5 ms) and `MAX_CHUNKS_PER_TICK` from 8 to 4 (`c50e005`).
2. `UniversalGoalExecution.selectOrApproachOre` ran full `evaluateBlockCost` (raycast + 36-slot tool scan) across all `oreCandidates`. Pre-sorted by geometric score and capped full raycast evaluation to top 32 (`c50e005`).
3. `ClientWorldProtection.inspectHarvestTarget` executed 3x3 chunk `getBlockEntities`, two `getEntitiesOfClass` scans, 196 `BlockPos` allocations, and `BuiltInRegistries.BLOCK.getKey` lookups dozens of times per tick during excavation/quarry checks. Added per-tick verdict cache, regional entity/BE pre-check, zero-alloc `MutableBlockPos`, and natural non-structure block fast-path without weakening `ProtectionPolicy` (`651c55a`).

---

## 2. Natural Survival Development Matrix (`651c55a`, `ordinary=true`, Normal, 18 000 active ticks)

All 5 runs executed sequentially, **1 isolated worker at a time (`--workers 1 --skip-build --jvm-prop mcaicore.flight=true`)**. New blind seeds were **not** touched (reserved for Codex).

Generated via `tools/audit/flight.py` + `tools/audit/bench.py` schema:

| Run | Seed | Spawn | HOME | Result | Active ticks | Wall (s) | RSS (MB) | CPU (s) | Meters | Reqs | Revisits | Failed legs | conn p50 (ms) | conn p95 (ms) | conn p99 (ms) | conn max (ms) |
|---|---|---|---|:---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `7771402-651c55a` | `7771402` | `-24, 77, -20` | `-24, 72, -22` | **`PASS`** | 11099 | 577.0 | 2108 | 327.2 | 888.75 | 175 | 281 | 39 | 0.2144 | 0.5085 | **1.3868** | 289.6573 |
| `3241517-651c55a` | `3241517` | `230, 65, -22` | `230, 65, -22` | `FOOD_RECOVERY_TIMEOUT:NO_REACHABLE_FOOD` | 15906 | 1023.8 | 2247 | 420.0 | 1791.34 | 166 | 736 | 35 | 0.1936 | 0.4635 | **1.0319** | 282.3294 |
| `2026121401-651c55a` | `2026121401` | `-4, 71, 6` | `-2, 72, 6` | `TIMEOUT_1200S` | — | 1200.3 | 1768 | 402.2 | — | — | — | 0 | 3.0779 | 4.3324 | 5.3031 | 196.4253 |
| `4242424242-651c55a` | `4242424242` | `0, 113, -2` | `0, 113, -2` | `PLAYER_LIFE_CHANGED` | 16223 | 1058.2 | 1825 | 351.2 | 1341.85 | 221 | 448 | 9 | 0.2063 | 0.4902 | **1.1491** | 254.2641 |
| `931625087-651c55a` | `931625087` | `-62, 67, -84` | `-62, 67, -84` | `INSUFFICIENT_RETURN_FOOD` | 2952 | 170.6 | 1698 | 210.2 | 626.04 | 32 | 54 | 2 | 0.2293 | 0.5792 | 3.9113 | 241.0713 |

### Key Observations from the Matrix
- **Budget compliance (`<= 1.5 ms` p99):** Achieved on all three long completed/terminated runs (`7771402`: `1.3868 ms`, `3241517`: `1.0319 ms`, `4242424242`: `1.1491 ms`). Short run `931625087` (`2952t`) had `p99 = 3.9113 ms` due to early cobblestone quarry startup spikes (`max = 241 ms`); `2026121401` hit wall-clock timeout at 1200s with elevated `p50 = 3.0779 ms` / `p99 = 5.3031 ms` (open anomaly in `Gather 1x coal` / forest terrain).
- **D08 verification:** **0 `PLANNING_TIMEOUT`** events across all 5 runs.
- **D01 verification:** **0 `hostile_route_failed`** spam loops across all 5 runs; `3241517` cleanly emitted `FOOD_RECOVERY_TIMEOUT:NO_REACHABLE_FOOD` (reached step 18/20 with `ironPicks=1`, `diamonds=2`, `alive=true`).
- **Open Natural reliability gaps:** Natural win rate on the 5-seed dev matrix is **1/5 PASS** (`7771402`). Remaining blockers are food exhaustion late in deep diamond steps (`3241517`), death at Y=46 (`4242424242`), early `INSUFFICIENT_RETURN_FOOD` on `931625087`, and the `2026121401` 1200s timeout/CPU spike. **`RELEASE_ACCEPTANCE` is NOT claimed.**

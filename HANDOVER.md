# HANDOVER.md — Authoritative Handoff Package for Astra / Codex

> **CRITICAL DIRECTIVE FOR NEXT AGENT (ASTRA / CODEX):**  
> Continue all core reliability and natural Survival work from **this exact branch and worktree**. Do **NOT** revert to `maintenance/core-reliability` (`b50c24a`), `main`, `develop`, or any pre-reconstruction JAR.

---

## 1. Authoritative Branch, Worktree & Provenance

- **Active Experimental Branch:** `research/fundamental-core-architecture`
- **Active Worktree Path:** `C:\Users\user\.gemini\antigravity\scratch\minecraft-ai-core-fundamental`
- **Verified Code HEAD (all tests & JAR built from):** `3561ae6e3b9fb84a8737981d3fd840414683e2f0` *(this documentation commit sits directly on top of `3561ae6`, touching only Markdown documentation files — zero bytecode changes)*
- **Base Control HEAD & Provenance:**
  - Control baseline: `maintenance/core-reliability` @ `b50c24af5888b72cd318c3f740619927384e48d2` (untouched in `C:\Users\user\.codex\worktrees\core-reliability\minecraft-ai-core`)
  - Integrated observer branch: `dev/controller-observer` @ `ee36f13` (merged in `31d7ce8a53cf710d663fe4d692fbe4e78c056383`; verified zero production diff vs `reliability/mcaicore-0.4.0-dev.jar`)
- **Tested Production JAR Path:** `C:\Users\user\.gemini\antigravity\scratch\minecraft-ai-core-fundamental\fabric\build\libs\mcaicore-0.4.0-dev.jar`
- **Tested Production JAR SHA-256:** `99E51DD717FC191C7A1542CC5743C30BBFF2D5AF979FC6661C7DF1BE18F50E77`
- **Working Directory State:** Clean (`git status` clean after committing these 13 docs; `main`, `develop`, `maintenance/core-reliability`, and user Modrinth JARs completely untouched; zero stray Java/Gradle processes).

### Commit Chain on `research/fundamental-core-architecture`
1. `31d7ce8` — `chore(sync): integrate dev/controller-observer (ee36f13) into b50c24a baseline`
2. `456736f` — `feat(stage-b): add execution contracts, loop-erased trail, logistics policy, crater bounds fix, and comparative experiments`
3. `403ffe2` — `feat(stage-c): reconstruct execution core, guard regen/threat priority, workstation portability, local stone quarry, reachability filter, origin-catch pickup, and stage-d contract tests`
4. `2c55086` — `fix(pickup): open 1-high recess when pickup goals degenerate to playerCell`
5. `9e6cdb9` — `fix(stage-f): pocket escape, vein focus switching, transient table retries, snowy ridge HOME transit, and unseen natural missions`
6. `5be158a` — `fix(stage-f): guard pocket escape by pickaxe and trapped/underground check; fix null source log`
7. `0da0c1f` — `fix(stage-f): guard low-health foraging hysteresis, link excavation drops to provenance, unify pocket escape`
8. `63b2d02` — `fix(pickup): filter playerCell in table reclaim and handle degenerate playerCell drop pickup`
9. `e07fed6` — `docs(handover): add complete 13-document architecture research and validation suite`
10. `3561ae6` — `feat(stage-f+): pre-reserve surface sticks before smelting, prefer lower trunk cuts, fix FOREIGN_GOAL_DETECTED arrival race, and equip fallback melee weapons`
11. *(HEAD)* — `docs(handover): update handover, benchmarks, and regression report for 3561ae6`

### Remaining Experimental / Reference Branches (Read-Only Reference)
- `maintenance/core-reliability` (`b50c24a`) — untouched control baseline
- `integration/shadow-playtest` (`5547c26`) — M2/M3 shadow playtest (regression root causes fixed independently in `PostBlastCraterWorld` & `ShadowTerrain`)
- `research/applied-science` (`d70d993`) — M3 research source
- `dev/controller-observer` (`ee36f13`) — already merged into `31d7ce8`
- `main` (`57da5a5`) / `develop` — untouched release/dev branches

---

## 2. Architectural Choice & Rejected Alternatives

- **Chosen Architecture (Option A3 — Hybrid Contract-Driven Modular Reconstruction):** Kept the verified control/provenance/planning kernel (`ControlManager`, `CoreEngine`, `ExecutionEpoch`, `InventoryProvenanceGate`, `ResourceDependencyPlanner`, pinned Baritone movement) and reconstructed the unstable execution, survival, logistics, and diagnostic layers around formal contracts (`ExecutionContract`, `LoopErasedTrail`, `ExpeditionLogisticsPolicy`, `WorkstationManager`, `LocalReachabilityFilter`, hysteretic `SurvivalGuard`, exact-kinematics pickup).
- **Rejected Alternatives:**
  - *Option A1 (Parameter / retry inflation):* Increased wasted dead-end excavation steps 38x (`190` vs `5`) and failed to solve deadlocks or Baritone no-ops.
  - *Option A2 (Full clean-slate BT/GOAP + custom physics pathfinder rewrite):* High risk to Section 9 invariants and 446 existing contract tests when Stage A proved the control/provenance kernel was not the root cause.

---

## 3. New & Reconstructed Component Contracts

See [EXECUTION_CONTRACTS.md](EXECUTION_CONTRACTS.md) and [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md):
- **`ExecutionContract`**: `LyapunovProgressMonitor`, `FailureCausalChain`, `SuspensionRecoveryClock`.
- **`LoopErasedTrail`**: 4 m loop-erasing return-trail compression feeding `FabricWorldPort` & `MiningBudget`.
- **`SurvivalGuard`**: `HOSTILE_THREAT > LOW_HEALTH`, safe-`HOME` eating to `food >= 18`, and `lowHealthForagingPermitted` hysteresis latch breaking the 37-cycle `Guard <-> Food` livelock.
- **`WorkstationManager` + `ExpeditionLogisticsPolicy`**: `botPlacedTables` reclamation before deep ore descent, fixed `WorldKnowledgeStore` lookup beyond 4.5 m, 3-attempt transient `DRIFTED_DURING_SETTLE` tolerance, underground pocket-escape ascent, and local overburden cobblestone quarry near `HOME`.
- **`LocalReachabilityFilter`**: Bounded zero-chunk-load 3D BFS rejecting **only** `PROVEN_SEALED_TARGET_POCKET` (never `PROVEN_TRAPPED_PLAYER_POCKET`).
- **`PickupTerrain.shouldOpenRecessContact` + `originCatchPos`**: Eliminates Baritone `GoalBlock(playerCell)` no-ops across 1-high ore recesses, diamond veins, and reclaimed crafting tables; catches single ledge ore drops within vanilla's 10-tick pickup delay.
- **`tickExcavation` provenance link**: Links target-matching `stone`/ore breaks to `GatherDrops` so `stoneQuarryMode` preserves strict `InventoryProvenanceGate` attribution.
- **M2/M3 performance fixes**: `PostBlastCraterWorld` crater-bounds-first (`-98.19%` `isBlastResistant` calls, `p99 = 0.701 ms`) and `ShadowTerrain` packed-`BlockPos` protection cache.

---

## 4. Confirmed Fixes, Unconfirmed Hypotheses & Known Defects

- **Confirmed Fixes:** RC-01 through RC-13, RC-16, RC-18 (see [ROOT_CAUSE_REGISTRY.md](ROOT_CAUSE_REGISTRY.md)).
- **Partially Fixed / Boundary Conditions:** RC-14 (snowy ridges fixed; isolated >3-block canopies remain a zero-fall-damage policy boundary), RC-15 (`FoodSurvivalCoordinator` improved; cumulative `MAX_SUSPENDED_TICKS = 2400` remains frozen by `GoalProofContractTest`).
- **Unconfirmed / Open Items:**
  - Multi-seed statistical pass rate ($N \ge 20$ unseen seeds) for `RELEASE_ACCEPTANCE` is **not yet measured**; **do not claim `RELEASE_ACCEPTANCE` yet**.
  - `FOREIGN_GOAL_DETECTED` rare arrival race in `NativeBaritoneNavigator` (`stage-f-batch2b/worker-2`) needs targeted audit.
- **Known Open Defects:** Full list in [KNOWN_LIMITATIONS.md](KNOWN_LIMITATIONS.md) (top 3: planner pre-reserving sticks/logs before underground descent, cumulative 2400-tick suspension budget across multi-night missions, and multi-mob night combat/shelter at `HOME`).

---

## 5. Summary of Verified Test & Natural Survival Results

- **Unit Tests (`3561ae6`):** **458 passed, 1 skipped, 0 failures** (`core`: 227/228, `research-modules`: 46/46, `fabric`: 185/185).
- **Stage D Execution Layer (`403ffe2`):** **12 / 12 PASS** (`160.8 s`, including previously broken `DiamondPickaxeFurnaceGameTest`).
- **Stage E `--preset fast` (`3561ae6`):** **31 / 31 PASS** in a single simultaneous 4-worker run (`290.6 s`, `peakRSS = 6,826 MB`), plus **5-worker stress test 5 / 5 PASS** (`63b2d02`).
- **Natural Survival (Unseen `ordinary=true` + Known Problematic Seeds + Consistent Baseline):**
  - `NaturalUnseenFurnaceGameTest` (`1357924680`, `ordinary=true`): **PASS** (`1,678t`, `115.4s`, `tick p99 = 0.436 ms`)
  - `NaturalUnseenIronPickaxeGameTest` (`9182736451`, `ordinary=true`): **PASS** (`2,452t`, `152.8s`, `tick p99 = 0.319 ms`)
  - `NaturalUnseenDiamondAGameTest` (`2468013579`, `ordinary=true`): **PASS** (`10,960t`, `593.7s`, `ironPicks=1, diamondPicks=1, COMPLETED_CONFIRMED`, `CALC_FAILED=9, STALLED=0, tick p99 = 0.320 ms`)
  - **`NaturalValleyStressGameTest` (`7771402`, known problematic seed, `ordinary=true`):** **PASS** (`10,162t`, `560.9s`, `ironPicks=1, diamondPicks=1, COMPLETED_CONFIRMED` at `HOME`, `0` post-smelt wood trips, `0` stalls, `0` pickup rejections, `tick p99 = 0.218 ms`)
  - `NaturalDiamondPickaxeGameTest` (`5567601237584859178`, consistent): **PASS** (`11,169t`, `589.1s`, `COMPLETED_CONFIRMED`, `tick p99 = 0.277 ms`)
  - Baseline comparison: **`0 / 8`** natural diamond pickaxe runs on `b50c24a` -> **2 `ordinary=true` diamond pickaxe PASSES** (`2468013579` unseen + `7771402` known problematic) + **`2 / 2` unseen `ordinary=true` furnace/iron-pickaxe PASSES** + **`1 / 1` consistent diamond pickaxe PASS**, with **0 invariant violations** and **0 false successes**.
- **Game-Thread Compute (`n = 56,550` ticks):** `p50 = 0.058–0.095 ms`, `p95 = 0.124–0.267 ms`, `p99 = 0.218–0.436 ms` (3.4x–6.8x below `1.5 ms` budget).

---

## 6. Evidence & Raw Log Paths

All raw Minecraft client logs, `summary.md`, and `FlightJournal` `.jsonl.gz` archives are preserved under:
`C:\Users\user\.gemini\antigravity\brain\66b23e48-c506-497d-8808-c08e2664ec40\scratch\runs\`
- `stage-d-exec-403ffe2` (12/12 PASS)
- `stage-e-fast-403ffe2`, `stage-e-pickup-fix` (4/4 PASS), `stage-e-fast-2c55086`, `stage-e-w0-recheck-2c55086` (31/31 PASS)
- `stage-f-wave1-2c55086`, `stage-f-diverse-9e6cdb9` (`NaturalUnseenIronPickaxe` PASS), `stage-f-known-a-5be158a`, `stage-f-batch2a-0da0c1f` (`NaturalUnseenFurnace` PASS, `CraftingWorkstation` PASS), `stage-f-batch2b-0da0c1f` (`2026121401` 2/3 diamonds, `2468013579` 3/3 diamonds)
- `stage-e-fast-3561ae6` (**31 / 31 PASS** in single simultaneous run on `3561ae6`)
- `stage-f-final-diamond-63b2d02` (`NaturalDiamondPickaxe` PASS, `NaturalUnseenDiamondA` PASS + `FlightJournal` telemetry)
- `stage-f-woodfix-3561ae6` (`NaturalValleyStress` `7771402` **PASS** + `FlightJournal` telemetry)
- `exp-5workers-63b2d02` (5/5 PASS 5-worker stress test)

---

## 7. Build & Run Instructions

See [REPRODUCTION.md](REPRODUCTION.md) for exact copy-paste PowerShell 5.1 commands.

---

## 8. Recommended Next Actions for Astra / Codex (In Priority Order)

1. **Canopy-descent primitive for isolated >3-block canopies (`2026121401` / `4242424242` / `82719051`):** Safely descend onto verified tree trunks without weakening `CanopyHomeGameTest`.
2. **Integrate `SuspensionRecoveryClock` (with approved update to `GoalProofContractTest`) + M3 `TacticalSurvivalPlanner` night kiting** to clear `8642097531` (`2400`-tick cumulative suspension cap) and multi-mob night ambushes.
3. **Run an unseen $N = 20$ seed `ordinary=true` matrix** before evaluating `RELEASE_ACCEPTANCE`.

---

## 9. Complete 13-Document Index

1. [ARCHITECTURE_AUDIT.md](ARCHITECTURE_AUDIT.md)
2. [ARCHITECTURE_MAP.md](ARCHITECTURE_MAP.md)
3. [ROOT_CAUSE_REGISTRY.md](ROOT_CAUSE_REGISTRY.md)
4. [ARCHITECTURE_PROPOSALS.md](ARCHITECTURE_PROPOSALS.md)
5. [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md)
6. [EXECUTION_CONTRACTS.md](EXECUTION_CONTRACTS.md)
7. [INVARIANTS.md](INVARIANTS.md)
8. [EXPERIMENTS.md](EXPERIMENTS.md)
9. [BENCHMARKS.md](BENCHMARKS.md)
10. [REGRESSION_REPORT.md](REGRESSION_REPORT.md)
11. [KNOWN_LIMITATIONS.md](KNOWN_LIMITATIONS.md)
12. [REPRODUCTION.md](REPRODUCTION.md)
13. [HANDOVER.md](HANDOVER.md)

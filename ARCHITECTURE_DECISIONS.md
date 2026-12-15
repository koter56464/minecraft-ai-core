# ARCHITECTURE_DECISIONS.md — Architectural Decision Records (ADRs)

All decisions below are implemented and tested on `research/fundamental-core-architecture` (`31d7ce8..63b2d02`).

---

## ADR-001: Keep Verified Control/Provenance Kernel, Reconstruct Execution & Survival Contracts (Option A3)
- **Context:** `ControlManager`, `ExecutionEpoch`, `InventoryProvenanceGate`, and `ResourceDependencyPlanner` passed all 446 unit tests and exhibited zero invariant breaches; failures clustered in execution/survival/Baritone contracts.
- **Decision:** Retain the control/provenance kernel and reconstruct execution, survival arbitration, trail compression, workstation portability, and pickup contracts in modular classes (`ExecutionContract`, `LoopErasedTrail`, `ExpeditionLogisticsPolicy`, `WorkstationManager`, `LocalReachabilityFilter`).
- **Consequences:** Zero Section 9 invariant regressions; 457/457 runnable unit tests pass; immediate live Survival gains (`0/8` -> `NaturalUnseenDiamondAGameTest`, `NaturalDiamondPickaxeGameTest`, `NaturalUnseenIronPickaxeGameTest`, `NaturalUnseenFurnaceGameTest` all PASS).

## ADR-002: Strict Safety Priority & Low-Health Foraging Hysteresis in `SurvivalGuard`
- **Context:** `LOW_HEALTH` previously disabled `HOSTILE_THREAT` combat escape at `HP <= 6`, deadlocked at `HOME` with `food=13` (`< 18` vanilla regen floor), and caused 37-cycle `HOME <-> FOOD_EXPLORE` oscillation when `hasFood=false`.
- **Decision:**
  1. Evaluate `HOSTILE_THREAT` strictly ahead of `LOW_HEALTH` and allow `FabricWorldPort.respondToHostiles()` during both `"HOSTILE_THREAT"` and `"LOW_HEALTH"` when hostiles are present.
  2. At verified threat-free `HOME`, eat up to `food >= 18` when carrying food.
  3. When at threat-free `HOME` with `HP <= 6`, `food in (6, 18)`, `hasFood=false`, and proactive foraging enabled, set hysteresis latch `lowHealthForagingPermitted = true` so `FoodSurvivalCoordinator` can step beyond 3 blocks from `HOME` without oscillating back to `RETREAT`. Immediately clear the latch on any hostile threat, lava/fire, low air, acquired food, starvation (`food <= 6`), recovery (`HP > 6`), or disconnect.
- **Verification:** `StageDExecutionLayerContractTest` + `StageC2SurvivalGuardTest` + live multi-minute survival under `ordinary=true`.

## ADR-003: Replace Fixed Excavation Cap (`56`) with Lyapunov Progress Monitoring & Spatial Vein Switching
- **Context:** Deep diamonds require 60–220 staircase legs from surface `Y=64..80` to `Y=-4..2`; `MAX_EXCAVATION_LEGS=56` aborted monotonic progress mid-tunnel, whereas stalling around one blocked vein previously terminated the whole step with `NO_ACCESSIBLE_SOURCE`.
- **Decision:** Use `ExecutionContract.LyapunovProgressMonitor(minDecrease=0.5, maxStalledSteps=6, hardSafetyCeiling=192)` plus pickaxe durability floor. On `STALLED_NO_PROGRESS`, defer the stalled vein, clear `excavationVisited`, reset the monitor, and switch to a spatially distinct (`distSqr > 16`) remaining vein hint.
- **Verification:** `StageBArchitectureExperimentsTest.experimentB2`, `NaturalUnseenDiamondAGameTest` (214 excavation legs, 0 stalls), `NaturalDiamondPickaxeGameTest` (220 excavation legs).

## ADR-004: Separate `PROVEN_SEALED_TARGET_POCKET` from `PROVEN_TRAPPED_PLAYER_POCKET`
- **Context:** Filtering targets on `PROVEN_TRAPPED_PLAYER_POCKET` rejected all 291–322 surface logs and crafting tables whenever the player stood in a self-dug pit or behind a placed furnace (`stage-f-wave1/worker-1,2`).
- **Decision:** Filter candidate targets **only** on `PROVEN_SEALED_TARGET_POCKET`. When the player is trapped or underground and needs surface resources (`!isOre`) or an elevated crafting table, trigger safe monotonic pocket-escape excavation (`startExcavation(..., target)`) gated by `world.hasUsablePickaxe()` and `excavationCellSafe()`.
- **Verification:** `NaturalValleyStressGameTest` (6-step pocket escape from underground iron cave to surface), `CraftingWorkstationGameTest` (PASS), `NaturalUnseenIronPickaxeGameTest` (PASS).

## ADR-005: Prohibit Baritone `GoalBlock(playerCell)` No-Ops in Pickup & Workstation Reclamation
- **Context:** Baritone treats `GoalBlock(playerCell)` as already satisfied on tick 1 without moving to cell center. When the player stopped at a cell edge (`!touching`), `collectGatherDrop` and `tickReclaimBotTable` looped `STOPPED_WITHOUT_VERIFIED_ARRIVAL` and either abandoned the bot's crafting table before diamond mining or aborted on the 3rd diamond (`PICKUP_RETRY_EXHAUSTED`).
- **Decision:**
  1. `PickupTerrain.shouldOpenRecessContact(...)` treats both empty `goals` and degenerate `[playerCell]` under a solid ceiling as triggering bounded monotonic `pickup_open_contact` (up to `MAX_RECESS_EXCAVATIONS = 4`).
  2. When degenerate `[playerCell]` is not under a solid ceiling, redirect to walkable `dropPt` or ore excavation instead of issuing a Baritone no-op.
  3. `tickReclaimBotTable` filters out `playerCell` and prefers `touchesThroughoutCell` / `dropCell`.
  4. `GatherDrops.exhaustedLocalPath()` contract (`GatherDropsTest`) remains strictly preserved (never weakened).
- **Verification:** `PickupTerrainTourTest`, `MixedBoundaryGameTest` (PASS), `NaturalUnseenDiamondAGameTest` (reclaimed table + crafted `diamond_pickaxe` underground -> PASS).

## ADR-006: Link Excavation Target-Block Breaks to `GatherDrops` Provenance
- **Context:** In `stoneQuarryMode`, `tickExcavation` broke `stone` blocks without calling `drops.mining(pos, gameTime)`, causing `TARGET_POSSESSION_WITHOUT_ACQUISITION_PROOF` once 3 cobblestones entered inventory.
- **Decision:** Call `drops.beforeBreak(...)` and `drops.mining(pos, client.level.getGameTime())` inside `tickExcavation` whenever `source != null && matchesGatherBlock(pos, source)`.
- **Consequences:** Full `InventoryProvenanceGate` strictness preserved with zero false provenance failures in quarries.

## ADR-007: Loop-Erased Return Trail (`LoopErasedTrail`) & Expedition Logistics (`WorkstationManager`, `ExpeditionLogisticsPolicy`)
- **Context:** 272 m uncompressed trails broke `MiningBudget`; orphaned crafting tables caused underground `oak_log` failures; distant exposed stone caused cliff-drop failures; transient `DRIFTED_DURING_SETTLE` permanently banned reachable tables.
- **Decision:** Compress `homeTrail` via `LoopErasedTrail(mergeRadius=4, maxWaypoints=64)`; extract `WorkstationManager` with `botPlacedTables` reclamation and 3-attempt transient settle tolerance; open local overburden cobblestone quarry within 24 m of `HOME` when nearest safe exposed stone is $>20$ m.
- **Verification:** `StageBArchitectureExperimentsTest` (`EXP-B1`, `EXP-B4`), `NaturalUnseenFurnaceGameTest`, `NaturalUnseenIronPickaxeGameTest`, `NaturalUnseenDiamondAGameTest`.

## ADR-008: Preserve Frozen `GoalProofContractTest` (`MAX_SUSPENDED_TICKS = 2400`) & `CanopyHomeGameTest` Semantics
- **Context:** Two existing contract tests enforce strict boundaries: (a) `GoalProofContractTest.survivalBusyDoesNotResetSuspensionDeadline` requires `UniversalGoalMission` not to reset `MAX_SUSPENDED_TICKS = 2400` merely because `survivalBusy == true`; (b) `CanopyHomeGameTest` requires an isolated 7-block-high floating leaf block to fail with `NO_NEARBY_SAFE_HOME`.
- **Decision:** Keep both frozen contracts 100% intact. Improve `findInitialHomeBounded` strictly within `drop <= 3` (adding `Blocks.SNOW` transit and diagonal steps for mountain ridges) and mitigate suspension pressure by fixing Guard/Food oscillation rather than weakening deadlines.

## ADR-009: Crater-Bounds-First (`PostBlastCraterWorld`) & Cached Protection (`ShadowTerrain`) for M2/M3 `< 1.5 ms` Budget
- **Context:** M2 p99 = `7.638 ms` and M3 p99 = `4.117 ms` on `5547c26` exceeded the `1.5 ms` budget due to uncached protection lookups and checking `isBlastResistant` outside crater radius.
- **Decision:** Reject outside `maxBlastRadius` before calling `isBlastResistant` in `PostBlastCraterWorld.isCratered`, and cache `isProtectedForTravel` per packed `BlockPos` in `ShadowTerrain.RouteView`.
- **Verification:** `PostBlastCraterPerformanceExperimentTest` (`isBlastResistant` calls `-98.19%`, two-creeper chain `p99 = 0.701 ms`).

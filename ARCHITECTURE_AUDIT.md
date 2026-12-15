# ARCHITECTURE_AUDIT.md — Fundamental Core Architecture Audit

**Branch:** `research/fundamental-core-architecture`  
**Worktree:** `C:\Users\user\.gemini\antigravity\scratch\minecraft-ai-core-fundamental`  
**Control Baseline:** `maintenance/core-reliability` @ `b50c24af5888b72cd318c3f740619927384e48d2` (446 unit tests passed, 1 skipped; 0/8 natural Survival diamond pickaxe runs across 6 seeds)  
**Integrated Observer Base:** `dev/controller-observer` @ `ee36f13` (merged cleanly in `31d7ce8`)

---

## 1. Executive Verdict: Why 446 Passing Unit Tests Yielded 0/8 in Natural Survival

The control baseline (`b50c24a`) had strong local invariants (`ControlManager`, `ExecutionEpoch`, `InventoryProvenanceGate`, `ProtectionPolicy`), yet failed **100% (0/8)** of natural Survival diamond-pickaxe missions. Static code analysis across all three modules (`core`, `research-modules`, `fabric`) combined with forensic log reconstruction (`reliability/07-natural`, `10-natural-head`, `12-pocket-after`, `13-check`) and live experiments on `research/fundamental-core-architecture` confirmed that the instability was **systemic and architectural**, not a collection of unrelated bugs:

1. **Fragmented, competing state machines without a unified execution/recovery contract:** `UniversalGoalMission`, `FoodSurvivalCoordinator`, `SurvivalGuard`, and legacy `C4OakMission` operated separate timers, pause semantics, and authority transitions without hysteresis or shared progress contracts.
2. **Safety-vs-Execution deadlocks and livelocks:** `SurvivalGuard` did not account for Minecraft's natural regeneration floor (`food >= 18`), evaluated `LOW_HEALTH` ahead of `HOSTILE_THREAT` (disabling combat escape at `HP <= 6`), and initially lacked foraging hysteresis—trapping the bot in 37-cycle `HOME <-> FOOD_EXPLORE` oscillation (`epoch 50..126`) until `ENVIRONMENTAL_RECOVERY_TIMEOUT`.
3. **Baritone contract mismatches:** High-level code repeatedly issued Baritone `GoalBlock(playerCell)` no-ops (producing immediate `STOPPED_WITHOUT_VERIFIED_ARRIVAL` on 1-high ore recesses, diamond veins, and reclaimed crafting tables), and queried Baritone on sealed pockets without bounded local reachability filtering.
4. **Fixed step counters substituted for progress observation:** `MAX_EXCAVATION_LEGS = 56` terminated monotonic deep-ore staircase descent mid-shaft at `Y=18`, then entered `exploreGatherFrontier(allowBreak=false)` inside a blind tunnel (`FRONTIER_EXHAUSTED:STALLED`).
5. **Uncompressed return-trail state & logistics blindness:** `homeTrail` grew to 272 blocks at 8.1 m from `HOME` (inflating `MiningBudget` return-food requirements into false `INSUFFICIENT_RETURN_FOOD`), bots abandoned their sole crafting table on the surface before descending to `Y=-4..18` with zero wood, and cobblestone gathering trekked 60–95 blocks to surface cliff overhangs instead of opening a local overburden quarry.
6. **Loss of causal failure diagnostics:** Primary failures (e.g., `PICKUP_FALL_TOO_DEEP`, `MISSING_WORKSTATION_ITEM`) were overwritten by secondary terminal codes (`FRONTIER_EXHAUSTED`, `NO_ACCESSIBLE_SOURCE`, `ENVIRONMENTAL_RECOVERY_TIMEOUT`).

---

## 2. Repository & Provenance Synchronization Audit

Before any code changes, all local/remote branches, worktrees, stashes, and JAR digests were audited:

- **Control baseline (`maintenance/core-reliability` @ `b50c24a`):** Most complete reliability baseline; untouched in `C:\Users\user\.codex\worktrees\core-reliability\minecraft-ai-core`.
- **Control JAR verification:** Fresh build on `31d7ce8` produced SHA-256 `d8d77455eb92c386e16c585e255225166b6e278f98ffa5523d5bd4955a180da3`, byte-for-byte identical to `reliability/mcaicore-0.4.0-dev.jar` (proving `dev/controller-observer` touched only test/dev observer code and zero production classes).
- **Selected cherry-picks vs rejected branches:**
  - Integrated `dev/controller-observer` (`ee36f13`): clean merge (`31d7ce8`), provides observer/controller tooling without mutating production core.
  - Audited `integration/shadow-playtest` (`5547c26`) and `research/applied-science` (`d70d993`): identified the confirmed root causes of M2/M3 `7.638 ms` / `4.117 ms` p99 regressions (`PostBlastCraterWorld.isCratered` evaluating `isBlastResistant` before crater bounds, and `ShadowTerrain.RouteView.isProtected` running uncached 555-block `previewHarvestTarget` on every A* cell). Fixed both without mechanically merging experimental shadow code into production.
  - **Missing historical artifacts (explicitly noted per Section 2):** Some early CSV files (`tests.csv`, `unit.csv`, `risks.csv`, `natural.csv`, `flight.csv`, `prior-findings.csv`) were not present inside the `minecraft-ai-core` git tree itself; their referenced outcomes were cross-checked directly against live raw logs in `reliability/07-natural`, `10-natural-head`, `12-pocket-after`, `13-check`, and `docs/P02_INTEGRATION_READINESS.md`. No unavailable evidence was reconstructed by speculation.

---

## 3. Subsystem-by-Subsystem Audit

### 3.1 Control Architecture (`CoreEngine`, `ControlManager`, `ExecutionEpoch`)
- **Strengths:** Single lock (`ControlManager.runLocked`), strict priority (`HUMAN > GUARD > AGENT`), monotonic `ExecutionEpoch`, hard/soft abort separation, and death/respawn non-resume (`PLAYER_LIFE_CHANGED`) are sound and verified by 200+ core tests.
- **Defects found:** Competing consumers (`UniversalGoalMission` vs `FoodSurvivalCoordinator` vs `SurvivalGuard`) still caused epoch thrashing (up to `controlEpoch=126`) when Guard's `LOW_HEALTH` policy and Food's `RESUME_HUNGRY_NO_FOOD` had overlapping, non-hysteretic trigger regions. Fixed via `SurvivalGuard` foraging hysteresis latch.

### 3.2 Navigation & Baritone Integration (`NativeBaritoneNavigator`, `FabricWorldPort`, `UniversalGoalExecution`)
- **Separated fault classes:**
  - *Baritone behavior (expected, not a Baritone bug):* `GoalBlock(playerCell).isInGoal(playerPos)` returns `true` on tick 1 without moving toward cell center; `allowBreak=false` cannot exit a 2-block pit or tunnel blocked by a placed furnace.
  - *Adapter / high-level control defects (fixed):* Passing `[playerCell]` to `GOAL_PICKUP` and `GOAL_RECLAIM_TABLE` while `!touching`; failing to filter sealed target pockets before Baritone A*; discarding all targets when the *player* (not the target) was in a small pocket (`PROVEN_TRAPPED_PLAYER_POCKET`); banning crafting tables permanently on a single transient `DRIFTED_DURING_SETTLE`.

### 3.3 World & Agent Model (`FabricWorldPort`, `WorldKnowledgeStore`, `GatherDrops`, `IntegratedServerProvenance`)
- **Strengths:** `IntegratedServerProvenance` + `InventoryProvenanceGate` strictly enforce server-backed break-to-pickup attribution so `/give` or player-added items can never satisfy a goal.
- **Defects found:**
  - `WorldKnowledgeStore` table lookup required `liveHit(known, 0.25) != null` (4.5 m reach), rendering remembered crafting tables invisible beyond 4.5 m.
  - `tickExcavation` broke target-matching `stone` blocks in `stoneQuarryMode` without calling `drops.mining(pos, gameTime)`, causing `TARGET_POSSESSION_WITHOUT_ACQUISITION_PROOF` after legitimately mining cobblestone.
  - `homeTrail` recorded unreduced loops, inflating perceived return distance up to 272 m at 8.1 m from `HOME`.

### 3.4 Elementary Action Execution (`UniversalGoalExecution`, `WorkstationManager`, `PickupDescentPolicy`, `PickupTerrain`)
- **Defects found:**
  - Ledge ore drops (`DiamondPickaxeFurnaceGameTest`) were cancelled mid-air by `falling` while the player stood 1 block away; exact vanilla kinematics (`Block.popResource` 10-tick delay) enabled safe `originCatchPos` mid-air catch.
  - 1-high recess drops (`MixedBoundaryGameTest`, deep diamond veins) failed 1 block short when `goals` degenerated to `[playerCell]` or hit the `excavations < 1` cap.
  - `tickReclaimBotTable` passed unfiltered `PickupTerrain.goals(client, drop)` (containing `playerCell`) to Baritone, causing the bot to break its crafting table and abandon it before descending for diamonds.

### 3.5 Survival (`SurvivalGuard`, `FoodSurvivalCoordinator`, `MiningBudget`, `HOME`)
- **Defects found:**
  - `LOW_HEALTH` checked before `HOSTILE_THREAT` and `FabricWorldPort.respondToHostiles()` gated strictly on `"HOSTILE_THREAT"` -> combat escape shut down at `HP <= 6`.
  - `LOW_HEALTH` at `HOME` ignored vanilla's `food >= 18` regeneration threshold and failed to yield cleanly with hysteresis when carrying 0 food.
  - `FoodSurvivalCoordinator` had inverted `partialReserveFloor` when `!standalone`, `|dy| <= 6` crop scan limit, and immediate underground failure (`|surface - player.Y| <= 18`).
  - `findInitialHomeBounded` rejected snowy mountain ridges (`Blocks.SNOW` layers) and narrow diagonal canopies (`4242424242` `start=(7, 120, 7)`).

### 3.6 Planning (`ResourceDependencyPlanner`, `UniversalGoalMission`, `ActionCostModel`)
- **Assessment:** `ResourceDependencyPlanner` and `ActionCostModel` are structurally clean and deterministic; most observed planning failures (`REPLAN:MISSING_WORKSTATION_ITEM`, `FRONTIER_EXHAUSTED`, `NO_ACCESSIBLE_SOURCE`) were cascading symptoms of execution-layer and workstation-portability defects rather than planner graph bugs.
- **Remaining planner-level limitation:** The linear dependency plan still schedules `Gather 1x oak_log` *after* smelting 3 iron ingots underground if sticks were not pre-reserved, forcing an unnecessary cave-to-surface round trip before crafting `iron_pickaxe`. Documented in `KNOWN_LIMITATIONS.md` as a high-leverage next-stage planner improvement.

---

## 4. Verification of Section 4 Research Hypotheses

| # | Hypothesis | Verdict | Evidence |
|---|---|---|---|
| H1 | Lack of a unified execution model | **CONFIRMED** | Separate progress, timeout, and recovery loops across `UniversalGoalMission`, `FoodSurvivalCoordinator`, `SurvivalGuard`, `UniversalGoalExecution`. |
| H2 | Competing finite state machines | **CONFIRMED** | 37-cycle `SurvivalGuard(LOW_HEALTH) <-> FoodSurvivalCoordinator(FOOD_EXPLORE)` livelock (`stage-f-known-a-5be158a/worker-3`). |
| H3 | Duplicated responsibility | **CONFIRMED** | Pickup retries split across `GatherDrops`, `PickupDescentPolicy`, `UniversalGoalExecution`; workstation checks split across `UniversalGoalExecution` & `WorldKnowledgeStore`. |
| H4 | Absence of global progress guarantees | **CONFIRMED** | `MAX_EXCAVATION_LEGS=56` aborted monotonic progress at `Y=18`, while circular excavation in `(34..36, 55..56, 19..21)` burned legs without Lyapunov checks. |
| H5 | Ambiguous component contracts | **CONFIRMED** | `LocalReachabilityFilter` conflated `PROVEN_TRAPPED_PLAYER_POCKET` with target unreachability; `tickExcavation` omitted `drops.mining()` provenance link. |
| H6 | Conflating intent, command, execution, result | **PARTIALLY CONFIRMED** | `GoalBlock(playerCell)` treated as a movement command when Baritone considers it already satisfied; `DRIFTED_DURING_SETTLE` treated as permanent unreachability. |
| H7 | Conflating physical unreachability with missing info | **CONFIRMED** | `NO_ACCESSIBLE_SOURCE` emitted while 3,220 ore hints or 322 surface logs existed because the player was in a local pocket or one vein stalled. |
| H8 | Inconsistent post-interruption recovery | **CONFIRMED** | Guard retreat + Food foraging shared a single unsegmented `MAX_SUSPENDED_TICKS = 2400` deadline (`07-natural/worker-3`, `stage-f-final-diamond/worker-3`). |
| H9 | Loss of causal failure history | **CONFIRMED** | Secondary `FRONTIER_EXHAUSTED` / `NO_ACCESSIBLE_SOURCE` overwrote primary `PICKUP_FALL_TOO_DEEP` / `MISSING_WORKSTATION_ITEM`; fixed with `FailureCausalChain`. |
| H10 | Cyclic dependencies between safety & execution | **CONFIRMED** | `LOW_HEALTH` retreat revoked `FoodSurvivalCoordinator` 5 ticks after leaving `HOME` to fetch the only food capable of restoring health. |
| H11 | Timers replacing progress observation | **CONFIRMED** | Fixed `MAX_EXCAVATION_LEGS=56` and flat `2400`-tick suspension timeout. |
| H12 | Excessive ad-hoc special cases | **CONFIRMED** | `UniversalGoalExecution.java` (~3,300 LOC) accumulated ad-hoc overrides; partially decomposed by extracting `WorkstationManager`, `LocalReachabilityFilter`, `ExecutionContract`, `LoopErasedTrail`, `ExpeditionLogisticsPolicy`. |
| H13 | Faulty assumptions about Baritone | **CONFIRMED** | Assumed `GoalBlock(playerCell)` moves to cell center; assumed `allowBreak=false` exits self-dug shafts/furnace dead-ends. |
| H14 | Local optimizations conflicting with global goal | **CONFIRMED** | Greedy nearest cobblestone led 60–95 blocks to cliff overhangs; greedy workstation abandon left table at surface before deep ore mining. |
| H15 | Misallocated planning vs execution duties | **CONFIRMED** | Execution layer tried to compensate for missing portable workstation / pre-reserved sticks by replanning underground `oak_log` gathering. |

# EXECUTION_CONTRACTS.md — Component & Action Lifecycle Contracts

This document defines the formal preconditions, invariants, progress criteria, cancellation semantics, failure classes, and recovery ownership implemented on `research/fundamental-core-architecture`.

---

## 1. Cross-Subsystem Contracts

### 1.1 Control & Authority Contract (`ControlManager` + `CoreEngine` + `ExecutionEpoch`)
- **Precondition for any actuator step:** Runs inside `control.runLocked(...)`, holds a live `CoreEngine.Token` whose `controlEpoch` equals `control.epoch()`, and `owner == AGENT` (or `GUARD` for Guard steps).
- **Hard Abort Contract (`F8`, manual input, death/respawn, disconnect):** Immediately increments `controlEpoch`, revokes active token, calls `stopAllMovement()`, cancels Baritone, releases held keys (`attack`/`use`), and **never** auto-resumes.
- **Soft Abort / Preemption Contract (`GUARD_REVOKE`, `SURVIVAL_FOOD_PREEMPT`):** Increments `controlEpoch`, pauses active mission into `SUSPENDED` preserving acquired `InventoryProvenanceGate` receipts and `FailureCausalChain`, cancels active Baritone leg cleanly, and resumes only after `SAFETY_RESTORED` + settle window + new token acquisition.

### 1.2 Progress & Bounded Execution Contract (`ExecutionContract`)
- **`LyapunovProgressMonitor`:** Every excavation step evaluates potential $V = \text{digDistance}(\text{player}, \text{focus})$ and remaining pickaxe cuts:
  - `ADVANCING`: $V \le V_{\min} - 0.5$ resets `stalledSteps = 0`.
  - `STALLED_NO_PROGRESS`: `stalledSteps >= 6` without $\Delta V \ge 0.5$ -> defer current focus, clear `excavationVisited`, switch to spatially distinct hint (`distSqr > 16`), or terminate if none remain.
  - `RESOURCE_FLOOR_REACHED`: usable pickaxe cuts $\le \text{reservedTierCuts} + 2$ -> stop excavating before destroying the required tier pickaxe.
  - `HARD_SAFETY_CEILING`: `excavationLegs >= 192` -> bounded termination.
- **`FailureCausalChain`:** First execution-layer failure is recorded once as `primaryCause(code, context)`; later terminal reasons are emitted as `terminalReason [PRIMARY=code(context)]` so primary diagnostics are never masked.

### 1.3 Baritone Navigation Contract (`NativeBaritoneNavigator` + `LocalReachabilityFilter`)
- **Single Leg Ownership:** Only one scoped Baritone leg is active at a time, bound to `(taskId, controlEpoch)` with travel bounds (`ExecutionBounds.RADIUS = 96`) and Baritone slot whitelist intact.
- **No Degenerate `GoalBlock(playerCell)`:** Callers (`collectGatherDrop`, `tickReclaimBotTable`) must never issue a lone `playerCell` goal when `!touching`.
- **Sealed-Pocket Separation:** `LocalReachabilityFilter` may pre-filter targets **only** on `PROVEN_SEALED_TARGET_POCKET`. `PROVEN_TRAPPED_PLAYER_POCKET` must never reject targets; instead it signals safe pocket-escape ascent.

### 1.4 Provenance Contract (`IntegratedServerProvenance` + `InventoryProvenanceGate` + `GatherDrops`)
- Every mined block matching the active gather `source`—whether broken by `tickGather` **or** `tickExcavation`—must arm `IntegratedServerProvenance` and register `drops.mining(pos, gameTime)`.
- Credits accrue **only** via server-linked pickup or verified craft/smelt recipes; external `/give` or player-added stacks are excluded (`TARGET_POSSESSION_WITHOUT_ACQUISITION_PROOF`).

---

## 2. Elementary Action Lifecycles (Section 3.4)

| Action | Preconditions | Expected Effect | Success Confirmation | Real Progress Signal | Cancellation Conditions | Failure Classes | Recovery Owner |
|---|---|---|---|---|---|---|---|
| **Initialize `HOME`** | Grounded/loaded chunk, unprotected | Verified dry sturdy `HOME` recorded | `world.recordedHome() != null` & `isHomeCandidate(home)` | BFS reaches candidate; leg moves toward candidate | F8, manual, disconnect, 320t timeout | `NO_NEARBY_SAFE_HOME`, `NO_REACHABLE_SAFE_HOME` | `UniversalGoalExecution` (5 candidate retries) |
| **Travel / Approach** | Valid token, within `ExecutionBounds`, unprotected | Player reaches approach stance | `legGoals.contains(cell)` + predicate satisfied + settled | Baritone path active & advancing | Guard, F8, foreign goal, timeout | `CALC_FAILED`, `PLANNING_TIMEOUT`, `STALLED`, `DRIFTED_DURING_SETTLE` | Caller (`WorkstationManager` 3 transient retries; `UniversalGoalExecution` defer/excavate/escape) |
| **Mine Block** | In reach (`miningHit != null`), `miningAllowed`, valid tool selected, unprotected | Target block broken, drop spawned | Block replaced by air + `IntegratedServerProvenance` break linked | Break stage advances within `STUCK_TIMEOUT` | Guard, F8, reach lost, tool floor | `MINING_RESTRICTED`, `PICKUP_OUTSIDE_HOME_RADIUS`, tool depleted | `UniversalGoalExecution` (re-approach or replan) |
| **Excavate / Pocket Escape** | Grounded, `excavationCellSafe(pos)` (no lava/water/falling/protected/workstation), pickaxe available | Safe 2-high step cleared & entered | Player enters `excavationLanding` | `LyapunovProgressMonitor` $\Delta V \ge 0.5$ or strict monotonic `digDistance(landing, target) < digDistance(player, target)` | Hazard revealed, Guard, F8, resource floor | `EXCAVATION_STALLED`, `RESOURCE_FLOOR_REACHED`, `HARD_SAFETY_CEILING` | `UniversalGoalExecution` (vein switch / backtrack / fail) |
| **Collect Drop** | Linked `GatherDrops.Pending`, `!abandonedUnsafe`, safe descent plan verified (`PickupDescentPolicy`) | Drop picked up & attributed | Server `integrated_pickup` -> `InventoryProvenanceGate` delta | Distance to drop closes, `originCatchPos` step, or monotonic `pickup_open_contact` (`<4`) | Hostile threat, fall $>3$ without staircase, outside bounds | `PICKUP_FALL_TOO_DEEP_*`, `PICKUP_NO_CANDIDATE_CELL`, `PICKUP_REPLACEMENT_LIMIT`, `PICKUP_RETRY_EXHAUSTED` | `UniversalGoalExecution` (`drops.abandon` up to `MAX_REPLACEMENTS=2`, recess excavation, scaffold exit) |
| **Workstation Craft (3x3)** | Reachable verified/placed crafting table + ingredients | Crafted item in inventory | Observed inventory delta $\ge$ expected | Approach leg / placement / GUI craft tick | Table gone, Guard, F8, missing item | `MISSING_WORKSTATION_ITEM`, `CRAFT_*` | `WorkstationManager` (3 transient retries, pocket-escape ascent, fallback placement) -> `UniversalGoalMission` replan |
| **Table Reclaim** | Bot-owned table in `botPlacedTables`, before deep ore step, `!canCraftPortableTable()` | Crafting table broken & collected | `inventoryCount(crafting_table) >= 1` | Table broken -> `GOAL_RECLAIM_TABLE` (filtered non-`playerCell`) | Hostile threat, 160t cap, Guard, F8 | Non-fatal (falls back to normal mining) | `UniversalGoalExecution` |
| **Smelt** | Reachable furnace, ore + fuel budget (`SmeltingPlan`) | Smelted ingots collected | `autonomy_smelting_complete` observed count | Furnace cook ticks advance | Guard, F8, furnace removed | `FURNACE_PLACEMENT_UNCONFIRMED`, fuel exhausted | `WorkstationManager` + `ClientSmeltingExecutor` |
| **Food Acquire / Eat** | `SurvivalGuard` `EAT_FOOD` or `FoodSurvivalCoordinator` active | Food $\ge$ target / clean reserve restored | Hunger delta / clean food score $\ge$ floor | Hunting/crop approach & pickup | Hostile threat (for foraging), F8, disconnect | `NO_REACHABLE_FOOD`, `NO_REACHABLE_FOOD_FRONTIER` | `FoodSurvivalCoordinator` (exponential cooldown + resume) |
| **Guard Retreat / Combat** | `SurvivalGuard` threat active, `owner != HUMAN` | Safe anchor reached / hostile neutralized / blast escaped | `threatPresent == false` for `RECOVERY_TICKS` | Distance to hostile/blast increases or anchor reached | `HUMAN` takeover (immediate!), death | `NO_SAFE_ROUTE` (`HALT_AND_ALERT`) | `SurvivalGuard` + `FabricWorldPort` |
| **Return `HOME`** | Goal count confirmed by `InventoryProvenanceGate` | Player grounded at exact `HOME` | `player.blockPosition().equals(home)` + `onGround` + Baritone idle + `homeArrival` settled | Direct route or compressed `LoopErasedTrail` waypoints | Guard, F8, 2400t timeout | `HOME_UNAVAILABLE`, `RETURN_HOME_TIMEOUT` | `UniversalGoalExecution` (direct + loop-erased waypoint fallback) |

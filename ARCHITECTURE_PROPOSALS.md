# ARCHITECTURE_PROPOSALS.md — Comparative Analysis of Architectural Alternatives (Stage B)

Per Sections 6 & 7, we evaluated four concrete architectural alternatives against the `b50c24a` control baseline across five critical axes: (1) trail & return-budget compression, (2) excavation progress & termination, (3) preemption & failure causality, (4) expedition logistics & workstation portability, and (5) reachability & tactical escape performance.

---

## 1. Candidate Architectures Considered

### Option A0 — Control Baseline (`maintenance/core-reliability` @ `b50c24a`)
- Uncompressed `homeTrail` deque; fixed `MAX_EXCAVATION_LEGS = 56`; flat `MAX_SUSPENDED_TICKS = 2400`; `LOW_HEALTH` checked before `HOSTILE_THREAT` and `EAT_FOOD`; no crafting-table reclamation; surface-only cobblestone search; no local sealed-pocket pre-screen.
- **Result:** 446 unit tests pass, **0/8 natural Survival diamond pickaxe**.

### Option A1 — Parameter Tuning & Retry Inflation (Rejected)
- Raise `MAX_EXCAVATION_LEGS` to 200, raise pickup retries and replacement limits, widen scan radii.
- **Benchmark (`EXP-B2`):** On an impassable bedrock obstacle, wasted excavation steps rose to **190** (vs **5** under Lyapunov monitoring). Does not fix `LOW_HEALTH` deadlocks, `GoalBlock(playerCell)` no-ops, or `homeTrail` inflation.
- **Verdict:** **REJECTED** (violates Section 13 and worsens failure-case waste by 38x).

### Option A2 — Full Clean-Slate Behavior Tree / GOAP / HTN Replacement of Core + Baritone (Rejected for Current Scope)
- Replace `CoreEngine`, `ControlManager`, `ResourceDependencyPlanner`, `SurvivalGuard`, and Baritone navigation with a brand-new BT/GOAP engine and custom 3D physics pathfinder.
- **Analysis:**
  - *Pros:* Clean formal syntax for preemption and sub-goal composition.
  - *Cons:* `ControlManager`, `ExecutionEpoch`, `InventoryProvenanceGate`, and `ResourceDependencyPlanner` are **not** the primary failure sources (verified in Stage A); rewriting proven safety/provenance primitives risks regressing Section 9 invariants and 446 passing contract tests, while replacing Baritone's full 3D Minecraft physics movement engine in one pass carries extreme risk and low ROI compared to fixing the Baritone adapter contracts.
- **Verdict:** **REJECTED** as unnecessary complexity where simpler formal contracts + targeted decomposition outperform it (Section 7 principle: *"If a simple method outperforms a complex one, prefer the simple one"*).

### Option A3 — Hybrid Contract-Driven Modular Core Reconstruction (**SELECTED**)
Keep the verified safety/control/provenance kernel (`ControlManager`, `CoreEngine`, `ExecutionEpoch`, `InventoryProvenanceGate`, `ResourceDependencyPlanner`, Baritone movement) and reconstruct the faulty execution, survival, logistics, and diagnostic layers around explicit formal contracts:

1. **Loop-Erased Trail (`LoopErasedTrail`):** Discrete-geometry loop-erased random walk compression on `homeTrail` (4 m proximity merge).
   - *Cost:* $O(k)$ per waypoint ($k \le 64$, $< 2\,\mu\text{s}$).
   - *Counterexample / Limit:* Does not guarantee shortest-path through walls if an intermediate shortcut is blocked by a newly placed wall; mitigated by falling back to direct Baritone return when a waypoint fails.
2. **Lyapunov Progress Monitor (`ExecutionContract.LyapunovProgressMonitor`):** Replaces fixed leg cap (`56`) with monotonic potential decrease ($\Delta V \ge 0.5$ blocks within 6 legs) + tool durability floor + hard safety ceiling (`192`), paired with spatially distinct vein switching on stall.
   - *Cost:* $O(1)$ per excavation step.
   - *Counterexample / Limit:* A staircase detouring sideways around a 7-block lava lake may temporarily trigger `STALLED_NO_PROGRESS` and switch to another vein—which is actually desirable in Survival.
3. **Hysteretic Survival Control (`SurvivalGuard`):** Strict priority `LAVA/FIRE > SEEK_AIR > HOSTILE_THREAT > LOW_HEALTH (safe-HOME regen to food>=18 + lowHealthForagingPermitted latch) > STARVING > EAT_FOOD > PROTECT_TOOL > RETURN_HOME`.
   - *Theory:* Classic control-theory hysteresis prevents limit-cycle oscillation between two conflicting regulators (`Guard` vs `Food`).
   - *Limit:* While latched outside `HOME` with `HP <= 6` and 0 food, the bot relies on `imminentHostileThreat` detection to retreat on mob appearance; a sudden skeleton arrow from beyond detection range remains a risk.
4. **Explicit Failure Causal Chain (`ExecutionContract.FailureCausalChain`):** Captures first primary cause + context without overwriting it when secondary terminal reasons fire.
5. **Bounded Bidirectional Reachability Pre-Screen (`LocalReachabilityFilter`):** Uses `FORWARD_MAX_NODES=160` and `REVERSE_MAX_NODES=96` to reject **only** `PROVEN_SEALED_TARGET_POCKET`, while treating `PROVEN_TRAPPED_PLAYER_POCKET` as a trigger for safe monotonic pocket escape (`startExcavation` toward `HOME`/table).
   - *Cost:* $< 0.15\,\text{ms}$ per candidate, zero chunk loads.
   - *Counterexample / Limit:* Walk-only BFS does not model 1-block-breaking shortcuts; hence it must never reject targets on `PROVEN_TRAPPED_PLAYER_POCKET`.
6. **Expedition Logistics & Workstation Portability (`WorkstationManager`, `ExpeditionLogisticsPolicy`):** Reclaim bot-placed crafting table before deep ore descent; open local overburden cobblestone quarry within 24 m of `HOME` when nearest safe exposed stone is $>20$ m; retry transient `DRIFTED_DURING_SETTLE` up to 3 times.
7. **Exact-Kinematics Pickup & Degenerate-Goal Contract (`PickupTerrain.shouldOpenRecessContact`, `originCatchPos`):** Prevent Baritone `GoalBlock(playerCell)` no-ops across both `collectGatherDrop` and `tickReclaimBotTable`; catch single ledge ore drops within vanilla's 10-tick `Block.popResource` pickup delay.
8. **Crater-Bounds-First & Cached Protection (`PostBlastCraterWorld`, `ShadowTerrain`):** Eliminate redundant world/protection queries in M2/M3.

---

## 2. Quantitative Stage B Comparison Summary (`StageBArchitectureExperimentsTest` & `PostBlastCraterPerformanceExperimentTest`)

| Experiment | Metric | A0 Baseline | A1 Cap-200 | **A3 Selected** |
|---|---|---:|---:|---:|
| **EXP-B1** (8.1 m near-HOME looped excursion) | Recorded trail length / waypoints | `310 m` / `15 wp` | `310 m` / `15 wp` | **`17 m` / `1 wp`** (`0 m` inside 6 m) |
| **EXP-B2a** (82-leg deep diamond staircase) | Completion | `FAIL` (aborts leg 56) | `PASS` | **`PASS`** (82 legs) |
| **EXP-B2b** (Impassable bedrock dead-end) | Wasted excavation steps | `56` | `190` | **`5`** |
| **EXP-B3** (550t retreat + 1950t active forage) | False timeout / Primary cause kept | `true` / lost | `true` / lost | **`false` / preserved** |
| **EXP-B4** (Expedition logistics) | Portable table / local quarry | Abandoned / 90 m cliff | Abandoned / 90 m cliff | **Reclaimed / local quarry** |
| **EXP-B5** (M3 two-creeper chain) | `isBlastResistant` calls / M3 p99 | `3,750` / `4.117 ms` (live) | N/A | **`68` (-98.19%) / `0.701 ms`** |

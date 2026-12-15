# ARCHITECTURE_MAP.md — Reconstructed Core Architecture & Dependency Map

**Branch:** `research/fundamental-core-architecture`  
**Verified Code HEAD:** `63b2d02be6fdcaf238985de9542a9f73c799a035`

---

## 1. Layered System Topology

```mermaid
flowchart TD
    UI["Local User / HUD / Keybinds (F8, F9, F10, GUI)"] --> CM["ControlManager + CoreEngine + ExecutionEpoch"]
    CM --> SG["SurvivalGuard (Priority: HUMAN > GUARD > AGENT)"]
    CM --> FS["FoodSurvivalCoordinator + FoodSurvivalExecutor"]
    CM --> UGM["UniversalGoalMission (Planner + Causal Diagnostics)"]

    UGM --> RDP["ResourceDependencyPlanner + RecipeCatalog + MiningBudget"]
    UGM --> EC["ExecutionContract (FailureCausalChain, LyapunovProgressMonitor, SuspensionRecoveryClock)"]
    UGM --> UGE["UniversalGoalExecution (Fabric Client Executor)"]

    UGE --> WM["WorkstationManager (Discovery, Placement, Pre-Descent Reclaim)"]
    UGE --> LRF["LocalReachabilityFilter (Bounded 3D Sealed-Pocket Filter)"]
    UGE --> ELP["ExpeditionLogisticsPolicy (Quarry & Reclaim Decisions)"]
    UGE --> LET["LoopErasedTrail (Compressed Return Path & Trail Budget)"]
    UGE --> PDP["PickupDescentPolicy + PickupTerrain + GatherDrops"]
    UGE --> NBN["NativeBaritoneNavigator (Single Scoped Baritone Leg Owner)"]

    SG --> FWP["FabricWorldPort (Sensors, Retreat, Combat, Auto-Eat, HOME)"]
    FS --> NBN
    NBN --> BAR["Baritone API (Pinned Scoped Settings + Slot Whitelist)"]
    UGE --> CWP["ClientWorldProtection (Villages & Structures)"]
    UGE --> ISP["IntegratedServerProvenance + InventoryProvenanceGate"]
    FWP --> WKS["WorldKnowledgeStore"]
    FWP --> FJ["FlightJournal v2 (Async Telemetry)"]
```

---

## 2. Module & Component Inventory

### 2.1 Domain Core (`src/main/java/dev/mcaicore/`)
| Component | Responsibility | Single Source of Truth For |
|---|---|---|
| `ControlManager` + `CoreEngine` | Atomic lock (`runLocked`), priority arbitration (`HUMAN > GUARD > AGENT`), `ExecutionEpoch`, lease lifecycle | Active control owner, human hold (`EMERGENCY_STOP`), active task token & epoch |
| `SurvivalGuard` | Deterministic safety policy (`LAVA/FIRE > SEEK_AIR > HOSTILE_THREAT > LOW_HEALTH (with safe-HOME regen & foraging hysteresis) > STARVING > EAT_FOOD > PROTECT_TOOL > RETURN_HOME`) | Safety threat classification & Guard action plan |
| `InventoryProvenanceGate` + `DropProvenanceLedger` | Strict attribution of mined/crafted/smelted deltas; rejects `/give` or player-added stock | Proven target acquisition credit |
| `autonomy/ExecutionContract` *(new)* | `FailureCausalChain`, `LyapunovProgressMonitor`, `SuspensionRecoveryClock` | Primary vs secondary failure causality, monotonic excavation progress verdict |
| `autonomy/LoopErasedTrail` *(new)* | Loop-erasing stack compression of breadcrumbs within 4 m proximity | Compressed safe return waypoints & realistic trail length |
| `autonomy/ExpeditionLogisticsPolicy` *(new)* | Pure policy predicates for crafting-table reclamation before deep ore descent and local cobblestone quarry opening near `HOME` | Expedition workstation & quarry policy decisions |
| `autonomy/UniversalGoalMission` | High-level mission state machine (`INIT_HOME -> PLANNING -> EXECUTING <-> SUSPENDED -> RETURNING_HOME -> TERMINAL`), replanning, causal failure chain | Mission phase, current plan step, primary & secondary failure reasons |
| `autonomy/ResourceDependencyPlanner` | Dependency DAG expansion from target item + live inventory to ordered `PlanStep`s | Recipe/resource step plan |
| `autonomy/FoodSurvivalCoordinator` | Proactive/reactive food acquisition coordinator, `FoodChainPolicy`, cooldowns | Food survival phase & clean reserve target |
| `autonomy/ActionCostModel` | Expected-cost target scoring, cluster cohesion, exponential failure cooldowns | Candidate target ranking & cooldown state |
| `autonomy/MiningBudget` | Tool durability & food margin estimation using compressed trail distance | Mining readiness & reserve floor |

### 2.2 Research Modules (`research-modules/src/main/java/dev/mcaicore/research/`)
| Component | Responsibility | Status |
|---|---|---|
| `reachability/BaritoneCompatibleReachabilityCertifier` (M2) | Formal Baritone-compatible 3D reachability certification | Verified (46/46 research-module tests pass) |
| `survival/TacticalSurvivalPlanner` & `PostBlastCraterWorld` (M3) | Multi-creeper blast escape planning with crater-bounds-first optimization (`isBlastResistant` calls reduced 98.19%; two-creeper chain `p99 = 0.701 ms`) | Verified; crater-bounds-first optimization committed in `456736f` |

### 2.3 Fabric Integration (`fabric/src/client/java/dev/mcaicore/fabric/` & `fabric/src/main/java/...`)
| Component | Responsibility | Single Source of Truth For |
|---|---|---|
| `MinecraftAiCoreClient` | Client tick orchestration under `control.runLocked()`, input readiness, spatial reset, life-change revocation | Session lifecycle, client tick clock, subsystem wiring |
| `FabricWorldPort` | Live Minecraft sensor adapter, `HOME` anchor validation, Guard retreat/combat/eat actuation, `LoopErasedTrail` | Recorded `HOME`, live safety snapshot, Baritone pause bridge |
| `UniversalGoalExecution` | Step execution for gather, excavate, pocket escape, pickup (with Origin-Catch & recess opening), craft, smelt, return `HOME` | Active step execution state |
| `WorkstationManager` *(new)* | Crafting table & furnace discovery (fixing 4.5 m `WorldKnowledgeStore` reach), placement, bot-owned table tracking (`botPlacedTables`), transient settle retries, pocket-escape ascent | Bot-placed workstations & active crafting/furnace station |
| `LocalReachabilityFilter` *(new)* | Zero-chunk-loading bounded bidirectional 3D BFS (`FORWARD_MAX_NODES=160`, `REVERSE_MAX_NODES=96`) separating `PROVEN_SEALED_TARGET_POCKET` from `PROVEN_TRAPPED_PLAYER_POCKET` | Fast local target-pocket pre-screening |
| `PickupTerrain` & `PickupDescentPolicy` | Vanilla pickup AABB geometry, TSP drop sweep ordering, 1-high recess contact contract (`shouldOpenRecessContact`), pre-verified 2–3 block descent/scaffold exit | Safe drop approach & return proof |
| `GatherDrops` | Step-local pending drop tracking, merge reconciliation, unsafe pocket quarantine (`MAX_REPLACEMENTS=2`) | Step-local drop linkage & replacement budget |
| `NativeBaritoneNavigator` | Single owner of scoped Baritone `CustomGoalProcess` legs, arrival settlement, travel-bound enforcement | Active Baritone leg & navigation failure reason |
| `ClientWorldProtection` | Village, player-build, and structure protection policy | Protected block/travel predicates |
| `server/IntegratedServerProvenance` | Server-side block break -> item spawn -> inventory pickup cryptographic/UUID ledger | Server-verified acquisition proof |
| `ShadowTerrain` *(dev)* | Cached protection lookup (`protectedTravelCache`) for M2/M3 shadow benchmarking | Dev shadow evaluation only |

---

## 3. State Machines & Authority Transitions

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> AGENT_RUNNING : Goal / Food task starts (epoch++)
    AGENT_RUNNING --> GUARD_ACTIVE : Guard acquires threat (epoch++, soft/hard cancel)
    GUARD_ACTIVE --> IDLE : SAFETY_RESTORED (RECOVERY_TICKS clear)
    IDLE --> AGENT_RUNNING : Mission/Food resumes on new epoch
    AGENT_RUNNING --> HUMAN_HOLD : F8 or manual input (epoch++, immediate hard stop)
    GUARD_ACTIVE --> HUMAN_HOLD : F8 or manual input (epoch++, Guard yields immediately)
    HUMAN_HOLD --> IDLE : F9 explicit release (NO auto-resume!)
    AGENT_RUNNING --> IDLE : Death/Respawn/Disconnect (epoch++, task cancelled, NO auto-resume)
```

---

## 4. Authoritative Data Ownership Rules (No Competing Sources of Truth)

1. **Control Authority:** Only `ControlManager` mutates `owner`, `hold`, and `controlEpoch`. All tick work runs inside `control.runLocked(...)`.
2. **HOME Anchor:** Only `FabricWorldPort.home` stores the verified `HOME` coordinate; set only on grounded, sturdy, hazard-free, unprotected ground (`validateHomeGround` + `SafeAnchorPolicy`), cleared on disconnect/dimension change.
3. **Acquisition Proof:** Only `IntegratedServerProvenance` + `InventoryProvenanceGate` credit target completion; client inventory counts alone can never confirm a goal.
4. **Baritone Movement:** `NativeBaritoneNavigator` owns all agent legs; `FabricWorldPort` owns Guard retreat legs and cancels `NativeBaritoneNavigator` before issuing any Guard goal.
5. **Failure Causality:** `ExecutionContract.FailureCausalChain` records the earliest primary execution failure separately from the terminal reason emitted by `UniversalGoalMission`.

# Architecture & Roadmap

Minecraft AI Core separates pure, offline-testable domain logic (**Java 21**) from Minecraft **26.3** Fabric client adapters (**Java 25**). This split keeps control ownership, survival logic, and task planning deterministic while delegating real-world pathfinding and interaction to pinned Baritone and vanilla client APIs.

> **Architectural Evolution Policy:** Internal abstractions are free to evolve, simplify, or be replaced when justified by new capabilities — provided the mandatory safety invariants in [`AGENTS.md`](../AGENTS.md) remain intact and verified.

---

## 1. Control Authority & Safety Hierarchy

Every autonomous action runs under a single exclusive control lock (`ControlManager`) and a monotonically increasing `controlEpoch`. Stale or asynchronous commands from an older epoch or session fail closed automatically.

```mermaid
stateDiagram-v2
    [*] --> NONE: World Join (Safe)
    NONE --> AGENT: Explicit Start Command
    AGENT --> NONE: Task Completed / Cancelled
    NONE --> GUARD: Hazard Detected
    AGENT --> GUARD: Hazard Preempts Agent (Epoch +1)
    GUARD --> NONE: Safety Restored (No Auto-Resume)
    NONE --> HUMAN: F8 Emergency Stop
    AGENT --> HUMAN: Manual Input / F8 / #stop (Epoch +1)
    GUARD --> HUMAN: Manual Input / F8 (Epoch +1)
    HUMAN --> NONE: Explicit F9 Release (No Auto-Resume)
```

### Mandatory Safety Guarantees
1. **Unconditional Human Priority:** Physical movement, Attack, Use, Sneak, or Baritone stop commands immediately revoke `AGENT` or `GUARD` control.
2. **Tick-Driven `SurvivalGuard`:** Evaluates lava/fire, drowning air, low health, starvation, critical tool durability, and (on `feat/autonomous-capabilities`) imminent hostile threats on every client tick with **zero LLM or network dependency**. Life-critical rescues (lava/fire, drowning, explicit Return `HOME`, and `F8`) remain active even if optional Guard interventions are disabled.
3. **Zero Unmanaged Threads:** Core logic runs on the client tick loop with zero unmanaged background threads, ensuring clean JVM shutdown.

---

## 2. System Module Boundaries

| Layer | Location | Responsibility |
| --- | --- | --- |
| **Pure Java 21 Core Domain** | `src/main/java/dev/mcaicore` | `CoreEngine` (task lifecycle, leases, timeouts, terminal outcomes), `ControlManager` (authority & monotonic epoch), `SurvivalGuard`, oak mission/sequence coordinators, and drop provenance ledger. |
| **Autonomous Planning & Policies** *(`develop`)* | `src/main/java/dev/mcaicore/autonomy` | `RecipeCatalog`, `ResourceDependencyPlanner` (recursive item/tool DAG with surplus accounting), `UniversalGoalMission`, `ProtectionPolicy`, `FoodPolicy`, `FoodChainPolicy`, and `HostileThreatPolicy`. |
| **Fabric Client Runtime** | `fabric/src/client/java/dev/mcaicore/fabric` | Tick orchestration (`MinecraftAiCoreClient`), input/focus/screen/survival sensing (`FabricWorldPort`), Baritone delegation (`FabricBaritonePort`, `NativeBaritoneNavigator`, `BaritoneSettingsScope`), mission executors, and client commands. |
| **Native GUI, HUD & Config** *(`develop`)* | `fabric/src/client/java/dev/mcaicore/fabric` | Non-pausing native screen (`AiCoreGuiScreen`), live HUD (`AiCoreHudOverlay`), cached controller (`AiCoreGuiController`), and validated versioned persistence (`AiCoreConfig`) with migration & corrupt-file recovery. |
| **Client-Side Autonomy & Food Adapters** *(`develop`)* | `fabric/src/client/java/dev/mcaicore/fabric` | Paced vanilla 2×2/3×3 crafting (`ClientCraftingExecutor`), vanilla smelting (`ClientSmeltingExecutor`), client-side village/structure protection (`ClientWorldProtection`), persistent per-world workstation & zone memory (`WorldKnowledgeStore`), `UniversalGoalExecution` (incl. underground excavation/backtracking), and `FoodSurvivalCoordinator` / `FoodSurvivalExecutor` (with AltoClef `GoalFollowEntity` pursuit). |
| **Optional Integrated-Server Provenance** | `fabric/src/main/java/dev/mcaicore/fabric/server` | Single-player mixins reconciling server block breaks, item spawns, merges, pickups, and consumptions with client inventory. Client-only/multiplayer mode operates without requiring server mixins. |
| **Optional MCP Loopback Bridge** | `fabric/src/client/...` & `tools/Invoke-C4OakPlanner.ps1` | Authenticated loopback mailbox for bounded external commands, unfocused `backgroundAutonomy` emergency stop, and optional one-shot local LLM planning. |

---

## 3. Baritone Navigation Boundary

Minecraft AI Core targets pinned Baritone API Fabric **`1.20.0-3-g5bb372ef`** (commit `5bb372eff0cf0da68f7c29f3917ed8d4828e5288`), verified by SHA-256 at build time.

| Operation | Baritone Executes | AI Core Decides & Verifies |
| --- | --- | --- |
| **Navigation Legs** | `CustomGoalProcess` paths to `GoalBlock` / `GoalComposite` and drives movement, including terrain steps and descents. | Permitted standable cells, loaded chunk residency, protected-cell vetoes, scoped settings (`BaritoneSettingsScope`), epoch fencing, hard cancellation, and grounded arrival verification. |
| **Block Gathering** | `MineProcess` (bounded C3 mining) or `BaritonePlayerController` (authorized target breaking). | Structure protection, tool-tier selection, raycast line-of-sight reach, stuck detection, and confirmed inventory increases. |
| **Lifecycle & Shutdown** | Input override clearing and world cache save APIs. | Releasing owned inputs on interruption/disconnect and saving the active world cache cleanly before shutdown. |

---

## 4. Client-Side & Paper Compatibility Design

To operate as a real client-side player (including on Paper multiplayer servers), all new autonomous capabilities follow strict client-only constraints:
- **Vanilla packets only:** 2×2 and 3×3 crafting use paced `MultiPlayerGameMode.handleContainerInput` (2-tick spacing with carried-stack reuse to avoid packet-sync races and anti-cheat bursts); hotbar food and tool swaps use vanilla `ContainerInput.SWAP`.
- **Loaded client state only:** Structure and village protection inspects loaded `LevelChunk.getBlockEntities()`, visible client entities (villagers, iron golems, armor stands, item frames, paintings, tamed pets), beehives, portals, and man-made block clusters — never server-only structure registries.
- **Revalidated persistent knowledge:** `WorldKnowledgeStore` persists remembered crafting tables, furnaces, storage blocks, and user-protected zones per world (`config/mcaicore-knowledge/<worldKey>.properties`) and revalidates every coordinate against live loaded chunks before use, evicting stale entries automatically.

---

## 5. Event-Driven Autonomy & Minimal LLM Consumption

```mermaid
flowchart LR
    Goal["User Goal or Event"] --> Det["Deterministic Planner & Skills (0 LLM tokens)"]
    Det -->|Success| Done["Confirmed Outcome"]
    Det -->|Expected World Change| Replan["Bounded Local Replan (0 LLM tokens)"]
    Replan --> Det
    Det -->|Ambiguous / High-Level Strategy Only| LLM["Optional LLM Bridge (Event-Driven)"]
    LLM -->|Validated Through ControlManager & Epoch| Det
```

- Tick-level survival, pathfinding, block gathering, crafting, and bounded replanning run **100% locally at zero token cost**.
- Optional LLM calls are strictly event-driven (e.g., high-level mission choice or ambiguous recovery) and can never bypass safety gates, expand hard bounds, or override human priority.

---

## 6. Development Roadmap

### Near-Term — Stabilization & Verification (`develop`)
1. Improve canopy descent, creeper defense and safe HOME selection after crafting. [Stabilization results](verification/42bb75b/README.md) cover three of five development seeds and both former blind seeds from empty inventory. Keep controlled fixtures and ordinary Survival separate.
2. Complete real input rebinds, shield across `F8`, OS focus, native GUI and remote Paper 26.3 checks before release acceptance.

### Next — Reusable Skill Library
3. Refactor gather, craft, smelt, food acquisition, workstation placement, and navigation executors into a uniform composable **Skill** interface with explicit preconditions, telemetry, and fail-closed cleanup.
4. Extend the trusted local `ExpeditionOrder` contract. It currently permits bounded transfers with authorized single chests. Preserve world, menu, block entity and inventory checks if adding discovery or a user interface.

### Medium-Term — Adaptive Mod Integration & Capability Discovery
6. Introduce a runtime **Capability Registry** that discovers installed mods, environment type (integrated single-player vs. multiplayer/Paper), available navigation or bridge providers, and active permissions on world join.
7. Enable skills and planners to adapt cleanly to discovered capabilities instead of assuming a fixed mod profile.

### Long-Term — Multi-Dimension & Nether Autonomy
8. Build on the controlled in-dimension Nether return. Shelter survey and paired-portal transitions remain on the [Nether roadmap](nether-autonomy-architecture.md).

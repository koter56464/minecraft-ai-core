# Minecraft AI Core — Autonomous Capability Research & Architecture

Branch: `feat/autonomous-capabilities` (branched from verified GUI state `bb39dfe`).

## 1. Research Findings

### 1.1 Borya (`Serj-Kir/mcfriend-remake`) — Algorithmic Analysis
Borya (`mcfriend`, Java 21 / Fabric 1.21.1, All-Rights-Reserved community remake of DoNila's companion mod) was studied strictly for **algorithmic and behavioral concepts** (zero source code copied).

| Borya Mechanism | Algorithmic Strength | Client-Side / Paper Compatibility | Adoption Decision |
| --- | --- | --- | --- |
| `box/Сундуки` (chunk block-entity scan) | Iterates loaded `LevelChunk.getBlockEntities()` instead of scanning 46k+ block coordinates (~100x faster). | **High** — chests, barrels, furnaces, beds, bells, lecterns, signs, beacons, hoppers, and shulkers are client-synced `BlockEntity` instances on Paper servers. | **Adopt independently** in `ClientWorldProtection` & `WorldKnowledgeStore`. |
| `home/HomeGuess` & `wood/Trees` | Weighted man-made feature scoring (doors, glass, crafted blocks, workstations, torches) + tree verification (natural non-persistent leaves, beehive & structure adjacency exclusion). | **High** — relies solely on client-loaded `BlockState`s and `BlockEntity`s. | **Adopt independently** as `ProtectionPolicy` (Java 21 domain) + `ClientWorldProtection` (Fabric client). |
| `home/Structures` | Uses `ServerWorld` structure registry (`StructureStart`, `PoolStructurePiece`). | **Incompatible** — unavailable to client-side players on Paper servers. | **Reject** server-only structure registry; replace with client-observable village signals (Villagers, Iron Golems, Bells, Beds, Job Workstations, man-made clusters). |
| `food/Food` | Scores food by safety, nutrition, and hunger deficit rather than blindly eating slot 0. | **High** — Minecraft 26.3 exposes `DataComponents.FOOD` (`FoodProperties`) and `DataComponents.CONSUMABLE` (`ApplyStatusEffectsConsumeEffect` / `MobEffectCategory.HARMFUL`) client-side. | **Adopt independently** as `FoodPolicy` + hotbar replenishment via vanilla `ContainerInput.SWAP`. |
| `task/Threat` | Queries `MobEntity.getTarget()` and `Brain` (`ATTACK_TARGET`, `RAM_TARGET`). | **Incompatible** — Paper servers do not sync mob AI targets or brain memory to clients. | **Reject** brain queries; replace with client-observable threat signals (Creeper swell/ignite/proximity, close-range hostile mob crowding, line-of-sight). |
| `task/Task` & `Tasks` | Ranked task lifecycle (`rank`, `claims`, `begin`, `tick`, `end`, `done`) with clean interruption. | **High** — maps cleanly onto `ControlManager` (`HUMAN > GUARD > AGENT > BARITONE`). | **Adopt concept** for step-level interruption/replanning under `ControlManager` epoch fencing. |

### 1.2 AltoClef (`gaucho-matrero/altoclef`), Mineflayer, and Baritone 1.20.0
- **AltoClef** demonstrates that general autonomy requires a **recursive, inventory-aware resource dependency planner** (`Goal -> Missing Ingredients -> Gather / Craft 2x2 / Craft 3x3`), delegating locomotion to **Baritone** rather than hardcoding single-resource state machines.
- **Mineflayer (`mineflayer-auto-eat`, `mineflayer-collectblock`)** reinforces safe food filtering (excluding harmful-effect and special items) and client-protocol container manipulation (`ContainerInput.PICKUP` / `QUICK_MOVE` / `SWAP`) with post-action inventory verification.
- **Baritone 1.20.0 (already pinned)** provides `ICustomGoalProcess`, `GoalBlock`, `GoalComposite`, `GoalNear`, `IPathingBehavior`, `IWorldScanner`, and `IInputOverrideHandler`, all already safely wrapped by our `NativeBaritoneNavigator` + `BaritoneSettingsScope`. Reusing `NativeBaritoneNavigator` preserves travel bounds, chunk residency, protected-cell checks, and settings restoration automatically.

---

## 2. Selected Capabilities & Architecture

We implement **five cohesive, Paper-compatible pillars** that advance AI Core from a single hardcoded oak-log mission to a general autonomous player without modifying frozen Stage B contracts (`CoreEngine`, `ControlManager`, `WorldPort`, `GuardPort`, `SafetyReading`, `GuardPlan`, `GuardV1`, `DropProvenanceLedger`):

### Pillar 1: Universal Resource Dependency Planner & Task Composer (`src/main/java/dev/mcaicore/autonomy/`)
Pure Java 21 domain package (zero Minecraft/Fabric imports, fully deterministic):
1. **`ItemRecipe` & `RecipeCatalog`**: Core survival crafting catalog (logs → planks → sticks, crafting table, wooden/stone/iron tools & weapons, furnace, chest, torches, shield, ladder, bed, stairs/slabs, buckets, shears) with exact 2×2 and 3×3 slot patterns so crafting works on Paper servers regardless of client recipe-book unlock state. Also encodes block-gathering sources and minimum pickaxe tool tier (e.g., `stone` → `cobblestone` requires `WOOD` pickaxe; `iron_ore` requires `STONE` pickaxe), enabling automatic tool-prerequisite planning.
2. **`ResourceDependencyPlanner`**: Inventory-aware recursive planner with surplus/leftover tracking (e.g., 1 log produces 4 planks reused across subsequent steps), cycle detection, bounded recursion depth, and fail-closed diagnostics. Produces an ordered `TaskPlan` of `PlanStep`s (`GATHER_BLOCK`, `CRAFT_2X2`, `ENSURE_CRAFTING_TABLE`, `CRAFT_3X3`).
3. **`UniversalGoalMission`**: Bounded, event-driven goal state machine operating under the existing `CoreEngine` external task lease and `ControlManager` epoch lock:
   - Re-evaluates inventory between steps and supports bounded replanning if a target block or crafting table disappears or becomes protected.
   - On SurvivalGuard preemption, retains the goal and gives up the lease. Once the Guard releases control and the client observes a safe interval, the mission acquires a fresh lease and replans from live inventory.
   - Physical takeover, F8, Cancel Task, and Autonomy OFF discard the suspended goal. F9 only releases the human hold.
   - Verifies or initializes HOME before the first acquisition action. After the target is confirmed, the player returns via Baritone and settles on the verified anchor before the mission succeeds.

### Pillar 2: Client-Side Village & Structure Protection (`ProtectionPolicy` + `ClientWorldProtection`)
- **Pure client-side, Paper-compatible** — never calls `ServerWorld` or server structure registries.
- Combines four independent signals:
  1. **Portal & hazard exclusion**: Nether/End portals & gateways.
  2. **Fast loaded-chunk `BlockEntity` scan**: Chests, barrels, shulkers, furnaces, beds, bells, lecterns, brewing stands, enchanting tables, beacons, signs, banners, hoppers, jukeboxes, campfires, spawners.
  3. **Client-visible entity protection**: Villagers, Iron Golems, Armor Stands, Item Frames, Paintings, and tamed pets.
  4. **Man-made block cluster & tree integrity heuristic**: Scores doors, glass/panes, fences/gates, crafted planks/stairs/slabs/bricks, torches/lanterns, beds, carpets, workstations, plus beehive protection and persistent-leaf checks.
- Integrated into **both** `C4FabricExecution` (existing oak missions) and `UniversalGoalExecution` (universal gathering and crafting-table placement), gated by `AiCoreConfig.protectStructures` (default `true`).

### Pillar 3: Client-Side Vanilla Crafting & Gathering Execution (`ClientCraftingExecutor` + `UniversalGoalExecution`)
- Executes `CRAFT_2X2` in `InventoryMenu` (`containerId=0`, slots `1..4`, result `0`) and `CRAFT_3X3` in `CraftingMenu` (slots `1..9`, result `0`) strictly via vanilla `MultiPlayerGameMode.handleContainerInput(...)` (`PICKUP`, `QUICK_MOVE`, `SWAP`).
- Paces clicks across ticks, verifies output via client-observed inventory count increase, and returns leftover grid items cleanly on finish/cancel/F8.
- Places a crafting table on a verified safe, non-protected floor cell via `gameMode.useItemOn(...)` and verifies `Blocks.CRAFTING_TABLE` before opening it.
- Reuses `NativeBaritoneNavigator` + `BaritoneSettingsScope` for all navigation legs and drop pickups, and `WorldKnowledgeStore` for remembering discovered crafting tables.
- Adapts AltoClef's search and acquisition pattern. Scan client-loaded chunks, try safe cave approaches, and explore a bounded set of new chunks when local sources are exhausted. For buried ores, each excavation leg checks the footing, fluid, gravity blocks, and structure protections before clearing one step with vanilla mining. The movement leg uses Baritone with a one-block dry fall limit to support the return journey.
- Reserves the floors the player traverses for the return journey and keeps their walking space clear of new workstations. At an excavation dead end, Baritone retraces to a verified landing to try a different branch. When a mining pocket has no safe placement site, it can retrace to an earlier waypoint.
- Confirms a gathered resource using the exact client-observed drop, the vanilla pickup packet for this player, removal of the targeted source block, and the inventory increase. The pickup and block update may arrive in either order.

### Pillar 4: Smart Food Selection, Hotbar Replenishment & Hostile Threat Assessment
- **`FoodPolicy`** (pure Java 21 domain): Scores food candidates by safety (rejecting harmful-effect items like Rotten Flesh, Spider Eye, Pufferfish, Raw Chicken unless starving with no clean alternative), special-item conservation (preserving Golden Apples / Enchanted Golden Apples / Chorus Fruit), and hunger-deficit efficiency.
- **`FabricWorldPort` integration**: Reads Minecraft 26.3 `FoodProperties` and `Consumable` effects; if no safe food is in hotbar `0..8`, safely swaps the best main-inventory (`9..35`) food into a free/non-essential hotbar slot via vanilla `ContainerInput.SWAP`.
- **`HostileThreatPolicy` + `SurvivalGuard` integration**: Client-observable threat assessment (Creeper ignited/swelling or within danger range; close hostile mob crowding at reduced health) triggers `SurvivalGuard` defensive retreat (`HOSTILE_THREAT`), configurable via `survivalGuard.hostileThreatRetreat` (default `true`) while keeping all existing Stage C2 contracts 100% backward-compatible.
- Hostile retreat prefers a verified anchor and probes nearby escape cells when the existing anchors are unsafe. It uses scoped Baritone settings. If no escape is available, the Guard can defend against a single nearby non-creeper hostile while the focused gameplay view is active.

### Pillar 5: Persistent World Knowledge Store & GUI/HUD/Command Integration
- **`WorldKnowledgeStore`**: Per-world atomic persistence (`config/mcaicore-knowledge/<worldKey>.properties`) storing known Crafting Tables, Furnaces, Storage Containers, and Protected Anchors. Always revalidated against loaded chunks before use; stale entries are evicted automatically.
- **Commands**: `/mcaicore goal <item> [count]`, `/mcaicore plan <item> [count]`, `/mcaicore protect`, `/mcaicore knowledge`.
- **GUI & HUD**: Live Universal Goal step/progress display, `Protect Structures` and `Hostile Threat Retreat` controls, and protection/knowledge telemetry in Advanced Diagnostics.

---

## 3. Preserved Invariants
- Zero changes to frozen Stage B/C contracts (`CoreEngine`, `ControlManager`, `WorldPort`, `GuardPort`, `SafetyReading`, `GuardPlan`, `GuardV1`, `DropProvenanceLedger`).
- Zero new unmanaged threads or executors (all execution is tick-driven on the Minecraft client thread; file writes are small atomic temp-and-move saves).
- Zero per-tick LLM calls (100% deterministic local planning and execution).
- Full preservation of Human Priority, F8/F9, SurvivalGuard critical lava/drowning protection, Baritone scoped lifecycle, background/open-screen autonomy, and clean shutdown.

# Install & Play Guide

> [!WARNING]
> Minecraft AI Core is an **early development prototype**. Always test in an isolated Fabric profile and disposable worlds first.

On `research/codex-stabilization`, supervise autonomous missions. Keep `F8` available and try a short HOME return on dry ground first. The [current test report](verification/42bb75b/README.md) records canopy, creeper and return failures. The new expedition scenarios use a trusted local API. The GUI cannot register chests or launch these scenarios.

## 1. Requirements

| Component | Version | Required? |
| --- | --- | --- |
| Minecraft Java Edition | `26.3` | Required |
| Fabric Loader | `0.20.1` | Required |
| Fabric API | `0.166.2+26.3` | Required |
| Baritone API Fabric | `1.20.0-3-g5bb372ef` *(pinned 26.3 CI build)* | Required |
| MCP Fabric | `0.10.0+26.3` | Optional (needed only for background autonomy E-stop & local LLM planner bridge) |

> **Why the pinned Baritone build?** Earlier Baritone 1.20.0 release builds could leave non-daemon worker threads alive on GUI Quit in Minecraft 26.3, triggering Minecraft's 15-second shutdown watchdog. The pinned `1.20.0-3-g5bb372ef` build resolves this cleanly. See [`fabric/libs/README.txt`](../fabric/libs/README.txt) for checksums and source reproduction steps.

## 2. Installing in a Fabric Profile

1. Create a new **Minecraft 26.3** profile with **Fabric Loader 0.20.1** (for example, using Modrinth App or the official Minecraft Launcher).
2. Open the profile's `mods/` folder and copy:
   - `mcaicore-0.4.0-dev.jar` *(do not install `-sources.jar`)*
   - `fabric-api-0.166.2+26.3.jar`
   - `baritone-api-fabric-1.20.0-3-g5bb372ef.jar`
   - *(Optional)* `mcpfabric-0.10.0+26.3.jar`
3. Launch Minecraft and open a disposable single-player Survival world.

## 3. Essential Safety Controls

Human input **always** has top priority over autonomy and `SurvivalGuard`:

- **Takeover:** Pressing any movement (`WASD`), Jump, Sneak, Attack, or Use key immediately revokes autonomous control.
- **`F8` (Emergency Stop):** Immediately halts all autonomous tasks, `SurvivalGuard` movement, and Baritone pathing, latching a human hold. Works even while inventory, chat, or AI Core screens are open.
- **`F9` (Release Hold):** Explicitly clears the human hold once `F8` is released. Cancelled tasks **never** auto-resume.
- **`F7` (Set HOME):** Validates that you are standing on safe ground and saves your manual `HOME` anchor.
- **`F10` (Return HOME):** Requests safe Baritone navigation back to your verified `HOME` anchor.

## 4. Commands & In-Game Controls

### Published Baseline (`main` / `fix/c4-survival-regressions`)

| Input / Command | Behavior |
| --- | --- |
| `F6` | Starts a bounded test mining task (`minecraft:stone`, count 1, radius 8) |
| `/mcaicore-c4 oak [radius]` | Starts a 16-log oak harvesting mission and returns to mission `HOME` (`radius` 1–16; default `8` expands to `12` and `16`) |
| `/mcaicore-c4 status` | Shows current oak mission phase and progress |
| `/mcaicore-c4 oak llm [radius]` | Requests one bounded planning decision through the optional local MCP Fabric bridge |
| `/mcaicore status` | Shows core engine state, control owner, control epoch, and Baritone status |

### Experimental Autonomy & GUI Commands (`main` / `develop`)

| Input / Command | Behavior |
| --- | --- |
| `K` or `/mcaicore gui` | Opens the non-pausing native AI Core GUI (Simple & Advanced modes, HUD overlay settings with live food-acquisition activity/target/progress, live Guard/Baritone/Autonomy controls, and diagnostics) |
| `/mcaicore goal <item> [count] [radius]` | Recursively plans and executes a multi-step item or tool goal (e.g., `/mcaicore goal stone_pickaxe 1`, `diamond_pickaxe 1`), including 2×2/3×3 crafting, furnace smelting, and underground excavation |
| `/mcaicore kit <diamond_armor\|diamond_full> [minLevel] [radius]` | Runs an ordered enchanted diamond kit expedition (armor or full armor + diamond pickaxe + diamond sword, enchanting table/bookshelves up to level 30, obsidian casting, leather hunting, sugar cane harvesting, and XP ore farming) |
| `/mcaicore plan <item> [count]` | Previews the dependency plan in chat without starting execution |
| `/mcaicore protect [add <radius> [label] \| clear]` | Inspects client-side structure protection or manages persistent user-protected zones |
| `/mcaicore knowledge` | Displays remembered crafting tables, furnaces, storage blocks, and protected zones for the current world |
| *(Automatic)* Food Acquisition | When hunger/reserves drop, `FoodSurvivalCoordinator` acquires, hunts (`GoalFollowEntity`), converts, or cooks food autonomously and reports live progress on the HUD |

## 5. Configuration (`config/mcaicore.properties`)

AI Core stores settings in `config/mcaicore.properties`:

- `openScreenAutonomy` (default `true`): Allows supported autonomous missions to continue while Inventory, Chat, or non-pausing AI Core screens are open. Pausing screens (such as the Escape menu) always pause execution.
- `backgroundAutonomy` (default `false`): Independent opt-in toggle allowing autonomy while the Minecraft window is unfocused. Requires an active, authenticated loopback MCP Fabric bridge so emergency stop remains reachable while unfocused.
- On `main` and `develop`, all settings (including Baritone sprinting, `SurvivalGuard` thresholds, Auto-Eat, and HUD layout) can be adjusted live from the in-game GUI (`K`) with automatic validation, migration, and corrupt-file recovery.

## 6. Troubleshooting

- **Task rejected immediately:** Wait ~1 second after joining a world (`activeWorldTick >= 20`), ensure no human hold is active (press `F9`), and verify you are standing on safe ground without an active hazard.
- **Autonomy stopped unexpectedly:** Check `/mcaicore status` or chat feedback — manual key presses, `SurvivalGuard` hazard intervention, or opening a pausing menu will safely revoke or pause active missions.
- **Optional LLM bridge setup:** See [`docs/BRIDGE.md`](BRIDGE.md).

# Minecraft AI Core

<p align="left">
  <img src="https://img.shields.io/badge/status-early%20development%20prototype-orange" alt="Status: Early Development Prototype" />
  <img src="https://img.shields.io/badge/Minecraft-26.3-52a535" alt="Minecraft 26.3" />
  <img src="https://img.shields.io/badge/Fabric-0.20.1-dbd0b4" alt="Fabric 0.20.1" />
  <img src="https://img.shields.io/badge/Java-21%20%7C%2025-ed8b00" alt="Java 21 and 25" />
  <img src="https://img.shields.io/badge/License-MIT-blue" alt="MIT License" />
</p>

> [!WARNING]
> **EARLY DEVELOPMENT PROTOTYPE**
>
> Minecraft AI Core is an **experimental, actively developed prototype**. Many capabilities are incomplete, exist only on local development branches, or have not yet been tested on live multiplayer servers or with physical human-in-the-loop acceptance runs. **It is not yet intended for reliable everyday gameplay.** Always test in disposable worlds first and keep `F8` (emergency stop) in mind.

**Minecraft AI Core** is a client-side Fabric mod for **Minecraft Java Edition 26.3** that builds a deterministic, safety-first autonomy foundation for controlling a real Minecraft player. Instead of driving every tick with slow or unreliable LLM calls, it separates **hard-enforced player safety and deterministic execution** from **optional, event-driven high-level planning**.

---

## Why This Architecture Is Interesting

Most Minecraft bot prototypes either wrap a brittle scripting loop around an LLM or depend on server-side cheats and privileged APIs. Minecraft AI Core takes a different approach:

- **Human Priority First (`HUMAN > GUARD > AGENT > BARITONE`):** Any manual movement, Attack, Use, Sneak, or Baritone stop command immediately revokes autonomous control. Physical `F8` is an unconditional emergency stop (even while screens are open), and `F9` explicitly releases the hold without auto-resuming cancelled work.
- **Deterministic Survival Without LLM Latency:** `SurvivalGuard` runs directly on client ticks to escape lava/fire, surface when drowning, retreat at low health, eat safe food, protect critically damaged tools, and return `HOME` — with zero dependency on any LLM or network connection.
- **Real Client-Side Execution:** Navigation is delegated to pinned **Baritone** (`CustomGoalProcess` / `MineProcess`) under scoped safety settings. Newer autonomous capabilities (crafting, structure protection, world knowledge, inventory swaps) are designed around vanilla client packets and loaded-chunk inspection so they can work on standard servers, including Paper, without privileged server APIs.
- **Event-Driven Autonomy, Minimal LLM Usage:** Routine navigation, resource dependency planning, crafting, and hazard response execute deterministically in Java. Optional local LLM integration (via an authenticated loopback MCP bridge) is reserved for high-level planning decisions — never per-tick control.

```mermaid
flowchart TB
    Human["Human Player (WASD / Attack / Use / F8 / F9)"] -->|Highest Priority| Control["Control Authority & Monotonic Epoch"]
    Control --> Guard["SurvivalGuard (Tick-Driven Safety, No LLM)"]
    Control --> Planner["Task Planner & Autonomous Skills"]
    LLM["Optional Event-Driven LLM (MCP Loopback Bridge)"] -.->|Bounded Decisions Only| Planner
    Guard --> Nav["Baritone Navigation (Scoped Settings)"]
    Planner --> Nav
    Planner --> Client["Vanilla Client Actions (Break / Craft / Swap)"]
    World["Loaded Client World & WorldKnowledgeStore"] --> Guard
    World --> Planner
```

---

## Current Status & Capabilities

The table below reflects the **actual verified repository state** as of December 2026. Published features (`main`), the experimental `develop` branch, controlled test results, natural-world observations, unresolved defects, and planned features are strictly separated.

| Area | Status | Where | What Actually Works & Verification Scope |
| --- | --- | --- | --- |
| **Human Priority & Safety Control** | **Published** *(physical checks open)* | `main`, `develop` | Exclusive ownership (`HUMAN > GUARD > AGENT > BARITONE`), monotonic control epochs, `F8` emergency stop, `F9` explicit release, and automated takeover/shield GameTests. Explicit `/mcaicore goal` after `HUMAN_MANUAL_INPUT` releases `CANCELLED` hold while keeping `F8` `EMERGENCY_STOP` locked (`develop`). Physical-device & OS focus acceptance remain open. |
| **SurvivalGuard** | **Published** | `main`, `develop` | Tick-level lava/fire escape, drowning air-seek, low-health retreat, auto-eat, critical tool protection, and Return `HOME`. Hostile-threat retreat is implemented on `develop`. Life-critical responses remain active independently of optional toggles. |
| **Baritone Navigation & Bounded Gathering** | **Published** | `main`, `develop` | Scoped Baritone pathing (`CustomGoalProcess` & `MineProcess`), bounded oak harvesting with `HOME` return, drop provenance reconciliation in single-player, open-screen autonomy, authenticated background autonomy, and clean disconnect cache save. |
| **Native In-Game GUI, HUD & Validated Config** | **Experimental (`develop`)** *(physical checks open)* | `develop` | Non-pausing native GUI (`K` / `/mcaicore gui`) with Simple & Advanced modes, live HUD overlay (including active food-acquisition activity/target/progress on `develop`), mid-mission sprint & Guard tuning, and versioned `mcaicore.properties` migration/recovery. |
| **Universal Goal Planning, Crafting, Smelting & Protection** | **Experimental (`develop`, `p0.2/execution-contracts`)** *(P0.2 Paper manual acceptance passed)* | `develop`, `p0.2/execution-contracts` | Recursive dependency planner, paced 2×2 & 3×3 vanilla crafting, resumable vanilla furnace smelting (`ClientSmeltingExecutor`), underground excavation/backtracking, client-side village/structure/beehive protection, persistent `WorldKnowledgeStore`, and smart food swap. On `p0.2/execution-contracts`, adds unified `ExecutionBounds` (`HOME` radius `96`), guarded `BaritoneSettingsScope` traversal, dual-mode provenance (`STRICT_INTEGRATED` vs `HEURISTIC_MULTIPLAYER`), `PickupDescentPolicy` scaffold exit, `GatherDrops` merge/quota reconciliation, cluster pickup sweep tour, cost-based direct obstacle hurdle (`ObstacleTraversal`), fast post-eat pre-planned resume, and `FlightJournal v2` diagnostics (**19/19** loopback Paper `PaperRangeGameTest` PASS, **12/12** SP GameTest suites PASS, hands-on Paper `MANUAL_ACCEPTANCE` **PASSED**, 18,072-tick natural Survival run reaching Step 23/23). See [`docs/P02_INTEGRATION_READINESS.md`](docs/P02_INTEGRATION_READINESS.md). |
| **Autonomous Food Acquisition & Hunting** | **Experimental (`develop`, `p0.2/execution-contracts`)** *(P0.2 Paper manual acceptance passed)* | `develop`, `p0.2/execution-contracts` | `FoodSurvivalCoordinator` & `FoodSurvivalExecutor` (modeled on AltoClef `CollectFoodTask` + `GoalFollowEntity` pursuit, crop/hay/berry foraging, raw food conversion & cooking). On `p0.2/execution-contracts`, adds standalone return `HOME` after hunting, reliable full-cell `FOOD_PICKUP`, fast post-eat mission resume, and verified loopback + hands-on Paper acceptance (`PaperRangeGameTest` + `MANUAL_ACCEPTANCE` PASS). |
| **Reusable Storage Skills (Chests & Offloading)** | **Planned** | Roadmap | Chest indexing in `WorldKnowledgeStore`, inventory-full offloading, and material retrieval; not yet implemented. |
| **Adaptive Mod Integration & Capability Discovery** | **Planned** | Roadmap | Runtime discovery of installed mods, server/client environment capabilities, and optional bridges; not yet implemented. |
| **Nether & Multi-Dimension Autonomy** | **Planned** | [`docs/nether-autonomy-architecture.md`](docs/nether-autonomy-architecture.md) | Architecture designed for sheltered Nether routing, lava/ghast/piglin admission checks, and paired-portal handoffs; not yet implemented. |

---

## Quick Start

### For Players (Installing & Trying the Prototype)

> Requires **Minecraft Java Edition 26.3**, **Fabric Loader 0.20.1**, **Fabric API 0.166.2+26.3**, and the pinned **Baritone API Fabric `1.20.0-3-g5bb372ef`** build.

1. Create a dedicated Minecraft **26.3** Fabric **0.20.1** profile (for example, in Modrinth App) so your main worlds stay untouched.
2. Place `mcaicore-*.jar` (not `-sources.jar`), Fabric API, and the pinned Baritone JAR into the profile's `mods/` folder. Optionally add **MCP Fabric `0.10.0+26.3`** if you want the loopback command/LLM bridge.
3. Launch into a disposable single-player world, stand on safe ground, and use `F7` (set HOME), `F8` (emergency stop), `F9` (release hold), `F10` (return HOME), or `/mcaicore-c4 oak` to test.

See the full player guide for controls, configuration, and troubleshooting: **[Install & Play Guide](docs/INSTALL_AND_PLAY.md)**.

### For Developers (Building & Testing from Source)

> Requires **JDK 21** (core domain build) and **JDK 25** (Fabric 26.3 build). The Gradle wrapper selects **Gradle 9.8.1** and **Fabric Loom 1.19.x**.

```sh
# 1. Place pinned Fabric dependency JARs in fabric/libs/ (see fabric/libs/README.txt)

# 2. Build and test the pure Java 21 domain module (JAVA_HOME = JDK 21)
./fabric/gradlew -p . clean build

# 3. Build the Fabric mod, run unit tests, and compile Client GameTests (JAVA_HOME = JDK 25)
./fabric/gradlew -p fabric clean build gametestClasses

# 4. Run the live Minecraft 26.3 Fabric Client GameTest suite (JAVA_HOME = JDK 25)
./fabric/gradlew -p fabric runClientGameTest
```

On Windows PowerShell, use `.\fabric\gradlew.bat`. See **[Developer Guide](docs/DEVELOPMENT.md)** for full setup details, module layout, and testing workflows.

---

## Documentation Map

| Document | Audience | Purpose |
| --- | --- | --- |
| **[Install & Play Guide](docs/INSTALL_AND_PLAY.md)** | Players & Testers | Profile setup, dependencies, controls, GUI overview, configuration, and safety tips. |
| **[Architecture & Roadmap](docs/ARCHITECTURE.md)** | Contributors & Curious Readers | System boundaries, control hierarchy, Baritone boundary, Paper-safe design, and long-term roadmap. |
| **[Developer Guide](docs/DEVELOPMENT.md)** | Developers | Toolchains, Gradle builds, JUnit & live Client GameTests, and contribution workflow. |
| **[Acceptance & Branch Status](docs/ACCEPTANCE_STATUS.md)** | Maintainers & Testers | Factual ledger of local branches, built JAR SHA-256 digests, automated test results, and open physical checks. |
| **[Known Issues](KNOWN_ISSUES.md)** | Everyone | Active limitations, unverified environments, and open release risks. |
| **[MCP Bridge Guide](docs/BRIDGE.md)** | Advanced Users | Optional loopback command mailbox and local LLM planning bridge. |
| **[Nether Autonomy Design](docs/nether-autonomy-architecture.md)** | Developers | Planned architecture for hazard-aware Nether navigation and portal transitions. |
| **[Engineering & Agent Policy](AGENTS.md)** | Human & AI Contributors | Active governance, reuse-first rules, safety invariants, and risk-based review triggers. |
| **[Historical Archive](docs/archive/README.md)** | Reference Only | Preserved early development logs, runbooks, and retired stage records. |

---

## License

Original project code is © 2026 KOTER56464 and licensed under the **[MIT License](LICENSE)**.  
Third-party runtime dependencies (Minecraft, Fabric Loader/API, Baritone, optional MCP Fabric) remain under their respective licenses — see **[THIRD_PARTY.md](THIRD_PARTY.md)**.

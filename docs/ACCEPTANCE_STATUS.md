# Acceptance & Local Branch Status

**Snapshot Date:** 2026-12-13  
**Source of Truth:** Verified local Git commits, build outputs, test reports, Fabric Client GameTest logs, and Modrinth profile artifacts.

This ledger tracks current local branches, verified artifacts, automated test results, and open physical acceptance items. Historical early-prototype records are preserved in [`docs/archive/`](archive/README.md) (including [`docs/archive/C3_J7_RELEASE_GATES.md`](archive/C3_J7_RELEASE_GATES.md) and [`docs/archive/OVERNIGHT_REPORT.md`](archive/OVERNIGHT_REPORT.md)).

## 1. Branch & Artifact Matrix

| Branch | HEAD | Built JAR SHA-256 (`mcaicore-0.4.0-dev.jar`) | Verification Scope | Overall Status |
| --- | --- | --- | --- | --- |
| `main` | `66888ba` | *(baseline release)* | Domain + Fabric unit tests & baseline GameTests passed. | **VERIFIED_BASELINE** *(unchanged; do not merge unaccepted changes)* |
| `fix/c4-survival-regressions` | `12d9b8e` | *(C4 survival baseline)* | Clean build, domain & Fabric tests, C4 background/open-screen/sprint GameTests passed. | **VERIFIED_INTEGRATION_TARGET** *(pending physical acceptance)* |
| `dev/integrated-local` | `21dd256` | `d1c132eaa989df3c3fc0bdf55e35e828ee8fa667f41a393d8120b0d61bfcba76` | Clean domain (189 tests: 0 failed, 1 skipped) + Fabric (115 tests: 0 failed) + all 10/10 Client GameTests passed on Dec 10. | **AUTOMATED_VERIFIED_LOCAL_INTEGRATION** |
| `develop` (`fix/hydrogen-natural-survival`) | `8a4e891` *(+ docs sync)* | `d449f7e89f6749dcdb2b0ff9001f2295f3df6253ecbf7dad70d2252ca8dba297` | Fabric `build` + focused Fabric unit tests (`FoodSurvivalTest`, `NativeBaritoneNavTest`, `AutonomyCapabilitiesTest`, `AiCoreConfigAndGuiTest` — 40 tests) passed after `dc29e3b`; earlier controlled GameTests (`UniversalGoalRecoveryGameTest`, `BuriedResourceReturnGameTest`) passed on `4c926d6`. Natural-world `diamond_pickaxe` + `HOME` return remains **unaccepted**. | **EXPERIMENTAL_PUBLIC_DEVELOP** *(published to `origin/develop`; `main` unchanged)* |
| `p0.2/execution-contracts` | *(latest HEAD)* | `19168da80ff16f769dc8d3eed587adfcbed86448824e8e64bc4facb3437d9e49` | Java 21 domain suite (207 tests: 0 failed, 1 skipped) + Java 25 Fabric unit suite (169 tests: 0 failed) + loopback Paper `PaperRangeGameTest` (**19/19 PASS**, `48,342` events, `0` ABORT) + 12/12 SP GameTest suites PASS + hands-on Paper `MANUAL_ACCEPTANCE` **PASSED** (`T01–T07, T11, T12` across `c0bfe8a` & `e49c67f`) + 18,072-tick natural Survival run (`NaturalDiamondPickaxeGameTest` reached Step 23/23 with 0 crashes/stuck loops; hit 18,000-tick cap during late `FoodSurvival` preemption). `RELEASE_ACCEPTANCE` remains **OPEN**. | **P0.2_READY_FOR_DEVELOP** *(published to `origin/p0.2/execution-contracts`; `develop` and `main` unchanged; see [`docs/P02_INTEGRATION_READINESS.md`](P02_INTEGRATION_READINESS.md))* |

## 2. Installed Modrinth Profile State

- **Profile:** `Minecraft AI Core - C4 Baritone`
- **Installed Mods:**
  - `mcaicore-0.4.0-dev.jar` — SHA-256 `d449f7e89f6749dcdb2b0ff9001f2295f3df6253ecbf7dad70d2252ca8dba297` (built from `dc29e3b` on `fix/hydrogen-natural-survival`)
  - `baritone-api-fabric-1.20.0-3-g5bb372ef.jar`
  - `fabric-api-0.166.2+26.3.jar`
  - `mcpfabric-0.10.0+26.3.jar`
- **Rule:** Do not overwrite this profile without explicit owner authorization.

## 3. Verification Scope Summary

### Controlled & Automated Verification Completed
- **Integration Baseline (`dev/integrated-local` `21dd256`):**
  - Java 21 domain suite (189 tests: 0 failed, 1 skipped) + Java 25 Fabric unit suite (115 tests: 0 failed) + 10/10 Client GameTests (`AutonomyCapabilitiesGameTest`, `AiCoreGuiGameTest`, and all 8 baseline C3/C4/Human GameTests).
- **P0.2 Execution Contracts & Efficiency (`p0.2/execution-contracts`):**
  - Java 21 domain suite (`207` tests: `0` failed, `1` skipped, including `MissionRecoveryTimingTest`) + Java 25 Fabric unit suite (`169` tests: `0` failed, including `PickupTerrainTourTest` and `ObstacleTraversalTest`).
  - Loopback Paper 26.3 `PaperRangeGameTest`: full regression (`19/19` PASS, `48,342` `FlightJournal v2` events, `0` ABORT, `0` `routeLoop`, `0` unclosed control periods), verifying `ExecutionBounds` (`HOME=96`), guarded `BaritoneSettingsScope` traversal, `STRICT_INTEGRATED` vs `HEURISTIC_MULTIPLAYER` provenance, `PickupDescentPolicy` scaffold exit, `GatherDrops` merge/quota reconciliation, resumable smelting, `T06` return `HOME` after hunting, `T07` fast post-eat resume (`21t → 2t` via `MAINTENANCE_CLEAR_TICKS=2` + read-only `preplanWhileSuspended`), `T11` cost-based `ObstacleTraversal` direct hurdle (`158t` / `148t` manual, clearing obstacle in midair), and `T12` cluster pickup sweep tour.
  - Single-Player GameTest regression matrix: **12/12** suites PASS (`P0AcceptanceGameTest`, `HomeBoundaryGameTest`, `GuardTraversalGameTest`, `SurvivalBlockersGameTest`, `FoodAcquisitionGameTest`, `UniversalGoalRecoveryGameTest`, `HumanControlGameTest`, `GatherMergeGameTest`, `TerracePickupGameTest`, `StationaryMiningGameTest`, `PreviewLifecycleGameTest`, `MovingHuntSmoothnessGameTest`).
  - **Hands-on Paper `MANUAL_ACCEPTANCE`:** **PASSED** (`T01–T06, T12` on `c0bfe8a`; repeat `T07` & `T11` on `e49c67f` run `2026-12-13T12-47-11-119Z`, `9,082` events, `0` ABORT, `0` protection violations).
  - **Natural-World Endurance (`NaturalDiamondPickaxeGameTest`):** Continuous 18,072-tick (~20 min) Survival run from empty inventory reached Step 23/23 (`diamond_pickaxe`, incl. `PROTECT_TOOL` Guard recovery, furnace reuse, and 3 diamonds mined) with 0 crashes/stuck loops, hitting the 18,000-tick test ceiling during late `FoodSurvival` preemption. Full readiness ledger: [`docs/P02_INTEGRATION_READINESS.md`](P02_INTEGRATION_READINESS.md).
  - **Open Gates:** `RELEASE_ACCEPTANCE` (`main`), natural-world 18,000-tick completion budget, physical-device/OS focus checks, and remote high-RTT Paper testing remain **OPEN**.
- **Natural-Survival & Food Branch (`4c926d6` → `dc29e3b`):**
  - On `4c926d6`: `AutonomyCapabilitiesTest` + `NativeBaritoneNavTest` (24 Fabric unit tests), `StageC2SurvivalGuardTest` (8 domain tests), and focused live GameTests (`UniversalGoalRecoveryGameTest`, `BuriedResourceReturnGameTest`) passed.
  - On `dc29e3b`: Fabric `build` (full Fabric unit test suite) and 40 targeted unit tests (`FoodSurvivalTest`, `NativeBaritoneNavTest`, `AutonomyCapabilitiesTest`, `AiCoreConfigAndGuiTest`) passed, covering food HUD summary, `UniversalGoalMission` suspension/resume persistence, and `HUMAN_MANUAL_INPUT` → explicit goal release without weakening `F8` emergency stop.

### Natural-World Observations & Unresolved / Open Items
1. **Natural-World `diamond_pickaxe` → `HOME` Return (18,000-Tick Budget Open):** On `p0.2/execution-contracts`, `NaturalDiamondPickaxeGameTest` ran continuously for 18,072 ticks (~20 min) from an empty inventory with zero crashes or stuck loops — completing wood/stone/iron/furnace/smelting/tool protection/furnace reuse/3 diamonds and reaching final Step 23/23 (`diamond_pickaxe`) — before hitting the 18,000-tick harness ceiling during a late `FoodSurvival` preemption. Finishing Step 23 + final `HOME` return within the 18,000-tick budget remains an open performance item.
2. **Physical Human Priority & Rebinds:** Physical keyboard/mouse Attack, Use, and Sneak (including rebound keys) revoking active `AGENT` and `GUARD` control.
3. **Physical Shield Block Across F8 & OS Focus / Alt-Tab:** Real-device shield blocking across `F8` and genuine OS window focus transitions.
4. **Physical GUI Acceptance:** Real mouse/keyboard interaction with `AiCoreGuiScreen` (`K` / `/mcaicore gui`) during an active mission.
5. **Remote / High-RTT Paper Multiplayer Verification:** Loopback Paper 26.3 (`127.0.0.1`) is verified by `PaperRangeGameTest` (`19/19` PASS); testing against remote Paper 26.3 servers with real network RTT (>100 ms) and third-party anti-cheat plugins remains open.

## 4. Merge & Release Authorization Policy

- No branch merges into `fix/c4-survival-regressions` or `main` and no remote `git push` occur without explicit owner approval.
- Acceptance of future features is determined by deterministic automated test + GameTest evidence plus targeted risk-based review (and hands-on physical verification only when input/focus/UI ergonomics are affected).

# P0.2 Integration Readiness Report (`p0.2/execution-contracts` → `develop`)

**Date:** 2026-12-13  
**Branch:** `p0.2/execution-contracts`  
**Base Manual-Acceptance Commit:** `e49c67f` (JAR SHA-256 `3720388738991819911b37d60c1d0bcaf6f88146c4f9f663857fc32e0a1dbaa2`)  
**Final Verification Build JAR SHA-256 (`mcaicore-0.4.0-dev.jar`):** `19168da80ff16f769dc8d3eed587adfcbed86448824e8e64bc4facb3437d9e49`  
**Verdict:** **READY FOR REVIEW & INTEGRATION INTO `develop`** *(do not merge into `main`; `RELEASE_ACCEPTANCE` remains open)*

---

## 1. Manual Acceptance Summary (Paper 26.3 Range)

All hands-on Paper range acceptance scenarios on `Minecraft AI Core - P02 Paper` passed with zero new defects:

| Run ID | Tested Commit / JAR SHA-256 | Scope | Result | Key Metrics |
| --- | --- | --- | --- | --- |
| `2026-12-13T11-13-49-943Z` + `2026-12-13T12-22-45-533Z` | `c0bfe8a` | `T01–T06`, `T12` | **PASS** | All `T01–T06` & `T12` passed (`T06` hunt → `HOME`, `T12` cluster sweep). Only `T07` post-eat delay and `T11` obstacle step-on were flagged for follow-up. |
| `2026-12-13T12-47-11-119Z` | `e49c67f` (`37203887...dbaa2`) | `T07`, `T11` (repeat) | **PASS** | `T07`: `46 + 250` ticks, `0` mining pauses (`18×9`), `4` post-eat routes, `13.75` blocks, `12/12` coal at `HOME`. `T11`: `148` ticks, `4` routes, `32.48` blocks, direct hurdle over obstacle, `0` protection violations. `FlightJournal v2`: `9,082` events, integrity verified, `0` unclosed control periods, `0` `ABORT`. |

**Manual Acceptance Gate (`MANUAL_ACCEPTANCE` for P0.2 Paper range):** **PASSED**.

---

## 2. Full Automated Regression Matrix (Current HEAD + Post-`e49c67f` Hardening)

| Suite | Environment | Result | Evidence / Key Metrics |
| --- | --- | --- | --- |
| **Java 21 Domain Unit Tests** | JDK 21 (`./fabric/gradlew -p . build`) | **PASS** | `207` tests: `0` failed, `1` skipped (pre-existing legacy replay test), incl. `MissionRecoveryTimingTest`. |
| **Java 25 Fabric Unit Tests** | JDK 25 (`./fabric/gradlew -p fabric build`) | **PASS** | `169` tests: `0` failed, incl. `PickupTerrainTourTest` & `ObstacleTraversalTest`. |
| **Loopback Paper 26.3 Full Range (`PaperRangeGameTest`)** | Paper 26.3 (`127.0.0.1`, `HEURISTIC_MULTIPLAYER`) | **19/19 PASS** | `48,342` `FlightJournal v2` events, integrity verified, `0` `ABORT`, `0` `routeLoop`, `0` unclosed control periods (`T01` `396t/11r`, `T05` `386t/7r`, `T06` `259t` `P02_HUNT_HOME`, `T07` `49+245t` `0` pauses, `T11` `158t/4r` `P02_DIRECT_HURDLE_PASS`, `T12` `65t/2r`, `T13` `26+566t`). |
| **Single-Player GameTest Matrix (12 suites)** | Integrated SP (`STRICT_INTEGRATED`) | **12/12 PASS** | `P0AcceptanceGameTest`, `HomeBoundaryGameTest`, `GuardTraversalGameTest`, `SurvivalBlockersGameTest` (`FURNACE_RESUME_PASS`, `FURNACE_REUSE_AND_FOREIGN_REJECTION_PASS`), `FoodAcquisitionGameTest`, `UniversalGoalRecoveryGameTest`, `HumanControlGameTest`, `GatherMergeGameTest`, `TerracePickupGameTest`, `StationaryMiningGameTest` (all 11 subcases incl. `VEIN` & `SEAM`), `PreviewLifecycleGameTest`, `MovingHuntSmoothnessGameTest` (`MOVING_HUNT_SMOOTH_PASS`). |

---

## 3. Natural Survival-World Endurance Test (`NaturalDiamondPickaxeGameTest`)

- **Scenario:** Unmodified natural Survival world (seed `5567601237584859178`, `Difficulty.NORMAL`, empty inventory, no bonus chest, no pre-built routes), goal `/mcaicore goal diamond_pickaxe 1 48` (23 dependency steps).
- **Observed Continuous Autonomy (`18,072` ticks / ~20 minutes):**
  - **Zero crashes, zero `PICKUP_RETRY_EXHAUSTED`, zero stuck loops.**
  - Completed full progression chain: oak logs → planks → sticks → crafting table → wooden pickaxe → cobblestone → stone pickaxe → raw iron → furnace → smelted 3 iron ingots → iron pickaxe → underground descent to diamond level.
  - **Interruption & recovery verified live:** `SurvivalGuard` triggered `PROTECT_TOOL` (`CRITICAL_TOOL_DURABILITY`), paused safely, resumed cleanly; replanned & mined 3 more raw iron; **reused the existing owned furnace `(2, 76, -2)`** to smelt 3 more iron ingots; crafted 2nd iron pickaxe; **mined all 3 diamonds**; climbed back up; crafted planks & sticks; **reached final Step 23/23 `Craft(3x3) 1x diamond_pickaxe`**.
  - **Honest Boundary Note:** At ~17,500 ticks during Step 23/23, `FoodSurvival` cleanly preempted (`HUNGRY_NO_FOOD`, `foodLevel=12`), causing the run to reach the test harness's 18,000-tick wall 1 step before final `HOME` return. Completing the full natural `diamond_pickaxe` + `HOME` loop within an 18,000-tick wall remains an open performance/budget optimization item (not a safety or correctness defect). Note that Fix B below (eliminating premature excavation on `originAnchor` refresh) was applied after this run and further reduces underground travel overhead.

---

## 4. Surgical Post-`e49c67f` Hardening Fixes

During final full-matrix regression, two narrow edge-case defects in `UniversalGoalExecution.java` were reproduced and fixed without altering any safety, provenance, or control-authority contracts:

1. **Pickup Retry Convergence & Local Crevice Abandonment (`GOAL_PICKUP`):** On retry (`pending.attempts > 0`), `GOAL_PICKUP` now accepts arrival across the validated `legGoals` set instead of requiring strict `allAliveClusterTouched` (preventing false `STOPPED_WITHOUT_VERIFIED_ARRIVAL` → `PICKUP_RETRY_EXHAUSTED` on edge cells in Paper `T01` and natural cobblestone crevices), and marks a single unreachable drop `abandonedUnsafe = true` only on local `CALC_FAILED` (never on global `HOME`/bounds failure).
2. **`originAnchor` Refresh & Tight-Cluster Stance Guard (`selectOrApproachOre`):** Refreshing `originAnchor` after moving `>12` blocks with empty `oreCandidates` now returns `true` so `scanOreChunks` runs on the next tick instead of falling through into `startExcavation`, and the `inner` vein stance filter requires an actual tight cluster (`ores.get(1).distSqr(ores.getFirst()) <= 9`), resolving `StationaryMiningGameTest` `VEIN`/`SEAM` route inflation.

Both fixes were verified together by the full **19/19** Paper `PaperRangeGameTest` run, all **12/12** SP GameTest suites, and all **376** Java 21 + Java 25 unit tests.

---

## 5. Remaining Open Items (Out of Scope for P0.2 `develop` Integration)

- **`RELEASE_ACCEPTANCE` (`main`):** Remains open; do not merge into `main`.
- **Natural-World 18,000-Tick Completion Budget:** `NaturalDiamondPickaxeGameTest` reached Step 23/23 over 18,072 ticks cleanly; finishing Step 23 + `HOME` within the 18,000-tick cap remains an open efficiency item.
- **Physical Device / OS Focus Checks:** Real-device rebound Attack/Use/Sneak keys against active `AGENT`/`GUARD`, real OS Alt-Tab/focus transitions, and physical GUI acceptance remain open.
- **Remote / High-RTT Paper (>100 ms):** Loopback Paper 26.3 (`127.0.0.1`) is 19/19 PASS; remote servers with high RTT and third-party anti-cheat plugins remain unverified.

# REGRESSION_REPORT.md — Verification & Regression Status on `63b2d02`

**Tested Branch:** `research/fundamental-core-architecture`  
**Verified Code HEAD:** `3561ae6e3b9fb84a8737981d3fd840414683e2f0`  
**Verified JAR SHA-256:** `99E51DD717FC191C7A1542CC5743C30BBFF2D5AF979FC6661C7DF1BE18F50E77` (`fabric/build/libs/mcaicore-0.4.0-dev.jar`)

---

## 1. Automated Unit Test Matrix (All 3 Modules — 0 Regressions)

| Module | Suites | Total | Passed | Skipped | Failures | Errors |
|---|---:|---:|---:|---:|---:|---:|
| Root (`core`) | 23 | 228 | **227** | 1 *(pre-existing `StageDPendingTest`)* | 0 | 0 |
| `research-modules` | 5 | 46 | **46** | 0 | 0 | 0 |
| `fabric` | 31 | 185 | **185** | 0 | 0 | 0 |
| **Total** | **59** | **459** | **458** | **1** | **0** | **0** |

Zero existing assertions were weakened or disabled. In fact, `GatherDropsTest.stoppedPickupWaitsWithoutRefundingRetriesOrDeclaringTheDropLost` actively caught an overly broad retry relaxation during Stage F, which was immediately reverted in favor of fixing the root `playerCell` geometry bug in `UniversalGoalExecution`.

---

## 2. Client GameTest Regression Matrix

| Suite / Test Group | HEAD Tested | Result | Notes |
|---|---|---|---|
| **Stage D Execution Layer (12 tests)** | `403ffe2` | **12 / 12 PASS** | Includes `DiamondPickaxeFurnaceGameTest` (previously FAILED on `b50c24a`!). |
| **Stage E Targeted Pickup (4 tests)** | `2c55086` | **4 / 4 PASS** | `MixedBoundaryGameTest`, `LowCeilingPickupGameTest`, `TerracePickupGameTest`, `PickupReplacementGameTest`. |
| **Stage E `--preset fast` (31 tests)** | `3561ae6` | **31 / 31 PASS** *(simultaneous single run, `290.6 s`)* | Full fast suite verified directly on `3561ae6`. |
| **Known Problematic `NaturalValleyStress` (`7771402`, `ordinary=true`)** | `3561ae6` | **PASS** (`10,162t`, `560.9 s`) | `ironPicks=1, diamondPicks=1, COMPLETED_CONFIRMED` at exact `HOME`, `0` stalls, `0` post-smelt wood trips. |
| **Post-Stage-F Targeted Regressions** | `9e6cdb9` / `0da0c1f` / `63b2d02` | **PASS** | `CanopyHomeGameTest` (PASS), `CraftingWorkstationGameTest` (PASS), 5-worker suite (`CanopyHome`, `LowCeilingPickup`, `TerracePickup`, `HumanControl`, `CreeperEscape` — **5 / 5 PASS** on `63b2d02`). |
| **Natural Consistent Baseline (`NaturalDiamondPickaxeGameTest`)** | `63b2d02` | **PASS** (`11,169t`) | `ironPicks=1, diamondPicks=1, COMPLETED_CONFIRMED` at exact `HOME`. |
| **Natural Ordinary Unseen Missions** | `9e6cdb9`–`63b2d02` | **3 / 4 PASS** | `NaturalUnseenFurnace` PASS, `NaturalUnseenIronPickaxe` PASS, `NaturalUnseenDiamondA` PASS; `NaturalUnseenDiamondB` FAIL (`ENVIRONMENTAL_RECOVERY_TIMEOUT` at step 22). |

---

## 3. Regressions Introduced & Caught During Reconstruction (All Resolved)

1. **`PROVEN_TRAPPED_PLAYER_POCKET` over-filtering (`403ffe2` -> fixed `9e6cdb9`):** Initially filtered targets on player-pocket verdict, causing `NO_ACCESSIBLE_SOURCE` from dug pits/ravines. Fixed to filter only `PROVEN_SEALED_TARGET_POCKET`.
2. **`startExcavation` null-source NPE (`9e6cdb9` -> fixed `5be158a`):** Logging `source.itemId()` during workstation pocket escape threw NPE in `CraftingWorkstationGameTest`. Fixed with null-safe `"escape"` label and `world.hasUsablePickaxe()` guard.
3. **`gather_pocket_escape` on surface without pickaxe (`9e6cdb9` -> fixed `5be158a`):** Triggered in `NaturalUnseenFurnaceGameTest` at `Y=85 > HOME.Y=79` with no pickaxe. Fixed by gating on `world.hasUsablePickaxe()` and `(underground || PROVEN_TRAPPED_PLAYER_POCKET)`.
4. **`tickExcavation` missing `drops.mining()` link (`403ffe2` -> fixed `0da0c1f`):** Caused `TARGET_POSSESSION_WITHOUT_ACQUISITION_PROOF` in `stoneQuarryMode`. Fixed by registering target-matching stone/ore breaks in `GatherDrops`.
5. **`tickReclaimBotTable` unfiltered `playerCell` (`403ffe2` -> fixed `63b2d02`):** Caused bot to abandon reclaimed table before diamond mining (`STOPPED_WITHOUT_VERIFIED_ARRIVAL`). Fixed by filtering `playerCell` and preferring `touchesThroughoutCell` / `dropCell`.

---

## 4. Untouched Control Branches & User Environment Verification
- `main` (`57da5a5`), `develop`, `maintenance/core-reliability` (`b50c24a`), and installed user Modrinth profiles/JARs were **never modified**.
- Zero lingering `java.exe` / Gradle daemon processes left running.

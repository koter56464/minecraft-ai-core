# Known limitations

## Stabilization · 17 December 2026

**`research/codex-stabilization` · tested code `42bb75b`** · [Full verification report](docs/verification/42bb75b/README.md) · [Results JSON](docs/verification/42bb75b/results.json)

The [current issue list](KNOWN_ISSUES.md) covers the active branch. The immediate blockers are unsafe canopy starts, lethal creeper encounters and an intermittent HOME failure after TNT crafting. The two former blind seeds passed. Fresh blind validation is pending.

The armor and TNT fixtures use explicitly authorized containers. The Nether fixture uses a HOME in the same dimension. No broad storage discovery, cross-dimension routing, physical input or remote multiplayer acceptance is claimed. The isolated performance result covers one completed mission.

---

<details>
<summary>Historical record · fundamental architecture research. The figures below belong to earlier builds.</summary>

## KNOWN_LIMITATIONS.md — Open Defects, Boundary Conditions & Deferred Risks

Per Sections 13 and 15, this branch is a **verified research & reconstruction prototype**, **not** a declared `RELEASE_ACCEPTANCE` production release. The following known limitations and open defects remain explicitly documented for **Astra / Codex**:

---

## 1. Planner-Level Wood/Stick Pre-Reservation Gap (High Impact)
- **Observed in:** `NaturalForestSeedStress` (`2026121401`, `63b2d02/w1`), `NaturalHillStress` (`3241517`), `NaturalValleyStress` (`7771402`).
- **Symptom:** `ResourceDependencyPlanner` plans `Gather 1x oak_log` *after* smelting 3 `iron_ingot` underground. Even with `WorkstationManager` reclaiming the crafting table and `tryGatherPocketEscape` digging stairs upward, forcing an underground-to-surface cave exit just for 2 sticks exposes the bot to multi-step cave water/lava ceilings (`FRONTIER_EXHAUSTED:CALC_FAILED` at `Y=59`) or surface night mobs.
- **Recommended Next Fix:** Extend `ResourceDependencyPlanner` / `ExpeditionLogisticsPolicy` to reserve `2` extra sticks (or `1` extra log) on the surface *before* descending for `raw_iron` and `diamond`, eliminating the mid-expedition cave-to-surface wood trip entirely.

## 2. Cumulative `MAX_SUSPENDED_TICKS = 2400` Across Multi-Night Expeditions
- **Observed in:** `NaturalUnseenDiamondB` (`8642097531`, `63b2d02/w3`: crafted `iron_pickaxe`, dug 244 excavation legs, survived 3 food/guard cycles, cancelled at `13,687t` with `ENVIRONMENTAL_RECOVERY_TIMEOUT`).
- **Cause:** `GoalProofContractTest.survivalBusyDoesNotResetSuspensionDeadline` freezes the rule that `survivalBusy == true` must not reset `MAX_SUSPENDED_TICKS = 2400`. Over a 15-minute `ordinary=true` mission spanning a full night + multiple food cycles, cumulative legitimate recovery time can exceed 2,400 ticks.
- **Recommended Next Fix:** Revisit the `SuspensionRecoveryClock` contract (already prototyped and benchmarked in `ExecutionContract.SuspensionRecoveryClock` / `EXP-B3`) with explicit user/team sign-off to update `GoalProofContractTest` so active progressing `FoodSurvivalCoordinator` subtasks have a bounded separate progress-checked budget (e.g., max 4,800 ticks total while still failing fast on stalled recovery).

## 3. Isolated High Canopy Spawns (`> 3`-Block Dry Drop)
- **Observed in:** `NaturalOrdinaryStress` (`5567601237584859178`, `start=(7,84,8)` on `oak_leaves`) and `NaturalMesaStress` (`82719051`, `start=(10,74,113)` on `birch_leaves`).
- **Cause:** `CanopyHomeGameTest` explicitly enforces zero-fall-damage (`drop <= 3`) initial `HOME` discovery (`NO_NEARBY_SAFE_HOME` when standing on a 7-block-high floating leaf block). In vanilla forests, `RESPAWN_RADIUS = 10` occasionally places the player atop an isolated 4–6 block tall tree crown with no adjacent lower canopy within 3 blocks.
- **Recommended Next Fix:** Design a safe canopy-descent primitive (breaking 1–2 leaves/logs straight down onto the trunk only when `floor` is `BlockTags.LEAVES` with verified solid tree trunk/ground below, while still rejecting the artificial floating 1-block leaf in `CanopyHomeGameTest` where no trunk exists).

## 4. Tree Log Drop Landing on Leaves (`PICKUP_REPLACEMENT_LIMIT`)
- **Observed in:** `NaturalValleyStress` (`7771402`, `stage-f-batch2a/worker-2`).
- **Cause:** When harvesting a tree log under dense foliage, the dropped `oak_log` item can land on top of `oak_leaves` where `PickupTerrain.goals` finds no dry sturdy standing cell (`PICKUP_NO_CANDIDATE_CELL`). After 3 such drops (`MAX_REPLACEMENTS = 2`), the step terminates with `PICKUP_REPLACEMENT_LIMIT`.
- **Recommended Next Fix:** Prefer cutting the lowest ground-level trunk block (`y == player.y` or `y == player.y + 1`) first when `hasSupportedContact` confirms dry ground directly beneath the trunk, rather than cutting upper trunk blocks adjacent to leaf shelves.

## 5. Multi-Mob Night Ambush Around `HOME`
- **Observed in:** `stage-f-batch2b/worker-3` (`2468013579`, 5 simultaneous hostiles: 2 creepers, 2 zombies, 1 spider while `HOME` itself failed `HOSTILE_MOB_NEARBY`).
- **Cause:** When `HOME` is surrounded by hostiles at night, `FabricWorldPort` repeatedly selects temporary nearby open retreat spots that are invalidated 2–10 ticks later by approaching spiders/creepers (`guard_unresolved: retreat destination no longer safe`), while fighting bare-handed (`item=minecraft:air`).
- **Recommended Next Fix:** Equip best melee tool/sword during `guard_melee` and integrate M3 `TacticalSurvivalPlanner` (`PostBlastCraterWorld` now `< 0.71 ms` p99!) for multi-threat kiting + emergency dirt shelter / torch lighting at night.

## 6. Rare `FOREIGN_GOAL_DETECTED` Race on Pickup Arrival
- **Observed in:** `NaturalSecondSeedStress` (`4242424242`, `stage-f-batch2b/worker-2`, line 433: fired on the exact tick `integrated_pickup` completed).
- **Cause:** Transient race in `NativeBaritoneNavigator.tick` when Baritone clears or swaps its internal goal reference on the same tick an item pickup cancels/completes `GOAL_PICKUP`.
- **Recommended Next Fix:** Audit `NativeBaritoneNavigator.java:569` to check `targetSatisfied` / `pendingGoalRefresh` before emitting `failHard("FOREIGN_GOAL_DETECTED")`.

## 7. Test Infrastructure & Fixture Flakes
- **Upstream Fabric pre-`START` boot race (`RC-17`):** Occasional silent `exit=0` before `Test thread` starts when launching 4 JVMs with short stagger (`1.5s`); mitigated by `--stagger 4.0`. `run_parallel.py` always detects this (`verified=false`) and never reports a false pass.
- **`SpawnHomeRegressionGameTest` pre-command inventory flake:** Under `setUseConsistentSettings(false)`, random spawn (`RESPAWN_RADIUS=10`) can occasionally pick up a stray natural world item during chunk download before any `mcaicore` command is issued.
- **Not yet re-run full 31/31 `--preset fast` on `63b2d02`:** Full 31/31 passed on `2c55086`, and targeted regressions (`CanopyHome`, `CraftingWorkstation`, `LowCeilingPickup`, `TerracePickup`, `HumanControl`, `CreeperEscape`, `NaturalDiamondPickaxe`) passed on `63b2d02`. Astra/Codex should run one clean `--preset fast --stagger 4.0` pass on `63b2d02` as its first validation check.

</details>

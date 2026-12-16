# REGRESSION_REPORT.md — Minecraft AI Core (`research/fundamental-core-architecture`)

> **Verified Code Commit:** `651c55a`
> **Packaged JAR:** `fabric/build/libs/mcaicore-0.4.0-dev.jar`
> **JAR SHA-256:** `1888CD35C523EDFD61E7B3A75596EBAEA8E70CD38E779A67D6DE86B711280B23`

---

## 1. Unit Test Verification (All 3 Modules on `651c55a`)

| Module | Codex Audit PASS | Current (`651c55a`) PASS | Skipped | Failures / Errors | New Regression Tests Added |
|---|---:|---:|---:|---:|---|
| `core` | 228 | **229** | 1 | **0** | `GoalProofContractTest.guardSuspensionTimeoutSeparatesGuardThreatFromFoodAndEnvironmentalTimeout` (`D01`) |
| `research-modules` | 46 | **46** | 0 | **0** | — |
| `fabric` | 191 | **199** | 0 | **0** | `NativeBaritoneNavTest` (`D10`, `D01`, `D08`), `ExecutionAuditTest` (`D02`, `D08`, `D03`, `D11`) |
| **Total** | **465** | **474** | **1** | **0** | **+9 new regression tests** |

Skipped test (pre-existing): `StageDPendingTest.replayedCommandIdMustReturnCurrentStateWithoutResettingCounters` in `core`.

---

## 2. Client GameTest Verification (`651c55a`, `--skip-build`)

| Suite | Directory | Result | Details |
|---|---|---:|---|
| `fast` (31 tests, 4 workers) | `build/audit-runs/fast-651c55a` | **30/31 PASS, 1 FAIL (`D12`)** | `worker-1` (7/7), `worker-2` (8/8), `worker-3` (8/8, incl. `DiamondPickaxeFurnace`, `TerracePickup`, `LowCeilingPickup`, `HumanControl`, `BoundaryRefresh`, `MixedBoundary`) PASSED. `worker-0` hit `D12` on `SpawnHomeRegressionGameTest` (`AssertionError: Expected unassigned canopy spawn with empty inventory` at line 31 after teleport from `(10.5, 70.0, -8.5)` to `(-8.5, 95.0, 8.5)` and `waitTicks(24)`). Raw log preserved verbatim at `build/audit-runs/fast-651c55a/worker-0/client.log`. |
| `extra-and-w0` (4 extras + `worker-0` tail, 2 workers) | `build/audit-runs/extra-and-w0-651c55a` | **9/9 PASS** | `AuditWorksiteGameTest`, `AuditQuarryProofGameTest`, `CanopyHomeGameTest`, `HomeBoundaryGameTest`, `SpawnHomeRegressionGameTest`, `GatherMergeGameTest`, `PreviewLifecycleGameTest`, `ChunkResidencyGameTest`, `PickupHandoffGameTest` all PASSED in 76.7s. |
| Natural Survival matrix (5 dev seeds, `--workers 1`, `mcaicore.flight=true`) | `build/audit-runs/*-651c55a` | **1/5 PASS** | `7771402` **PASS** (`11 099t`, `COMPLETED_CONFIRMED`, `delta=1`, `diamondPicks=1`, `p99=1.3868 ms`); `3241517` FAIL (`FOOD_RECOVERY_TIMEOUT:NO_REACHABLE_FOOD`, `diamonds=2`); `2026121401` FAIL (`TIMEOUT 1200s`); `4242424242` FAIL (`PLAYER_LIFE_CHANGED` at Y=46); `931625087` FAIL (`INSUFFICIENT_RETURN_FOOD`). |

---

## 3. Exact Defect Status (`D01`–`D12`)

| ID | Priority | Status | Evidence & Notes |
|---|:---:|---|---|
| **D01** | P0 | **PARTIALLY FIXED (Core split + Guard stall/fencing fixed; death on `4242424242` & food exhaustion on `3241517` remain open)** | `f28333d`: Split `ENVIRONMENTAL_RECOVERY_TIMEOUT` into `FOOD_RECOVERY_TIMEOUT[:detail]`, `GUARD_RECOVERY_TIMEOUT:<reason>`, and `ENVIRONMENTAL_RECOVERY_TIMEOUT`; added Guard retreat destination cooldown + height/distance stall tracking (0 `hostile_route_failed` loops across all 5 Natural runs); added token/owner check in `NativeBaritoneNavigator.clearStateAndCancel` and `FabricBaritonePort.cancelNativeGoal` so subtask cleanup cannot abort active `GUARD` evacuation. Verified by unit tests and live `3241517` (`FOOD_RECOVERY_TIMEOUT:NO_REACHABLE_FOOD`). However, `4242424242` still died at Y=46 (`PLAYER_LIFE_CHANGED`) and `3241517` still ran out of reachable food late in diamond mining. |
| **D02** | P0 | **PARTIALLY FIXED (Bounds alignment + underground ascent fallback + descent food guard implemented; `931625087` early `INSUFFICIENT_RETURN_FOOD` remains open)** | `e66db69`, `651c55a`: Aligned local step radius with global `HOME` radius (inward return never blocked by `originAnchor`), added 6-block outbound excavation margin inside `ExecutionBounds.RADIUS`, seeded `returnWaypoints` with `excavationTrail`, added `startExcavation(null, tick, home)` staircase ascent fallback in `returnHome`, and guarded deeper descent with sprint-floor return food check. `7771402` returned to `HOME` cleanly (`PASS`); `931625087` still failed at step 11/20 with `INSUFFICIENT_RETURN_FOOD` (`food=14`, 59m from `HOME`). |
| **D03** | P1 | **FIXED (Locally verified; free-fall limit kept strictly at 3)** | `b197468`: Kept `MAX_SAFE_NO_DAMAGE_DROP = 3` untouched. Added pre-break 4+ block cliff depth check (`PickupTerrain.maxAdjacentDropDepth` / `requiresFlushStanceOrVerifiedExit`) requiring flush-adjacent stance (`horizDistSq <= 1`) or verified multi-step exit before breaking over a 4+ drop, plus `recoverDeepDropStaircase` safe 1-block-per-step descent fallback (or honest `PICKUP_FALL_TOO_DEEP_*` without free fall). Unit test + `DiamondPickaxeFurnaceGameTest` + `TerracePickupGameTest` PASSED. |
| **D04** | P1 | **FIXED (Ported from Codex audit `2d3398e` / `e289734`)** | `5a8892f`, `d5d44f2`: `registerGatherRemoval` unifies same-tick gather removal evidence across excavation and ordinary mining. `AuditQuarryProofGameTest` PASSED on `651c55a`. |
| **D05** | P1 | **FIXED / PORTED (`b7db47a`, `6337c2c`, `d9f0767`)** | `2256dff`, `4bcd6af`, `0760629`: Reuses verified owned station across elevation, orders quarry candidates by distance, removes false `PROVEN_SEALED_TARGET_POCKET`. |
| **D06** | P1 | **FIXED / PORTED (`04abd6b`, `5fc0793`, `91640ec`)** | `20321de`, `20d5462`, `1ddb075`: Separates reversible pre-HOME survey from grounded anchor admission; `PickupTerrain.nearestStance` finds dry reversible worksite approach with empty travel history. `AuditWorksiteGameTest` & `CanopyHomeGameTest` PASSED on `651c55a`. |
| **D07** | P1 | **FIXED ON LONG RUNS (`p99 <= 1.5 ms` achieved on `7771402`/`3241517`/`4242424242`); OPEN ANOMALY on `2026121401` and cobblestone quarry max-spikes** | `c50e005`, `651c55a`: Isolated warm-client `p99 connectedTick` dropped from `2.19 ms` to `1.3868 ms` (`7771402`), `1.0319 ms` (`3241517`), `1.1491 ms` (`4242424242`). Remaining spikes: `Gather 3x cobblestone` quarry single-tick max (~240–290 ms) and `2026121401` elevated `p50=3.08 ms` / `p99=5.30 ms` during 1200s timeout. |
| **D08** | P1 | **FIXED** | `59c6d47`: Separated `calcWaitStartTick` from active movement progress in `NativeBaritoneNavigator` and added return-anchor cost (`combinedTargetScore`) to ore/vein ranking. **0 `PLANNING_TIMEOUT`** across all 5 Natural Survival runs; unit tests PASSED. |
| **D09** | P1 | **FIXED / PORTED (`cf2b70c`, `62c1b59`, `3aea7d9`)** | `15a4986`, `58be23e`, `d0c2dd8`: Branch resource debiting in `ResourceDependencyPlanner`, compact staircase tie-breaker, foreign-goal fencing on `getGoal() == null`, and failed-stance diversification. |
| **D10** | P1 | **FIXED** | `2bea1fc`: Bound `NativeBaritoneNavigator.inspectPath` cache invalidation to `WorldKnowledgeStore.protectionRevision()` and `IPath` reference/length changes. Verified by `NativeBaritoneNavTest.newProtectedZoneOrPathChangeInvalidatesInspectPathCache` + `BoundaryRefreshGameTest` + `MixedBoundaryGameTest` + `HomeBoundaryGameTest`. |
| **D11** | P2 | **FIXED** | `8ccdf82`: Separated `firstCause`, `lastCause`, `primaryCause`, and `terminalCause` in `FailureCausalChain` / `MissionEnded` / `goal_terminal` (clearing step blocker on `STEP_COMPLETED`); injected real Git revision, commit, and build hash into `mcaicore-build.properties` / `BuildMetadata` / `RunStarted` (removed hardcoded `e77ffc5`). Verified by unit tests and live Natural logs. |
| **D12** | P1 | **OPEN (Reproduced & logged verbatim)** | Reproduced in `build/audit-runs/fast-651c55a/worker-0/client.log` (`SpawnHomeRegressionGameTest`, line 31: `Expected unassigned canopy spawn with empty inventory` after teleport `(10.5,70,-8.5) -> (-8.5,95,8.5)` + `waitTicks(24)`). Passed on isolated re-run (`extra-and-w0-651c55a`). Not masked; raw logs preserved. |

---

## 4. Mandatory Invariants Check

- `HUMAN` highest priority, `F8` emergency stop, `F9` release, `SurvivalGuard` never preempts `HUMAN`: **PRESERVED** (`HumanControlGameTest`, `DiamondPickaxeFurnaceGameTest`, `NativeBaritoneNavTest` PASS).
- `ProtectionPolicy` & `ExecutionBounds` (96m `HOME` radius): **PRESERVED** (`BoundaryRefresh`, `MixedBoundary`, `HomeBoundary`, `D10` cache invalidation test PASS).
- Server provenance verification & `18 000` active-tick limit: **PRESERVED** (`7771402` `SERVER_VERIFIED`, `COMPLETED_CONFIRMED`, `delta=1`).
- Baritone remains the sole movement executor: **PRESERVED**.
- `3f3af35` (rejected early partial-route abort): **NOT PORTED**.
- New blind seeds: **UNTOUCHED** (reserved for Codex).

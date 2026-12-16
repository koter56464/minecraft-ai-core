# HANDOVER.md — Minecraft AI Core (`research/fundamental-core-architecture`)

> **Date:** 2026-12-16
> **Status:** Experimental reconstruction iteration complete (ready for independent Codex validation, including blind seeds). **`RELEASE_ACCEPTANCE` is NOT claimed.**

---

## 1. Exact Version & Artifact Provenance

- **Active Branch:** `research/fundamental-core-architecture`
- **Worktree Path:** `C:\Users\user\.gemini\antigravity\scratch\minecraft-ai-core-fundamental`
- **Verified Code Commit (Full SHA):** `651c55af71f33a46d26efe45d2a3646dbfc9459b` (`651c55a`)
- **Base Commit Prior to This Iteration:** `e50e592c493350f312285a16e13b8a0edc5aa7e4` (`e50e592`)
- **Codex Audit Reference Ported From:** `research/execution-audit` (`c9a1c7f896215c851285caddb632d747950d5313`, client build `5fc079373e9f0c517c780c498269e6af5d4d2723`) — **read-only, untouched.**
- **Packaged JAR:** `fabric/build/libs/mcaicore-0.4.0-dev.jar`
- **JAR SHA-256:** `1888CD35C523EDFD61E7B3A75596EBAEA8E70CD38E779A67D6DE86B711280B23`
- **Untouched Surfaces:** `main`, `develop`, Codex audit worktree (`C:\Users\user\.codex\worktrees\execution-audit\minecraft-ai-core`), and the user's normal Minecraft profile were **not modified**.

---

## 2. Integrated Changes (Atomic Commit Chain `e50e592..651c55a`)

### Stage 1 — Ported Verified Audit Fixes & Telemetry (19 commits; `3f3af35` / `5a5509d` intentionally excluded)
- **Telemetry & Analyzers:** `0119b48` (`53a1593`), `a58a859` (`a370108`), `ebbc661` (`49d7c15`), `6eb73fc` (`bb6d4ce`), `a131692` (`74ed708`), `0259e93` (`c9a1c7f`) — `ExecutionTiming` around `control.runLocked(connectedTick)`, `tools/audit/flight.py`, `tools/audit/bench.py`, `tools/audit/geometry.py`, and holdout fixtures (`AuditControlAGameTest`, `AuditControlBGameTest`).
- **Confirmed Audit Fixes:** `15a4986` (`cf2b70c`), `58be23e` (`62c1b59`), `9a42497` (`154742c`), `20321de` (`04abd6b`), `d0c2dd8` (`3aea7d9`), `4dc74ea` (`99b4104`), `2256dff` (`b7db47a`), `4bcd6af` (`6337c2c`), `0760629` (`d9f0767`), `d5d44f2` (`e289734`), `5a8892f` (`2d3398e`), `20d5462` (`91640ec`), `1ddb075` (`5fc0793`).
- **Rejected Experiment Excluded:** `3f3af35` (early partial-route abort) was **not** ported.

### Stage 2 & Stage 3 — Priority Defect Fixes & Profiling (`2bea1fc..651c55a`)
1. `2bea1fc` — **D10 (P1):** Invalidate `NativeBaritoneNavigator.inspectPath` cache on `WorldKnowledgeStore.protectionRevision()` and `IPath` reference/length changes + unit test.
2. `f28333d` — **D01 (P0):** Split `ENVIRONMENTAL_RECOVERY_TIMEOUT` into `FOOD_RECOVERY_TIMEOUT[:detail]`, `GUARD_RECOVERY_TIMEOUT:<reason>`, and `ENVIRONMENTAL_RECOVERY_TIMEOUT`; add Guard hostile-retreat destination cooldowns + height/distance stall detection; fence `NativeBaritoneNavigator.clearStateAndCancel` and `FabricBaritonePort.cancelNativeGoal` against aborting active `GUARD` evacuation + unit tests.
3. `e66db69` — **D02 (P0):** Align local step bounds with global `HOME` radius (`withinStepOrHomeBound` allows inward return), enforce 6-block outbound excavation margin (`withinOutboundExcavationMargin`), seed `returnWaypoints` with `excavationTrail`, add underground staircase ascent fallback (`startExcavation(null, tick, home)`) in `returnHome`, and guard deeper descent return-food reserve + unit test.
4. `59c6d47` — **D08 (P1):** Separate continuous calculation wait (`calcWaitStartTick`) from active movement progress in `NativeBaritoneNavigator` (eliminating false `PLANNING_TIMEOUT` on long working approaches); add return-anchor cost (`combinedTargetScore`) to ore/vein ranking + unit tests.
5. `b197468` — **D03 (P1):** Keep `MAX_SAFE_NO_DAMAGE_DROP = 3` untouched; add pre-break 4+ block drop cliff check (`PickupTerrain.maxAdjacentDropDepth` / `requiresFlushStanceOrVerifiedExit`) requiring flush-adjacent stance or verified multi-step exit, plus safe 1-block-per-step `recoverDeepDropStaircase` fallback (or honest `PICKUP_FALL_TOO_DEEP_*` without free fall) + unit test.
6. `8ccdf82` — **D11 (P2):** Separate `firstCause`, `lastCause`, `primaryCause`, and `terminalCause` in `FailureCausalChain` / `MissionEnded` / `goal_terminal` (clearing step blocker on `STEP_COMPLETED`); inject real Git revision, full commit, and build hash into `mcaicore-build.properties` / `BuildMetadata` / `RunStarted` (removing hardcoded `e77ffc5`) + unit tests.
7. `c50e005` & `651c55a` — **D07 (P1):** Cap chunk scan budget to `0.5 ms` / `4` chunks per tick, pre-filter `oreCandidates` full raycast to top 32, emit `ExecutionTiming` phase breakdown (`sampleNs`, `guardNs`, `foodNs`, `goalNs`, `scanNs`), and optimize `ClientWorldProtection.inspectHarvestTarget` with per-tick verdict cache, regional entity/BE pre-check, zero-alloc `MutableBlockPos`, and natural non-structure block fast-path; refine `D02` descent return-food check to sprint-floor margin (`food - 6`).

---

## 3. Verification Summary (Commit `651c55a`, Zero Class Rebuilds During Client Runs)

- **Unit Tests:** **474 PASS, 1 skipped, 0 errors** (`core`: 229/1/0, `research-modules`: 46/0/0, `fabric`: 199/0/0).
- **`fast` GameTest (`build/audit-runs/fast-651c55a`):** 30/31 PASS; `worker-0` hit `D12` flake on `SpawnHomeRegressionGameTest` (raw log preserved verbatim, not masked).
- **Extra 4 Scenarios + `worker-0` Tail (`build/audit-runs/extra-and-w0-651c55a`):** **9/9 PASS** (`AuditWorksite`, `AuditQuarryProof`, `CanopyHome`, `HomeBoundary`, `SpawnHomeRegression`, `GatherMerge`, `PreviewLifecycle`, `ChunkResidency`, `PickupHandoff`).
- **Isolated Warm-Client `connectedTick` Budget (`<= 1.5 ms` p99):**
  - `7771402` (`11 099t`, **PASS**): `p50 = 0.2144 ms`, `p95 = 0.5085 ms`, **`p99 = 1.3868 ms`** (`<= 1.5 ms`).
  - `3241517` (`15 906t`): **`p99 = 1.0319 ms`**.
  - `4242424242` (`16 223t`): **`p99 = 1.1491 ms`**.
- **Natural Survival Dev Matrix (`ordinary=true`, Normal, 18 000 ticks, `--workers 1`, `mcaicore.flight=true`):** **1/5 PASS** (`7771402` PASS; see [BENCHMARKS.md](BENCHMARKS.md) and [REGRESSION_REPORT.md](REGRESSION_REPORT.md) for all 5 seeds).

---

## 4. Open / Unverified Items (Explicit)

1. **Natural Survival win rate (1/5 on dev matrix):**
   - `3241517`: reached step 18/20 (`ironPicks=1`, `diamonds=2`, `alive=true`), failed with `FOOD_RECOVERY_TIMEOUT:NO_REACHABLE_FOOD`. Needs sustainable underground/late-game food replenishment strategy without violating safety bounds.
   - `4242424242`: reached step 18/20, died at `Y=46` (`PLAYER_LIFE_CHANGED` / `CANCELLED_BY_GUARD`). Needs root-cause inspection of the fatal combat/fall event in `build/audit-runs/natural-4242424242-651c55a/worker-0/client.log`.
   - `2026121401`: hit 1200s wall-clock timeout during `Gather 1x coal` with elevated `connectedTick` (`p50 = 3.08 ms`, `p99 = 5.30 ms`). Needs targeted profiling of why forest/coal loop sustained 3–5 ms per tick.
   - `931625087`: failed early at step 11/20 (`2 952t`) with `INSUFFICIENT_RETURN_FOOD` (`food=14`, 59m from `HOME`) and `p99 = 3.91 ms` (early cobblestone quarry spike).
2. **Single-tick max spikes (~240–290 ms) during `Gather 3x cobblestone` quarry scan:** Although `p99 <= 1.5 ms` is met on long runs, `orderedQuarryOffsets` still produces 1–2 large spikes on initial quarry scan; time-slicing quarry candidate evaluation across ticks would eliminate these max spikes.
3. **`D12` (`SpawnHomeRegressionGameTest` precondition flake):** Reproduced in `build/audit-runs/fast-651c55a/worker-0/client.log` (`Expected unassigned canopy spawn with empty inventory`). Passed in `extra-and-w0-651c55a`. Likely ambient item pickup during `waitTicks(24)` before the precondition assertion; left untouched and logged verbatim.
4. **Unverified surfaces:** New blind seeds (intentionally reserved for Codex), physical OS keyboard/focus tests, remote Paper multiplayer server, and `-Xlog:gc` pause breakdown (GC logging was not added to `run_parallel.py` JVM args in this pass).

---

## 5. Build & Run Instructions

```powershell
$env:JAVA_HOME = 'C:\dev\tools\jdk-25.0.5.1+2'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
$env:PYTHONUTF8 = '1'
cd C:\Users\user\.gemini\antigravity\scratch\minecraft-ai-core-fundamental

# 1. Unit tests (all 3 modules)
.\fabric\gradlew.bat -p . test '-Porg.gradle.java.installations.paths=C:\Users\user\Documents\Codex\2026-11-19\v\work\c3-jdk21\jdk-21.0.13.1+2'
.\fabric\gradlew.bat -p research-modules test '-Porg.gradle.java.installations.paths=C:\Users\user\Documents\Codex\2026-11-19\v\work\c3-jdk21\jdk-21.0.13.1+2'
.\fabric\gradlew.bat -p fabric test jar gametestClasses

# 2. Fast GameTest suite (31 tests)
python tools/parallel-gametest/run_parallel.py --preset fast --workers 4 --stagger 3 --offline --out build/audit-runs/fast-run

# 3. Single isolated Natural Survival run with Flight telemetry
python tools/parallel-gametest/run_parallel.py --workers 1 --skip-build --tests NaturalValleyStressGameTest --jvm-prop mcaicore.flight=true --out build/audit-runs/natural-7771402 --timeout 1200
```

## 6. Evidence Paths (`651c55a`)
- `build/audit-runs/fast-651c55a/` (31-test `fast` run + verbatim `D12` log in `worker-0/client.log`)
- `build/audit-runs/extra-and-w0-651c55a/` (`9/9 PASS`: 4 extras + `worker-0` tail)
- `build/audit-runs/profile-7771402-651c55a/` (`7771402` **PASS**, isolated warm-client profile `p99 = 1.3868 ms`)
- `build/audit-runs/natural-3241517-651c55a/` (`3241517` FAIL `FOOD_RECOVERY_TIMEOUT:NO_REACHABLE_FOOD`, `p99 = 1.0319 ms`)
- `build/audit-runs/natural-2026121401-651c55a/` (`2026121401` TIMEOUT 1200s)
- `build/audit-runs/natural-4242424242-651c55a/` (`4242424242` FAIL `PLAYER_LIFE_CHANGED`, `p99 = 1.1491 ms`)
- `build/audit-runs/natural-931625087-651c55a/` (`931625087` FAIL `INSUFFICIENT_RETURN_FOOD`)

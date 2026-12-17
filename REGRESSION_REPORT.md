# Regression results

## Stabilization · 17 December 2026

**`research/codex-stabilization` · tested code `42bb75b`** · [Full verification report](docs/verification/42bb75b/README.md) · [Results JSON](docs/verification/42bb75b/results.json)

| Check | Result |
|---|---|
| Java | 573/573 across three modules, zero skips |
| Python | 11 replay/schema checks and one preset check passed |
| Fast, extra, full inventory | 31/31, 4/4, 1/1 |
| Milestones | 2/3 first pass. TNT acquired all three items but failed HOME selection. Both independent retries passed. |
| Natural Survival | 3/5 development, 2/2 former blind. No new blind draws. |
| Isolated 7771402 | PASS, 9,578 ticks, 1.1504 ms session p99 |
| Flight | 16/16 sealed and verified, including all three failed attempts |

[All controlled attempts](docs/verification/42bb75b/GAMETESTS.md) · [Natural mission evidence](docs/verification/42bb75b/BENCH.md) · [Open issues](KNOWN_ISSUES.md)

---

<details>
<summary>Historical record · 7ce4efb. The figures below belong to earlier builds.</summary>

## REGRESSION_REPORT.md — Minecraft AI Core (`research/fundamental-core-architecture`)

> **Verified Code Commit:** `7ce4efb6c67082aea888e04f750f4acdde2c28c4` (`7ce4efb`)
> **Packaged JAR:** `fabric/build/libs/mcaicore-0.4.0-dev.jar`
> **JAR SHA-256:** `2CDABC22B03FD1B22EE3841EA1E80F114B151F9530FDC3BD0B202CED923754F9`

---

## 1. Unit Test Verification (All 3 Modules on `7ce4efb`)

| Module | Codex Audit PASS | `651c55a` PASS | Current (`7ce4efb`) PASS | Skipped | Failures / Errors |
|---|---:|---:|---:|---:|---:|
| `core` | 228 | 229 | **229** | 1 | **0** |
| `research-modules` | 46 | 46 | **46** | 0 | **0** |
| `fabric` | 191 | 199 | **201** | 0 | **0** |
| **Total** | **465** | **474** | **476** | **1** | **0** |

Skipped test (pre-existing): `StageDPendingTest.replayedCommandIdMustReturnCurrentStateWithoutResettingCounters` in `core`.

---

## 2. Client GameTest Verification (`7ce4efb`)

| Suite | Directory | Result | Details |
|---|---|---:|---|
| `fast` (31 tests, 4 workers) | `build/audit-runs/fast-final-recheck` | **31/31 PASS** | All 4 workers passed in 315.3s (peakRSS 6168 MB), including `GuardMiningRecoveryGameTest`, `SpawnHomeRegressionGameTest`, `DiamondPickaxeFurnaceGameTest`, `HumanControlGameTest`, `BoundaryRefreshGameTest`, `MixedBoundaryGameTest`, `TerracePickupGameTest`, `LowCeilingPickupGameTest`. |
| Extra 4 scenarios (`AuditWorksite`, `AuditQuarryProof`, `CanopyHome`, `HomeBoundary`) | `build/audit-runs/extra-and-w0-651c55a` | **4/4 PASS** (verified on `651c55a`; untouched in `fbf6321..7ce4efb`) | — |
| Natural Survival matrix (5 dev seeds, `--workers 1`, `--skip-build`, `mcaicore.flight=true`) | `build/audit-runs/natural-*-7ce4efb` | **1/5 PASS** | `7771402` **PASS** (`9 769t`, `COMPLETED_CONFIRMED`, `delta=1`); `3241517` `TIMEOUT_1200S` (`food=20, reserve=10` at `Y=17`); `2026121401` `PLAYER_LIFE_CHANGED` (`Y=19`, `food=20`); `4242424242` `PLAYER_LIFE_CHANGED` (Skeleton at `Y=79`); `931625087` `STOPPED_WITHOUT_VERIFIED_ARRIVAL` (step 8/20). |

---

## 3. Exact Defect Status (`D01`–`D12`)

| ID | Priority | Status | Evidence & Notes |
|---|:---:|---|---|
| **D01** | P0 | **PARTIALLY FIXED (Timeout split, Guard stall/cooldown, subtask fencing & distant screened-cover priority implemented; Skeleton ranged-combat lethality remains open)** | `f28333d`, `77eee16`, `7ce4efb`: Split `ENVIRONMENTAL_RECOVERY_TIMEOUT`; 0 `hostile_route_failed` loops; `GuardMiningRecoveryGameTest` PASS; `3241517` survived 37 hostile episodes. However, Skeleton ranged combat still killed the player on `4242424242` (`Y=79`) and `2026121401` (`Y=19`). |
| **D02** | P0 | **PARTIALLY FIXED (Bounds alignment, underground ascent fallback, surface trail calibration & proactive diamond buffer implemented; `931625087` hit `STOPPED_WITHOUT_VERIFIED_ARRIVAL`)** | `e66db69`, `651c55a`, `77eee16`: `INSUFFICIENT_RETURN_FOOD` false positive on `931625087` eliminated; proactive surface food buffer kept `3241517` at `food=20, reserve=10` through tick 17 628; `7771402` returned to `HOME` in `9 769t`. |
| **D03** | P1 | **FIXED (Free-fall limit kept strictly at 3; 0-tick ledge loop fixed)** | `b197468`, `fbf6321`: Pre-break 4+ cliff check + safe multi-step staircase descent fallback + eliminated 0-tick `GOAL_ORE_APPROACH` loop when no distinct flush stance exists. |
| **D04** | P1 | **FIXED (Ported from Codex `2d3398e` / `e289734`)** | `5a8892f`, `d5d44f2`. |
| **D05** | P1 | **FIXED / PORTED (`b7db47a`, `6337c2c`, `d9f0767`)** | `2256dff`, `4bcd6af`, `0760629`. |
| **D06** | P1 | **FIXED / PORTED (`04abd6b`, `5fc0793`, `91640ec`)** | `20321de`, `20d5462`, `1ddb075`. |
| **D07** | P1 | **PARTIALLY FIXED (`p50` 0.20–0.27 ms on all 5 seeds; `p99 <= 1.5 ms` on `3241517` (`1.39 ms`), `1.53 ms` on `7771402`, `2.02–2.40 ms` on shorter runs with `204–291 ms` first-scan spikes)** | `c50e005`, `651c55a`, `fbf6321`: `2026121401` `p50` dropped 11.2× (`3.08 -> 0.27 ms`); `tickFindBestGatherBlock` & `seedLocalStoneQuarryHints` time-sliced. Remaining spikes occur on initial `Baritone` chunk-cache / `LocalReachabilityFilter` calls. |
| **D08** | P1 | **FIXED** | `59c6d47`: 0 `PLANNING_TIMEOUT` across all 10 Natural Survival runs (`651c55a` + `7ce4efb`). |
| **D09** | P1 | **FIXED / PORTED (`cf2b70c`, `62c1b59`, `3aea7d9`)** | `15a4986`, `58be23e`, `d0c2dd8`. |
| **D10** | P1 | **FIXED** | `2bea1fc`: `inspectPath` cache invalidated on `protectionRevision()` and `IPath` change. |
| **D11** | P2 | **FIXED** | `8ccdf82`: Separated `firstCause`/`lastCause`/`primaryCause`/`terminalCause` + real Git build metadata in `RunStarted`. |
| **D12** | P1 | **OPEN (Intermittent precondition flake; did not recur in `fast-final-recheck` 31/31)** | Reproduced in `fast-651c55a/worker-0/client.log`; passed cleanly in `fast-final-recheck` (`7ce4efb`). |

</details>

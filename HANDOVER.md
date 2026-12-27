# Stabilization handover

## Stabilization · 17 December 2026

**`research/codex-stabilization` · tested code `42bb75b`** · [Full verification report](docs/verification/42bb75b/README.md) · [Results JSON](docs/verification/42bb75b/results.json)

Keep this branch experimental. The [35 changes since `c6d7242`](docs/verification/42bb75b/COMMITS.md) cover canopy descent, HOME recovery, resource reserves, tick cost, authorized storage, armor, Nether return and combat. The [test workflow](REPRODUCTION.md) distinguishes first attempts from reruns.

1. Reproduce the canopy start on `4242424242`. HOME registration failed after 118 ticks even though the earlier canopy replay and both former blind seeds passed.
2. Review the fatal creeper encounter on `931625087` at tick 16,932. Mining and recovery consumed 8,194 and 1,841 ticks respectively.
3. Investigate `NO_SAFE_GOAL` after crafting three TNT. Preserve the first failure when evaluating the two successful repeats.
4. Repeat the development matrix and both former blind seeds after changes. Draw two fresh seeds only at 4/5 or better and 2/2. Keep the 18,000-active-tick limit and repeat the isolated timing check.
5. Check physical takeover during bow draw, rebound keys, OS focus and remote Paper before release acceptance.

---

<details>
<summary>Historical record · 7ce4efb. The figures below belong to earlier builds.</summary>

## HANDOVER.md — Minecraft AI Core (`research/fundamental-core-architecture`)

> **Date:** 2026-12-16
> **Status:** Targeted fix pass completed on `7ce4efb`. **Win rate on dev matrix is 1/5 PASS (below the 3/5 target for blind-seed testing); `RELEASE_ACCEPTANCE` is NOT claimed.**

---

## 1. Exact Version & Artifact Provenance

- **Active Branch:** `research/fundamental-core-architecture`
- **Worktree Path:** `C:\Users\user\.gemini\antigravity\scratch\minecraft-ai-core-fundamental`
- **Verified Code Commit (Full SHA):** `7ce4efb6c67082aea888e04f750f4acdde2c28c4` (`7ce4efb`)
- **Packaged JAR:** `fabric/build/libs/mcaicore-0.4.0-dev.jar`
- **JAR SHA-256:** `2CDABC22B03FD1B22EE3841EA1E80F114B151F9530FDC3BD0B202CED923754F9`
- **Untouched Surfaces:** `main`, `develop`, Codex audit worktree (`C:\Users\user\.codex\worktrees\execution-audit\minecraft-ai-core`), user Minecraft profile, and new blind seeds were **not modified**.

---

## 2. Targeted Fixes Added Since `651c55a` (`fbf6321..7ce4efb`)

1. `fbf6321` — **Eliminated `2026121401` 0-tick `GOAL_ORE_APPROACH` loop (14 316 iterations, `p50=3.08 ms -> 0.27 ms`) & time-sliced gather/quarry scans:**
   - In `UniversalGoalExecution.selectOrApproachOre`: never issue a `GOAL_ORE_APPROACH` leg containing `playerPt` when `needsCloserLedgeStance` blocks mining; defer or mine directly if no distinct flush-adjacent stance exists.
   - Time-sliced `tickFindBestGatherBlock` (`0.5 ms`/tick + nearest-chunk ordering + geometric lower-bound/ring pruning), `seedLocalStoneQuarryHints` (`0.4 ms`/tick), and `selectOrApproachOre` (`0.6 ms`/tick).
2. `77eee16` & `7ce4efb` — **Food calibration & distant Guard screened-cover survival:**
   - Calibrated surface `miningBudget` trail (`calibrateSurfaceTrail` when `climb <= 6`), widened `FoodSurvivalExecutor.supplyMargin()` to `food - 8` (sprint-safe margin), and added proactive surface food buffer (`>= 14`) before deep `IRON`-tier (diamond) steps in `UniversalGoalMission`.
   - Added `FabricWorldPort.preferScreenedCoverOverDistantHome` (`> 36m` or `|dy| >= 12`) + `takingExposedDamage` abort (`>= 15t` route age) + screened-cell sorting in `findHostileEscape`.

---

## 3. Verification Summary (`7ce4efb`)

- **Unit Tests:** **476 PASS, 1 skipped, 0 errors** (`core`: 229/1/0, `research-modules`: 46/0/0, `fabric`: 201/0/0).
- **`fast` GameTest (`build/audit-runs/fast-final-recheck`):** **31/31 PASS** (4 workers, 315.3s, zero flakes).
- **Natural Survival Dev Matrix (`--workers 1 --skip-build --jvm-prop mcaicore.flight=true`):** **1/5 PASS** (`7771402` **PASS** in **9 769 active ticks**, fastest verified run so far; `3241517` `TIMEOUT_1200S` with `food=20, reserve=10` and `p99=1.3918 ms`; `2026121401` `PLAYER_LIFE_CHANGED` at `Y=19` with `p50=0.2738 ms`; `4242424242` `PLAYER_LIFE_CHANGED` to Skeleton at `Y=79`; `931625087` `STOPPED_WITHOUT_VERIFIED_ARRIVAL` at step 8/20).

---

## 4. Open Blockers Before Blind-Seed Validation

1. **Skeleton ranged-combat lethality (`2026121401`, `4242424242`):** Both runs died to skeletons (`PLAYER_LIFE_CHANGED`) despite screened-cover prioritization — in open terrain/caves where Baritone cannot break LOS within 2–3 seconds, Guard needs a faster close-range tactical response (e.g., immediate strafe/block-cover or single-skeleton melee rush when within ~8 blocks instead of slow Baritone path calculation).
2. **`931625087` step 8/20 `STOPPED_WITHOUT_VERIFIED_ARRIVAL`:** Needs inspection of `build/audit-runs/natural-931625087-7ce4efb/worker-0/client.log` around tick 3 260 (why a workstation/approach leg stopped without retry).
3. **`3241517` 1200s wall-clock timeout:** Reached deep diamond mining (`Y=17`, `food=20, reserve=10`, 9 713 active ticks), slowed by 37 `HOSTILE_THREAT` suspensions.
4. **First-scan single-tick `max` spikes (`204–291 ms`) keeping short-run `p99` at `2.0–2.4 ms`:** Caused by initial `Baritone` chunk-cache warmup / `LocalReachabilityFilter` BFS spikes (`goalNs`).
5. **Unverified:** New blind seeds (untouched), physical OS keyboard/focus, remote Paper server, `-Xlog:gc`.

---

## 5. Evidence Paths (`7ce4efb`)
- `build/audit-runs/fast-final-recheck/` (**31/31 PASS**)
- `build/audit-runs/natural-7771402-7ce4efb/` (**PASS**, `9 769t`, `p99=1.5267 ms`)
- `build/audit-runs/natural-3241517-7ce4efb/` (`TIMEOUT_1200S`, `food=20`, `p99=1.3918 ms`)
- `build/audit-runs/natural-2026121401-7ce4efb/` (`PLAYER_LIFE_CHANGED` at `Y=19`, `p50=0.2738 ms`, `p99=2.2310 ms`)
- `build/audit-runs/natural-4242424242-7ce4efb/` (`PLAYER_LIFE_CHANGED` at `Y=79`, `p99=2.0156 ms`)
- `build/audit-runs/natural-931625087-7ce4efb/` (`STOPPED_WITHOUT_VERIFIED_ARRIVAL`, `p99=2.4016 ms`)

</details>

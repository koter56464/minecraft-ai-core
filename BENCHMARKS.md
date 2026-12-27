# Performance and navigation

## Stabilization · 17 December 2026

**`research/codex-stabilization` · tested code `42bb75b`** · [Full verification report](docs/verification/42bb75b/README.md) · [Results JSON](docs/verification/42bb75b/results.json)

One isolated client completed `7771402` with a diamond pickaxe at HOME. Flight was enabled and G1 logged 176 pauses. The maximum pause was 16.086 ms across the process lifetime.

| Phase | Samples | p50 ms | p95 ms | p99 ms | max ms |
|---|---:|---:|---:|---:|---:|
| connectedTick, active | 9,578 | 0.2342 | 0.6332 | 1.1363 | 15.6900 |
| connectedTick, session | 9,642 | 0.2353 | 0.6341 | 1.1504 | 42.1785 |
| goal, active | 9,578 | 0.0707 | 0.3441 | 0.7195 | 15.3153 |
| goal, session | 9,642 | 0.0704 | 0.3438 | 0.7195 | 40.7044 |

Whole-session p99 had 0.3496 ms to spare against 1.5 ms. No goal sample exceeded 100 ms. Treat this as a single successful run. M3 ran separately without game clients and reached 0.968 ms p99.

[Navigation, recovery, inventory and timing by run](docs/verification/42bb75b/BENCH.md) · [Measurement procedure](REPRODUCTION.md)

---

<details>
<summary>Historical record · 7ce4efb. The figures below belong to earlier builds.</summary>

## BENCHMARKS.md — Minecraft AI Core (`research/fundamental-core-architecture`)

> **Code Commit:** `7ce4efb6c67082aea888e04f750f4acdde2c28c4` (`7ce4efb`)
> **Built JAR:** `fabric/build/libs/mcaicore-0.4.0-dev.jar`
> **JAR SHA-256:** `2CDABC22B03FD1B22EE3841EA1E80F114B151F9530FDC3BD0B202CED923754F9`
> **Hardware:** Intel Core i5-14600KF, 32 GB RAM, NVIDIA RTX 5070 12 GB, Windows 11, JDK 25 (`25.0.5.1+2`)
> **Measurement Methodology:** `ExecutionTiming` around `control.runLocked(() -> connectedTick(client))` with per-phase nanosecond breakdown (`sampleNs`, `guardNs`, `foodNs`, `goalNs`, `scanNs`, `otherNs`), analyzed via `tools/audit/flight.py` and `tools/audit/bench.py` on **single isolated warm clients (`--workers 1 --skip-build --jvm-prop mcaicore.flight=true`)** with zero parallel builds or JVM contention.

---

## 1. Natural Survival Development Matrix (`7ce4efb`, `ordinary=true`, Normal, 18 000 active ticks)

All 5 runs executed sequentially, **1 isolated worker at a time (`--workers 1 --skip-build --jvm-prop mcaicore.flight=true`)**. New blind seeds were **not** touched (reserved for Codex).

| Run | Seed | Spawn | HOME | Result | Active ticks | Wall (s) | RSS (MB) | CPU (s) | Meters | Reqs | Revisits | Failed legs | conn p50 (ms) | conn p95 (ms) | conn p99 (ms) | conn max (ms) |
|---|---|---|---|:---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `7771402-7ce4efb` | `7771402` | `-12, 72, -8` | `-12, 72, -8` | **`PASS`** | **9769** | 511.9 | 2012 | 313.2 | 837.24 | 128 | 232 | 28 | 0.2171 | 0.5219 | 1.5267 | 278.8640 |
| `3241517-7ce4efb` | `3241517` | `232, 65, -28` | `232, 65, -28` | `TIMEOUT_1200S` | 9713 | 1200.2 | 2342 | 471.1 | 1294.35 | 103 | 373 | 36 | 0.2040 | 0.5573 | **1.3918** | 209.6055 |
| `2026121401-7ce4efb` | `2026121401` | `-7, 69, 2` | `-4, 72, 1` | `PLAYER_LIFE_CHANGED` | 8326 | 440.6 | 1910 | 278.8 | 450.70 | 247 | 240 | 38 | **0.2738** | 0.7047 | 2.2310 | 240.6668 |
| `4242424242-7ce4efb` | `4242424242` | `-5, 116, 9` | `-6, 113, 9` | `PLAYER_LIFE_CHANGED` | 4653 | 256.6 | 2048 | 243.4 | 650.50 | 32 | 71 | 9 | 0.2235 | 0.5756 | 2.0156 | 204.5232 |
| `931625087-7ce4efb` | `931625087` | `-64, 69, -70` | `-64, 69, -70` | `STOPPED_WITHOUT_VERIFIED_ARRIVAL` | 3260 | 185.7 | 1758 | 213.1 | 614.52 | 41 | 99 | 4 | 0.2271 | 1.0659 | 2.4016 | 290.8787 |

---

## 2. Comparison: `651c55a` vs `7ce4efb`

| Dimension | `651c55a` | `7ce4efb` | Delta / Verdict |
|---|---|---|---|
| `7771402` (`PASS`) active ticks / wall | 11 099t / 577.0s / 175 reqs | **9 769t / 511.9s / 128 reqs** | **-1 330t (-12.0%)**, -47 reqs, -49 revisits |
| `2026121401` CPU & progress | `p50=3.078 ms`, `p99=5.303 ms`, 1200s TIMEOUT on coal (14 316 0-tick loops) | **`p50=0.274 ms`**, `p99=2.231 ms`, reached step 18/20 (`Y=19`, `food=20`) | **11.2× p50 reduction**, 0-tick loop eliminated |
| `3241517` food survival | `FOOD_RECOVERY_TIMEOUT:NO_REACHABLE_FOOD` at step 18/20 | **`food=20, reserve=10`** at tick 17 628 (`Y=17`), survived 37 hostile episodes (`p99=1.392 ms`) | Food exhaustion eliminated; hit 1200s wall limit |
| `931625087` early failure & CPU | `INSUFFICIENT_RETURN_FOOD` (`food=14`), `p99=3.911 ms` | No `INSUFFICIENT_RETURN_FOOD`; `p99=2.402 ms`; failed `STOPPED_WITHOUT_VERIFIED_ARRIVAL` at step 8/20 | Return-food false positive eliminated |
| `4242424242` survival | Died to Skeleton at `Y=46` (step 18/20) | Died to Skeleton at `Y=79` (step 12/14, `food=17`) | Open ranged-combat lethality gap |
| `fast` GameTest suite | 30/31 (`D12` flake on `SpawnHomeRegression`) | **31/31 PASS** (315.3s, 4 workers) | Clean green sweep |

### Remaining Performance Note (`D07`)
- `p50` is now consistently **0.20–0.27 ms** across all 5 seeds (including `2026121401`).
- `p99 <= 1.5 ms` was met on `3241517` (`1.3918 ms`) and nearly met on `7771402` (`1.5267 ms`), while shorter/early-terminated runs (`4242424242`, `2026121401`, `931625087`) still showed `p99 = 2.02–2.40 ms` and single-tick `max = 204–291 ms` (caused by the first `Gather 3x oak_log` / `Gather 3x cobblestone` tick before `Baritone` chunk-cache warmup and `LocalReachabilityFilter` BFS spikes).

</details>

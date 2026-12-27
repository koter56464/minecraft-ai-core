# Parallel Isolated Fabric Client GameTest Runner

Minimal, zero-invasive parallel runner for Minecraft 26.3 Fabric Client GameTests.
Compiles `gametestClasses` **once** via Gradle, exports Fabric Loom's exact launch specification (`export-launch-spec.gradle`), and launches **1–4 fully isolated Minecraft Client GameTest JVMs** directly via Java `@argfile` without Gradle daemon contention, repo cloning, or edits to `fabric/build.gradle` / production bot code.

P0.3 defaults to four workers and the fast preset when no selection is given. Use a fresh output directory for each run. Each selected entrypoint is wrapped by a test-only Fabric language adapter. PASS requires an exact ordered START/DONE pair per class, no test errors, a zero process exit and no timeout. A completed class proves only its own assertions. The older benchmark below used process exits alone. Timers run during staggered launches. Cleanup owns and waits for each direct child JVM, including after a forced kill. A hard kill of the Python parent bypasses its cleanup. Only mcaicore.* properties are accepted. Use --skip-build only with unchanged compiled inputs.

## Stabilization selections

`fast` has 31 tests. The three `milestones` test armor from authorized storage, a Nether HOME return and TNT crafting after creeper combat. Full inventory and the four extra cases use explicit selections. These suites are independent of Natural Survival.

See the [build, hidden-desktop requirements and launch commands](../../REPRODUCTION.md) and [per-test outcomes](../../docs/verification/42bb75b/GAMETESTS.md). Worker directories isolate files. The stock runner does not create hidden Win32 desktops. Use a separate desktop launcher when running unattended.

## Isolation Model (Per Worker `worker-<i>`)

Each worker runs with completely separate runtime state under `<out>/worker-<i>/`:
- `run/` — isolated `cwd` (`saves/`, `config/`, `logs/`, `baritone/`, `mcaicore-flight/`, `options.txt`)
- `gametest-resources/` — isolated copy of gametest resources with a filtered `fabric.mod.json` containing only that worker's assigned `fabric-client-gametest` entrypoints
- `launch.cfg` — rewritten copy of Loom's `launch.cfg` pointing `fabric.classPathGroups` to `worker-<i>/gametest-resources`
- `tmp/` — isolated `-Djava.io.tmpdir`
- `jvm.args` — Java `@argfile` (avoids Windows 32 KB command-line limits)
- `client.log` — per-worker combined stdout/stderr

After completion, `<out>/summary.json` and `<out>/summary.md` record pass/fail, wall-clock duration, peak RSS (MB), and CPU seconds per worker.

---

## Ready-to-Use Commands for Astra (Windows PowerShell)

Run from the repository root:

```powershell
# 1. Full fast SP regression matrix (excl. NaturalDiamondPickaxe & AutonomyCapabilities) on 4 JVMs
python tools\parallel-gametest\run_parallel.py --workers 4 --preset fast --offline

# 2. Fast re-run after inspecting logs (no code changes -> skip 5s Gradle spec export)
python tools\parallel-gametest\run_parallel.py --workers 4 --preset fast --skip-build

# 3. Targeted P0.3 subset across 4 JVMs (explicit comma-separated list; also supports unregistered compiled GameTests)
python tools\parallel-gametest\run_parallel.py --workers 4 --offline --tests StationaryMiningGameTest,SurvivalBlockersGameTest,UniversalGoalRecoveryGameTest,FoodAcquisitionGameTest,GatherMergeGameTest,TerracePickupGameTest,HomeBoundaryGameTest,GuardTraversalGameTest

# 4. Regex filter (e.g. all Pickup / Mining / Food tests) on 4 JVMs
python tools\parallel-gametest\run_parallel.py --workers 4 --offline --cases "Pickup|Mining|Food"

# 5. Run with FlightJournal v2 enabled and custom output directory
python tools\parallel-gametest\run_parallel.py --workers 4 --preset fast --offline --jvm-prop mcaicore.flight=true --out fabric\build\parallel-gametest\p03-check

# 6. Standalone natural mission
python tools\parallel-gametest\run_parallel.py --tests NaturalDiamondPickaxeGameTest --offline --timeout 1800
```

> **Note on Java 25:** `run_parallel.py` automatically uses `JAVA_HOME` if it points to JDK 25, or falls back to the local JDK 25 installation before invoking Gradle. The exported spec pins the exact JDK 25 `java.exe` for all workers.

---

## Comparative Benchmark Results (1 vs 2 vs 4 Instances)

**Test host:** Intel Core i5-14600KF (14 cores / 20 threads), 31.8 GB RAM, Windows, JDK 25.0.5.1, `-Xmx2G`, `--stagger 1.5`, `--skip-build` (one-time incremental Gradle spec export: `5.0s`).

### A. 8-Test Diverse Subset (Apples-to-Apples Scaling)
Tests: `StationaryMiningGameTest`, `SurvivalBlockersGameTest`, `UniversalGoalRecoveryGameTest`, `FoodAcquisitionGameTest`, `GatherMergeGameTest`, `TerracePickupGameTest`, `HumanControlGameTest`, `PreviewLifecycleGameTest`.

| Workers | Result | Wall Time | Speedup vs 1w | Peak Combined RSS | Total CPU Time | Slowest Worker (Critical Path) |
| --- | --- | ---: | ---: | ---: | ---: | --- |
| **1 JVM** | **PASS (8/8)** | **241.4 s** | **1.00×** | 1,829 MB | 186.1 s | `worker-0`: 241.4 s (all 8 tests) |
| **2 JVMs** | **PASS (8/8)** | **171.7 s** | **1.41×** | 3,451 MB | 299.4 s | `worker-0`: 171.7 s (`StationaryMining` + 2 tests) |
| **4 JVMs** | **PASS (8/8)** | **106.4 s** | **2.27×** | 6,029 MB | 518.7 s | `worker-0`: 105.4 s (`StationaryMining` alone — Amdahl floor) |

### B. Historical Full Fast Matrix Validation (`--preset fast`, 26 Tests, 4 JVMs)

| Workers | Result | Wall Time | Sum of Worker Times | Peak Combined RSS | Per-Worker Durations |
| --- | --- | ---: | ---: | ---: | --- |
| **4 JVMs** | **PASS (26/26)** | **334.7 s (5m 35s)** | 899.1 s (~15 min seq.) | 6,178 MB | `w0`: 151.5 s, `w1`: 207.6 s, `w3`: 209.1 s, `w2`: 330.9 s |

All 26 original fast Single-Player Client GameTests — including `AiCoreGuiGameTest`, `OpenScreenAutonomyGameTest`, and `HumanControlGameTest` — passed concurrently with zero flakes or window-focus conflicts.

---

## Known Limitations & Operational Guardrails

1. **Single-Player Client GameTests only:**
   - `PaperRangeGameTest` connects to hardcoded `127.0.0.1:25773` (single shared Paper instance) and must NOT be sharded across workers sharing one server.
   - `BackgroundSprintProbe` checks real OS foreground window focus (`User32.FindWindow`) and must run standalone.
2. **Do not overlap two heavy matrices:** Never run two parallel GameTest matrices (or a 4-worker SP matrix + a live Paper benchmark) simultaneously when measuring performance or tick timings.
3. **Amdahl's Law floor:** Parallelism is bounded by the single longest test class in the selection (`StationaryMiningGameTest` ≈ 105 s; `NaturalDiamondPickaxeGameTest` ≈ 1,200 s). For fast iteration, use `--preset fast` (31 tests) and run `NaturalDiamondPickaxeGameTest` separately or with `--timeout 1800`.
4. **Memory & GPU init budget:** Each Minecraft 26.3 Client GameTest JVM uses ~1.4–1.9 GB peak RSS (`~6.2 GB` combined at 4 workers with `-Xmx2G`). Keep `--stagger 1.5` (seconds) so 4 GLFW/OpenGL contexts do not initialize in the exact same millisecond. Going above 4 workers on this machine is not recommended due to OpenGL context contention and diminishing returns.
5. **Disk space:** Worker `run/` directories remain under `<out>` for post-mortem log/journal inspection; remove old `fabric/build/parallel-gametest/*` folders periodically.

The fast preset now also runs SpawnHomeRegression, GuardMiningRecovery, MixedBoundary, LowCeilingPickup and BoundaryRefresh.
These exercise a replayed spawn, a controlled threat and a controlled resource boundary.
Count a natural mission only from a separate Natural run with its server postconditions.
The all preset covers registered entrypoints. Use --tests for the additional stress classes.

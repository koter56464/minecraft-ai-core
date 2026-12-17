# Stabilization verification · 17 December 2026

**Decision · Keep this branch experimental.** Use a disposable single-player world under supervision. The performance check passed, but two development missions failed and the TNT return was inconsistent. Merge into `develop` remains blocked.

| Build identity | Value |
|---|---|
| Branch | `research/codex-stabilization` |
| Tested code | [`42bb75baa0a3108149768e38aa16e57d81c4a3c7`](https://github.com/koter56464/minecraft-ai-core/commit/42bb75baa0a3108149768e38aa16e57d81c4a3c7) |
| Round base | [`c6d7242`](https://github.com/koter56464/minecraft-ai-core/commit/c6d72425e2ef49062edb6dcf5dca028d4796f891) |
| Platform | Minecraft Java 26.3, Fabric Loader 0.20.1, Fabric API 0.166.2+26.3, pinned Baritone 1.20.0-3-g5bb372ef |
| Artifact | `mcaicore-0.4.0-dev.jar` |
| SHA-256 | `9D04E3355AC4C5183C8FCC3720D3C76067C89AA90C27D9B68D9A99AA55AF4EF5` |
| Build check | Clean checkout. All 374 packaged mod classes matched the GameTest classpath. |

This snapshot describes the tested code revision. Later documentation commits have different Git IDs. The build embeds its revision, so a rebuild from another commit can have a different digest.

[Per-test results](GAMETESTS.md) · [Navigation and timing tables (Russian)](BENCH.md) · [Machine-readable results](results.json) · [Reproduction notes](../../../REPRODUCTION.md) · [Changes since the base](COMMITS.md)

## Build and regression tests

| Check | Passed | Failures / errors | Skipped |
|---|---:|---:|---:|
| core | 243 | 0 | 0 |
| research-modules | 47 | 0 | 0 |
| fabric | 283 | 0 | 0 |
| **Java total** | **573** | **0** | **0** |
| Python replay and schema | 11 | 0 | 0 |
| Python preset selection | 1 | 0 | 0 |

M3 ran before the game clients started. Two-creeper planning took 0.485 ms at p50, 0.865 ms at p95 and 0.968 ms at p99. M3 tests the research planner separately from the integrated client profile below.

| Mode A suite | First pass | What was verified |
|---|---:|---|
| `fast` | 31/31 | Includes the furnace-to-diamond chain and simulated F8/F9 in a furnace menu |
| Extra selection | 4/4 | AuditWorksite, AuditQuarryProof, CanopyHome and HomeBoundary |
| FullInventoryDiamond | 1/1 | Server checks both a protected inventory and successful pickup after making space |
| `milestones` | **2/3** | Armor and Nether passed. TNT failed on return. |
| Separate diagnostics | 2/2 | Historical canopy spawn replay and ShortAscentGameTest, a two-block pit |

The furnace chain passed three additional times. The canopy replay used an external diagnostic fixture at a previous spawn. It is separate from the empty-inventory Natural matrix. ShortAscentGameTest is compiled in the repository.

## Milestones

- **HomeChestFullDiamondArmorGameTest** started empty. The agent took one diamond and six logs from authorized home chests, mined 23 more diamonds and equipped all four armor pieces. The server checked the remaining chest contents.
- **NetherSafeHomeReturnGameTest** returned from 45 blocks away in 179 ticks in the Nether with lava, fire, drops and live magma cubes. This covers one controlled return to a registered HOME. General portal routing is still open.
- **CraftThreeTntCombatGameTest** started with eight durability points per worn iron piece, four steaks and 35 stacks of dirt. The authorized armory supplied a bow and 192 arrows and accepted nine redundant stacks. The fixture supplied no gunpowder or TNT. The checks cover creeper kills, harvesting sand, retained armor, three TNT, survival, HOME arrival and released control.

| TNT attempt | Outcome | Server evidence or failure |
|---|---|---|
| Preset | FAIL | Three TNT acquired. Return ended with `RETURN_HOME_ROUTE_FAILED:NO_SAFE_GOAL`. |
| Separate repeat 1 | PASS | 28 kills, 98 shots, 20 HP, 3 TNT at HOME |
| Separate repeat 2 | PASS | 28 kills, 100 shots, 20 HP, 3 TNT at HOME |

Both repeats used the same build after the isolated profile. The primary preset score remains 2/3.

## Natural Survival

Ordinary Survival, Normal difficulty, empty inventory, structures and mobs enabled, time and weather enabled, spawn radius 10, limit 18,000 active ticks. Each successful mission required a living player back at HOME and a confirmed diamond pickaxe on the integrated server. Functional runs used up to three concurrent clients. All game clients ran on hidden Win32 desktops with `--skip-build` and separate run directories.

| Cohort | Seed | Result | Server ticks | Break ticks | Recovery ticks | Distance (m) | Pickaxes |
|---|---|---|---:|---:|---:|---:|---:|
| A · development | `7771402` | PASS | 8225 | 4513 | 52 | 447.09 | 1 |
| A · development | `3241517` | PASS | 11599 | 5280 | 1123 | 1025.68 | 1 |
| A · development | `2026121401` | PASS | 10433 | 4722 | 1450 | 714.56 | 1 |
| A · development | `4242424242` | FAIL · no safe HOME on the canopy | 118 | 55 | 0 | 7.10 | 0 |
| A · development | `931625087` | FAIL · killed by a creeper | 16932 | 8194 | 1841 | 1402.04 | 0 |
| A · former blind | `1134905636248016745` | PASS | 8916 | 5461 | 114 | 372.93 | 1 |
| A · former blind | `3382160634631401811` | PASS | 12895 | 6696 | 1226 | 918.41 | 1 |
| B · isolated | `7771402` | PASS | 9578 | 5658 | 285 | 453.52 | 1 |

**Development 3/5. Former blind seeds 2/2.** The rule required at least 4/5 and both former blind seeds before drawing two new seeds. No new blind seeds were generated or run. The separate B run contributes no additional functional pass.

For `931625087`, the server recorded death at tick 16,932. The benchmark includes 16,931 active ticks. The other server and benchmark tick counts agree. Spawn position and entity behavior can vary between attempts on the same seed. The two failures warrant further work on safe canopy descent and creeper defense underground.

## Isolated profile

One worker on `7771402`, Flight enabled, `-Xlog:gc:file=gc.log`. JVM monitoring observed one game JVM. The mission passed in 9,578 ticks. The 1.5 ms budget applies to the p99 of connectedTick. It leaves 0.364 ms headroom on active ticks and 0.350 ms on the whole session. No goal tick exceeded 100 ms.

| Interval / phase | Samples | p50 ms | p95 ms | p99 ms | max ms |
|---|---:|---:|---:|---:|---:|
| Active · connected | 9578 | 0.2342 | 0.6332 | 1.1363 | 15.69 |
| Active · sample | 9578 | 0.0528 | 0.1151 | 0.1908 | 1.1889 |
| Active · guard | 9578 | 0.0474 | 0.1187 | 0.19 | 14.0138 |
| Active · food | 9578 | 0.0091 | 0.0214 | 0.0362 | 2.2185 |
| Active · goal | 9578 | 0.0707 | 0.3441 | 0.7195 | 15.3153 |
| Active · scan | 9578 | 0.0 | 0.0 | 0.3023 | 0.6422 |
| Active · reach | 9578 | 0.0 | 0.0 | 0.0 | 0.4202 |
| Session · connected | 9642 | 0.2353 | 0.6341 | 1.1504 | 42.1785 |
| Session · goal | 9642 | 0.0704 | 0.3438 | 0.7195 | 40.7044 |
| Process · GC pauses | 176 | 4.093 | 9.925 | 13.143 | 16.086 |

Scan and reachability are included in goal. GC covers the whole process including startup. Earlier builds varied with load and mission duration. On `701dce7` M3 measured 1.713 ms and 1.384 ms on a full repeat. A short failed B mission on that build measured 1.899 ms at p99. The current pass is one isolated sample.

## Flight verification

**16/16 journals passed** `tools/stage-a/verify.py`. All were sealed and closed with zero violations, zero open calls and exit code 0. A valid journal can record a failed mission. Flight was disabled for fast, the four extra cases and furnace repeats.

| Run | Events | Attempts | Verify |
|---|---:|---:|---|
| full | 1922 | 60 | PASS |
| milestones0 · TNT | 54715 | 7011 | PASS |
| milestones1 · armor | 29986 | 2208 | PASS |
| milestones2 · Nether | 3376 | 182 | PASS |
| canopy | 5703 | 174 | PASS |
| ascent | 1443 | 54 | PASS |
| combat1 | 58766 | 7474 | PASS |
| combat2 | 58891 | 7630 | PASS |
| A7771402 | 113853 | 10738 | PASS |
| A3241517 | 159035 | 13394 | PASS |
| A2026121401 | 136109 | 11683 | PASS |
| A4242424242 | 4000 | 151 | PASS |
| A931625087 | 228937 | 20861 | PASS |
| A1134905636248016745 | 123897 | 12402 | PASS |
| A3382160634631401811 | 175488 | 16043 | PASS |
| B7771402 | 134906 | 13265 | PASS |

The aggregate tables use the repository's `tools/audit/bench.py` calculations. A local adapter selected the new run folders and replaced historical report prose. The JSON contains summary data only. Raw Flight records, process logs, launch specs, world saves and local machine paths stay private.

## Control and safety review

Baritone executes movement. The client checks ownership and the active lease. Food, shield and bow share exclusive Use control. Simulated F8/F9 passed, while real keyboard takeover during bow draw, focus loss and remote Paper behavior remain unverified. Inventory changes from chest transfers and ammunition consumption do not prove mining.

The trusted local `submitExpedition` API binds an explicit order to specific loaded single chests near HOME. Each transfer checks the world, block entity, menu, name, stack limits and inventory delta. Unregistered containers remain protected. The prototype has no general chest catalog or expedition menu. Test it only in an isolated profile.

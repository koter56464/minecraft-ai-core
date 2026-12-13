# Known Issues & Open Limitations

Minecraft AI Core is an **early development prototype**. The list below summarizes active limitations, unverified environments, and open acceptance items. For exact local branch hashes and build digests, see [`docs/ACCEPTANCE_STATUS.md`](docs/ACCEPTANCE_STATUS.md).

## Active Limitations

- **Release Acceptance Open (`RELEASE_ACCEPTANCE`):** On `p0.2/execution-contracts`, hands-on Paper range `MANUAL_ACCEPTANCE` (`T01–T07, T11, T12`), loopback Paper 26.3 `PaperRangeGameTest` (`19/19` PASS), 12/12 SP GameTest suites, and all Java 21/25 unit suites pass (`READY_FOR_DEVELOP`; see [`docs/P02_INTEGRATION_READINESS.md`](docs/P02_INTEGRATION_READINESS.md)). `RELEASE_ACCEPTANCE` for `main` remains **open**.
- **Natural-World `diamond_pickaxe` + `HOME` 18,000-Tick Budget Open:** On `p0.2/execution-contracts`, `NaturalDiamondPickaxeGameTest` ran 18,072 ticks (~20 min) continuously from empty inventory with zero crashes or stuck loops — completing wood/stone/iron/furnace/smelting/`PROTECT_TOOL` recovery/furnace reuse/3 diamonds and reaching final Step 23/23 (`diamond_pickaxe`) — before hitting the 18,000-tick harness wall during late `FoodSurvival` preemption. Completing Step 23 + `HOME` within 18,000 ticks remains an open performance item.
- **Physical Human-in-the-Loop Acceptance Pending:** Automated Fabric Client GameTests verify simulated keyboard/mouse takeover, shield blocking across `F8`, fresh `F9` release, open-screen autonomy, and native GUI interactions. Hands-on verification with real physical devices — including rebound Attack/Use/Sneak keys against active `AGENT` and `GUARD` control, real OS Alt-Tab/focus changes, and physical GUI interactions — remains open.
- **Remote / High-RTT Paper Multiplayer Unverified:** Loopback Paper 26.3 (`127.0.0.1`) is verified by `PaperRangeGameTest` (`19/19` PASS, `HEURISTIC_MULTIPLAYER` mode), but remote Paper servers with real network RTT (>100 ms), third-party anti-cheat pacing, and `FOOD_PICKUP` `inventory_anomaly` log suppression remain unverified.
- **Experimental Branches Not Merged into `main`:** `develop` and `p0.2/execution-contracts` remain experimental branches. `main` stays on the verified baseline until acceptance gates are closed.
- **Single-Player Provenance Edge Cases:** Break-to-drop provenance correlation binds outgoing break actions to task tokens and prevents cross-task credit on delayed break delivery. Rare missing break-to-drop links and quarantined inventory deltas can still occur in field runs. If 4,096 outstanding mining actions fill the correlation queue, further mining receives no provenance credit until reconnect.
- **Baritone Cache Save Latency & CI Pin:** Pinning Baritone `1.20.0-3-g5bb372ef` resolved the post-main shutdown watchdog exit observed on earlier Baritone 1.20.0 builds, and the client invokes public Baritone cache save on disconnect. Save latency on very large world caches remains unmeasured. Upstream CI archives eventually expire, though the pinned source commit reproduces the exact binary (see [`fabric/libs/README.txt`](fabric/libs/README.txt)).
- **Planned Domains Not Yet Implemented:** Chest/storage indexing and offloading, dynamic runtime mod capability discovery, and autonomous Nether navigation are planned and not yet implemented.
- **Disabled Legacy Test:** One legacy replay unit test remains disabled in the domain test suite.

## Risk-Based Review Triggers

Routine iteration does not require formal arbitration. Changes touching any of the following areas require a focused risk review:
- Human Priority (`HUMAN > GUARD > AGENT > BARITONE`), `F8`/`F9` semantics, or input/focus handling (invalidates prior physical-input evidence).
- `SurvivalGuard` tick order or life-critical hazard handling.
- Baritone version upgrades, replacement, or client disconnect/shutdown behavior.
- Introducing any `mcaicore` thread, executor, shutdown hook, or network/LLM client.

## Historical Findings

Archived investigations from earlier prototype builds (including the resolved Baritone 1.20.0 release shutdown watchdog analysis and historical provenance modeling) are preserved in [`docs/archive/`](docs/archive/README.md) — see [`docs/archive/shutdown-verification.md`](docs/archive/shutdown-verification.md) and [`docs/archive/C3_J7_RELEASE_GATES.md`](docs/archive/C3_J7_RELEASE_GATES.md).

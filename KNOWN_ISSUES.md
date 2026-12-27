# Known Issues & Open Limitations

Minecraft AI Core is an **early development prototype**. The list below summarizes active limitations, unverified environments, and open acceptance items. For exact local branch hashes and build digests, see [`docs/ACCEPTANCE_STATUS.md`](docs/ACCEPTANCE_STATUS.md).

## Active Limitations

- **Release acceptance remains open.** See the [17 December report](docs/verification/42bb75b/README.md) for `42bb75b`. The [P0.2 review](docs/P02_INTEGRATION_READINESS.md) records earlier builds.
- **Natural Survival reached 3/5 on the development matrix.** `4242424242` failed to establish HOME on a canopy after 118 ticks. A creeper killed the player on `931625087` at tick 16,932. Both former blind seeds passed. The threshold for drawing new seeds remains unmet.
- **TNT return can fail after crafting.** The initial milestone obtained all three TNT but failed with `RETURN_HOME_ROUTE_FAILED:NO_SAFE_GOAL`. Two separate repeats passed. The fixture provides an authorized armory. It does not test acquiring the bow and ammunition from scratch.
- **Timing coverage is limited.** The isolated whole-session p99 reached 1.1504 ms on one successful mission. Concurrent functional runs do not establish isolated timing across other seeds.
- **Physical Human-in-the-Loop Acceptance Pending:** Automated Fabric Client GameTests verify simulated keyboard/mouse takeover, shield blocking across `F8`, fresh `F9` release, open-screen autonomy, and native GUI interactions. Hands-on verification with real physical devices — including rebound Attack/Use/Sneak keys against active `AGENT` and `GUARD` control, real OS Alt-Tab/focus changes, and physical GUI interactions — remains open.
- **Remote Paper remains unverified.** Tests cover a local Paper 26.3 range in `HEURISTIC_MULTIPLAYER` mode. High RTT (>100 ms), third-party anti-cheat pacing and `FOOD_PICKUP` `inventory_anomaly` log suppression remain open.
- **Experimental Prototype on `main` & Separate Branches:** `develop` and `feat/enchanted-diamond-kit` (`9498ccd`) have been merged into `main` as an experimental prototype while release acceptance remains open (`p0.2/execution-contracts` remains a separate unmerged experimental branch). `/mcaicore kit` is verified in controlled Survival GameTests (`EnchantingKitGameTest`); an uninterrupted empty-handed natural-seed full enchanted-kit run has not yet been executed.
- **Single-Player Provenance Edge Cases:** Break-to-drop provenance correlation binds outgoing break actions to task tokens and prevents cross-task credit on delayed break delivery. Rare missing break-to-drop links and quarantined inventory deltas can still occur in field runs. If 4,096 outstanding mining actions fill the correlation queue, further mining receives no provenance credit until reconnect.
- **Baritone Cache Save Latency & CI Pin:** Pinning Baritone `1.20.0-3-g5bb372ef` resolved the post-main shutdown watchdog exit observed on earlier Baritone 1.20.0 builds, and the client invokes public Baritone cache save on disconnect. Save latency on very large world caches remains unmeasured. Upstream CI archives eventually expire, though the pinned source commit reproduces the exact binary (see [`fabric/libs/README.txt`](fabric/libs/README.txt)).
- **Scope of storage and Nether support.** Only explicitly authorized single chests are eligible for planned transfers. Arbitrary storage discovery, portal handoffs and broad mod discovery remain open. The Nether test exercises a single dimension.
- **Manual combat checks remain open.** Verify real key takeover during bow draw, loss of focus and emergency stop with rebound keys. All 573 Java tests ran with zero skips.

## Risk-Based Review Triggers

Routine iteration does not require formal arbitration. Changes touching any of the following areas require a focused risk review:
- Human Priority (`HUMAN > GUARD > AGENT > BARITONE`), `F8`/`F9` semantics, or input/focus handling (invalidates prior physical-input evidence).
- `SurvivalGuard` tick order or life-critical hazard handling.
- Baritone version upgrades, replacement, or client disconnect/shutdown behavior.
- Introducing any `mcaicore` thread, executor, shutdown hook, or network/LLM client.

## Historical Findings

Archived investigations from earlier prototype builds (including the resolved Baritone 1.20.0 release shutdown watchdog analysis and historical provenance modeling) are preserved in [`docs/archive/`](docs/archive/README.md) — see [`docs/archive/shutdown-verification.md`](docs/archive/shutdown-verification.md) and [`docs/archive/C3_J7_RELEASE_GATES.md`](docs/archive/C3_J7_RELEASE_GATES.md).

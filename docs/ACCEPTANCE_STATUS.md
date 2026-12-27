# Acceptance and branch status

## Planner update · 27 December 2026

`main` was merged with `develop` at `7c0b7d9` (NEON-97 planner fixes: `NativeBaritoneNavigator` sealed water-overhang barrier cache and time-sliced fail-open `ReachableComponentSolver`, build `neon97i`, SHA-256 `b21a3d2b0890278db21a15060e67e12dd72fad14904e65d04154194488063df0`). Verification on `7c0b7d9` passed 434/434 unit tests, 25/25 Flight checks, and `DiamondToolsGameTest` B and K. Overall release acceptance remains open.

## Enchanted diamond kit · 27 December 2026

`feat/enchanted-diamond-kit` (`9498ccd`) was merged into `main` and `develop`. Final build `neon97t` (SHA-256 `6807cd0b53f428a0636e578abd84da19ae8cb4ad74e191d36c9854f27b921860`, 421 classes) passed 438/438 unit tests. Three controlled Survival `EnchantingKitGameTest` scenes passed (`kit_full5` and `kit_place_xp5` on `neon97s`, SHA-256 `c82c10dfd99b46a67d393750f05b80ee7a0eac84a3cd1b3ef1032a5cd09b9260`; `kit_obs_cow6` and four NEON-97 regressions `flood_k1`/`sealed_k1`/`pool_k1`/`drop_k1` on `neon97t`, differing only in `ObsidianHarvester.java`, all `verifyOk=true`, `gaps=0`, `hurt=0`). An uninterrupted empty-handed natural-seed full enchanted-kit run and overall release acceptance remain open.

## Stabilization · 17 December 2026

**`research/codex-stabilization` · tested code `42bb75b`** · [Full verification report](verification/42bb75b/README.md) · [Results JSON](verification/42bb75b/results.json)

**Decision · Keep experimental.** The server confirmed 3/5 development missions and 2/2 former blind missions. New blind runs required at least 4/5 development passes. The initial milestones score was 2/3 and both TNT repeats passed. [Known issues](../KNOWN_ISSUES.md) include physical takeover and remote Paper.

| Evidence | Result |
|---|---|
| JAR | `mcaicore-0.4.0-dev.jar` |
| SHA-256 | `9D04E3355AC4C5183C8FCC3720D3C76067C89AA90C27D9B68D9A99AA55AF4EF5` |
| Automated checks | Java 573/573, Python 12/12, zero skips |
| Controlled suites | Fast 31/31, extra 4/4, full inventory 1/1 |
| Isolated profile | PASS, 1.1504 ms session connectedTick p99 and 40.7044 ms maximum goal |
| Flight | 16/16 journals verified |

[GameTest ledger](verification/42bb75b/GAMETESTS.md) · [Reproduction](../REPRODUCTION.md) · [Code history](verification/42bb75b/COMMITS.md)

---

<details>
<summary>Historical record · 13 December 2026. The figures below belong to earlier builds.</summary>

## Acceptance & Local Branch Status

Snapshot taken on 2026-12-13. The P0.2 entries identify the tested code separately from the documentation checkpoint.

**Source of Truth:** Verified local Git commits, build outputs, test reports, Fabric Client GameTest logs, and Modrinth profile artifacts.

This ledger tracks current local branches, verified artifacts, automated test results, and open physical acceptance items. Historical early-prototype records are preserved in [`docs/archive/`](archive/README.md) (including [`docs/archive/C3_J7_RELEASE_GATES.md`](archive/C3_J7_RELEASE_GATES.md) and [`docs/archive/OVERNIGHT_REPORT.md`](archive/OVERNIGHT_REPORT.md)).

## 1. Branch & Artifact Matrix

| Branch | HEAD | Built JAR SHA-256 (`mcaicore-0.4.0-dev.jar`) | Verification Scope | Overall Status |
| --- | --- | --- | --- | --- |
| `main` | `57da5a5` | Historical baseline | Local and remote branch identity checked. No new release or revalidation of this branch. | **UNCHANGED** |
| `fix/c4-survival-regressions` | `12d9b8e` | *(C4 survival baseline)* | Clean build, domain & Fabric tests, C4 background/open-screen/sprint GameTests passed. | **VERIFIED_INTEGRATION_TARGET** *(pending physical acceptance)* |
| `dev/integrated-local` | `21dd256` | `d1c132eaa989df3c3fc0bdf55e35e828ee8fa667f41a393d8120b0d61bfcba76` | Clean domain (189 tests: 0 failed, 1 skipped) + Fabric (115 tests: 0 failed) + all 10/10 Client GameTests passed on Dec 10. | **AUTOMATED_VERIFIED_LOCAL_INTEGRATION** |
| Previous `develop` | `8a4e891` | Historical | Pre-integration baseline. The natural diamond pickaxe and HOME outcome was already open. | **BASELINE** |
| `p0.2/execution-contracts` | `8ffdb68` | `19168da80ff16f769dc8d3eed587adfcbed86448824e8e64bc4facb3437d9e49` | Submitted build. The old regression evidence spans revisions. | **REVIEWED_INPUT** |
| `develop` | `13dd5d3` code plus this ledger | `576272c50c8b7127ed3ba268a7bf95e4de2299eddc53324a884f504c12130631` | [P0.2 evidence by revision](P02_INTEGRATION_READINESS.md). Natural Survival and release acceptance remain open. | **EXPERIMENTAL_DEVELOP** |

## 2. Installed Modrinth Profile State

- **Profile:** `Minecraft AI Core - C4 Baritone`
- **Installed Mods:**
  - `mcaicore-0.4.0-dev.jar` with observed SHA-256 `a97f627470159ed6c2c5bfc1d2079b867e91b26c51014b3549c90a38d7bd966f`. The installed C4 file differs from the older ledger. Its exact source revision was not established.
  - `baritone-api-fabric-1.20.0-3-g5bb372ef.jar`
  - `fabric-api-0.166.2+26.3.jar`
  - `mcpfabric-0.10.0+26.3.jar`
- The P01 Paper profile retains `7360eeadef087ab6d127c6a361efb965305136a1d0231ece16d59509740f74e6`. P02 Paper retains the submitted `19168da8…` build. The reviewed `576272c5…` build was tested in disposable environments. Profile changes require owner authorization.

## 3. Verification Scope Summary

### Controlled & Automated Verification Completed
- **Integration Baseline (`dev/integrated-local` `21dd256`):**
  - Java 21 domain suite (189 tests: 0 failed, 1 skipped) + Java 25 Fabric unit suite (115 tests: 0 failed) + 10/10 Client GameTests (`AutonomyCapabilitiesGameTest`, `AiCoreGuiGameTest`, and all 8 baseline C3/C4/Human GameTests).
- **P0.2 experimental integration**
  - Domain 208 passed and one legacy skip. Fabric 173 passed. Ten offline replay tests passed.
  - On `7b4eefa`, Paper had 19/19 expected outcomes with 12 heuristic goals, six negative controls and one unconfirmed food completion. The full log includes one F8 cleanup ABORT. Singleplayer passed 11 selected classes with 18 strict goal successes.
  - Subsequent checks covered lost drops, batches, V5B, delayed food, supported stone contact, workstation retrace, terrace pickup and Paper T03. See the [build and scenario ledger](P02_INTEGRATION_READINESS.md) for precise coverage.
  - Hands-on marks were recorded on `828480a`, `c0bfe8a` and `e49c67f`. No final-build manual sign-off or release acceptance is claimed.
- **Natural-Survival & Food Branch (`4c926d6` → `dc29e3b`):**
  - On `4c926d6`: `AutonomyCapabilitiesTest` + `NativeBaritoneNavTest` (24 Fabric unit tests), `StageC2SurvivalGuardTest` (8 domain tests), and focused live GameTests (`UniversalGoalRecoveryGameTest`, `BuriedResourceReturnGameTest`) passed.
  - On `dc29e3b`: Fabric `build` (full Fabric unit test suite) and 40 targeted unit tests (`FoodSurvivalTest`, `NativeBaritoneNavTest`, `AutonomyCapabilitiesTest`, `AiCoreConfigAndGuiTest`) passed, covering food HUD summary, `UniversalGoalMission` suspension/resume persistence, and `HUMAN_MANUAL_INPUT` → explicit goal release without weakening `F8` emergency stop.

### Natural-World Observations & Unresolved / Open Items
1. **Natural Survival remains open.** The last consistent Fabric run cancelled on food recovery at 7,298 ticks. Ordinary Survival stopped at 20 ticks without a safe HOME. Earlier acquisition and return in the consistent fixture at 12,903 ticks used another build. The investigation found both planning limitations and recovery defects. The original 18,000-tick budget still applies.
2. **Physical Human Priority & Rebinds:** Physical keyboard/mouse Attack, Use, and Sneak (including rebound keys) revoking active `AGENT` and `GUARD` control.
3. **Physical Shield Block Across F8 & OS Focus / Alt-Tab:** Real-device shield blocking across `F8` and genuine OS window focus transitions.
4. **Physical GUI Acceptance:** Real mouse/keyboard interaction with `AiCoreGuiScreen` (`K` / `/mcaicore gui`) during an active mission.
5. **Remote Paper verification remains open.** The local Paper 26.3 results cover loopback only. Real RTT above 100 ms and third-party anti-cheat plugins remain unverified.

## 4. Merge & Release Authorization Policy

- No branch merges into `fix/c4-survival-regressions` or `main` and no remote `git push` occur without explicit owner approval.
- Acceptance of future features is determined by deterministic automated test + GameTest evidence plus targeted risk-based review (and hands-on physical verification only when input/focus/UI ergonomics are affected).

</details>

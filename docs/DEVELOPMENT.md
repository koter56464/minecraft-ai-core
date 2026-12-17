# Developer Guide

For `research/codex-stabilization`, start with the [build and verification workflow](../REPRODUCTION.md) and [results for `42bb75b`](verification/42bb75b/README.md). Core and `research-modules` target Java 21. Fabric uses JDK 25. Run M3 without game clients, then reuse the exported launch spec for all client checks.

This guide covers building Minecraft AI Core from source, running automated tests and live Minecraft 26.3 Fabric Client GameTests, and contributing cleanly under the project's engineering policies.

For supervised gameplay tests in a disposable world, see [Manual Test Runner](MANUAL_TEST_RUNNER.md).

## 1. Toolchains & Dependencies

- **JDK 21:** Builds and tests the pure Java 21 domain module (`src/main`, `src/test`).
- **JDK 25:** Builds and tests the Minecraft 26.3 Fabric module (`fabric/`), including live Client GameTests.
- **Gradle:** Wrapper selects **Gradle 9.8.1** with **Fabric Loom 1.19.x** (resolved `1.19.7`).
- **Pinned local JARs:** Place the required Fabric dependency JARs in `fabric/libs/` and verify their SHA-256 digests as documented in [`fabric/libs/README.txt`](../fabric/libs/README.txt). The Gradle `verifyBaritone` task enforces the pinned Baritone digest automatically.

## 2. Repository Structure

```text
.
├── src/main/java/dev/mcaicore/          # Pure Java 21 domain logic (zero Minecraft/Fabric imports)
│   └── autonomy/                        # (feat/autonomous-capabilities) Planner, recipes, safety policies
├── src/test/java/dev/mcaicore/          # Fast deterministic domain JUnit tests
├── fabric/
│   ├── src/main/java/dev/mcaicore/      # Optional integrated-server provenance mixins
│   ├── src/client/java/dev/mcaicore/    # Fabric client adapters, Baritone integration, commands, GUI
│   ├── src/test/java/dev/mcaicore/      # Fabric unit tests (config, Baritone scope, autonomy, Guard)
│   └── src/gametest/java/dev/mcaicore/  # Live Minecraft 26.3 Fabric Client GameTests
├── docs/                                # Active public & technical documentation
│   └── archive/                         # Preserved historical engineering records
└── tools/                               # Optional PowerShell helpers (MCP planner & evidence scripts)
```

## 3. Build & Test Commands

Run from the repository root (use `.\fabric\gradlew.bat` on Windows PowerShell):

```sh
# 1. Pure Java 21 domain build & unit tests (JAVA_HOME = JDK 21)
./fabric/gradlew -p . clean build

# 2. Fabric mod JAR, unit tests, and GameTest compilation (JAVA_HOME = JDK 25)
./fabric/gradlew -p fabric clean build gametestClasses

# 3. Live Minecraft 26.3 Fabric Client GameTest suite (JAVA_HOME = JDK 25)
./fabric/gradlew -p fabric runClientGameTest
```

### Build Outputs
- **Playable Mod JAR:** `fabric/build/libs/mcaicore-<version>.jar`
- **Sources JAR (for IDE/source browsing only):** `fabric/build/libs/mcaicore-<version>-sources.jar`
- **Client GameTest run directory:** Disposable profile under `fabric/build/run/clientGameTest/` (cleaned automatically between runs).

## 4. Engineering Guidelines

See [`AGENTS.md`](../AGENTS.md) for the complete active policy. Key expectations for every change:

1. **Keep domain logic pure:** Put planning, scoring, state machines, and safety policies in pure Java 21 under `src/main/java/dev/mcaicore` whenever possible so they run in milliseconds with deterministic JUnit tests.
2. **Client-side & Paper-safe runtime:** Use vanilla client APIs/packets (`handleContainerInput`, `useItemOn`, loaded chunk inspection, Baritone API) and verify real observed state before crediting completion. Never rely on privileged server APIs or unconfirmed action outcomes.
3. **Reuse first & verify licenses:** Prefer mature compatible upstream APIs (Fabric API, Baritone, vanilla Minecraft) over reimplementations. Verify license compatibility (`MIT` / `Apache-2.0` / `LGPL-3.0`) and never copy unlicensed or All-Rights-Reserved code.
4. **Preserve mandatory safety invariants:** Human Priority (`HUMAN > GUARD > AGENT > BARITONE`), unconditional `F8` stop, non-resuming `F9` release, `SurvivalGuard` independence, structure protection, clean JVM shutdown, and zero unmanaged threads.
5. **Risk-based review:** Routine changes are accepted via deterministic builds, unit tests, and GameTests. Flag changes touching input/focus handling, `ControlManager`, `SurvivalGuard`, Baritone upgrades/lifecycle, or new threads/network clients for focused risk review.

# REPRODUCTION.md — Exact Build, Test & Benchmark Reproduction Guide

All commands below assume **Windows PowerShell 5.1** on the workstation (`JDK 25` at `C:\dev\tools\jdk-25.0.5.1+2`, `JDK 21` toolchain at `C:\Users\user\Documents\Codex\2026-11-19\v\work\c3-jdk21\jdk-21.0.13.1+2`).

---

## 1. Checkout & Verify Exact Branch / HEAD / JAR

```powershell
Set-Location 'C:\Users\user\.gemini\antigravity\scratch\minecraft-ai-core-fundamental'
git status -sb
git rev-parse HEAD
# Expected code commit: 63b2d02be6fdcaf238985de9542a9f73c799a035 (plus final docs commit on top; see HANDOVER.md)
(Get-FileHash 'fabric\build\libs\mcaicore-0.4.0-dev.jar' -Algorithm SHA256).Hash
# Expected JAR SHA-256: 3BCCC89C067B3216340654F97154A54C78B5CBDBC3B089DDEB4EEAA96FD3E550
```

---

## 2. Build & Run All 3 Unit Test Suites (457 Passed, 1 Skipped)

```powershell
$env:JAVA_HOME = 'C:\dev\tools\jdk-25.0.5.1+2'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
Set-Location 'C:\Users\user\.gemini\antigravity\scratch\minecraft-ai-core-fundamental'

# 1) Root core domain tests (226 passed, 1 skipped)
.\fabric\gradlew.bat -p . test --offline --no-daemon "-Porg.gradle.java.installations.paths=C:\Users\user\Documents\Codex\2026-11-19\v\work\c3-jdk21\jdk-21.0.13.1+2"

# 2) Research modules M2/M3 & crater performance tests (46 passed)
.\fabric\gradlew.bat -p research-modules test --offline --no-daemon "-Porg.gradle.java.installations.paths=C:\Users\user\Documents\Codex\2026-11-19\v\work\c3-jdk21\jdk-21.0.13.1+2"

# 3) Fabric unit tests (185 passed) + production JAR + GameTest classes
Set-Location 'C:\Users\user\.gemini\antigravity\scratch\minecraft-ai-core-fundamental\fabric'
.\gradlew.bat test build gametestClasses --offline --no-daemon
```

---

## 3. Run Parallel Client GameTests (4 Isolated JVMs)

### 3.1 Fast Integration Matrix (31 Tests)
```powershell
$env:JAVA_HOME = 'C:\dev\tools\jdk-25.0.5.1+2'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
Set-Location 'C:\Users\user\.gemini\antigravity\scratch\minecraft-ai-core-fundamental'
python tools\parallel-gametest\run_parallel.py --workers 4 --stagger 4.0 --offline --preset fast
```

### 3.2 Natural Survival Diverse & Diamond Pickaxe Validation (`ordinary=true` + FlightJournal)
```powershell
$env:JAVA_HOME = 'C:\dev\tools\jdk-25.0.5.1+2'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
Set-Location 'C:\Users\user\.gemini\antigravity\scratch\minecraft-ai-core-fundamental'

# Diverse unseen ordinary Survival missions (furnace + iron_pickaxe)
python tools\parallel-gametest\run_parallel.py --workers 2 --stagger 4.0 --offline --timeout 900 --jvm-prop mcaicore.flight=true --tests NaturalUnseenFurnaceGameTest,NaturalUnseenIronPickaxeGameTest

# Unseen ordinary diamond pickaxe + consistent baseline
python tools\parallel-gametest\run_parallel.py --workers 2 --stagger 4.0 --offline --timeout 1500 --jvm-prop mcaicore.flight=true --tests NaturalDiamondPickaxeGameTest,NaturalUnseenDiamondAGameTest
```

---

## 4. Extract Tick Telemetry (`p50 / p95 / p99`) from `FlightJournal`
Run the saved analysis scripts against any output folder containing `worker-*/run/mcaicore-flight/`:
- `C:\Users\user\.gemini\antigravity\brain\66b23e48-c506-497d-8808-c08e2664ec40\scratch\analyze_wave.py`
- `C:\Users\user\.gemini\antigravity\brain\66b23e48-c506-497d-8808-c08e2664ec40\scratch\extract_flight_metrics.py`
- `C:\Users\user\.gemini\antigravity\brain\66b23e48-c506-497d-8808-c08e2664ec40\scratch\count_unit_tests.py`

---

## 5. Hygiene Check Before/After Runs
Verify no stray Minecraft/Gradle JVM processes remain:
```powershell
Get-Process java -ErrorAction SilentlyContinue | Select-Object Id, ProcessName, WorkingSet64
```

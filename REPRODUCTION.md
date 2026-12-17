# Reproducing stabilization checks

[17 December results](docs/verification/42bb75b/README.md) · [Per-test outcomes](docs/verification/42bb75b/GAMETESTS.md) · [Earlier workflow](https://github.com/koter56464/minecraft-ai-core/blob/42bb75baa0a3108149768e38aa16e57d81c4a3c7/REPRODUCTION.md)

Use the tested source `42bb75baa0a3108149768e38aa16e57d81c4a3c7` in a clean, isolated checkout. The following PowerShell commands use the default build directories. The recorded run redirected Fabric output to `fabric/build/round3f` with a local Gradle init script. The JAR embeds revision metadata. Record the checksum for each build.

## Build before opening any game clients

Use JDK 25 as `JAVA_HOME` with the Java 21 toolchain discoverable by Gradle. Place pinned dependencies as described in [fabric/libs/README.txt](fabric/libs/README.txt). The recorded build used a populated offline cache. Run M3 without any game JVMs.

```powershell
$gradle = '.\fabric\gradlew.bat'
$spec = Join-Path $PWD 'fabric\build\tmp\client-gametest-spec.json'
$export = Join-Path $PWD 'tools\parallel-gametest\export-launch-spec.gradle'
python -B -m unittest discover -s tools/stage-a -p test_replay.py
if ($LASTEXITCODE) { throw 'Replay or schema check failed' }
python -B -m unittest discover -s tools/parallel-gametest -p test_milestones.py
if ($LASTEXITCODE) { throw 'Preset check failed' }
foreach ($module in '.', 'research-modules', 'fabric') {
    $extra = @()
    if ($module -eq 'fabric') {
        $extra = @('-I', $export, "-Dmcaicore.specOut=$spec", 'exportClientGameTestSpec')
    }
    & $gradle -p $module --offline --no-daemon --max-workers=3 --rerun-tasks build @extra
    if ($LASTEXITCODE) { throw "Build failed in $module" }
}
Get-FileHash fabric/build/libs/mcaicore-0.4.0-dev.jar -Algorithm SHA256
Select-String -Path 'research-modules/build/test-results/test/*PostBlastCraterPerformanceExperimentTest.xml' -Pattern 'M3 two-creeper'
```

Check each module's `build/test-results/test/TEST-*.xml` for failures, errors and skips. The recorded build also compared all 374 packaged mod classes to the compiled client classpath. Preserve the same class files throughout both modes.

## Mode A · functional checks

The [runner](tools/parallel-gametest/README.md) uses separate worker directories. **Run the commands below from a hidden Win32 desktop** or wrap the runner with a launcher that assigns the game processes to one. The local verification used an external Win32 wrapper. The repository runner alone can show windows on the current desktop. Do not use a normal player profile.

```powershell
$runner = 'tools/parallel-gametest/run_parallel.py'
if (!(Test-Path -LiteralPath $spec -PathType Leaf)) { throw 'Missing launch spec' }
$run = Join-Path $PWD ('fabric/build/verification-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
$base = @('--skip-build','--spec',$spec)
$flight = @('--jvm-prop','mcaicore.flight=true')
python -B $runner @base --workers 3 --stagger 4 --timeout 2100 --preset fast --jvm-prop mcaicore.flight=false --out "$run/fast"
python -B $runner @base --workers 3 --stagger 4 --timeout 2100 --tests 'AuditWorksiteGameTest,AuditQuarryProofGameTest,CanopyHomeGameTest,HomeBoundaryGameTest' --jvm-prop mcaicore.flight=false --out "$run/extra"
python -B $runner @base @flight --workers 1 --tests FullInventoryDiamondGameTest --out "$run/full"
python -B $runner @base @flight --workers 3 --stagger 4 --timeout 1500 --preset milestones --out "$run/milestones"
python -B $runner @base @flight --workers 1 --tests ShortAscentGameTest --out "$run/ascent"
```

Keep each summary and worker log, including failures. For a repeat use a fresh output folder and `--workers 1 --tests CraftThreeTntCombatGameTest` with Flight, or `--workers 1 --tests DiamondPickaxeFurnaceGameTest` without Flight. The additional historical canopy replay used an external diagnostic fixture unavailable in this checkout.

Each Natural entrypoint calls the ordinary Survival fixture. The example runs serially. The original matrix ran up to three independent one-worker jobs concurrently. Record the server marker `NATURAL_DIAMOND_PICKAXE_PASSED`, seed, `ordinary=true`, living player, inventory and HOME return. Keep Normal difficulty and 18,000 active ticks. The runner timeout is in wall-clock seconds.

```powershell
$cases = [ordered]@{
    '7771402' = 'NaturalValleyStressGameTest'
    '3241517' = 'NaturalHillStressGameTest'
    '2026121401' = 'NaturalForestSeedStressGameTest'
    '4242424242' = 'NaturalSecondSeedStressGameTest'
    '931625087' = 'AuditControlAGameTest'
}
foreach ($seed in $cases.Keys) {
    python -B $runner @base @flight --workers 1 --timeout 2100 --tests $cases[$seed] --out "$run/A$seed"
}
foreach ($seed in '1134905636248016745','3382160634631401811') {
    python -B $runner @base @flight --workers 1 --timeout 2100 --tests NaturalSeedGameTest --jvm-prop "mcaicore.test.seed=$seed" --out "$run/A$seed"
}
```

Only draw two unused blind seeds after at least four of the first five and both former blind seeds pass. Use the same `NaturalSeedGameTest` invocation for each new draw. The recorded 3/5 score stopped the draw.

## Mode B · isolated performance

Wait for all other game clients and Gradle JVMs to exit. Keep one client on a hidden desktop. Use the same spec with GC logging added to JVM arguments. Keep the original spec intact.

```powershell
$gcSpec = Join-Path $run 'gc-spec.json'
python -B -c "import json,sys,pathlib as p; s=json.loads(p.Path(sys.argv[1]).read_text(encoding='utf-8')); s['jvmArgs'].append('-Xlog:gc:file=gc.log'); p.Path(sys.argv[2]).write_text(json.dumps(s),encoding='utf-8')" $spec $gcSpec
if ($LASTEXITCODE) { throw 'GC spec creation failed' }
python -B $runner --skip-build --spec $gcSpec @flight --workers 1 --timeout 2100 --tests NaturalValleyStressGameTest --out "$run/B7771402"
```

Verify each journal, including failed attempts. Inspect `sealedAndClosed`, violations and outstanding calls along with the exit status.

```powershell
$manifests = @(Get-ChildItem -LiteralPath $run -Recurse -Filter manifest.json | Where-Object { $_.FullName -match 'mcaicore-flight' })
if (!$manifests.Count) { throw 'No Flight journals found' }
foreach ($manifest in $manifests) {
    python -B tools/stage-a/verify.py $manifest.DirectoryName
    if ($LASTEXITCODE) { Write-Warning "Verification failed for $($manifest.DirectoryName)" }
}
```

The 16 recorded journals include the external canopy replay and two TNT repeats. The main commands omit these three attempts. The original [bench script](tools/audit/bench.py) uses historical folder selections. The recorded run adapted those selections locally. For each phase sort times and take index `floor(p * (n - 1))`. Report active and session samples separately. Check connectedTick p99 against 1.5 ms, count goal times above 100 ms and preserve `worker-0/run/gc.log`. See the [timing tables](docs/verification/42bb75b/BENCH.md) for phase definitions and coverage.

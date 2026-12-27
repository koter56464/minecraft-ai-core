param([Parameter(Mandatory)][string]$Label,
      [Parameter(Mandatory)][string]$Evidence,
      [string]$Cases='(?!NaturalDiamondPickaxeGameTest|AutonomyCapabilitiesGameTest).*',
      [switch]$Off)
$ErrorActionPreference='Stop'
$root=(Resolve-Path "$PSScriptRoot/../..").Path
$dest=Join-Path $Evidence $Label
if (Test-Path $dest) { throw "Choose a fresh output directory" }
New-Item $dest -ItemType Directory | Out-Null
$dest=(Resolve-Path $dest).Path
$asm=(Get-ChildItem "$HOME\.gradle\caches\modules-2\files-2.1\org.ow2.asm\asm\9.10.1\*\asm-9.10.1.jar")[0].FullName
Push-Location $dest
try {
 "Premain-Class: TickProbe","" | Set-Content probe.mf -Encoding ascii
 javac -cp $asm -d . "$PSScriptRoot/agent/Sample.java" "$PSScriptRoot/agent/TickProbe.java"
 if ($LASTEXITCODE) {throw "Agent compile failed"}
 jar cf sample.jar timing
 jar cfm probe.jar probe.mf TickProbe*.class
 $env:AUDIT_AGENT="$dest\probe.jar=$dest\sample.jar"
 $env:AUDIT_OUTPUT="$dest\ticks.csv"
 $env:AUDIT_NAV="false"
 $env:AUDIT_CASES=$Cases
 $env:STAGE_RECORD=(!$Off).ToString().ToLowerInvariant()
 Set-Location $root
 .\fabric\gradlew.bat -p fabric --offline -I "$PSScriptRoot\profile.gradle" runClientGameTest *> "$dest\client.log"
 $result=$LASTEXITCODE
 $flight="$root\fabric\build\run\clientGameTest\mcaicore-flight"
 if (Test-Path $flight) {Copy-Item -Recurse $flight "$dest\recordings"}
 Set-Content "$dest\exit.txt" $result
 exit $result
} finally {Pop-Location}

param([Parameter(Mandatory)][string]$Evidence)
$ErrorActionPreference='Stop'
# Six independent JVMs. The same four existing missions in each. A=OFF, B=ON.
foreach ($mode in 'A1','B1','B2','A2','A3','B3') {
    $params=@{Label=$mode; Cases='TraceOak'; Evidence=$Evidence; Off=$mode.StartsWith('A')}
    & "$PSScriptRoot/run.ps1" @params
    if ($LASTEXITCODE -ne 0) { throw "Oak run $mode failed. Inspect its evidence." }
    $options=Join-Path $PSScriptRoot '../../fabric/build/run/clientGameTest/options.txt'
    if (Test-Path $options) {
        Get-Content $options | Where-Object {$_ -match '^(enableVsync|maxFps|inactivityFpsLimit|renderDistance|simulationDistance|overrideWidth|overrideHeight|fullscreen):'} |
            Set-Content "$Evidence/$mode/video.txt"
    }
}

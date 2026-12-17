# Opt-in integration test. Opens a temporary private IPv4 listener with a disposable desktop profile.
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$work = Join-Path $root 'companion/.work'
$runtime = Join-Path $work ('runtime-' + (node -p "require('./companion/build').SHA"))
$journey = Join-Path $work ('lan-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $journey | Out-Null
$previous = $env:CLAWD_LAN_JOURNEY
$env:CLAWD_LAN_JOURNEY = $journey
try {
    $run = Start-Process -FilePath 'node.exe' -ArgumentList @('companion/tests/electron-smoke.js', ('"' + $runtime + '"')) -WorkingDirectory $root -WindowStyle Hidden -PassThru -RedirectStandardOutput "$journey/desktop.log" -RedirectStandardError "$journey/error.log"
    Push-Location (Join-Path $root 'companion/android')
    try {
        for ($i = 0; $i -lt 250 -and !$run.HasExited -and !(Test-Path "$journey/qr.gif"); $i++) { Start-Sleep -Milliseconds 100 }
        if (!(Test-Path "$journey/qr.gif")) { throw 'No QR produced' }
        & .\gradlew.bat --offline --max-workers=3 -PuseGoogleMirror=true :app:testDebugUnitTest --tests '*DesktopLanJourney'
        if ($LASTEXITCODE -ne 0 -or !(Test-Path "$journey/done")) {
            New-Item -ItemType File "$journey/failed" -Force | Out-Null
            throw 'Kotlin LAN journey failed'
        }
    } finally { Pop-Location }
    if (!$run.WaitForExit(30000) -or $run.ExitCode -ne 0) { throw 'Electron LAN journey failed' }
} finally {
    $env:CLAWD_LAN_JOURNEY = $previous
    Get-Content "$journey/desktop.log", "$journey/error.log" -ErrorAction SilentlyContinue
    if (Test-Path "$journey/qr.gif") { Remove-Item -LiteralPath "$journey/qr.gif" }
}

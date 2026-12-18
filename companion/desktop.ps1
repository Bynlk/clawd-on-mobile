[CmdletBinding()]
param([switch]$Open, [switch]$PrepareOnly, [string]$CheckPhone)
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
if (($Open -and $PrepareOnly) -or ($CheckPhone -and ($Open -or $PrepareOnly))) { throw 'Choose one desktop mode' }
$work = Join-Path $PSScriptRoot '.work'
New-Item -ItemType Directory -Force -Path $work | Out-Null
try {
    $lease = [IO.File]::Open((Join-Path $work 'desktop.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
} catch [IO.IOException] {
    throw 'Clawd Mobile is already starting or running. Check the system tray.'
}
try {
    & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $PSScriptRoot 'preview.ps1') -RuntimeOnly
    if ($LASTEXITCODE -ne 0) { throw 'Cannot prepare desktop runtime' }
    $mode = if ($Open) { '--open' } elseif ($PrepareOnly) { '--prepare' } else { '--smoke' }
    $options = @($mode)
    if ($CheckPhone) { $options += $CheckPhone }
    & node (Join-Path $PSScriptRoot 'desktop.js') @options
    if ($LASTEXITCODE -ne 0) { throw 'Desktop process failed' }
} finally {
    $lease.Dispose()
}

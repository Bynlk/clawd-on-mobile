# Run in a new PowerShell process so environment changes cannot escape.
[CmdletBinding()]
param([switch]$Open, [switch]$CheckLatest, [switch]$Prepare, [switch]$Capture, [switch]$RuntimeOnly)
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
function Invoke-Checked([string]$Program, [string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program exited with $LASTEXITCODE" }
}
if ($Open -and $Capture) { throw 'Choose either -Open or -Capture' }
if ([int](node -p 'parseInt(process.versions.node,10)') -lt 24) { throw 'Node 24 required' }
$work = Join-Path $PSScriptRoot '.work'
$cache = Join-Path $work 'cache'
New-Item -ItemType Directory -Force -Path $cache | Out-Null
$env:TEMP = $env:TMP = $env:npm_config_cache = $env:electron_config_cache = $cache
$env:ELECTRON_OVERRIDE_DIST_PATH = $null
$env:ELECTRON_SKIP_BINARY_DOWNLOAD = $null
$env:ELECTRON_RUN_AS_NODE = $null
$env:NODE_OPTIONS = '--use-system-ca --dns-result-order=ipv4first'
$sha = (Select-String -LiteralPath 'companion/build/index.js' -Pattern '^const SHA = "([0-9a-f]{40})";$').Matches.Groups[1].Value
if (!$sha) { throw 'Missing pinned upstream commit' }
$repo = 'https://github.com/rullerzhou-afk/clawd-on-desk.git'
$runtime = Join-Path $work "runtime-$sha"
if ($CheckLatest) {
    $line = git -c http.proxy= -c http.version=HTTP/1.1 ls-remote $repo refs/heads/main
    if ($LASTEXITCODE -ne 0 -or !$line) { throw 'Cannot verify upstream main' }
    if (($line -split '\s+')[0] -ne $sha) { throw "New upstream detected: $line. Review before changing the pin." }
}
git rev-parse --verify --quiet "$sha^{commit}" | Out-Null
if ($LASTEXITCODE -ne 0) {
    Invoke-Checked git @('-c','http.proxy=','-c','http.version=HTTP/1.1','fetch','--no-tags',$repo,'main')
    Invoke-Checked git @('cat-file','-e',"$sha^{commit}")
}
Write-Host "Upstream: $sha"
if ($Prepare -or !(Test-Path 'companion/build/node_modules/node-forge') -or !(Test-Path 'companion/build/node_modules/qrcode-generator')) {
    Invoke-Checked npm.cmd @('ci','--prefix','companion/build','--ignore-scripts','--no-fund','--no-audit')
}
if ($Prepare -or !(Test-Path "$runtime/node_modules/electron/dist/electron.exe")) {
    New-Item -ItemType Directory -Force -Path $runtime | Out-Null
    $archive = Join-Path $runtime 'dependencies.tar'
    Invoke-Checked git @('archive','--format=tar','-o',$archive,$sha,'package.json','package-lock.json')
    Invoke-Checked tar @('-xf',$archive,'-C',$runtime)
    Invoke-Checked npm.cmd @('ci','--prefix',$runtime,'--ignore-scripts','--no-fund','--no-audit','--replace-registry-host=always')
    Invoke-Checked npm.cmd @('rebuild','--prefix',$runtime,'electron','--foreground-scripts','--no-fund','--no-audit')
}
$expected = node -e "console.log(require(process.argv[1]).packages['node_modules/electron'].version)" "$runtime/package-lock.json"
$actual = (Get-Content -LiteralPath "$runtime/node_modules/electron/dist/version" -Raw).Trim().TrimStart('v')
if (!$expected -or $actual -ne $expected) { throw 'Runtime mismatch. Run again with -Prepare.' }
if ($RuntimeOnly) { return }
Invoke-Checked node @('--test','companion/tests/build.test.js','companion/tests/host.test.js')
$options = @('companion/tests/electron-smoke.js',$runtime)
if ($Open) { $options += '--preview' }
if ($Capture) { $options += '--capture' }
if ($Open) {
    # The interactive preview shares one encrypted identity across launches.
    $lease = [IO.File]::Open((Join-Path $work 'preview-android.lock'), 'OpenOrCreate', 'ReadWrite', 'None')
    try { Invoke-Checked node $options } finally { $lease.Dispose() }
} else {
    Invoke-Checked node $options
}

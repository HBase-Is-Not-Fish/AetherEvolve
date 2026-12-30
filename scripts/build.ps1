[CmdletBinding()]
param(
    [switch]$Offline,
    [switch]$SkipInstall,
    [switch]$SkipFrontend,
    [switch]$SkipTests
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path

function Invoke-BuildStep([string]$FilePath, [string[]]$Arguments) {
    Write-Host "> $FilePath $($Arguments -join ' ')" -ForegroundColor Cyan
    & $FilePath @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$FilePath exited with code $LASTEXITCODE"
    }
}

foreach ($tool in @('node', 'pnpm')) {
    if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) {
        throw "Required build tool '$tool' is not on PATH. See docs/getting-started.md."
    }
}
$maven = Join-Path $repoRoot 'mvnw.cmd'
if (-not (Test-Path -LiteralPath $maven)) {
    $mavenCommand = Get-Command mvn -ErrorAction SilentlyContinue
    if (-not $mavenCommand) { throw 'Neither mvnw.cmd nor Maven on PATH is available.' }
    $maven = $mavenCommand.Source
}

Push-Location -LiteralPath $repoRoot
try {
    if (-not $SkipFrontend) {
        if (-not $SkipInstall) {
            Invoke-BuildStep 'pnpm' @('--dir', 'web', 'install', '--frozen-lockfile')
        }
        # Vite can leave old hashed chunks in an existing output directory; remove it so a worktree
        # rebuild never ships historical frontend assets from earlier builds.
        $frontendDist = Join-Path $repoRoot 'web\apps\web-antd\dist'
        if (Test-Path -LiteralPath $frontendDist) { Remove-Item -LiteralPath $frontendDist -Recurse -Force }
        Invoke-BuildStep 'pnpm' @('--dir', 'web', 'run', 'build:antd')
    }

    # A repeated worktree build must not merge old target/classes/static files into the new Jar.
    $targetDir = Join-Path $repoRoot 'target'
    if (Test-Path -LiteralPath $targetDir) { Remove-Item -LiteralPath $targetDir -Recurse -Force }

    $mavenCommon = @('-B')
    if ($Offline) { $mavenCommon += '-o' }
    if (-not $SkipTests) {
        Invoke-BuildStep $maven ($mavenCommon + @('test'))
    }
    Invoke-BuildStep $maven ($mavenCommon + @('-DskipTests', 'package'))
}
finally {
    Pop-Location
}

$jar = Join-Path $repoRoot 'target\aether-0.0.8.0.jar'
if (-not (Test-Path -LiteralPath $jar)) {
    throw "Build finished but jar was not produced: $jar"
}
$hash = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash.ToLowerInvariant()
Write-Host "Built: $jar" -ForegroundColor Green
Write-Host "SHA256: $hash"
$apiJar = Join-Path $repoRoot 'target\aether-0.0.8.0-plugin-api-0.1.jar'
if (-not (Test-Path -LiteralPath $apiJar)) {
    throw "Build finished but plugin API jar was not produced: $apiJar"
}
Write-Host "Plugin API: $apiJar SHA256: $((Get-FileHash -LiteralPath $apiJar -Algorithm SHA256).Hash.ToLowerInvariant())"
$supervisorJar = Join-Path $repoRoot 'target\aether-0.0.8.0-supervisor.jar'
if (-not (Test-Path -LiteralPath $supervisorJar)) {
    throw "Build finished but update supervisor jar was not produced: $supervisorJar"
}
Write-Host "Update supervisor: $supervisorJar SHA256: $((Get-FileHash -LiteralPath $supervisorJar -Algorithm SHA256).Hash.ToLowerInvariant())"

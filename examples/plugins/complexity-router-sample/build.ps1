[CmdletBinding()]
param([string]$ApiJar = '')

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\..\..')).Path
if ([string]::IsNullOrWhiteSpace($ApiJar)) {
    $ApiJar = Join-Path $repoRoot 'target\aether-0.0.7.0-plugin-api-0.1.jar'
}
if (-not (Test-Path -LiteralPath $ApiJar -PathType Leaf)) {
    throw "API jar not found: $ApiJar. Build the core first (scripts/build.ps1)."
}
$javac = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\javac.exe' } else { (Get-Command javac -ErrorAction Stop).Source }
$jarTool = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\jar.exe' } else { (Get-Command jar -ErrorAction Stop).Source }
$build = Join-Path $PSScriptRoot 'build'
if (Test-Path -LiteralPath $build) { Remove-Item -LiteralPath $build -Recurse -Force }
$classes = Join-Path $build 'classes'
$package = Join-Path $build 'taiyan.official.complexity-router\1.0.0'
New-Item -ItemType Directory -Path $classes, (Join-Path $package 'lib') -Force | Out-Null
$sources = @(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'src') -Recurse -File -Filter '*.java' | ForEach-Object FullName)
$old = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
& $javac --release 25 -encoding UTF-8 -classpath $ApiJar -d $classes @sources
$compileExit = $LASTEXITCODE
$ErrorActionPreference = $old
if ($compileExit -ne 0) { throw "javac exited with $compileExit" }
& $jarTool --create --file (Join-Path $package 'lib\complexity-router-1.0.0.jar') -C $classes .
if ($LASTEXITCODE -ne 0) { throw "jar exited with $LASTEXITCODE" }
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'taiyan-plugin.json') -Destination $package -Force
Write-Host "Example plugin package: $package"

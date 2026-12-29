[CmdletBinding()]
param(
    [string]$JarPath = '',
    [string]$Java = ''
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\..')).Path
if ([string]::IsNullOrWhiteSpace($JarPath)) { $JarPath = Join-Path $repoRoot 'target\aether-0.0.6.0.jar' }
if (-not (Test-Path -LiteralPath $JarPath -PathType Leaf)) { throw "Jar not found: $JarPath" }
if ([string]::IsNullOrWhiteSpace($Java)) {
    if ($env:JAVA_HOME) { $Java = Join-Path $env:JAVA_HOME 'bin\java.exe' } else { $Java = (Get-Command java -ErrorAction Stop).Source }
}
$suffix = [guid]::NewGuid().ToString('N')
$tempRoot = [IO.Path]::GetTempPath()
$workRoot = Join-Path $tempRoot ("aether-dag-smoke-$suffix")
$clientDir = Join-Path $tempRoot ("aether-dag-smoke-client-$suffix")
New-Item -ItemType Directory -Path $workRoot, $clientDir -Force | Out-Null
$script:passed = 0
$script:failed = 0
$script:server = $null
$script:instance = 0
$script:token = ''
function Check([string]$name, [scriptblock]$body) {
    try { & $body; $script:passed++; Write-Host "[PASS] $name" -ForegroundColor Green }
    catch { $script:failed++; Write-Host "[FAIL] $name - $($_.Exception.Message)" -ForegroundColor Red }
}
function Assert-True([bool]$condition, [string]$message) { if (-not $condition) { throw $message } }
function Get-FreePort {
    $listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, 0)
    $listener.Start(); $p = ([System.Net.IPEndPoint]$listener.LocalEndpoint).Port; $listener.Stop(); return $p
}
function Start-Aether {
    $script:instance++
    $script:port = Get-FreePort
    $script:base = "http://127.0.0.1:$($script:port)"
    $out = Join-Path $clientDir "server-$($script:instance).out.log"
    $err = Join-Path $clientDir "server-$($script:instance).err.log"
    $argLine = "-jar `"$JarPath`" --server.address=127.0.0.1 --server.port=$($script:port) --aether.work-root=`"$workRoot`""
    $script:server = Start-Process -FilePath $Java -ArgumentList $argLine -WorkingDirectory $clientDir -RedirectStandardOutput $out -RedirectStandardError $err -WindowStyle Hidden -PassThru
    $healthy = $false
    for ($i = 0; $i -lt 70; $i++) {
        Start-Sleep -Milliseconds 400
        if ($script:server.HasExited) { break }
        try { $h = Invoke-RestMethod "$($script:base)/api/v1/health" -TimeoutSec 2; if ($h.ok) { $healthy = $true; break } } catch { }
    }
    Assert-True $healthy "server did not become healthy on port $($script:port)"
    $login = Invoke-RestMethod "$($script:base)/api/v1/auth/login" -Method Post -ContentType 'application/json' -Body '{"username":"AetherEvolve","password":"123456"}' -TimeoutSec 5
    $script:token = $login.accessToken
    $script:auth = @{ Authorization = "Bearer $($script:token)" }
}
function Stop-Aether {
    if ($null -ne $script:server -and -not $script:server.HasExited) {
        Stop-Process -Id $script:server.Id -Force -ErrorAction SilentlyContinue
        try { $script:server.WaitForExit(3000) | Out-Null } catch { }
    }
}
function Invoke-Api([string]$method, [string]$path, $body = $null) {
    $headers = $script:auth.Clone()
    $params = @{ Uri = "$($script:base)$path"; Method = $method; Headers = $headers; TimeoutSec = 15 }
    if ($null -ne $body) {
        $params.ContentType = 'application/json'
        $params.Body = ($body | ConvertTo-Json -Depth 20 -Compress)
    }
    return Invoke-RestMethod @params
}
function Get-Task([string]$taskId) { return Invoke-Api 'GET' "/api/v1/tasks/$taskId" }
function Get-Node($task, [string]$id) { return @($task.nodes | Where-Object id -eq $id)[0] }
function Await-Task([string]$taskId, [scriptblock]$predicate, [int]$timeoutMs) {
    $deadline = [DateTime]::UtcNow.AddMilliseconds($timeoutMs)
    $last = $null
    while ([DateTime]::UtcNow -lt $deadline) {
        $last = Get-Task $taskId
        if (& $predicate $last) { return $last }
        Start-Sleep -Milliseconds 100
    }
    throw "task condition timeout; last status=$($last.status) nodes=$(@($last.nodes | ForEach-Object { $_.id + ':' + $_.status }) -join ',')"
}

try {
    Start-Aether

    Check 'diamond branches overlap and join node runs after both' {
        $request = @{
            goal = 'diamond parallel smoke'; autoStart = $true; maxParallelism = 4
            nodes = @(
                @{ id = 'left'; kind = 'delay'; durationMs = 500; dependsOn = @() },
                @{ id = 'right'; kind = 'delay'; durationMs = 500; dependsOn = @() },
                @{ id = 'join'; kind = 'tool'; toolName = 'file-write'; arguments = @{ path = 'dag/join.txt'; content = 'joined' }; dependsOn = @('left', 'right') }
            )
        }
        $created = Invoke-Api 'POST' '/api/v1/tasks' $request
        $done = Await-Task $created.taskId { param($t) $t.status -eq 'succeeded' } 12000
        Assert-True ((Get-Content -LiteralPath (Join-Path $workRoot 'dag\join.txt') -Raw).Trim() -eq 'joined') 'join output missing'
        $leftAttempt = @($done.attempts | Where-Object nodeId -eq 'left')[0]
        $rightAttempt = @($done.attempts | Where-Object nodeId -eq 'right')[0]
        $leftStart = [DateTimeOffset]::Parse($leftAttempt.startedAt); $leftEnd = [DateTimeOffset]::Parse($leftAttempt.endedAt)
        $rightStart = [DateTimeOffset]::Parse($rightAttempt.startedAt); $rightEnd = [DateTimeOffset]::Parse($rightAttempt.endedAt)
        Assert-True ($leftStart -lt $rightEnd -and $rightStart -lt $leftEnd) 'left/right attempts did not overlap'
        Assert-True ((Get-Node $done 'join').status -eq 'succeeded') 'join not succeeded'
    }

    Check 'revise while running removes/replaces/adds only unexecuted nodes' {
        $request = @{
            goal = 'live revise smoke'; autoStart = $true; maxParallelism = 2
            nodes = @(
                @{ id = 'gate'; kind = 'delay'; durationMs = 1400; dependsOn = @() },
                @{ id = 'remove-me'; kind = 'tool'; toolName = 'file-write'; arguments = @{ path = 'dag/remove.txt'; content = 'bad' }; dependsOn = @('gate') },
                @{ id = 'replace-me'; kind = 'tool'; toolName = 'file-write'; arguments = @{ path = 'dag/replace.txt'; content = 'old' }; dependsOn = @('gate') },
                @{ id = 'keep'; kind = 'tool'; toolName = 'file-write'; arguments = @{ path = 'dag/keep.txt'; content = 'keep' }; dependsOn = @('gate') }
            )
        }
        $created = Invoke-Api 'POST' '/api/v1/tasks' $request
        $running = Await-Task $created.taskId { param($t) $t.status -eq 'running' -and (Get-Node $t 'gate').status -eq 'running' } 5000
        $revise = @{
            reason = 'operator changed pending work'; remove = @('remove-me')
            replace = @(@{ id = 'replace-me'; kind = 'tool'; toolName = 'file-write'; arguments = @{ path = 'dag/replace.txt'; content = 'new' }; dependsOn = @('gate') })
            add = @(@{ id = 'added'; kind = 'tool'; toolName = 'file-write'; arguments = @{ path = 'dag/added.txt'; content = 'added' }; dependsOn = @('gate') })
        }
        $plan2 = Invoke-Api 'POST' "/api/v1/tasks/$($created.taskId)/plan/revise" $revise
        Assert-True ($plan2.revision -eq 2) 'revision did not increment'
        Assert-True ($null -eq (Get-Node $plan2 'remove-me')) 'removed node still present'
        Assert-True ((Get-Node $plan2 'replace-me').arguments.content -eq 'new') 'replace definition not active'
        $done = Await-Task $created.taskId { param($t) $t.status -eq 'succeeded' } 12000
        Assert-True (-not (Test-Path -LiteralPath (Join-Path $workRoot 'dag\remove.txt'))) 'removed node executed'
        Assert-True ((Get-Content -LiteralPath (Join-Path $workRoot 'dag\replace.txt') -Raw).Trim() -eq 'new') 'replaced content wrong'
        Assert-True ((Get-Content -LiteralPath (Join-Path $workRoot 'dag\added.txt') -Raw).Trim() -eq 'added') 'added node output missing'
        Assert-True (-not (@($done.attempts | Where-Object nodeId -eq 'remove-me').Count)) 'removed node has attempt'
    }

    Check 'kill JVM during delay, restart retries safe node and never reruns confirmed side effect' {
        $onceScript = if ($env:OS -eq 'Windows_NT') { "Add-Content -LiteralPath 'once.txt' -Value 'once'" } else { "echo once >> once.txt" }
        $request = @{
            goal = 'restart resume smoke'; autoStart = $true; maxParallelism = 1
            nodes = @(
                @{ id = 'once'; kind = 'tool'; toolName = 'command'; arguments = @{ script = $onceScript; workdir = '.' }; dependsOn = @() },
                @{ id = 'slow-retry'; kind = 'delay'; durationMs = 2500; dependsOn = @('once') },
                @{ id = 'finished'; kind = 'tool'; toolName = 'file-write'; arguments = @{ path = 'resumed-done.txt'; content = 'resumed-ok' }; dependsOn = @('slow-retry') }
            )
        }
        $created = Invoke-Api 'POST' '/api/v1/tasks' $request
        $taskId = $created.taskId
        $null = Await-Task $taskId { param($t) (Get-Node $t 'once').status -eq 'succeeded' -and (Get-Node $t 'slow-retry').status -eq 'running' } 7000
        $onceLines = @(Get-Content -LiteralPath (Join-Path $workRoot 'once.txt') | Where-Object { $_.Trim() -eq 'once' }).Count
        Assert-True ($onceLines -eq 1) 'first side effect did not run exactly once before kill'
        Stop-Aether
        Start-Aether
        $done = Await-Task $taskId { param($t) $t.status -eq 'succeeded' } 15000
        $onceLinesAfter = @(Get-Content -LiteralPath (Join-Path $workRoot 'once.txt') | Where-Object { $_.Trim() -eq 'once' }).Count
        Assert-True ($onceLinesAfter -eq 1) "confirmed node side effect repeated; lines=$onceLinesAfter"
        Assert-True ((Get-Content -LiteralPath (Join-Path $workRoot 'resumed-done.txt') -Raw).Trim() -eq 'resumed-ok') 'post-restart node did not finish'
        $onceAttempts = @($done.attempts | Where-Object nodeId -eq 'once')
        Assert-True ($onceAttempts.Count -eq 1 -and $onceAttempts[0].status -eq 'succeeded') 'confirmed node was attempted again'
        $retryAttempts = @($done.attempts | Where-Object nodeId -eq 'slow-retry')
        Assert-True ($retryAttempts.Count -eq 2 -and @($retryAttempts | Where-Object status -eq 'unknown').Count -eq 1) 'interrupted read-only attempt was not classified/retried'
    }
}
catch {
    $script:failed++
    Write-Host "[FAIL] harness setup - $($_.Exception.Message)" -ForegroundColor Red
}
finally {
    Stop-Aether
    if ($script:failed -gt 0) {
        Get-ChildItem -LiteralPath $clientDir -File -ErrorAction SilentlyContinue | ForEach-Object { Write-Host "--- $($_.Name) tail ---"; Get-Content -LiteralPath $_.FullName -Tail 15 -ErrorAction SilentlyContinue }
    }
    Remove-Item -LiteralPath $workRoot, $clientDir -Recurse -Force -ErrorAction SilentlyContinue
}
Write-Host "DAG smoke summary: PASS=$($script:passed) FAIL=$($script:failed)"
if ($script:failed -gt 0) { exit 1 }
exit 0

[CmdletBinding()]
param(
    [string]$JarPath = '',
    [string]$Java = '',
    [string]$PluginPackage = ''
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\..')).Path
if ([string]::IsNullOrWhiteSpace($JarPath)) {
    $JarPath = Join-Path $repoRoot 'target\aether-0.0.8.0.jar'
}
if (-not (Test-Path -LiteralPath $JarPath -PathType Leaf)) {
    throw "Jar not found: $JarPath. Build first (see docs/getting-started.md)."
}
if ([string]::IsNullOrWhiteSpace($Java)) {
    if ($env:JAVA_HOME) {
        $Java = Join-Path $env:JAVA_HOME 'bin\java.exe'
    } else {
        $Java = (Get-Command java -ErrorAction Stop).Source
    }
}
if (-not (Test-Path -LiteralPath $Java -PathType Leaf)) {
    throw "Java executable not found: $Java"
}
if ([string]::IsNullOrWhiteSpace($PluginPackage)) {
    $PluginPackage = Join-Path $repoRoot 'examples\plugins\echo-tool\build\org.example.echo-tool\1.0.0'
}
if (-not (Test-Path -LiteralPath (Join-Path $PluginPackage 'taiyan-plugin.json') -PathType Leaf)) {
    throw "Example plugin package not found: $PluginPackage. Build it with examples\plugins\echo-tool\build.ps1 first."
}

$suffix = [guid]::NewGuid().ToString('N')
$tempRoot = [IO.Path]::GetTempPath()
$workRoot = Join-Path $tempRoot ("aether-http-smoke-$suffix")
$clientDir = Join-Path $tempRoot ("aether-http-smoke-client-$suffix")
New-Item -ItemType Directory -Path $workRoot, $clientDir -Force | Out-Null
$serverOut = Join-Path $clientDir 'server.out.log'
$serverErr = Join-Path $clientDir 'server.err.log'

$listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, 0)
$listener.Start()
$port = ([System.Net.IPEndPoint]$listener.LocalEndpoint).Port
$listener.Stop()
$base = "http://127.0.0.1:$port"

$script:passed = 0
$script:failed = 0
function Check([string]$name, [scriptblock]$body) {
    try {
        & $body
        $script:passed++
        Write-Host "[PASS] $name" -ForegroundColor Green
    } catch {
        $script:failed++
        Write-Host "[FAIL] $name - $($_.Exception.Message)" -ForegroundColor Red
    }
}
function Assert-True([bool]$condition, [string]$message) {
    if (-not $condition) { throw $message }
}
function Status-Of([scriptblock]$request) {
    try { & $request | Out-Null; return 200 }
    catch {
        if ($_.Exception.Response) { return [int]$_.Exception.Response.StatusCode }
        throw
    }
}

$server = $null
try {
    $argLine = "-jar `"$JarPath`" --server.address=127.0.0.1 --server.port=$port --aether.work-root=`"$workRoot`""
    $server = Start-Process -FilePath $Java -ArgumentList $argLine -WorkingDirectory $clientDir -RedirectStandardOutput $serverOut -RedirectStandardError $serverErr -WindowStyle Hidden -PassThru
    $health = $null
    for ($i = 0; $i -lt 60; $i++) {
        Start-Sleep -Milliseconds 500
        if ($server.HasExited) { break }
        try {
            $health = Invoke-RestMethod -Uri "$base/api/v1/health" -TimeoutSec 2
            if ($health.ok -eq $true) { break }
        } catch { }
    }
    if ($null -eq $health -or $health.ok -ne $true) {
        throw "server did not become healthy at $base"
    }

    Check 'health: public, UP, isolated work root' {
        Assert-True ($health.status -eq 'UP') 'status is not UP'
        $reported = [IO.Path]::GetFullPath([string]$health.workRoot).TrimEnd('\', '/')
        $expected = [IO.Path]::GetFullPath($workRoot).TrimEnd('\', '/')
        Assert-True ($reported -eq $expected) "workRoot mismatch: $reported"
    }
    Check 'version: coreVersion is 0.0.8.0' {
        $version = Invoke-RestMethod -Uri "$base/api/v1/version" -TimeoutSec 5
        Assert-True ($version.ok -eq $true -and $version.coreVersion -eq '0.0.8.0') 'unexpected version response'
    }
    Check 'static Vben page is bundled with the jar' {
        $index = Invoke-WebRequest -Uri "$base/" -UseBasicParsing -TimeoutSec 5
        Assert-True ($index.StatusCode -eq 200 -and $index.Content -match 'AetherEvolve') 'root page missing AetherEvolve branding'
    }
    Check 'protected endpoint rejects missing token with 401' {
        $status = Status-Of { Invoke-WebRequest -Uri "$base/api/v1/files?path=none.txt" -UseBasicParsing -TimeoutSec 5 }
        Assert-True ($status -eq 401) "expected 401, got $status"
        $pluginStatus = Status-Of { Invoke-WebRequest -Uri "$base/api/v1/plugins" -UseBasicParsing -TimeoutSec 5 }
        $toolStatus = Status-Of { Invoke-WebRequest -Uri "$base/api/v1/tools" -UseBasicParsing -TimeoutSec 5 }
        $modelStatus = Status-Of { Invoke-WebRequest -Uri "$base/api/v1/models" -UseBasicParsing -TimeoutSec 5 }
        $pricingStatus = Status-Of { Invoke-WebRequest -Uri "$base/api/v1/pricing" -UseBasicParsing -TimeoutSec 5 }
        $tokenStatus = Status-Of { Invoke-WebRequest -Uri "$base/api/v1/observability/tokens" -UseBasicParsing -TimeoutSec 5 }
        $executionStatus = Status-Of { Invoke-WebRequest -Uri "$base/api/v1/execution/events" -UseBasicParsing -TimeoutSec 5 }
        Assert-True ($pluginStatus -eq 401 -and $toolStatus -eq 401 -and $modelStatus -eq 401 -and $pricingStatus -eq 401 -and $tokenStatus -eq 401 -and $executionStatus -eq 401) 'plugin/tool/model/pricing/token/execution APIs must require bearer token'
    }

    $loginBody = '{"username":"AetherEvolve","password":"123456"}'
    Check 'wrong password is rejected with 401' {
        $status = Status-Of { Invoke-WebRequest -Uri "$base/api/v1/auth/login" -Method Post -ContentType 'application/json' -Body '{"username":"AetherEvolve","password":"wrong"}' -UseBasicParsing -TimeoutSec 5 }
        Assert-True ($status -eq 401) "expected 401, got $status"
    }

    $login = Invoke-RestMethod -Uri "$base/api/v1/auth/login" -Method Post -ContentType 'application/json' -Body $loginBody -TimeoutSec 5
    $auth = @{ Authorization = "Bearer $($login.accessToken)" }

    Check 'login returns a bearer token for the default sample admin' {
        Assert-True ($login.ok -eq $true -and $login.tokenType -eq 'Bearer' -and $login.accessToken.Length -ge 32) 'missing token fields'
        $me = Invoke-RestMethod -Uri "$base/api/v1/user/info" -Headers $auth -TimeoutSec 5
        Assert-True ($me.username -eq 'AetherEvolve') 'user/info mismatch'
    }

    Check 'model overview exposes built-in Basalt plaintext preset and OpenAI protocol' {
        $overview = Invoke-RestMethod -Uri "$base/api/v1/models" -Headers $auth -TimeoutSec 5
        $basalt = @($overview.providers | Where-Object id -eq 'basalt-local')[0]
        Assert-True ($null -ne $basalt) 'built-in basalt-local provider missing'
        Assert-True ($basalt.builtIn -eq $true -and $basalt.apiKey -eq 'basalt-local') 'Basalt plaintext preset mismatch'
        Assert-True ($basalt.baseUrl -eq 'http://192.168.88.1:18080/v1') 'Basalt LAN base URL mismatch'
        Assert-True (@($overview.protocols | Where-Object { $_ -eq 'openai-completions' }).Count -eq 1) 'openai-completions protocol missing'
        Assert-True ($null -ne $overview.pluginProviders) 'pluginProviders list missing'
    }

    Check 'custom OpenAI-compatible source is stored and returned in plaintext and removable' {
        $config = @{
            id = 'smoke-openai'; displayName = 'Smoke OpenAI-compatible'
            type = 'openai-compatible'; baseUrl = 'http://127.0.0.1:9/v1'; apiKey = 'smoke-plain-text-key'
            fallbackBaseUrls = @(); timeoutMs = 30000; enabled = $true
        } | ConvertTo-Json -Depth 8
        Invoke-RestMethod -Uri "$base/api/v1/models/providers" -Method Post -Headers $auth -ContentType 'application/json' -Body $config -TimeoutSec 5 | Out-Null
        $stored = Invoke-RestMethod -Uri "$base/api/v1/models" -Headers $auth -TimeoutSec 5
        $custom = @($stored.providers | Where-Object id -eq 'smoke-openai')[0]
        Assert-True ($null -ne $custom -and $custom.apiKey -eq 'smoke-plain-text-key' -and $custom.builtIn -eq $false) 'custom source or plaintext key missing'
        Invoke-RestMethod -Uri "$base/api/v1/models/providers/smoke-openai" -Method Delete -Headers $auth -TimeoutSec 5 | Out-Null
        $after = Invoke-RestMethod -Uri "$base/api/v1/models" -Headers $auth -TimeoutSec 5
        Assert-True (@($after.providers | Where-Object id -eq 'smoke-openai').Count -eq 0) 'custom source not removed'
    }

    Check 'pricing defaults expose the built-in table and no active plugin policy' {
        $pricing = Invoke-RestMethod -Uri "$base/api/v1/pricing" -Headers $auth -TimeoutSec 5
        Assert-True ($pricing.currency -eq 'USD') 'default pricing currency is not USD'
        Assert-True ($pricing.tablePolicy.name -eq 'builtin:price-table') 'built-in price table policy missing'
        Assert-True ($pricing.activePluginPolicy -eq $null) 'no pricing plugin should be active on a clean work root'
        $rules = @($pricing.rules)
        Assert-True ($rules.Count -eq 1 -and $rules[0].providerId -eq 'basalt-local' -and $rules[0].modelPattern -eq '*' -and $rules[0].promptPerMillion -eq 0 -and $rules[0].completionPerMillion -eq 0) 'default Basalt-only zero-price rule mismatch'
    }

    Check 'price table update validates rates and persists generic provider/model rules' {
        $pricingBody = @{
            currency = 'USD'
            rules = @(
                @{ providerId = 'basalt-local'; modelPattern = '*'; promptPerMillion = 0; completionPerMillion = 0 },
                @{ providerId = 'smoke-generic'; modelPattern = 'model-*'; promptPerMillion = 1.25; completionPerMillion = 3.5; note = 'public smoke' }
            )
        } | ConvertTo-Json -Depth 8 -Compress
        $updated = Invoke-RestMethod -Uri "$base/api/v1/pricing" -Method Put -Headers $auth -ContentType 'application/json' -Body $pricingBody -TimeoutSec 5
        Assert-True (@($updated.rules).Count -eq 2 -and @($updated.rules | Where-Object { $_.providerId -eq 'smoke-generic' -and $_.modelPattern -eq 'model-*' }).Count -eq 1) 'updated price table rules mismatch'
        $badBody = '{"rules":[{"providerId":"bad","modelPattern":"*","promptPerMillion":-1,"completionPerMillion":0}]}'
        $status = Status-Of { Invoke-WebRequest -Uri "$base/api/v1/pricing" -Method Put -Headers $auth -ContentType 'application/json' -Body $badBody -UseBasicParsing -TimeoutSec 5 }
        Assert-True ($status -eq 400) "expected 400 for a negative price, got $status"
        $still = Invoke-RestMethod -Uri "$base/api/v1/pricing" -Headers $auth -TimeoutSec 5
        Assert-True (@($still.rules).Count -eq 2) 'invalid price update replaced the stored table'
    }

    Check 'empty token analytics is available, persistent-backed and continuous for every granularity' {
        $tokenHour = Invoke-RestMethod -Uri "$base/api/v1/observability/tokens?granularity=hour&limit=3" -Headers $auth -TimeoutSec 5
        Assert-True ($tokenHour.available -eq $true -and $tokenHour.hasData -eq $false) 'clean ledger should be available with no data'
        Assert-True ($tokenHour.summary.requests -eq 0 -and $tokenHour.summary.totalTokens -eq 0 -and $tokenHour.summary.modelCount -eq 0) 'empty ledger summary mismatch'
        Assert-True (@($tokenHour.buckets).Count -eq 3 -and $tokenHour.bucketCount -eq 3) 'hourly continuous buckets mismatch'
        Assert-True (@($tokenHour.models).Count -eq 0 -and @($tokenHour.byModel).Count -eq 0) 'empty ledger should not invent models'
        foreach ($granularity in @('minute','hour','day','week','month','year','total')) {
            $analysis = Invoke-RestMethod -Uri "$base/api/v1/observability/tokens?granularity=$granularity" -Headers $auth -TimeoutSec 5
            Assert-True ($analysis.available -eq $true -and $analysis.granularity -eq $granularity -and @($analysis.buckets).Count -ge 1) "granularity $granularity failed"
        }
        $tokenTotal = Invoke-RestMethod -Uri "$base/api/v1/observability/tokens?granularity=total" -Headers $auth -TimeoutSec 5
        Assert-True (@($tokenTotal.buckets).Count -eq 1 -and $tokenTotal.rangeLabel.Length -gt 0 -and $tokenTotal.buckets[0].fullLabel -eq $tokenTotal.rangeLabel) 'total granularity should have one all-history bucket'
        $overview = Invoke-RestMethod -Uri "$base/api/v1/observability/overview?mode=light" -Headers $auth -TimeoutSec 10
        Assert-True ($overview.tokens.available -eq $true -and $overview.tokens.requests -eq 0 -and $overview.tokens.currency -eq 'USD') 'overview tokens should reflect the real empty ledger instead of a placeholder'
        $status = Status-Of { Invoke-WebRequest -Uri "$base/api/v1/observability/tokens?granularity=century" -Headers $auth -UseBasicParsing -TimeoutSec 5 }
        Assert-True ($status -eq 400) "expected 400 for an invalid granularity, got $status"
    }

    $payload = Join-Path $clientDir 'payload.txt'
    [IO.File]::WriteAllText($payload, "aether smoke 太衍`n", (New-Object System.Text.UTF8Encoding($false)))
    $sha = (Get-FileHash -LiteralPath $payload -Algorithm SHA256).Hash.ToLowerInvariant()
    $size = (Get-Item -LiteralPath $payload).Length

    Check 'upload valid file with size and SHA-256 headers' {
        $h = $auth.Clone()
        $h['X-Aether-SHA256'] = $sha
        $h['X-Aether-Size'] = [string]$size
        $h['Idempotency-Key'] = 'public-smoke-upload'
        $r = Invoke-WebRequest -Uri "$base/api/v1/files?path=smoke/payload.txt" -Method Put -Headers $h -InFile $payload -ContentType 'application/octet-stream' -UseBasicParsing -TimeoutSec 10
        $upload = $r.Content | ConvertFrom-Json
        Assert-True ($upload.ok -eq $true -and $upload.bytes -eq $size -and $upload.sha256 -eq $sha) 'upload response mismatch'
    }
    Check 'upload with wrong hash returns 422 and preserves stored file' {
        $h = $auth.Clone()
        $h['X-Aether-SHA256'] = '0' * 64
        $h['X-Aether-Size'] = [string]$size
        $h['Idempotency-Key'] = 'public-smoke-upload-bad'
        $status = Status-Of { Invoke-WebRequest -Uri "$base/api/v1/files?path=smoke/payload.txt" -Method Put -Headers $h -InFile $payload -ContentType 'application/octet-stream' -UseBasicParsing -TimeoutSec 10 }
        Assert-True ($status -eq 422) "expected 422, got $status"
        $stored = Join-Path $workRoot 'smoke\payload.txt'
        Assert-True ((Test-Path -LiteralPath $stored) -and ((Get-FileHash -LiteralPath $stored -Algorithm SHA256).Hash.ToLowerInvariant() -eq $sha)) 'old file was damaged'
    }
    Check 'download returns identical content and SHA-256 header' {
        $downloaded = Join-Path $clientDir 'downloaded.txt'
        $r = Invoke-WebRequest -Uri "$base/api/v1/files?path=smoke/payload.txt" -Headers $auth -UseBasicParsing -OutFile $downloaded -PassThru -TimeoutSec 10
        Assert-True ($r.StatusCode -eq 200) 'download status'
        Assert-True ((Get-FileHash -LiteralPath $downloaded -Algorithm SHA256).Hash.ToLowerInvariant() -eq $sha) 'downloaded hash mismatch'
    }

    $scriptText = if ($env:OS -eq 'Windows_NT') {
        "Write-Output 'hello-smoke'; [Console]::Error.WriteLine('err-smoke'); cmd /c exit 7; exit `$LASTEXITCODE"
    } else {
        "echo hello-smoke; echo err-smoke >&2; exit 7"
    }
    $execJson = @{ script = $scriptText; workdir = '.'; timeoutMs = 5000 } | ConvertTo-Json -Compress
    $eh = $auth.Clone()
    $eh['Idempotency-Key'] = 'public-smoke-exec'

    Check 'exec returns real stdout, stderr, exit code and log files' {
        $r = Invoke-WebRequest -Uri "$base/api/v1/exec" -Method Post -Headers $eh -ContentType 'application/json' -Body $execJson -UseBasicParsing -TimeoutSec 15
        $firstContent = $r.Content
        $exec = $firstContent | ConvertFrom-Json
        Assert-True ($exec.ok -eq $true -and $exec.status -eq 'completed' -and $exec.exitCode -eq 7 -and $exec.timedOut -eq $false) 'exec status mismatch'
        Assert-True ($exec.stdout -match 'hello-smoke' -and $exec.stderr -match 'err-smoke') 'exec streams mismatch'
        $stdoutFile = Join-Path $workRoot ($exec.stdoutLog -replace '/', '\')
        Assert-True (Test-Path -LiteralPath $stdoutFile) 'stdout log missing'
        Assert-True ((Get-Content -LiteralPath $stdoutFile -Raw) -match 'hello-smoke') 'stdout log content mismatch'

        $r2 = Invoke-WebRequest -Uri "$base/api/v1/exec" -Method Post -Headers $eh -ContentType 'application/json' -Body $execJson -UseBasicParsing -TimeoutSec 15
        Assert-True ($r2.Content -eq $firstContent) 'idempotent replay response differs'
        $different = @{ script = $scriptText + ' '; workdir = '.'; timeoutMs = 5000 } | ConvertTo-Json -Compress
        $status = Status-Of { Invoke-WebRequest -Uri "$base/api/v1/exec" -Method Post -Headers $eh -ContentType 'application/json' -Body $different -UseBasicParsing -TimeoutSec 15 }
        Assert-True ($status -eq 409) "expected 409 for idempotency conflict, got $status"
    }

    $sleepScript = if ($env:OS -eq 'Windows_NT') { "Start-Sleep -Seconds 3; Write-Output 'should-not-finish'" } else { "sleep 3; echo should-not-finish" }
    $th = $auth.Clone()
    $th['Idempotency-Key'] = 'public-smoke-timeout'
    Check 'exec timeout kills the process and returns no fake completion' {
        $body = @{ script = $sleepScript; workdir = '.'; timeoutMs = 500 } | ConvertTo-Json -Compress
        $r = Invoke-WebRequest -Uri "$base/api/v1/exec" -Method Post -Headers $th -ContentType 'application/json' -Body $body -UseBasicParsing -TimeoutSec 15
        $timed = $r.Content | ConvertFrom-Json
        Assert-True ($timed.status -eq 'timed_out' -and $timed.timedOut -eq $true -and $timed.killed -eq $true) 'timeout flags mismatch'
        Assert-True ($timed.exitCode -eq $null -and $timed.stdout -notmatch 'should-not-finish') 'timeout returned completed output'
    }

    Check 'builtin tools are present without any external plugin active' {
        $tools = Invoke-RestMethod -Uri "$base/api/v1/tools" -Headers $auth -TimeoutSec 5
        $names = @($tools.tools | ForEach-Object name)
        foreach ($required in @('system-info','file-read','file-write','command')) {
            Assert-True ($names -contains $required) "missing builtin tool $required"
        }
        $infoBody = '{"arguments":{}}'
        $info = Invoke-RestMethod -Uri "$base/api/v1/tools/system-info/invoke" -Method Post -Headers $auth -ContentType 'application/json' -Body $infoBody -TimeoutSec 5
        Assert-True ($info.status -eq 'succeeded' -and $info.owner -eq 'core' -and $info.output.os.Length -gt 0) 'system-info failed'
    }

    Check 'O0 execution events record a real direct tool call as unlinked and expose schema v3 health' {
        $infoBody = '{"arguments":{}}'
        $info = Invoke-RestMethod -Uri "$base/api/v1/tools/system-info/invoke" -Method Post -Headers $auth -ContentType 'application/json' -Body $infoBody -TimeoutSec 5
        $toolCallId = $info.toolCallId
        Assert-True (-not [string]::IsNullOrWhiteSpace($toolCallId)) 'toolCallId missing'
        $events = Invoke-RestMethod -Uri "$base/api/v1/execution/events?toolCallId=$toolCallId" -Headers $auth -TimeoutSec 5
        Assert-True ($events.ok -eq $true -and @($events.events).Count -eq 2) 'expected started+completed execution events'
        $types = @($events.events | ForEach-Object type)
        Assert-True ($types -contains 'tool.call.started' -and $types -contains 'tool.call.completed') 'execution event types mismatch'
        $started = @($events.events | Where-Object type -eq 'tool.call.started')[0]
        Assert-True ($started.taskId -eq $null -and $started.sessionId -eq $null) 'direct tool call should not invent task/session'
        Assert-True ($started.linkage.taskId -eq 'unlinked' -and @($started.unlinkedFields) -contains 'taskId') 'unlinked linkage missing'
        $health = Invoke-RestMethod -Uri "$base/api/v1/execution/health" -Headers $auth -TimeoutSec 5
        Assert-True ($health.contract.schemaVersion -eq 1 -and @($health.eventStore.schemaVersions) -contains 3) 'execution contract/schema missing'
        Assert-True ($health.ingest.available -eq $true -and $health.ingest.writeFailures -eq 0) 'execution ingest health should be available with zero failures'
    }

    $pluginId = 'org.example.echo-tool'
    $pluginVersion = '1.0.0'
    $pluginTarget = Join-Path $workRoot "plugins\$pluginId\$pluginVersion"
    New-Item -ItemType Directory -Path $pluginTarget -Force | Out-Null
    Copy-Item -Path (Join-Path $PluginPackage '*') -Destination $pluginTarget -Recurse -Force
    Check 'refresh validates a copied plugin but does not enable it' {
        $scan = Invoke-RestMethod -Uri "$base/api/v1/plugins/refresh" -Method Post -Headers $auth -TimeoutSec 5
        $plugin = @($scan.plugins | Where-Object id -eq $pluginId)[0]
        Assert-True ($null -ne $plugin -and $plugin.activeVersion -eq $null -and $plugin.versions[0].state -eq 'validated') 'plugin state mismatch after refresh'
        $tools = Invoke-RestMethod -Uri "$base/api/v1/tools" -Headers $auth -TimeoutSec 5
        Assert-True (@($tools.tools | Where-Object name -eq 'example.echo').Count -eq 0) 'plugin tool appeared before enable'
    }
    Check 'enable registers plugin tool and invoke returns real plugin output' {
        $body = @{ config = @{ prefix = '[smoke] ' } } | ConvertTo-Json -Compress
        $enabled = Invoke-RestMethod -Uri "$base/api/v1/plugins/$pluginId/versions/$pluginVersion/enable" -Method Post -Headers $auth -ContentType 'application/json' -Body $body -TimeoutSec 10
        $plugin = @($enabled.plugins | Where-Object id -eq $pluginId)[0]
        Assert-True ($plugin.activeVersion -eq $pluginVersion) 'plugin not active'
        $tools = Invoke-RestMethod -Uri "$base/api/v1/tools" -Headers $auth -TimeoutSec 5
        Assert-True (@($tools.tools | Where-Object { $_.name -eq 'example.echo' -and $_.owner -eq $pluginId }).Count -eq 1) 'plugin tool missing'
        $invoke = @{ arguments = @{ message = 'hello' } } | ConvertTo-Json -Compress
        $call = Invoke-RestMethod -Uri "$base/api/v1/tools/example.echo/invoke" -Method Post -Headers $auth -ContentType 'application/json' -Body $invoke -TimeoutSec 10
        Assert-True ($call.status -eq 'succeeded' -and $call.output.message -eq '[smoke] hello' -and $call.output.pluginVersion -eq $pluginVersion) 'plugin invoke output mismatch'
        $stored = Invoke-RestMethod -Uri "$base/api/v1/tool-calls/$($call.toolCallId)" -Headers $auth -TimeoutSec 5
        Assert-True ($stored.status -eq 'succeeded' -and $stored.owner -eq $pluginId) 'tool call record mismatch'
    }
    Check 'same-version hot config changes next invocation without restart' {
        $body = @{ config = @{ prefix = '[hot] ' } } | ConvertTo-Json -Compress
        Invoke-RestMethod -Uri "$base/api/v1/plugins/$pluginId/versions/$pluginVersion/enable" -Method Post -Headers $auth -ContentType 'application/json' -Body $body -TimeoutSec 10 | Out-Null
        $invoke = @{ arguments = @{ message = 'again' } } | ConvertTo-Json -Compress
        $call = Invoke-RestMethod -Uri "$base/api/v1/tools/example.echo/invoke" -Method Post -Headers $auth -ContentType 'application/json' -Body $invoke -TimeoutSec 10
        Assert-True ($call.output.message -eq '[hot] again') 'hot config not reflected'
        Assert-True ($server.HasExited -eq $false) 'server process exited during hot config'
    }
    Check 'disable removes tool and uninstall deletes only that version' {
        Invoke-RestMethod -Uri "$base/api/v1/plugins/$pluginId/disable" -Method Post -Headers $auth -TimeoutSec 10 | Out-Null
        $tools = Invoke-RestMethod -Uri "$base/api/v1/tools" -Headers $auth -TimeoutSec 5
        Assert-True (@($tools.tools | Where-Object name -eq 'example.echo').Count -eq 0) 'disabled plugin tool still listed'
        $invoke = '{"arguments":{"message":"no"}}'
        $status = Status-Of { Invoke-WebRequest -Uri "$base/api/v1/tools/example.echo/invoke" -Method Post -Headers $auth -ContentType 'application/json' -Body $invoke -UseBasicParsing -TimeoutSec 5 }
        Assert-True ($status -eq 404) "expected 404 after disable, got $status"
        $removed = Invoke-RestMethod -Uri "$base/api/v1/plugins/$pluginId/versions/$pluginVersion" -Method Delete -Headers $auth -TimeoutSec 10
        Assert-True (-not (Test-Path -LiteralPath $pluginTarget)) 'plugin directory still exists after uninstall'
        Assert-True (@($removed.tombstones | Where-Object { $_.pluginId -eq $pluginId -and $_.version -eq $pluginVersion }).Count -eq 1) 'tombstone missing'
    }
}
catch {
    $script:failed++
    Write-Host "[FAIL] harness setup - $($_.Exception.Message)" -ForegroundColor Red
}
finally {
    if ($null -ne $server -and -not $server.HasExited) {
        Stop-Process -Id $server.Id -Force -ErrorAction SilentlyContinue
        try { $server.WaitForExit(3000) | Out-Null } catch { }
    }
    if ($script:failed -gt 0) {
        Write-Host "--- server stdout tail ---"
        if (Test-Path -LiteralPath $serverOut) { Get-Content -LiteralPath $serverOut -Tail 20 }
        Write-Host "--- server stderr tail ---"
        if (Test-Path -LiteralPath $serverErr) { Get-Content -LiteralPath $serverErr -Tail 20 }
    }
    if ($null -ne $server -and -not $server.HasExited) { Stop-Process -Id $server.Id -Force -ErrorAction SilentlyContinue }
    Start-Sleep -Milliseconds 300
    Remove-Item -LiteralPath $workRoot, $clientDir -Recurse -Force -ErrorAction SilentlyContinue
}

Write-Host "HTTP smoke summary: PASS=$($script:passed) FAIL=$($script:failed)"
if ($script:failed -gt 0) { exit 1 }
exit 0

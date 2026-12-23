# CI에서 배포와 작업 등록을 모의 상태로 검사한다.
# 스키마 변경 차단, 앱 복구와 실패 버전 재시도 방지를 확인한다.

[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot '../Deploy.Common.ps1')
. (Join-Path $PSScriptRoot '../Deploy.Runtime.ps1')
. (Join-Path $PSScriptRoot '../Deploy.Run.ps1')
$script:realWaitPendingReady = ${function:Wait-PendingReady}
$script:realConfirmAppRuntime = ${function:Confirm-AppRuntime}
$script:realGetRuntimeInput = ${function:Get-RuntimeInput}
$script:ExpectedRuntimeRevision = 'a' * 64
$script:RuntimeInput = $null
$script:RuntimeProvider = $null
$script:runtimeFailure = $false
$script:previousRuntimeFailure = $false
$script:runtimeCalls = 0
$script:configMismatch = $false
$script:candidateHealth = 'healthy'
$script:previousHealth = 'healthy'
$script:candidateStarted = [DateTimeOffset]::UtcNow.AddHours(-1)
$script:failInfraAfterCandidateFailure = $false
$script:pendingHealthFailure = $false
function Confirm-AppRuntime {
    param($Manifest, [string]$ExpectedRevision, [switch]$Establish, [ref]$Delivered)
    if ($null -ne $Delivered) { $Delivered.Value = $false }
    $script:runtimeCalls++
    if ($script:runtimeFailure -and $Manifest.version -eq '1.1.0') { throw 'Runtime command failed' }
    if ($script:previousRuntimeFailure -and $Manifest.version -eq '1.0.0') { throw 'Runtime command failed' }
    return ('a' * 64)
}
function Assert-RuntimePreflight { param($Manifest) }
function Get-RuntimeInput { return @{ Revision = 'a' * 64; Values = @{}; Json = '{}' } }
function Assert-ObjectRead { param([hashtable]$Values) }

function Assert-That {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw $Message }
}
function Assert-Throws {
    param([scriptblock]$Operation)
    $threw = $false
    try { & $Operation | Out-Null } catch { $threw = $true }
    Assert-That $threw 'Expected failure'
}

function Invoke-Compose {
    param([string[]]$Arguments)
    return $script:rows
}
$manifest = @{ migrations = @(@{ version = '1'; checksum = -123 }, @{ version = '2'; checksum = 456 }) }
$script:rows = "1$([char]9)SQL$([char]9)-123$([char]9)1$([char]10)2$([char]9)SQL$([char]9)456$([char]9)1"
Assert-Migrations $manifest
$script:rows = "1$([char]9)SQL$([char]9)-123$([char]9)1"
Assert-Throws { Assert-Migrations $manifest }
$script:rows = "1$([char]9)SQL$([char]9)-123$([char]9)0"
Assert-Throws { Assert-Migrations $manifest }
$script:rows = "1$([char]9)BASELINE$([char]9)NULL$([char]9)1$([char]10)2$([char]9)SQL$([char]9)456$([char]9)1"
Assert-Throws { Assert-Migrations $manifest }
Assert-Migrations $manifest -VerifiedBaseline
$script:rows = "1$([char]9)SQL$([char]9)NULL$([char]9)1"
Assert-Throws { Assert-Migrations $manifest -VerifiedBaseline }
$script:rows = "1$([char]9)BASELINE$([char]9)NULL$([char]9)0"
Assert-Throws { Assert-Migrations $manifest -VerifiedBaseline }

Assert-That ((Convert-BindPath 'C:\Fixture\minio-data') -ceq (Convert-BindPath '/run/desktop/mnt/host/c/Fixture/minio-data')) 'Windows bind normalization failed'
Assert-That ((Convert-BindPath 'C:\Fixture\minio-data') -ceq (Convert-BindPath 'C:\Fixture\minio-data')) 'Windows bind normalization failed'

function Invoke-Compose { param([string[]]$Arguments) return $script:containerIds }
$script:containerIds = ''
Assert-Throws { Get-ServiceContainer 'app' -IncludeStopped }
$script:containerIds = ('a' * 12) + [char]10 + ('b' * 12)
Assert-Throws { Get-ServiceContainer 'app' -IncludeStopped }
Assert-That (Test-StructuralFailure 'Image binding mismatch' $false) 'Image mismatch must hold'
Assert-That (Test-StructuralFailure 'Unexpected service container' $false) 'Service mismatch must hold'
Assert-That (-not (Test-StructuralFailure 'docker failed' $true)) 'Docker outage must defer'
Assert-That (-not (Test-StructuralFailure 'Database query unavailable' $true)) 'Database outage must defer'

function Assert-Image { param($Manifest) return 'image' }
function Get-ServiceContainer { param($Service, [switch]$IncludeStopped) return @{ Image = 'image'; State = $script:healthState } }
$script:healthState = @{ Running = $true; Health = @{ Status = 'healthy' } }
$script:probePaths = @()
function Invoke-Compose {
    param([string[]]$Arguments)
    Assert-That ($Arguments[0] -ceq 'exec' -and $Arguments[2] -ceq 'app') 'Unexpected probe command'
    Assert-That ($Arguments[5].Contains('${SERVER_PORT:-8080}')) 'Probe must use the container port'
    $script:probePaths += $Arguments[7]
    if ($script:health -eq 'docker failed') { throw 'docker failed' }
    if ($script:health -eq 'PROBE_FAILED') { return 'PROBE_FAILED' }
    return ('{"status":"' + $script:health + '"}')
}
$script:health = 'UP'
Assert-App @{}
Assert-That (($script:probePaths -join ',') -ceq '/actuator/health,/actuator/health/readiness') 'Unexpected probe endpoints'
$script:health = 'UNKNOWN'
Assert-Throws { Assert-App @{} }
foreach ($pair in @(@('docker failed', 'docker failed'), @('PROBE_FAILED', 'App health unavailable'))) {
    $script:health = $pair[0]
    try { Assert-App @{}; throw 'Expected failure' }
    catch { Assert-That ($_.Exception.Message -ceq $pair[1]) 'Health probe failure was misclassified' }
}
$script:healthState = @{ Running = $true }
Assert-Throws { Assert-App @{} }
Assert-Throws { Wait-PendingReady }
$script:healthState = @{ Running = $true; Health = @{} }
Assert-Throws { Wait-PendingReady }

function Assert-App { param($Manifest, [switch]$Proxied) throw $script:probeFailure }
foreach ($probe in @('Proxied API unavailable', 'App health status is not UP', 'sensitive unexpected error')) {
    $script:probeFailure = $probe
    try { Wait-App @{} -TimeoutSeconds 0; throw 'Expected timeout' }
    catch {
        $reason = Get-FailureReason $_
        $expected = if ($probe -eq 'sensitive unexpected error') { 'Operation failed' } else { $probe }
        Assert-That ($reason -ceq "App verification timed out ($expected)") 'Timeout reason was not sanitized'
    }
}

function Invoke-Tool {
    param([string]$Tool, [string[]]$Arguments)
    if ($Tool -ne 'gh') { throw 'Unexpected tool' }
    return '[[{"tag_name":"v1.9.0","draft":false,"prerelease":false,"assets":[{"name":"deployment.json"}]},{"tag_name":"v1.10.0","draft":false,"prerelease":false,"assets":[{"name":"deployment.json"}]},{"tag_name":"V99.0.0","draft":false,"prerelease":false,"assets":[{"name":"deployment.json"}]},{"tag_name":"v2.0.0-rc1","draft":false,"prerelease":true}]]'
}
Assert-That ((Get-LatestTag '1.2.0' @()) -ceq 'v1.10.0') 'Numeric ordering failed'
Assert-That ((Get-LatestTag '1.2.0' @('v1.10.0')) -ceq 'v1.9.0') 'Quarantine failed'

$script:old = @{ version = '1.0.0'; digest = 'sha256:old'; commit = 'old'; minimumDeployerVersion = '2.0.0'; deploymentMode = 'MAINTENANCE'; migrations = @(@{ version = '1'; checksum = 123 }) }
$script:new = @{ version = '1.1.0'; digest = 'sha256:new'; commit = 'new'; minimumDeployerVersion = '2.0.0'; deploymentMode = 'AUTO'; migrations = @(@{ version = '1'; checksum = 123 }) }
$script:sim = @{}
function Get-ReleaseManifest {
    param([string]$Tag)
    if ($Tag -eq 'v1.0.0') { return $script:old }
    if ($Tag -eq 'v1.1.0') { return $script:new }
    throw 'Unknown tag'
}
function Get-AppConfigHash {
    param([string]$Reference)
    if ($script:sim.afterReady -and $script:sim.lookupFault -like 'record-*') { $script:sim.recordChecking = $true }
    if ($Reference -like '*old') { if ($script:configMismatch) { return 'changed-hash' }; return 'old-hash' }
    return 'new-hash'
}
function Get-ServiceContainer {
    param([string]$Service, [switch]$IncludeStopped)
    if ($script:sim.ContainsKey('dockerFailure') -and $script:sim.dockerFailure) { throw 'docker failed' }
    if ($script:sim.recordChecking -and $script:sim.lookupFault -eq 'record-container') {
        $script:sim.lookupFault = $null; $script:sim.recordChecking = $false; $script:sim.afterReady = $false
        throw 'docker failed'
    }
    if ($script:sim.afterReady -and $script:sim.lookupFault -eq 'container') {
        $script:sim.lookupFault = $null; $script:sim.afterReady = $false
        throw 'docker failed'
    }
    if ($script:sim.missingApp) { throw 'Expected exactly one service container' }
    if ($script:sim.badLabel) { throw 'Unexpected service container' }
    return @{ Id = 'b' * 64; Config = @{ Labels = @{ 'com.docker.compose.config-hash' = ($script:sim.live + '-hash') } };
        Image = $script:sim.live; State = @{ Running = $script:sim.running; StartedAt = $script:candidateStarted;
            Health = @{ Status = $(if ($script:sim.live -eq 'new') { $script:candidateHealth } else { $script:previousHealth }) } } }
}
function Assert-App {
    param($Manifest, [switch]$Proxied)
    if ($script:pendingHealthFailure -and $Manifest.version -eq '1.1.0') { throw 'App health status is not UP' }
    if ($script:sim.recordChecking -and $script:sim.lookupFault -eq 'record-health') {
        $script:sim.lookupFault = $null; $script:sim.recordChecking = $false; $script:sim.afterReady = $false
        throw 'docker failed'
    }
    if ($script:sim.recordChecking) { $null = Assert-Image $Manifest }
    if ($script:sim.previousProbeBroken -and $Manifest.version -eq '1.0.0') { throw 'Proxied API unavailable' }
    if ($script:sim.probeBroken -and $Manifest.version -eq '1.1.0') { throw 'Proxied API unavailable' }
    if (-not $script:sim.running -or $script:sim.live -ne $(if ($Manifest.version -eq '1.0.0') { 'old' } else { 'new' })) { throw 'App unavailable' }
}
function Assert-Infrastructure {
    if ($script:sim.failNextInfra) { $script:sim.failNextInfra = $false; throw 'docker failed' }
    if ($script:sim.structuralBroken) { throw 'Unexpected infrastructure image' }; if ($script:sim.infraBroken) { throw 'docker failed' } }
function Get-SchemaHash {
    if ($script:sim.afterReady -and $script:sim.lookupFault -eq 'rollback-schema') {
        $script:sim.lookupFault = $null; $script:sim.afterReady = $false
        throw 'Database query unavailable'
    }
    if ($script:sim.schemaDrift) { return 'b' * 64 }; return 'a' * 64 }
function Wait-PendingReady { $script:sim.afterReady = $true; if ($script:sim.starting) { return 'starting' }; if ($script:sim.running) { return 'healthy' }; return 'stopped' }
function Get-InfraIdentity { return 'db,redis,minio' }
function Assert-Migrations { param($Manifest, [switch]$VerifiedBaseline)
    if ($script:sim.recordChecking -and $script:sim.lookupFault -eq 'record-db') {
        $script:sim.lookupFault = $null; $script:sim.recordChecking = $false; $script:sim.afterReady = $false
        throw 'Database query unavailable'
    }
    if ($script:sim.migrationBlocked -and $Manifest.version -eq '1.1.0') { throw 'Migration change' } }
function Assert-Ancestry { param($Previous, $Next) }
function Get-LatestTag {
    param($Current, $Quarantined)
    if ($Current -eq '1.0.0' -and 'v1.1.0' -notin $Quarantined) { return 'v1.1.0' }
    return $null
}
function Assert-Image { param($Manifest)
    $kind = if ($Manifest.version -eq '1.0.0') { 'previous' } else { 'target' }
    if ($script:sim.recordChecking -and $script:sim.lookupFault -eq ('record-image-' + $kind)) {
        $script:sim.lookupFault = $null; $script:sim.recordChecking = $false; $script:sim.afterReady = $false
        throw 'docker failed'
    }
    if ($script:sim.afterReady -and $script:sim.lookupFault -eq $kind) {
        $script:sim.lookupFault = $null; $script:sim.afterReady = $false
        throw 'docker failed'
    }
    if ($script:sim.badImage) { throw 'Image binding mismatch' }; if ($Manifest.version -eq '1.0.0') { return 'old' }; return 'new' }
function Invoke-Compose {
    param([string[]]$Arguments)
    if ($Arguments[0] -eq 'stop') { $script:sim.running = $false }
    if ($Arguments[0] -notin @('stop', 'pull')) { throw 'Unexpected compose action' }
}
function Set-App {
    param($Manifest)
    if ($script:sim.rollbackBroken -and $Manifest.version -eq '1.0.0') { throw 'App replacement failed' }
    $script:sim.live = if ($Manifest.version -eq '1.0.0') { 'old' } else { 'new' }
    $script:sim.running = $true
}
function Wait-App {
    param($Manifest, [int]$TimeoutSeconds = 360)
    $script:waitCalls++
    if ($script:sim.previousProbeBroken -and $Manifest.version -eq '1.0.0') { throw 'Proxied API unavailable' }
    if ($script:sim.probeBroken -and $Manifest.version -eq '1.1.0') {
        if ($script:sim.breakOnRecheck) { $script:sim.structuralBroken = $true }
        throw 'App verification timed out'
    }
    if ($script:sim.healthBroken -and $Manifest.version -eq '1.1.0') {
        if ($script:failInfraAfterCandidateFailure) {
            $script:sim.failNextInfra = $true
            $script:failInfraAfterCandidateFailure = $false
        }
        if ($script:sim.driftOnFailure) { $script:sim.schemaDrift = $true }
        throw 'App verification timed out'
    }
    Assert-App $Manifest
    if ($script:sim.failPostTarget -and $Manifest.version -eq '1.1.0') { $script:sim.failNextInfra = $true; $script:sim.failPostTarget = $false }
    if ($script:sim.failPostPrevious -and $Manifest.version -eq '1.0.0') { $script:sim.failNextInfra = $true; $script:sim.failPostPrevious = $false }
}

$temp = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString())
$script:waitCalls = 0
[void][IO.Directory]::CreateDirectory($temp)
try {
    foreach ($scenario in @('success', 'rollback', 'hold', 'migration', 'interrupted', 'transient', 'starting', 'pending-probe', 'previous-probe', 'missing-app', 'bad-label', 'bad-image', 'second-mismatch', 'previous-running', 'adopt-pending', 'lookup-container', 'lookup-target', 'lookup-previous', 'lookup-rollback-schema', 'lookup-record-container', 'lookup-record-image-target', 'lookup-record-image-previous', 'lookup-record-db', 'lookup-record-health', 'postcheck', 'rollback-postcheck', 'pending-start-timeout', 'baseline-checksum', 'drift', 'rollback-drift')) {
        $script:StateDirectory = Join-Path $temp $scenario
        $script:sim = @{ live = 'old'; running = $true; healthBroken = $false; rollbackBroken = $false; migrationBlocked = $false; infraBroken = $false; schemaDrift = $false; driftOnFailure = $false; starting = $false; probeBroken = $false; previousProbeBroken = $false; missingApp = $false; badLabel = $false; badImage = $false; structuralBroken = $false; breakOnRecheck = $false; afterReady = $false; recordChecking = $false; lookupFault = $null; failNextInfra = $false; failPostTarget = $false; failPostPrevious = $false }
        $beforeWait = $script:waitCalls
        Assert-That ((Invoke-Deployment 'Initialize' 'v1.0.0' ('a' * 64)) -eq 0) 'Initialization failed'
        Assert-That ($script:waitCalls -eq ($beforeWait + 1)) 'Initialization did not wait for health'
        if ($scenario -eq 'success') {
            $beforeWait = $script:waitCalls
            Assert-That ((Invoke-Deployment 'Resume' '') -eq 0 -and $script:waitCalls -eq ($beforeWait + 1)) 'Resume did not wait for health'
        }
        if ($scenario -in @('rollback', 'hold', 'rollback-postcheck')) { $script:sim.healthBroken = $true }
        if ($scenario -eq 'postcheck') { $script:sim.failPostTarget = $true }
        if ($scenario -eq 'rollback-postcheck') { $script:sim.failPostPrevious = $true }
        if ($scenario -eq 'hold') { $script:sim.rollbackBroken = $true }
        if ($scenario -eq 'migration') { $script:sim.migrationBlocked = $true }
        if ($scenario -eq 'baseline-checksum') { $script:new.migrations[0].checksum = 999 }
        if ($scenario -eq 'drift') { $script:sim.schemaDrift = $true }
        if ($scenario -eq 'rollback-drift') { $script:sim.healthBroken = $true; $script:sim.driftOnFailure = $true }
        if ($scenario -in @('interrupted', 'transient', 'starting', 'pending-probe', 'previous-probe', 'missing-app', 'bad-label', 'bad-image', 'second-mismatch', 'previous-running', 'adopt-pending', 'lookup-container', 'lookup-target', 'lookup-previous', 'lookup-rollback-schema', 'lookup-record-container', 'lookup-record-image-target', 'lookup-record-image-previous', 'lookup-record-db', 'lookup-record-health', 'pending-start-timeout')) {
            $path = Join-Path $script:StateDirectory 'state.json'
            $s = Get-Content -Raw $path | ConvertFrom-Json -AsHashtable
            $s.pending = $script:new
            $s.pendingInfra = 'db,redis,minio'
            $s.pendingSince = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
            if ($scenario -like 'lookup-record-*') { $s.pendingSince = [DateTimeOffset]::UtcNow.AddMinutes(-11).ToUnixTimeSeconds() }
            if ($scenario -eq 'pending-start-timeout') { $s.pendingSince = [DateTimeOffset]::UtcNow.AddMinutes(-11).ToUnixTimeSeconds() }
            Write-State $s
            $script:sim.running = $false
            if ($scenario -like 'lookup-*') {
                $script:sim.live = 'new'; $script:sim.running = $true
                $script:sim.lookupFault = $scenario.Substring(7)
                if ($scenario -eq 'lookup-rollback-schema') { $script:sim.live = 'old'; $script:sim.running = $false }
                if ($scenario -eq 'lookup-record-image-previous') { $script:sim.live = 'old' }
            }
            if ($scenario -in @('previous-running', 'adopt-pending')) { $script:sim.running = $true }
            if ($scenario -eq 'bad-label') { $script:sim.badLabel = $true }
            if ($scenario -eq 'bad-image') { $script:sim.badImage = $true }
            if ($scenario -eq 'second-mismatch') {
                $script:sim.live = 'new'; $script:sim.running = $true
                $script:sim.probeBroken = $true; $script:sim.breakOnRecheck = $true
            }
            if ($scenario -eq 'missing-app') { $script:sim.missingApp = $true }
            if ($scenario -eq 'previous-probe') { $script:sim.running = $true; $script:sim.previousProbeBroken = $true }
            if ($scenario -eq 'transient') { $script:sim.infraBroken = $true }
            if ($scenario -eq 'pending-probe') { $script:sim.live = 'new'; $script:sim.running = $true; $script:sim.probeBroken = $true }
            if ($scenario -in @('starting', 'pending-start-timeout')) { $script:sim.live = 'new'; $script:sim.running = $true; $script:sim.starting = $true }
        }
        $result = Invoke-Deployment 'Run' ''
        $state = Get-Content -Raw (Join-Path $script:StateDirectory 'state.json') | ConvertFrom-Json -AsHashtable
        switch ($scenario) {
            'success' { Assert-That ($result -eq 0 -and $state.current.version -eq '1.1.0' -and -not $state.pending) 'Deployment failed' }
            'rollback' { Assert-That ($result -eq 1 -and $state.current.version -eq '1.0.0' -and 'v1.1.0' -in $state.quarantined -and -not $state.hold) 'Rollback failed' }
            'transient' {
                Assert-That ($result -eq 1 -and $state.pending -and -not $state.hold) 'Transient outage held permanently'
                $state.pendingSince = [DateTimeOffset]::UtcNow.AddMinutes(-11).ToUnixTimeSeconds()
                Write-State $state
                Assert-That ((Invoke-Deployment 'Run' '') -eq 1) 'Expired outage did not defer'
                $state = Get-Content -Raw (Join-Path $script:StateDirectory 'state.json') | ConvertFrom-Json -AsHashtable
                Assert-That ($state.pending -and -not $state.hold) 'Unavailable Docker caused a hold'
                $script:sim.infraBroken = $false
                Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.running) 'Transient recovery failed'
            }
            'pending-start-timeout' {
                Assert-That ($result -eq 1 -and $script:sim.live -eq 'old' -and 'v1.1.0' -in $state.quarantined -and -not $state.hold) 'Timed out startup was not rolled back'
            }
            { $_ -in @('postcheck', 'rollback-postcheck') } {
                $expectedLive = if ($scenario -eq 'postcheck') { 'new' } else { 'old' }
                Assert-That ($result -eq 1 -and $state.pending -and -not $state.hold -and $script:sim.live -eq $expectedLive) 'Postcheck outage caused hold'
                if ($scenario -eq 'postcheck') {
                    Assert-That ($state.quarantined.Count -eq 0 -and -not $state['rollbackRequired']) 'Postcheck outage required rollback'
                } else {
                    Assert-That ($state['rollbackRequired'] -and 'v1.1.0' -in $state.quarantined) 'Rollback decision was lost'
                }
                $script:sim.healthBroken = $false
                $recovered = Invoke-Deployment 'Run' ''
                if ($scenario -eq 'postcheck') {
                    Assert-That ($recovered -eq 0 -and $script:sim.live -eq 'new') 'Healthy target was not promoted'
                } else {
                    Assert-That ($recovered -eq 1 -and $script:sim.live -eq 'old') 'Healthy rollback was not reconciled'
                }
            }
            { $_ -like 'lookup-*' } {
                Assert-That ($result -eq 1 -and $state.pending -and -not $state.hold -and $state.quarantined.Count -eq 0) 'Transient lookup caused hold or quarantine'
                $recovered = Invoke-Deployment 'Run' ''
                if ($scenario -eq 'lookup-record-image-previous') {
                    Assert-That ($recovered -eq 1 -and $script:sim.live -eq 'old') 'Previous lookup did not recover'
                } elseif ($scenario -eq 'lookup-rollback-schema') {
                    Assert-That ($recovered -eq 1 -and $script:sim.live -eq 'old' -and $script:sim.running) 'Rollback lookup did not recover'
                } else {
                    Assert-That ($recovered -eq 0 -and $script:sim.live -eq 'new') 'Transient lookup did not recover'
                }
            }
            'previous-running' {
                Assert-That ($result -eq 1 -and 'v1.1.0' -in $state.quarantined) 'Previous app was not retained'
                $events = Get-Content (Join-Path $script:StateDirectory 'events.jsonl') | ForEach-Object { $_ | ConvertFrom-Json -AsHashtable }
                Assert-That ($events[-1].reason -eq 'Previous app still running') 'Previous app reason missing'
            }
            'adopt-pending' {
                Assert-That ((Invoke-Deployment 'Adopt' 'v1.0.0' ('a' * 64)) -eq 0) 'Adoption failed'
                $state = Get-Content -Raw (Join-Path $script:StateDirectory 'state.json') | ConvertFrom-Json -AsHashtable
                Assert-That ('v1.1.0' -in $state.quarantined -and -not $state.pending) 'Adoption lost pending failure'
                Assert-That ((Invoke-Deployment 'Run' '') -eq 0 -and $script:sim.live -eq 'old') 'Adoption retried failed version'
                Assert-That ((Invoke-Deployment 'ClearFailure' 'v1.1.0') -eq 0) 'Clear failure failed'
                Assert-That ((Invoke-Deployment 'Run' '') -eq 0 -and $script:sim.live -eq 'new') 'Cleared version did not deploy'
            }
            { $_ -in @('bad-label', 'bad-image', 'second-mismatch') } {
                Assert-That ($result -eq 1 -and $state.hold -and $state.pending) 'Structural mismatch did not hold'
                Assert-That ($script:sim.live -eq $(if ($scenario -eq 'second-mismatch') { 'new' } else { 'old' })) 'Unknown app was replaced'
            }
            'missing-app' {
                Assert-That ($result -eq 1 -and $state.pending -and -not $state.hold) 'Missing app was held before deadline'
                $state.pendingSince = [DateTimeOffset]::UtcNow.AddMinutes(-11).ToUnixTimeSeconds()
                Write-State $state
                Assert-That ((Invoke-Deployment 'Run' '') -eq 1) 'Missing app did not stop'
                $state = Get-Content -Raw (Join-Path $script:StateDirectory 'state.json') | ConvertFrom-Json -AsHashtable
                Assert-That ($state.hold -and $state.pending -and -not $script:sim.running) 'Missing app was not held'
            }
            'previous-probe' {
                Assert-That ($result -eq 1 -and $state.pending -and -not $state.hold) 'Previous probe not deferred'
                $state.pendingSince = [DateTimeOffset]::UtcNow.AddMinutes(-11).ToUnixTimeSeconds()
                Write-State $state
                Assert-That ((Invoke-Deployment 'Run' '') -eq 1) 'Previous probe timeout did not stop'
                $state = Get-Content -Raw (Join-Path $script:StateDirectory 'state.json') | ConvertFrom-Json -AsHashtable
                Assert-That $state.hold 'Previous probe timeout did not hold'
            }
            'pending-probe' {
                Assert-That ($result -eq 1 -and $state.pending -and -not $state.hold -and $script:sim.live -eq 'new') 'Candidate rolled back before timeout'
                $path = Join-Path $script:StateDirectory 'state.json'
                $state.pendingSince = [DateTimeOffset]::UtcNow.AddMinutes(-11).ToUnixTimeSeconds()
                Write-State $state
                $result = Invoke-Deployment 'Run' ''
                $state = Get-Content -Raw $path | ConvertFrom-Json -AsHashtable
                Assert-That ($result -eq 1 -and $script:sim.live -eq 'old' -and 'v1.1.0' -in $state.quarantined -and -not $state.hold) 'Failed candidate probe was not rolled back'
                $events = Get-Content (Join-Path $script:StateDirectory 'events.jsonl') | ForEach-Object { $_ | ConvertFrom-Json -AsHashtable }
                Assert-That ($events[-1].reason -eq 'Proxied API unavailable') 'Failed probe reason missing'
            }
            'starting' {
                Assert-That ($result -eq 1 -and $state.pending -and -not $state.hold -and $script:sim.live -eq 'new') 'Starting app was replaced'
                $script:sim.starting = $false
                Assert-That ((Invoke-Deployment 'Run' '') -eq 0 -and $script:sim.live -eq 'new') 'Starting app did not recover'
            }
            'baseline-checksum' {
                Assert-That ($result -eq 1 -and $script:sim.live -eq 'old' -and $script:sim.running -and -not $state.pending) 'Changed baseline checksum was not blocked'
                $script:new.migrations[0].checksum = 123
            }
            'drift' { Assert-That ($result -eq 1 -and $script:sim.live -eq 'old' -and $script:sim.running -and -not $state.pending) 'Schema drift was not blocked' }
            'rollback-drift' { Assert-That ($result -eq 1 -and $state.hold -and $script:sim.live -eq 'new') 'Schema drift rollback was not blocked' }
            'hold' { Assert-That ($result -eq 1 -and $state.hold -and $state.pending) 'Failed rollback did not hold'
                $events = Get-Content (Join-Path $script:StateDirectory 'events.jsonl') | ForEach-Object { $_ | ConvertFrom-Json -AsHashtable }
                Assert-That ($events[-1].reason -eq 'Original: App verification timed out; rollback: App replacement failed') 'Failure reasons missing'
                Assert-That ('v1.1.0' -in $state.quarantined) 'Failed rollback did not quarantine'
                $script:sim.live = 'old'; $script:sim.running = $true; $script:sim.healthBroken = $false; $script:sim.rollbackBroken = $false
                Assert-That ((Invoke-Deployment 'Adopt' 'v1.0.0' ('a' * 64)) -eq 0) 'Held adoption failed'
                Assert-That ((Invoke-Deployment 'Run' '') -eq 0 -and $script:sim.live -eq 'old') 'Held adoption retried failed version'
            }
            'migration' { Assert-That ($result -eq 1 -and $state.current.version -eq '1.0.0' -and $script:sim.running -and -not $state.pending) 'Migration did not hold replacement' }
            'interrupted' { Assert-That ($result -eq 1 -and $script:sim.running -and $script:sim.live -eq 'old' -and 'v1.1.0' -in $state.quarantined) 'Interrupted recovery failed' }
        }
    }
    $script:StateDirectory = Join-Path $temp 'rollback-record'
    foreach ($key in @($script:sim.Keys)) {
        if ($script:sim[$key] -is [bool]) { $script:sim[$key] = $false }
    }
    $script:sim.live = 'old'
    $script:sim.running = $true
    Assert-That ((Invoke-Deployment 'Initialize' 'v1.0.0' ('a' * 64)) -eq 0) 'Rollback test initialization failed'
    $script:sim.healthBroken = $true
    $script:failInfraAfterCandidateFailure = $true
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.live -eq 'new') 'Rollback outage did not defer'
    $rollbackPath = Join-Path $script:StateDirectory 'state.json'
    $record = Get-Content -LiteralPath $rollbackPath -Raw | ConvertFrom-Json -AsHashtable
    Assert-That ($record.rollbackRequired -and $record.pending -and $record.current.version -eq '1.0.0' -and
        @($record.quarantined | Where-Object { $_ -eq 'v1.1.0' }).Count -eq 1) 'Confirmed failure was not recorded'
    $script:sim.healthBroken = $false
    $calls = $script:runtimeCalls
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.live -eq 'old' -and $script:runtimeCalls -eq $calls) 'Recovered candidate was promoted or queried'
    $record = Get-Content -LiteralPath $rollbackPath -Raw | ConvertFrom-Json -AsHashtable
    Assert-That (-not $record.pending -and -not $record.rollbackRequired -and
        @($record.quarantined | Where-Object { $_ -eq 'v1.1.0' }).Count -eq 1) 'Rollback record was not cleared'
    $record.pending = $script:new
    $record.pendingInfra = 'db,redis,minio'
    $record.pendingSince = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
    $record['rollbackRequired'] = $false
    Write-State $record
    $script:sim.live = 'new'
    $script:sim.healthBroken = $true
    $script:pendingHealthFailure = $true
    $script:failInfraAfterCandidateFailure = $true
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1) 'Pending failure did not defer'
    $record = Get-Content -LiteralPath $rollbackPath -Raw | ConvertFrom-Json -AsHashtable
    Assert-That ($record.rollbackRequired -and $record.pending) 'Pending failure was not recorded'
    $script:pendingHealthFailure = $false
    $script:sim.healthBroken = $false
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.live -eq 'old') 'Pending failure was promoted'
    $script:StateDirectory = Join-Path $temp 'compatibility'
    foreach ($key in @($script:sim.Keys)) {
        if ($script:sim[$key] -is [bool]) { $script:sim[$key] = $false }
    }
    $script:sim.live = 'old'
    $script:sim.running = $true
    Assert-That ((Invoke-Deployment 'Initialize' 'v1.0.0' ('a' * 64)) -eq 0) 'Compatibility initialization failed'
    $path = Join-Path $script:StateDirectory 'state.json'
    $saved = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    foreach ($field in @('current', 'pending')) {
        $changed = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
        if ($field -eq 'pending') { $changed.pending = $script:new.Clone() }
        $changed[$field] = $changed[$field].Clone()
        $changed[$field].minimumDeployerVersion = '1.0.0'
        Write-State $changed
        Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.running) 'Incompatible manifest was accepted'
        $actual = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
        Assert-That (-not $actual.hold) 'Incompatible state was changed'
        Write-State $saved
    }
    $saved.pending = $script:new
    $saved.pendingInfra = 'db,redis,minio'
    $saved.pendingSince = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
    Write-State $saved
    $script:sim.running = $false
    function Get-RuntimeInput { throw 'Runtime input unavailable' }
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and -not $script:sim.running) 'Unavailable input changed the app'
    $actual = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    Assert-That ($actual.pending -and -not $actual.hold -and $actual.quarantined.Count -eq 0) 'Unavailable input caused a permanent hold'
    function Get-RuntimeInput { return @{ Revision = 'a' * 64; Values = @{}; Json = '{}' } }
    Set-Item -Path Function:Wait-PendingReady -Value $script:realWaitPendingReady
    $saved.pendingSince = [DateTimeOffset]::UtcNow.AddMinutes(-20).ToUnixTimeSeconds()
    $saved['pendingGraceUntil'] = $null
    Write-State $saved
    $script:sim.live = 'new'
    $script:sim.running = $true
    $script:candidateHealth = 'unhealthy'
    $script:candidateStarted = [DateTimeOffset]::UtcNow
    $script:runtimeFailure = $true
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.live -eq 'new') 'Fresh candidate was replaced'
    $actual = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    $grace = $actual.pendingGraceUntil
    Assert-That ($grace -gt [DateTimeOffset]::UtcNow.ToUnixTimeSeconds() -and -not $actual.hold) 'Restart grace was not recorded'
    $script:runtimeFailure = $false
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.live -eq 'new') 'Starting candidate was replaced'
    $script:candidateHealth = 'healthy'
    $script:runtimeFailure = $true
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.live -eq 'new') 'Healthy candidate was replaced during a lookup failure'
    $script:sim['dockerFailure'] = $true
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.live -eq 'new') 'Docker outage caused replacement'
    $script:sim.dockerFailure = $false
    $script:candidateHealth = 'unhealthy'
    $actual = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    $actual.pendingGraceUntil = [DateTimeOffset]::UtcNow.AddSeconds(-1).ToUnixTimeSeconds()
    Write-State $actual
    $script:candidateStarted = [DateTimeOffset]::UtcNow
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.live -eq 'old') 'Expired candidate did not recover'
    $actual = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    Assert-That (-not $actual.pending -and -not $actual.hold -and 'v1.1.0' -in $actual.quarantined) 'Recovery did not quarantine candidate'
    $script:runtimeFailure = $false
    $script:runtimeCalls = 0
    $script:configMismatch = $true
    Assert-That ((Invoke-Deployment 'Resume' '') -eq 1 -and $script:runtimeCalls -eq 0) 'Resume sent input before checking recorded configuration'
    $script:configMismatch = $false
    $script:StateDirectory = Join-Path $temp 'untrusted-infrastructure'
    $script:sim.infraBroken = $true
    $script:runtimeCalls = 0
    Assert-That ((Invoke-Deployment 'Initialize' 'v1.0.0' ('a' * 64)) -eq 1 -and $script:runtimeCalls -eq 0) 'Initialization sent input before infrastructure validation'
    $script:sim.infraBroken = $false
    $script:StateDirectory = Join-Path $temp 'compatibility'
    $actual = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    $actual.pending = $script:new
    $actual.pendingInfra = 'db,redis,minio'
    $actual.pendingSince = [DateTimeOffset]::UtcNow.AddMinutes(-20).ToUnixTimeSeconds()
    $actual['pendingGraceUntil'] = [DateTimeOffset]::UtcNow.AddSeconds(-1).ToUnixTimeSeconds()
    Write-State $actual
    $script:sim.live = 'new'
    $script:sim.running = $true
    $script:candidateHealth = 'unhealthy'
    $script:configMismatch = $true
    $script:runtimeCalls = 0
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.live -eq 'new' -and $script:runtimeCalls -eq 0) 'Pending sent input before checking recorded configuration'
    $script:configMismatch = $false
    $actual = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    $actual.hold = $false
    Write-State $actual
    $script:sim.live = 'old'
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.live -eq 'old') 'Healthy previous app was replaced'
    $actual = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    Assert-That (-not $actual.pending -and 'v1.1.0' -in $actual.quarantined) 'Previous app was not reconciled'
    $actual.pending = $script:new
    $actual.pendingInfra = 'db,redis,minio'
    $actual.pendingSince = [DateTimeOffset]::UtcNow.AddMinutes(-20).ToUnixTimeSeconds()
    $actual['pendingGraceUntil'] = $null
    $actual['pendingPreviousGraceUntil'] = $null
    Write-State $actual
    $script:sim.live = 'old'
    $script:previousHealth = 'unhealthy'
    $script:candidateStarted = [DateTimeOffset]::UtcNow
    $script:previousRuntimeFailure = $true
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.live -eq 'old') 'Restarted previous app was replaced'
    $actual = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    $previousGrace = $actual.pendingPreviousGraceUntil
    Assert-That (-not $actual.hold -and $previousGrace -gt [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()) 'Previous startup did not receive grace'
    $script:previousRuntimeFailure = $false
    $script:candidateStarted = [DateTimeOffset]::UtcNow.AddSeconds(1)
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.live -eq 'old') 'Previous startup was interrupted'
    $actual = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    Assert-That ($actual.pendingPreviousGraceUntil -eq $previousGrace -and -not $actual.hold) 'Restart extended previous startup grace'
    $actual.pendingPreviousGraceUntil = [DateTimeOffset]::UtcNow.AddSeconds(-1).ToUnixTimeSeconds()
    Write-State $actual
    $script:previousRuntimeFailure = $true
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.live -eq 'old') 'Unhealthy previous app was replaced'
    $actual = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    Assert-That ($actual.hold -and $actual.pending) 'Previous app timeout did not hold'
    $actual.hold = $false
    $script:previousHealth = 'healthy'
    $script:previousRuntimeFailure = $false
    $script:sim.live = 'new'
    $actual['pendingGraceUntil'] = [DateTimeOffset]::UtcNow.AddSeconds(-1).ToUnixTimeSeconds()
    Write-State $actual
    $script:sim.rollbackBroken = $true
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.live -eq 'new') 'Broken rollback unexpectedly replaced app'
    $actual = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    Assert-That ($actual.hold -and $actual.pending) 'Broken rollback did not hold'
    $script:sim.rollbackBroken = $false
    $actual.hold = $false
    $actual['pendingGraceUntil'] = [DateTimeOffset]::UtcNow.AddSeconds(-1).ToUnixTimeSeconds()
    $actual['pendingPreviousGraceUntil'] = $null
    Write-State $actual
    $script:sim.live = 'old'
    $script:previousHealth = 'unhealthy'
    $script:candidateStarted = [DateTimeOffset]::UtcNow
    $script:wireStatus = 'WAITING'
    $script:sent = 0
    function Get-TrustedAppTarget {
        param($Manifest)
        return @{ Id = 'b' * 64; StartedAt = $script:candidateStarted }
    }
    function Invoke-RuntimeCommand {
        param([string]$ContainerId, [string]$Command, [string]$Json)
        if ($Command -eq 'status') { return $script:wireStatus }
        if ($Command -eq 'send') { $script:sent++; $script:wireStatus = 'a' * 64; return }
        throw 'Unexpected runtime command'
    }
    Set-Item -Path Function:Confirm-AppRuntime -Value $script:realConfirmAppRuntime
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.live -eq 'old' -and $script:sent -eq 1) 'Previous app was not given fresh input after rollback interruption'
    $actual = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    Assert-That (-not $actual.hold -and $actual.pendingPreviousGraceUntil -gt [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()) 'Previous grace reused the expired target deadline'
    $script:previousHealth = 'healthy'
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.live -eq 'old' -and $script:sent -eq 1) 'Previous app did not recover'
    $actual = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    Assert-That (-not $actual.pending -and -not $actual.hold -and 'v1.1.0' -in $actual.quarantined) 'Interrupted rollback was not reconciled'
    $actual.pending = $script:new
    $actual.pendingInfra = 'db,redis,minio'
    $actual.pendingSince = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
    Write-State $actual
    $script:sim.live = 'new'
    $script:candidateHealth = 'healthy'
    $script:providerMode = 'unavailable'
    $script:providerCalls = 0
    $script:RuntimeProvider = {
        $script:providerCalls++
        if ($script:providerMode -eq 'unavailable') { throw 'Input unavailable' }
        return @{
            RUNTIME_REVISION = $(if ($script:providerMode -eq 'rotated') { 'c' * 64 } else { 'a' * 64 })
            PROD_DB_USERNAME = 'test-user'; PROD_DB_PASSWORD = 'test-password'
            STORAGE_ACCESS_KEY = 'test-access'; STORAGE_SECRET_KEY = 'test-secret'
            JWT_KEY = 'test-jwt'; ADMIN_OTP_ENCRYPTION_KEY = 'test-otp'
            DISCORD_WEBHOOK_URL = 'test-url'; OUTBOUNDEMAIL_APIKEY = 'test-mail'
            FIREBASE_CREDENTIALS_JSON = '{"type":"service_account"}'
        }
    }
    Set-Item -Path Function:Get-RuntimeInput -Value $script:realGetRuntimeInput
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1) 'Unavailable provider promoted candidate'
    $actual = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    Assert-That ($actual.current.version -eq '1.0.0' -and $actual.pending.version -eq '1.1.0' -and -not $actual.hold) 'Provider failure changed pending state'
    $script:providerMode = 'rotated'
    Assert-That ((Invoke-Deployment 'Run' '') -eq 1) 'Rotated input promoted candidate'
    $actual = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    Assert-That ($actual.current.version -eq '1.0.0' -and $actual.pending.version -eq '1.1.0' -and $actual.hold) 'Rotation did not hold'
    $actual.hold = $false
    Write-State $actual
    $script:providerMode = 'available'
    Assert-That ((Invoke-Deployment 'Run' '') -eq 0) 'Healthy candidate was not promoted after retry'
    $actual = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable
    Assert-That ($actual.current.version -eq '1.1.0' -and -not $actual.pending -and -not $actual.hold) 'Retry did not record promotion'
    $script:providerMode = 'unavailable'
    $script:providerCalls = 0
    Assert-That ((Invoke-Deployment 'Run' '') -eq 0 -and $script:providerCalls -eq 0) 'Unchanged deployment queried input'
} finally { Remove-Item -LiteralPath $temp -Recurse -Force }
Write-Host 'Windows deployment mock checks passed'

# Scheduler registration uses an action supplied by the caller.
function Get-ScheduledTask {
    [CmdletBinding()]
    param($TaskName)
    return $global:PikSchedulerTestState.existing
}
function New-ScheduledTaskTrigger {
    param([switch]$Once, [datetime]$At, [timespan]$RepetitionInterval, [switch]$AtLogOn, [string]$User)
    return @{ Once = $Once; At = $At; Interval = $RepetitionInterval; AtLogOn = $AtLogOn; User = $User }
}
function New-ScheduledTaskSettingsSet {
    param($MultipleInstances, [switch]$StartWhenAvailable, [timespan]$ExecutionTimeLimit)
    return @{ MultipleInstances = $MultipleInstances; StartWhenAvailable = $StartWhenAvailable; Limit = $ExecutionTimeLimit }
}
function New-ScheduledTaskPrincipal {
    param($UserId, $LogonType, $RunLevel)
    return @{ UserId = $UserId; LogonType = $LogonType; RunLevel = $RunLevel }
}
function whoami { $global:LASTEXITCODE = 0; return 'test-user' }
function Register-ScheduledTask {
    param($TaskName, $Action, $Trigger, $Settings, $Principal, [switch]$Force)
    $global:PikSchedulerTestState.registered = @{ Name = $TaskName; Action = $Action; Trigger = $Trigger; Settings = $Settings; Principal = $Principal; Force = $Force }
}
$global:PikSchedulerTestState = @{ existing = $null; registered = $null }
$register = Join-Path $PSScriptRoot '../Register-DeployTask.ps1'
$taskAction = @{ Execute = 'test-executable'; Argument = 'test-argument' }
& $register -Action $taskAction -TaskName 'test-task' -WhatIf
Assert-That (-not $global:PikSchedulerTestState.registered) 'WhatIf registered a task'
& $register -Action $taskAction -TaskName 'test-task'
$task = $global:PikSchedulerTestState.registered
Assert-That ($task.Name -eq 'test-task' -and $task.Action.Execute -eq 'test-executable') 'Action was not preserved'
Assert-That ($task.Trigger.Count -eq 2 -and $task.Trigger[0].Once -and $task.Trigger[0].Interval.TotalMinutes -eq 2 -and
    $task.Trigger[1].AtLogOn -and $task.Trigger[1].User -eq 'test-user') 'Task triggers changed'
Assert-That ($task.Settings.MultipleInstances -eq 'IgnoreNew' -and $task.Settings.StartWhenAvailable -and $task.Settings.Limit.TotalHours -eq 1) 'Task settings changed'
Assert-That ($task.Principal.UserId -eq 'test-user' -and $task.Principal.LogonType -eq 'Interactive' -and $task.Principal.RunLevel -eq 'Limited') 'Task principal changed'
$global:PikSchedulerTestState.existing = @{ Name = 'test-task' }
$global:PikSchedulerTestState.registered = $null
Assert-Throws { & $register -Action $taskAction -TaskName 'test-task' }
Assert-That (-not $global:PikSchedulerTestState.registered) 'Existing task was replaced'
& $register -Action $taskAction -TaskName 'test-task' -Replace
Assert-That $global:PikSchedulerTestState.registered.Force 'Replace was not passed through'
Write-Host 'Scheduler mock checks passed'
& (Join-Path $PSScriptRoot 'Deploy.Runtime.Tests.ps1')

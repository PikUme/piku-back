# CI에서 배포와 작업 등록을 모의 상태로 검사한다.
# 스키마 변경 차단, 앱 복구와 실패 버전 재시도 방지를 확인한다.

[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot '../Deploy.Common.ps1')
. (Join-Path $PSScriptRoot '../Deploy.Run.ps1')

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

$fixtureDirectory = [IO.Directory]::CreateTempSubdirectory('pik69-path-').FullName
$fixtureFile = Join-Path $fixtureDirectory 'fixture.txt'
[IO.File]::WriteAllText($fixtureFile, 'fixture')
$savedTool = (Get-Command Invoke-Tool).ScriptBlock
try {
    $env:FIREBASE_CREDENTIALS_PATH = $fixtureFile
    $env:GEMINI_API_KEY = 'inherited-fixture'
    $script:providerCalls = 0
    $script:RuntimeProvider = {
        $script:providerCalls++
        $values = @{}
        foreach ($key in $script:AppKeys) { $values[$key] = 'fixture-value' }
        return $values
    }
    Initialize-AppRuntime
    Initialize-AppRuntime
    Assert-That ($script:providerCalls -eq 1) 'Runtime must be reused within one deployment'
    Assert-That ([string]::IsNullOrEmpty($env:GEMINI_API_KEY)) 'Optional value must not be inherited'
    Assert-That ($env:PROD_DB_USERNAME -ceq 'fixture-value') 'Runtime must be passed to Compose'
    Push-Location $fixtureDirectory
    try {
        $env:FIREBASE_CREDENTIALS_PATH = 'fixture.txt'
        Assert-Throws { Assert-FirebasePath }
    } finally { Pop-Location }
    $env:FIREBASE_CREDENTIALS_PATH = $fixtureFile
    $script:toolCalls = 0
    function Invoke-Tool { $script:toolCalls++; return 'unexpected' }
    foreach ($invalidPath in @((Join-Path $fixtureDirectory 'missing.txt'), $fixtureDirectory)) {
        $env:FIREBASE_CREDENTIALS_PATH = $invalidPath
        Assert-Throws { Invoke-Compose @('stop', '-t', '120', 'app') }
        Assert-Throws { Set-App @{ digest = 'sha256:fixture' } }
        Assert-That ($script:toolCalls -eq 0) 'Invalid file path must prevent app stop and creation'
    }
    Set-Item -Path Function:Invoke-Tool -Value $savedTool
    $env:FIREBASE_CREDENTIALS_PATH = $fixtureFile
    Clear-AppRuntime
    Assert-That ($env:GEMINI_API_KEY -ceq 'inherited-fixture') 'Process environment must be restored'
    $script:RuntimeProvider = { @{ PROD_DB_USERNAME = 'fixture-value' } }
    Assert-Throws { Initialize-AppRuntime }
    $script:RuntimeProvider = { @{ UNKNOWN = 'fixture-value' } }
    Assert-Throws { Initialize-AppRuntime }
    $script:RuntimeProvider = { throw 'sensitive provider failure' }
    try { Initialize-AppRuntime; throw 'Expected failure' }
    catch { Assert-That ($_.Exception.Message -ceq 'App runtime unavailable') 'Provider errors must be sanitized' }
    $env:FIREBASE_CREDENTIALS_PATH = $null
    Assert-Throws { Initialize-AppRuntime }
} finally {
    Set-Item -Path Function:Invoke-Tool -Value $savedTool
    Clear-AppRuntime
    $script:RuntimeProvider = $null
    Remove-Item -LiteralPath $fixtureDirectory -Recurse -Force
}

$savedHash = (Get-Command Get-AppConfigHash).ScriptBlock
$savedContainer = (Get-Command Get-ServiceContainer).ScriptBlock
$savedImage = (Get-Command Assert-Image).ScriptBlock
try {
    $script:previousHash = 'recorded-hash'
    $script:containerCalls = 0
    function Get-AppConfigHash {
        param([string]$Reference)
        if ($Reference.EndsWith('@old')) { return $script:previousHash }
        return 'target-hash'
    }
    function Get-ServiceContainer {
        $script:containerCalls++
        return @{ Image = 'new'; Config = @{ Labels = @{ 'com.docker.compose.config-hash' = 'target-hash' } } }
    }
    function Assert-Image { param($Manifest) return $Manifest.digest }
    $previous = @{ digest = 'old' }
    $target = @{ digest = 'new' }
    Assert-ReplacementTarget $previous $target 'recorded-hash'
    $script:containerCalls = 0
    $script:previousHash = 'changed-hash'
    try { Assert-ReplacementTarget $previous $target 'recorded-hash'; throw 'Expected failure' }
    catch { Assert-That ($_.Exception.Message -ceq 'Recorded configuration changed') 'Changed baseline must block promotion' }
    Assert-That ($script:containerCalls -eq 0) 'Baseline must be checked before target inspection'
} finally {
    Set-Item Function:Get-AppConfigHash -Value $savedHash
    Set-Item Function:Get-ServiceContainer -Value $savedContainer
    Set-Item Function:Assert-Image -Value $savedImage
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
function Get-ServiceContainer { param($Service, [switch]$IncludeStopped) return @{ Image = 'image'; State = $script:healthState; NetworkSettings = @{ Networks = @{ 'pikume-prod_default' = @{} } } } }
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

function Assert-AppRuntime {
    Assert-That (-not [string]::IsNullOrWhiteSpace($env:APP_IMAGE)) 'App image must be set before runtime checks'
    $script:runtimeChecks++
}
$script:runtimeChecks = 0

$script:old = @{ version = '1.0.0'; digest = 'sha256:old'; commit = 'old'; deploymentMode = 'MAINTENANCE'; migrations = @(@{ version = '1'; checksum = 123 }) }
$script:new = @{ version = '1.1.0'; digest = 'sha256:new'; commit = 'new'; deploymentMode = 'AUTO'; migrations = @(@{ version = '1'; checksum = 123 }) }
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
    if ($Reference -like '*old') { return 'old-hash' }
    return 'new-hash'
}
function Get-ServiceContainer {
    param([string]$Service, [switch]$IncludeStopped)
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
    return @{ Config = @{ Labels = @{ 'com.docker.compose.config-hash' = ($script:sim.live + '-hash') } }; Image = $script:sim.live; State = @{ Running = $script:sim.running; Health = @{ Status = 'healthy' } } }
}
function Assert-App {
    param($Manifest, [switch]$Proxied)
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
    if ($script:sim.previousProbeBroken -and $Manifest.version -eq '1.0.0') { throw 'Proxied API unavailable' }
    if ($script:sim.probeBroken -and $Manifest.version -eq '1.1.0') {
        if ($script:sim.breakOnRecheck) { $script:sim.structuralBroken = $true }
        throw 'App verification timed out'
    }
    if ($script:sim.healthBroken -and $Manifest.version -eq '1.1.0') {
        if ($script:sim.driftOnFailure) { $script:sim.schemaDrift = $true }
        throw 'App verification timed out'
    }
    Assert-App $Manifest
    if ($script:sim.failPostTarget -and $Manifest.version -eq '1.1.0') { $script:sim.failNextInfra = $true; $script:sim.failPostTarget = $false }
    if ($script:sim.failPostPrevious -and $Manifest.version -eq '1.0.0') { $script:sim.failNextInfra = $true; $script:sim.failPostPrevious = $false }
}

$temp = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString())
[void][IO.Directory]::CreateDirectory($temp)
try {
    foreach ($scenario in @('success', 'rollback', 'hold', 'migration', 'interrupted', 'transient', 'starting', 'pending-probe', 'previous-probe', 'missing-app', 'bad-label', 'bad-image', 'second-mismatch', 'previous-running', 'adopt-pending', 'lookup-container', 'lookup-target', 'lookup-previous', 'lookup-rollback-schema', 'lookup-record-container', 'lookup-record-image-target', 'lookup-record-image-previous', 'lookup-record-db', 'lookup-record-health', 'rollback-persist', 'postcheck', 'rollback-postcheck', 'pending-start-timeout', 'baseline-checksum', 'drift', 'rollback-drift')) {
        $script:StateDirectory = Join-Path $temp $scenario
        $script:sim = @{ live = 'old'; running = $true; healthBroken = $false; rollbackBroken = $false; migrationBlocked = $false; infraBroken = $false; schemaDrift = $false; driftOnFailure = $false; starting = $false; probeBroken = $false; previousProbeBroken = $false; missingApp = $false; badLabel = $false; badImage = $false; structuralBroken = $false; breakOnRecheck = $false; afterReady = $false; recordChecking = $false; lookupFault = $null; failNextInfra = $false; failPostTarget = $false; failPostPrevious = $false }
        $env:APP_IMAGE = $null
        Assert-That ((Invoke-Deployment 'Initialize' 'v1.0.0' ('a' * 64)) -eq 0) 'Initialization failed'
        if ($scenario -in @('rollback', 'hold', 'rollback-postcheck')) { $script:sim.healthBroken = $true }
        if ($scenario -eq 'postcheck') { $script:sim.failPostTarget = $true }
        if ($scenario -eq 'rollback-postcheck') { $script:sim.failPostPrevious = $true }
        if ($scenario -eq 'hold') { $script:sim.rollbackBroken = $true }
        if ($scenario -eq 'migration') { $script:sim.migrationBlocked = $true }
        if ($scenario -eq 'baseline-checksum') { $script:new.migrations[0].checksum = 999 }
        if ($scenario -eq 'drift') { $script:sim.schemaDrift = $true }
        if ($scenario -eq 'rollback-drift') { $script:sim.healthBroken = $true; $script:sim.driftOnFailure = $true }
        if ($scenario -in @('interrupted', 'transient', 'starting', 'pending-probe', 'previous-probe', 'missing-app', 'bad-label', 'bad-image', 'second-mismatch', 'previous-running', 'adopt-pending', 'lookup-container', 'lookup-target', 'lookup-previous', 'lookup-rollback-schema', 'lookup-record-container', 'lookup-record-image-target', 'lookup-record-image-previous', 'lookup-record-db', 'lookup-record-health', 'rollback-persist', 'pending-start-timeout')) {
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
            if ($scenario -eq 'rollback-persist') {
                $script:sim.live = 'new'; $script:sim.running = $true; $script:sim.probeBroken = $true
                $script:sim.lookupFault = 'rollback-schema'
                $s.pendingSince = [DateTimeOffset]::UtcNow.AddMinutes(-11).ToUnixTimeSeconds()
                Write-State $s
            }
            if ($scenario -eq 'pending-probe') { $script:sim.live = 'new'; $script:sim.running = $true; $script:sim.probeBroken = $true }
            if ($scenario -in @('starting', 'pending-start-timeout')) { $script:sim.live = 'new'; $script:sim.running = $true; $script:sim.starting = $true }
        }
        $result = Invoke-Deployment 'Run' ''
        $state = Get-Content -Raw (Join-Path $script:StateDirectory 'state.json') | ConvertFrom-Json -AsHashtable
        switch ($scenario) {
            'success' {
                Assert-That ($result -eq 0 -and $state.current.version -eq '1.1.0' -and -not $state.pending) 'Deployment failed'
                $checks = $script:runtimeChecks
                Assert-That ((Invoke-Deployment 'Run' '') -eq 0 -and $script:runtimeChecks -eq $checks) 'Idle deployment queried credentials'
            }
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
            'rollback-persist' {
                Assert-That ($result -eq 1 -and $state.pending -and $state.rollbackRequired -and
                    @($state.quarantined | Where-Object { $_ -eq 'v1.1.0' }).Count -eq 1) 'Confirmed failure was not persisted'
                $script:sim.probeBroken = $false
                Assert-That ((Invoke-Deployment 'Run' '') -eq 1 -and $script:sim.live -eq 'old') 'Failed target was promoted'
                $state = Get-Content -Raw (Join-Path $script:StateDirectory 'state.json') | ConvertFrom-Json -AsHashtable
                Assert-That (-not $state.rollbackRequired -and -not $state.pending -and
                    @($state.quarantined | Where-Object { $_ -eq 'v1.1.0' }).Count -eq 1) 'Rollback state was not cleared'
            }
            'pending-start-timeout' {
                Assert-That ($result -eq 1 -and $script:sim.live -eq 'old' -and 'v1.1.0' -in $state.quarantined -and -not $state.hold) 'Timed out startup was not rolled back'
            }
            { $_ -in @('postcheck', 'rollback-postcheck') } {
                $expectedLive = if ($scenario -eq 'postcheck') { 'new' } else { 'old' }
                $expectedQuarantine = if ($scenario -eq 'postcheck') { 0 } else { 1 }
                Assert-That ([bool]$state['rollbackRequired'] -eq ($scenario -eq 'rollback-postcheck')) 'Rollback decision was not preserved'
                Assert-That ($result -eq 1 -and $state.pending -and -not $state.hold -and
                    $state.quarantined.Count -eq $expectedQuarantine -and $script:sim.live -eq $expectedLive) 'Postcheck outage caused incorrect state'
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
} finally { Remove-Item -LiteralPath $temp -Recurse -Force }
Write-Host 'Windows deployment mock checks passed'

# Scheduler registration uses an action supplied by the caller.
function Get-ScheduledTask {
    [CmdletBinding()]
    param($TaskName)
    return $global:PikSchedulerTestState.existing
}
function New-ScheduledTaskTrigger {
    param([switch]$Once, [switch]$AtLogOn, [string]$User, [datetime]$At, [timespan]$RepetitionInterval)
    return @{ Once = $Once; AtLogOn = $AtLogOn; User = $User; At = $At; Interval = $RepetitionInterval }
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

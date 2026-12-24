# CI에서 배포와 작업 등록을 모의 상태로 검사한다.
# 새 SQL 적용과 Flyway 실패 시에만 직전 앱을 복구하는지 확인한다.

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

function Invoke-Compose {
    param([string[]]$Arguments)
    return $script:rows
}
$manifest = @{ migrations = @(@{ version = '1'; checksum = -123; script = 'V1__baseline.sql'; sha256 = ('a' * 64) }, @{ version = '2'; checksum = 456; script = 'nested/V2__change.sql'; sha256 = ('a' * 64) }) }
$legacyManifest = @{ migrations = @(@{ version = '1'; checksum = -123 }, @{ version = '2'; checksum = 456 }) }
function Set-HistoryRows {
    param([string[]]$First, [string[]]$Second)
    $script:rows = @(($First -join [char]9), ($Second -join [char]9)) -join [char]10
}
Set-HistoryRows @('1', 'SQL', '-123', '1', 'V1__baseline.sql') @('2', 'SQL', '456', '1', 'nested/V2__change.sql')
$historyHash = Assert-Migrations $manifest -ReturnHistoryHash
Assert-Migrations $manifest -ExpectedHistoryHash $historyHash
$firstManifest = @{ migrations = @($manifest.migrations[0]) }
$firstRows = (@('1', 'SQL', '-123', '1', 'V1__baseline.sql') -join [char]9)
$firstHash = Get-Sha256 $firstRows
Assert-Migrations $manifest -PrefixHistoryHash $firstHash -PrefixCount 1
Assert-Migrations $legacyManifest -Candidate $manifest
$renamed = @{ migrations = @(@{ version = '1'; checksum = -123; script = 'V1__renamed.sql'; sha256 = ('a' * 64) }, @{ version = '2'; checksum = 456; script = 'nested/V2__change.sql'; sha256 = ('a' * 64) }) }
Assert-Throws { Assert-Migrations $legacyManifest -Candidate $renamed }
Assert-Throws { Assert-Migrations $manifest -Candidate $renamed }
$script:rows = (@('1', 'SQL', '-123', '1', 'V1__baseline.sql') -join [char]9)
Assert-Throws { Assert-Migrations $manifest }
Set-HistoryRows @('1', 'BASELINE', 'NULL', '1', '<< Flyway Baseline >>') @('2', 'SQL', '456', '1', 'nested/V2__change.sql')
Assert-Throws { Assert-Migrations $manifest }
Assert-Migrations $manifest -VerifiedBaseline
Assert-Throws { Assert-Migrations $manifest -VerifiedBaseline -ExpectedHistoryHash $historyHash }
Assert-Throws { Assert-Migrations $manifest -VerifiedBaseline -PrefixHistoryHash $firstHash -PrefixCount 1 }
Assert-Migrations $legacyManifest -VerifiedBaseline -Candidate $renamed
Set-HistoryRows @('2', 'SQL', '456', '1', 'nested/V2__change.sql') @('1', 'SQL', '-123', '1', 'V1__baseline.sql')
Assert-Throws { Assert-Migrations $manifest -VerifiedBaseline }
$script:rows = (@('1', 'SQL', 'NULL', '1', 'V1__baseline.sql') -join [char]9)
Assert-Throws { Assert-Migrations $manifest -VerifiedBaseline }
$script:rows = (@('1', 'BASELINE', 'NULL', '0', '<< Flyway Baseline >>') -join [char]9)
Assert-Throws { Assert-Migrations $manifest -VerifiedBaseline }

Assert-That ((Convert-BindPath 'C:\Fixture\minio-data') -ceq (Convert-BindPath '/run/desktop/mnt/host/c/Fixture/minio-data')) 'Windows bind normalization failed'
Assert-That ((Convert-BindPath 'C:\Fixture\minio-data') -ceq (Convert-BindPath 'C:\Fixture\minio-data')) 'Windows bind normalization failed'

function Invoke-Compose { param([string[]]$Arguments) return $script:containerIds }
$script:containerIds = ''
Assert-Throws { Get-ServiceContainer 'app' -IncludeStopped }
$script:containerIds = ('a' * 12) + [char]10 + ('b' * 12)
Assert-Throws { Get-ServiceContainer 'app' -IncludeStopped }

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
$script:healthState = @{ Running = $true; Health = @{} }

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
}

$script:dockerArguments = @()
function Invoke-Tool {
    param([string]$Tool, [string[]]$Arguments)
    if ($Tool -ne 'docker') { throw 'Unexpected tool' }
    if ($Arguments[0] -eq 'ps') { return '' }
    if ($Arguments[0] -eq 'run' -and $Arguments[-1] -ceq 'test -x /app/migrate') { return '' }
    throw 'Unexpected command'
}
function docker {
    $script:dockerArguments = @($args)
    $global:LASTEXITCODE = 42
}
try {
    $script:AppRuntimeValues = @{ PROD_DB_USERNAME = 'fixture-user'; PROD_DB_PASSWORD = 'fixture-password' }
    $runner = @{ minimumDeployerVersion = '2.0.0'; digest = 'sha256:fixture' }
    Assert-MigrationRunner $runner
    Assert-Throws { Assert-MigrationRunner @{ minimumDeployerVersion = '1.0.0'; digest = 'sha256:fixture' } }
    Assert-That ((Invoke-FlywayMigration $runner) -eq 42) 'Flyway exit code was lost'
    $arguments = $script:dockerArguments -join ' '
    Assert-That ($arguments.Contains('--name pikume-prod-migrate') -and $arguments.Contains('--pull never') -and
        $arguments.Contains('--network pikume-prod_default') -and $arguments.Contains('-e PROD_DB_USERNAME -e PROD_DB_PASSWORD') -and
        $arguments.Contains('--entrypoint /app/migrate') -and $arguments -notmatch 'fixture-user|fixture-password') 'Flyway invocation changed'
} finally {
    $script:AppRuntimeValues = $null
    Remove-Item Function:docker
}

$deployedV1 = @{ migrations = @(@{ version = '1'; checksum = 123 }) }
$skippedRelease = @{ migrations = @(@{ version = '1'; checksum = 123; script = 'V1__baseline.sql'; sha256 = ('a' * 64) }, @{ version = '2'; checksum = 200; script = 'V2__change.sql'; sha256 = ('a' * 64) }) }
$candidate = @{ migrations = @(@{ version = '1'; checksum = 123; script = 'V1__baseline.sql'; sha256 = ('a' * 64) }, @{ version = '2'; checksum = 201; script = 'V2__change.sql'; sha256 = ('a' * 64) }) }
Assert-That (Test-MigrationExtension $deployedV1 $candidate) 'Unapplied SQL from a skipped release blocked deployment'
Assert-Throws { Test-MigrationExtension $skippedRelease $candidate }

$previous = @{ migrations = @(@{ version = '1'; checksum = 123; script = 'V1__baseline.sql'; sha256 = ('a' * 64) }, @{ version = '2'; checksum = -45; script = 'V2__change.sql'; sha256 = ('a' * 64) }) }
$extended = @{ migrations = @(@{ version = '1'; checksum = 123; script = 'V1__baseline.sql'; sha256 = ('a' * 64) }, @{ version = '2'; checksum = -45; script = 'V2__change.sql'; sha256 = ('a' * 64) }, @{ version = '10'; checksum = 789; script = 'V10__next.sql'; sha256 = ('a' * 64) }) }
$changedBytes = @{ migrations = @(@{ version = '1'; checksum = 123; script = 'V1__baseline.sql'; sha256 = ('b' * 64) }, @{ version = '2'; checksum = -45; script = 'V2__change.sql'; sha256 = ('a' * 64) }) }
Assert-Throws { Test-MigrationExtension $previous $changedBytes }
$missingFingerprint = @{ migrations = @(@{ version = '1'; checksum = 123; script = 'V1__baseline.sql' }, @{ version = '2'; checksum = -45; script = 'V2__change.sql'; sha256 = ('a' * 64) }) }
Assert-Throws { Test-MigrationExtension $previous $missingFingerprint }
Assert-That (Test-MigrationExtension $previous $extended) 'New SQL was not detected'
Assert-That (-not (Test-MigrationExtension $previous $previous)) 'Unchanged SQL was detected'
Assert-That ((Compare-MigrationVersion '10' '2') -gt 0 -and (Compare-MigrationVersion '2.0' '2') -eq 0) 'Version ordering failed'
foreach ($versions in @(
    @{ migrations = @(@{ version = '1'; checksum = 123; script = 'V1__baseline.sql'; sha256 = ('a' * 64) }) },
    @{ migrations = @(@{ version = '1'; checksum = 999; script = 'V1__baseline.sql'; sha256 = ('a' * 64) }, @{ version = '2'; checksum = -45; script = 'V2__change.sql'; sha256 = ('a' * 64) }) },
    @{ migrations = @(@{ version = '1'; checksum = 123; script = 'V1__baseline.sql'; sha256 = ('a' * 64) }, @{ version = '1.5'; checksum = 12; script = 'V1.5__insert.sql'; sha256 = ('a' * 64) }, @{ version = '2'; checksum = -45; script = 'V2__change.sql'; sha256 = ('a' * 64) }) },
    @{ migrations = @(@{ version = '1'; checksum = 123; script = 'V1__baseline.sql'; sha256 = ('a' * 64) }, @{ version = '2'; checksum = -45; script = 'V2__change.sql'; sha256 = ('a' * 64) }, @{ version = '2.0'; checksum = 12; script = 'V2.0__duplicate.sql'; sha256 = ('a' * 64) }) },
    @{ migrations = @(@{ version = '1'; checksum = 123; script = 'V1__renamed.sql'; sha256 = ('a' * 64) }, @{ version = '2'; checksum = -45; script = 'V2__change.sql'; sha256 = ('a' * 64) }) },
    @{ migrations = @(@{ version = '1'; checksum = 123; script = 'V1__renamed.sql'; sha256 = ('a' * 64) }, @{ version = '2'; checksum = -45; script = 'V2__change.sql'; sha256 = ('a' * 64) }, @{ version = '10'; checksum = 789; script = 'V10__next.sql'; sha256 = ('a' * 64) }) },
    @{ migrations = @(@{ version = '1'; checksum = 123 }, @{ version = '2'; checksum = -45; script = 'V2__change.sql'; sha256 = ('a' * 64) }) }
)) { Assert-Throws { Test-MigrationExtension $previous $versions } }

$script:old = @{ version = '1.0.0'; digest = 'sha256:old'; commit = 'old'; deploymentMode = 'MAINTENANCE'; minimumDeployerVersion = '1.0.0'; migrations = $previous.migrations }
$script:new = @{ version = '2.1.0'; digest = 'sha256:new'; commit = 'new'; deploymentMode = 'AUTO'; minimumDeployerVersion = '2.0.0'; migrations = $extended.migrations }
function Get-ReleaseManifest { param($Tag) if ($Tag -eq 'v1.0.0') { return $script:old }; if ($Tag -eq 'v2.1.0') { return $script:new }; throw 'Unknown tag' }
function Get-AppConfigHash {
    param($Reference)
    if ($Reference -like '*old') { return 'old-hash' }
    if ($script:sim.configChangedBeforeStart -and -not $script:sim.running) { return 'changed-hash' }
    return 'new-hash'
}
function Get-ServiceContainer {
    param($Service, [switch]$IncludeStopped)
    $hash = $script:sim.live + '-hash'
    if ($script:sim.live -eq 'new' -and $script:sim.runningLabelChanged) { $hash = 'changed-hash' }
    $id = 'a' * 64
    return @{ Id = $id; Image = $script:sim.live; Config = @{ Labels = @{ 'com.docker.compose.config-hash' = $hash } }; State = @{ Running = $script:sim.running } }
}
function Assert-App {
    param($Manifest, [switch]$Proxied)
    $expected = if ($Manifest.version -eq '1.0.0') { 'old' } else { 'new' }
    if (-not $script:sim.running -or $script:sim.live -ne $expected -or ($expected -eq 'new' -and $script:sim.appFailure) -or ($expected -eq 'old' -and $script:sim.restoreFailure)) { throw 'App health status is not UP' }
}
function Wait-App { param($Manifest) Assert-App $Manifest -Proxied }
function Assert-Infrastructure { }
function Get-InfraIdentity { return 'db,redis,minio' }
function Get-SchemaHash { if ($script:sim.drift) { return 'b' * 64 }; return 'a' * 64 }
function Assert-Migrations {
    param($Manifest, [switch]$VerifiedBaseline, $Candidate, [string]$ExpectedHistoryHash, [string]$PrefixHistoryHash,
        [int]$PrefixCount, [switch]$ReturnHistoryHash)
    $expected = if ($script:sim.database -eq '1.0.0') { $script:old } else { $script:new }
    if ($script:sim.dbMismatch -or $Manifest.migrations.Count -ne $expected.migrations.Count) { throw 'Unexpected Flyway history' }
    for ($i = 0; $i -lt $expected.migrations.Count; $i++) {
        if ($Manifest.migrations[$i].version -ne $expected.migrations[$i].version -or $Manifest.migrations[$i].checksum -ne $expected.migrations[$i].checksum) { throw 'Unexpected Flyway history' }
    }
    $hash = if ($script:sim.database -eq '1.0.0') { 'a' * 64 } else { 'b' * 64 }
    if ($script:sim.historyChanged -or ($ExpectedHistoryHash -and $ExpectedHistoryHash -cne $hash) -or
        ($PrefixHistoryHash -and $PrefixHistoryHash -cne ('a' * 64))) { throw 'Flyway history changed' }
    if ($ReturnHistoryHash) { return $hash }
}
function Assert-Ancestry { param($Previous, $Next) }
function Assert-Image { param($Manifest) if ($Manifest.version -eq '1.0.0') { return 'old' }; return 'new' }
function Assert-MigrationRunner { param($Manifest) if ($script:sim.oldRunner) { throw 'Migration runner unavailable' } }
function Assert-NoMigrationRunning { if ($script:sim.activeMigration) { throw 'Migration already running' } }
function Get-LatestTag { param($Current, $Quarantined) if ($Current -eq '1.0.0' -and 'v2.1.0' -notin $Quarantined) { return 'v2.1.0' }; return $null }
function Invoke-Compose {
    param([string[]]$Arguments)
    if ($Arguments[0] -eq 'stop') { $script:sim.running = $false }
    elseif ($Arguments[0] -ne 'pull') { throw 'Unexpected compose action' }
}
function Set-App { param($Manifest) $script:sim.live = 'new'; $script:sim.running = $true; $script:sim.starts++ }
function Invoke-FlywayMigration {
    param($Manifest)
    $script:sim.migrations++
    if ($script:sim.exitCode -eq 0) { $script:sim.database = $Manifest.version; $script:sim.drift = $true }
    if ($script:sim.driftOnFailure) { $script:sim.dbMismatch = $true; $script:sim.drift = $true }
    if ($script:sim.historyOnFailure) { $script:sim.historyChanged = $true }
    return $script:sim.exitCode
}
function Invoke-Tool {
    param($Tool, [string[]]$Arguments)
    if ($Tool -ne 'docker' -or $Arguments[0] -ne 'start' -or $Arguments[1] -ne ('a' * 64)) { throw 'Unexpected tool action' }
    $script:sim.restores++
    if ($script:sim.startFailure) { throw 'docker failed' }
    $script:sim.live = 'old'; $script:sim.running = $true
}
$temp = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString())
[void][IO.Directory]::CreateDirectory($temp)
try {
    foreach ($scenario in @('success', 'no-sql', 'flyway-failure', 'partial', 'history-drift', 'restore-failure', 'unknown', 'app-failure', 'config-before-start', 'running-label', 'old-runner', 'interrupted', 'active', 'edited', 'inserted', 'renamed', 'renamed-with-new', 'starting-reconcile', 'starting-hash', 'resume')) {
        $script:StateDirectory = Join-Path $temp $scenario
        $script:sim = @{ live = 'old'; running = $true; database = '1.0.0'; drift = $false; dbMismatch = $false; driftOnFailure = $false; historyChanged = $false; historyOnFailure = $false; exitCode = 0; starts = 0; restores = 0; migrations = 0; appFailure = $false; configChangedBeforeStart = $false; runningLabelChanged = $false; restoreFailure = $false; startFailure = $false; oldRunner = $false; activeMigration = $false }
        $script:new.migrations = $extended.migrations
        if ($scenario -eq 'no-sql') { $script:new.migrations = $previous.migrations }
        if ($scenario -in @('renamed', 'renamed-with-new')) {
            $script:new.migrations = @(@{ version = '1'; checksum = 123; script = 'V1__renamed.sql'; sha256 = ('a' * 64) },
                @{ version = '2'; checksum = -45; script = 'V2__change.sql'; sha256 = ('a' * 64) })
            if ($scenario -eq 'renamed-with-new') { $script:new.migrations += $extended.migrations[2] }
        }
        if ($scenario -eq 'edited') { $script:new.migrations = @(@{ version = '1'; checksum = 999; script = 'V1__baseline.sql'; sha256 = ('a' * 64) }, @{ version = '2'; checksum = -45; script = 'V2__change.sql'; sha256 = ('a' * 64) }) }
        if ($scenario -eq 'inserted') { $script:new.migrations = @(@{ version = '1'; checksum = 123; script = 'V1__baseline.sql'; sha256 = ('a' * 64) }, @{ version = '1.5'; checksum = 9; script = 'V1.5__insert.sql'; sha256 = ('a' * 64) }, @{ version = '2'; checksum = -45; script = 'V2__change.sql'; sha256 = ('a' * 64) }) }
        if ($scenario -in @('flyway-failure', 'partial', 'history-drift', 'restore-failure')) { $script:sim.exitCode = 42 }
        if ($scenario -eq 'partial') { $script:sim.driftOnFailure = $true }
        if ($scenario -eq 'history-drift') { $script:sim.historyOnFailure = $true }
        if ($scenario -eq 'restore-failure') { $script:sim.startFailure = $true }
        if ($scenario -eq 'unknown') { $script:sim.exitCode = 125 }
        if ($scenario -eq 'app-failure') { $script:sim.appFailure = $true }
        if ($scenario -eq 'config-before-start') { $script:sim.configChangedBeforeStart = $true }
        if ($scenario -eq 'running-label') { $script:sim.runningLabelChanged = $true }
        if ($scenario -eq 'old-runner') { $script:sim.oldRunner = $true }
        Assert-That ((Invoke-Deployment 'Initialize' 'v1.0.0' ('a' * 64)) -eq 0) 'Initialization failed'
        if ($scenario -eq 'active') { $script:sim.activeMigration = $true }
        if ($scenario -in @('interrupted', 'starting-reconcile', 'starting-hash', 'resume')) {
            $path = Join-Path $script:StateDirectory 'state.json'
            $state = Get-Content -Raw $path | ConvertFrom-Json -AsHashtable
            $state.pending = $script:new; $state['phase'] = 'migrating'; $state.pendingInfra = 'db,redis,minio'
            if ($scenario -in @('starting-reconcile', 'starting-hash')) {
                $state['phase'] = 'starting'; $state['targetSchemaHash'] = 'b' * 64; $state['targetHistoryHash'] = 'b' * 64
                $state['targetConfigHash'] = if ($scenario -eq 'starting-hash') { 'changed' } else { 'new-hash' }
                $script:sim.live = 'new'; $script:sim.database = '2.1.0'; $script:sim.drift = $true
            }
            if ($scenario -eq 'resume') {
                $state.hold = $true; Write-State $state
                Assert-That ((Invoke-Deployment 'Resume' '') -eq 0) 'Resume failed'
                $state = Get-Content -Raw $path | ConvertFrom-Json -AsHashtable
                Assert-That (-not $state.pending -and -not $state.hold -and -not $state['phase'] -and -not $state['targetConfigHash']) 'Resume did not clear phase'
            } else { Write-State $state }
        }
        $result = Invoke-Deployment 'Run' ''
        $state = Get-Content -Raw (Join-Path $script:StateDirectory 'state.json') | ConvertFrom-Json -AsHashtable
        switch ($scenario) {
            { $_ -in @('success', 'no-sql') } {
                Assert-That ($result -eq 0 -and $state.current.version -eq '2.1.0' -and -not $state.pending -and $script:sim.restores -eq 0) 'Deployment failed'
                Assert-That ($script:sim.migrations -eq $(if ($scenario -eq 'success') { 1 } else { 0 })) 'Unexpected migration count'
            }
            { $_ -in @('config-before-start', 'running-label') } {
                $expectedStarts = if ($scenario -eq 'running-label') { 1 } else { 0 }
                Assert-That ($result -eq 1 -and $state.hold -and $state.current.version -eq '1.0.0' -and
                    $script:sim.starts -eq $expectedStarts -and $script:sim.restores -eq 0) 'Changed app configuration was promoted or rolled back'
            }
            'starting-reconcile' { Assert-That ($result -eq 0 -and $state.current.version -eq '2.1.0' -and $script:sim.migrations -eq 0) 'Completed deployment was not reconciled' }
            'starting-hash' { Assert-That ($result -eq 1 -and $state.hold -and $script:sim.restores -eq 0 -and $script:sim.migrations -eq 0) 'Changed configuration was promoted' }
            'resume' { Assert-That ($result -eq 0 -and -not $state.hold -and $script:sim.restores -eq 0) 'Resume did not restore normal operation' }
            'flyway-failure' { Assert-That ($result -eq 1 -and $script:sim.restores -eq 1 -and $script:sim.live -eq 'old' -and -not $state.hold -and 'v2.1.0' -in $state.quarantined) 'Flyway failure did not restore previous app' }
            { $_ -in @('partial', 'history-drift', 'restore-failure') } {
                if ($scenario -eq 'partial') {
                    $events = Get-Content (Join-Path $script:StateDirectory 'events.jsonl') | ForEach-Object { $_ | ConvertFrom-Json -AsHashtable }
                    Assert-That ($events[-1].reason -match 'history: Unexpected Flyway history' -and $events[-1].reason -match 'schema: Schema fingerprint changed') 'History and schema differences were not both recorded'
                }
                Assert-That ($result -eq 1 -and $script:sim.restores -eq 1 -and $state.hold -and 'v2.1.0' -in $state.quarantined) 'Failed recovery did not hold'
            }
            { $_ -in @('unknown', 'app-failure', 'interrupted') } {
                Assert-That ($result -eq 1 -and $script:sim.restores -eq 0 -and $state.hold) 'Uncertain or app failure triggered rollback'
                $count = $script:sim.migrations
                $null = Invoke-Deployment 'Run' ''
                Assert-That ($script:sim.migrations -eq $count -and $script:sim.restores -eq 0) 'Interrupted migration was retried'
            }
            { $_ -in @('old-runner', 'edited', 'inserted', 'renamed', 'renamed-with-new') } { Assert-That ($result -eq 1 -and $script:sim.running -and $script:sim.live -eq 'old' -and $script:sim.migrations -eq 0) 'Unsafe candidate stopped current app' }
            'active' { Assert-That ($result -eq 1 -and $script:sim.running -and $script:sim.migrations -eq 0) 'Active migration was ignored' }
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

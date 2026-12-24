# 배포 진입점에서 불러와 릴리스와 데이터 호환성을 확인한다.
# 앱을 교체하고 Flyway 실패 시에만 직전 앱을 재시작한다.

function Test-LookupUnavailable {
    param([string]$Reason)
    return $Reason -in @('docker failed', 'Database query unavailable', 'Redis unavailable', 'Object read failed',
        'App verification timed out (docker failed)', 'App verification timed out (Database query unavailable)',
        'App verification timed out (Redis unavailable)', 'App verification timed out (Object read failed)',
        'App runtime unavailable', 'Firebase path missing', 'App database read failed')
}

function Write-Event {
    param([string]$Result, [string]$Detail, $Target = $null, [string]$Reason = "")
    $event = @{ utc = [DateTime]::UtcNow.ToString('o'); result = $Result; stage = $Detail }
    if ($state -and $state.current) { $event.version = $state.current.version; $event.digest = $state.current.digest }
    if ($Target) { $event.targetVersion = $Target.version; $event.targetDigest = $Target.digest }
    if ($Result -in @('failed', 'rolled-back', 'recovered-previous', 'held', 'maintenance-required', 'deferred')) { $event.reason = if ($Reason) { $Reason } else { $Detail } }
    $line = $event | ConvertTo-Json -Compress
    [IO.File]::AppendAllText((Join-Path $script:StateDirectory 'events.jsonl'), $line + [Environment]::NewLine)
    Write-Host $line
}

function Assert-Recorded {
    param($Manifest, [string]$Hash, [string]$SchemaHash, [switch]$RunningOnly, [string]$HistoryHash)
    if (-not $RunningOnly) {
        $computed = Get-AppConfigHash (Get-ImageReference $Manifest)
        if ($computed -cne $Hash) { throw 'Recorded configuration changed' }
    }
    $app = Get-ServiceContainer 'app'
    if ($app.Config.Labels['com.docker.compose.config-hash'] -cne $Hash) { throw 'Running configuration changed' }
    Assert-App $Manifest -Proxied
    Assert-Infrastructure
    Assert-Schema $SchemaHash
    Assert-Migrations $Manifest -VerifiedBaseline -ExpectedHistoryHash $HistoryHash
}


function Complete-Deployment {
    param($State, $Target, [string]$ConfigHash, [string]$SchemaHash, [string]$HistoryHash)
    $State.current = $Target
    $State.configHash = $ConfigHash
    $State.schemaHash = $SchemaHash
    $State['historyHash'] = $HistoryHash
    $State.pending = $null
    $State.pendingInfra = $null
    $State.pendingSince = $null
    $State['phase'] = $null
    $State['targetSchemaHash'] = $null
    $State['targetConfigHash'] = $null
    $State['targetHistoryHash'] = $null
    $State['previousContainerId'] = $null
    $State['rollbackRequired'] = $false
    $State['rollbackReason'] = $null
    Write-State $State
}

function Restore-AfterFlywayFailure {
    param($State, $Target)
    $State.hold = $true
    $State['phase'] = 'migration-failed'
    $State.quarantined = @(@($State.quarantined) + @('v' + $Target.version) | Select-Object -Unique)
    $stateSaved = $true
    try { Write-State $State } catch { $stateSaved = $false }
    $appRestored = $false
    $appReason = ''
    $history = 'unavailable'
    $schema = 'unavailable'
    $infra = 'unavailable'
    try {
        Start-PreviousApp $State.current $State.previousContainerId $State.configHash
        Wait-App $State.current
        $appRestored = $true
    } catch { $appReason = Get-FailureReason $_ }
    try { Assert-InfraIdentity $State.pendingInfra; $infra = 'matched' }
    catch { $infra = Get-FailureReason $_ }
    if ($infra -eq 'matched') {
        try { Assert-Migrations $State.current -VerifiedBaseline -ExpectedHistoryHash $State.historyHash; $history = 'matched' }
        catch { $history = Get-FailureReason $_ }
        try { Assert-Schema $State.schemaHash; $schema = 'matched' }
        catch { $schema = Get-FailureReason $_ }
    }
    if ($stateSaved -and $appRestored -and $history -eq 'matched' -and $schema -eq 'matched') {
        $State.hold = $false
        $State.pending = $null
        $State.pendingInfra = $null
        $State.pendingSince = $null
        $State['phase'] = $null
        $State['previousContainerId'] = $null
        $State['targetSchemaHash'] = $null
        $State['targetConfigHash'] = $null
        Write-State $State
        Write-Event 'rolled-back' 'flyway' $Target 'Flyway failed; previous app restored; database checks matched'
    } else {
        Write-State $State
        $reason = "Flyway failed; app restored: $appRestored; app: $appReason; infrastructure: $infra; history: $history; schema: $schema; state saved: $stateSaved"
        Write-Event 'held' 'flyway' $Target $reason
    }
    return 1
}

function Invoke-Deployment {
    param([string]$Action, [string]$Tag, [string]$TrustedSchemaHash)
    $stage = "startup"
    $lock = $null
    $state = $null
    $target = $null
    try {
        [void][IO.Directory]::CreateDirectory($script:StateDirectory)
        $stage = 'lock'
        try {
            $lock = [IO.File]::Open((Join-Path $script:StateDirectory 'deploy.lock'), [IO.FileMode]::OpenOrCreate,
                [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
        } catch [IO.IOException] { Write-Host 'Deployment already running'; return 0 }
        $statePath = Join-Path $script:StateDirectory 'state.json'
        if (Test-Path -LiteralPath $statePath) { $state = Get-Content -LiteralPath $statePath -Raw | ConvertFrom-Json -AsHashtable }
        if ($Action -eq 'InspectSchema') {
            $stage = 'inspect-schema'
            if (-not $Tag) { throw 'Release tag required' }
            $manifest = Get-ReleaseManifest $Tag
            $env:APP_IMAGE = Get-ImageReference $manifest
            Write-Host (Get-SchemaHash)
            return 0
        }
        Assert-NoMigrationRunning
        if ($Action -in @('Initialize', 'Adopt')) {
            $stage = 'adopt'
            if ($Action -eq 'Initialize' -and $state) { throw 'State already exists' }
            if (-not $Tag) { throw 'Release tag required' }
            $manifest = Get-ReleaseManifest $Tag
            $env:APP_IMAGE = Get-ImageReference $manifest
            Assert-AppRuntime
            $hash = Get-AppConfigHash (Get-ImageReference $manifest)
            if ($TrustedSchemaHash -cnotmatch '^[a-f0-9]{64}$') { throw 'Trusted schema fingerprint required' }
            Assert-Recorded $manifest $hash $TrustedSchemaHash
            $quarantine = @()
            if ($state) {
                $quarantine = @($state.quarantined)
                if ($state.pending) { $quarantine = @(@($quarantine) + @('v' + $state.pending.version) | Select-Object -Unique) }
            }
            $historyHash = Assert-Migrations $manifest -VerifiedBaseline -ReturnHistoryHash
            $state = @{ schema = 1; current = $manifest; configHash = $hash; schemaHash = $TrustedSchemaHash; historyHash = $historyHash; quarantined = $quarantine; pending = $null; pendingInfra = $null; pendingSince = $null; hold = $false }
            Write-State $state
            Write-Event 'adopted' $stage
            return 0
        }
        if (-not $state -or $state.schema -ne 1) { throw 'Initialize verified running release first' }
        $env:APP_IMAGE = Get-ImageReference $state.current
        if ($Action -eq 'ClearFailure') {
            $stage = 'clear'
            if ($state.hold -or $state.pending -or $Tag -cnotmatch '^v[0-9]+\.[0-9]+\.[0-9]+$') { throw 'Cannot clear failure' }
            $state.quarantined = @($state.quarantined | Where-Object { $_ -cne $Tag })
            Write-State $state
            Write-Event 'cleared' $stage
            return 0
        }
        if ($Action -eq 'Resume') {
            $stage = 'resume'
            Assert-AppRuntime
            Assert-Recorded $state.current $state.configHash $state.schemaHash -HistoryHash $state['historyHash']
            $state['historyHash'] = Assert-Migrations $state.current -VerifiedBaseline -ExpectedHistoryHash $state['historyHash'] -ReturnHistoryHash
            if ($state.pending) { $state.quarantined = @(@($state.quarantined) + @('v' + $state.pending.version) | Select-Object -Unique) }
            $state.pending = $null
            $state['rollbackRequired'] = $false
            $state['rollbackReason'] = $null
            $state['phase'] = $null
            $state['targetSchemaHash'] = $null
            $state['targetConfigHash'] = $null
            $state['targetHistoryHash'] = $null
            $state['previousContainerId'] = $null
            $state.pendingInfra = $null
            $state.pendingSince = $null
            $state.hold = $false
            Write-State $state
            Write-Event 'resumed' $stage
            return 0
        }
        if ($state.hold) { Write-Event 'held' 'operator action required'; return 1 }
        $stage = 'reconcile'
        if ($state.pending) {
            $target = $state.pending
            # Only a recorded completed migration may be reconciled. Never rerun it or start an old app here.
            if ($state['phase'] -eq 'starting' -and $state['targetSchemaHash'] -match '^[a-f0-9]{64}$' -and $state['targetHistoryHash'] -match '^[a-f0-9]{64}$') {
                try {
                    Assert-AppRuntime
                    Assert-InfraIdentity $state.pendingInfra
                    $targetHash = Get-AppConfigHash (Get-ImageReference $target)
                    if ($targetHash -cne $state['targetConfigHash']) { throw 'Recorded configuration changed' }
                    Assert-Recorded $target $targetHash $state.targetSchemaHash -HistoryHash $state.targetHistoryHash
                    Complete-Deployment $state $target $targetHash $state.targetSchemaHash $state.targetHistoryHash
                    Write-Event 'recovered-success' $stage $target
                    return 0
                } catch { $reason = Get-FailureReason $_ }
            } else { $reason = 'Migration result unknown' }
            $state.hold = $true
            $state.quarantined = @(@($state.quarantined) + @('v' + $target.version) | Select-Object -Unique)
            Write-State $state
            Write-Event 'held' $stage $target $reason
            return 1
        }
        $stage = 'preflight-current'
        Assert-Recorded $state.current $state.configHash $state.schemaHash -RunningOnly -HistoryHash $state['historyHash']
        if (-not $state['historyHash']) {
            $state['historyHash'] = Assert-Migrations $state.current -VerifiedBaseline -ReturnHistoryHash
            Write-State $state
        }
        $stage = 'discover'
        $tag = Get-LatestTag $state.current.version $state.quarantined
        if (-not $tag) { return 0 }
        $target = Get-ReleaseManifest $tag
        Assert-Ancestry $state.current.commit $target.commit
        if ($target.deploymentMode -ne 'AUTO') { Write-Event 'maintenance-required' $stage $target; return 0 }
        $hasMigrations = Test-MigrationExtension $state.current $target
        if ([version]$target.minimumDeployerVersion -lt [version]'2.0.0') { throw 'Migration runner unavailable' }
        $stage = 'preflight-app'
        Assert-AppRuntime
        Assert-Recorded $state.current $state.configHash $state.schemaHash -HistoryHash $state.historyHash
        $stage = 'pull'
        $env:APP_IMAGE = Get-ImageReference $target
        $null = Invoke-Compose @('pull', 'app')
        $null = Assert-Image $target
        Assert-MigrationRunner $target
        $stage = 'preflight-target'
        Assert-Infrastructure
        Assert-Schema $state.schemaHash
        Assert-Migrations $state.current -VerifiedBaseline -Candidate $target -ExpectedHistoryHash $state.historyHash
        $targetHash = Get-AppConfigHash (Get-ImageReference $target)
        Assert-Recorded $state.current $state.configHash $state.schemaHash -HistoryHash $state.historyHash
        $stage = 'replace'
        Assert-Schema $state.schemaHash
        $previous = Get-ServiceContainer 'app'
        if ($previous.Id -notmatch '^[a-f0-9]{64}$') { throw 'Previous app container changed' }
        $state.pending = $target
        $state['phase'] = 'stopping'
        $state['previousContainerId'] = $previous.Id
        $state['targetSchemaHash'] = $null
        $state['targetConfigHash'] = $targetHash
        $state['targetHistoryHash'] = $null
        $state['rollbackRequired'] = $false
        $state['rollbackReason'] = $null
        $state.pendingSince = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
        $state.pendingInfra = Get-InfraIdentity
        Write-State $state
        $null = Invoke-Compose @('stop', '-t', '120', 'app')
        $stopped = Get-ServiceContainer 'app' -IncludeStopped
        if ($stopped.Id -cne $state.previousContainerId -or $stopped.State.Running) { throw 'Previous app container changed' }
        $targetSchemaHash = $state.schemaHash
        $targetHistoryHash = $state.historyHash
        if ($hasMigrations) {
            $stage = 'flyway'
            $state['phase'] = 'migrating'
            Write-State $state
            $exitCode = Invoke-FlywayMigration $target
            if ($exitCode -eq 42) { return (Restore-AfterFlywayFailure $state $target) }
            if ($exitCode -ne 0) { throw 'Migration result unknown' }
            Assert-InfraIdentity $state.pendingInfra
            $targetHistoryHash = Assert-Migrations $target -VerifiedBaseline -PrefixHistoryHash $state.historyHash -PrefixCount $state.current.migrations.Count -ReturnHistoryHash
            $targetSchemaHash = Get-SchemaHash
        }
        $stage = 'replace'
        $state['phase'] = 'starting'
        $state['targetSchemaHash'] = $targetSchemaHash
        $state['targetHistoryHash'] = $targetHistoryHash
        Write-State $state
        if ((Get-AppConfigHash (Get-ImageReference $target)) -cne $targetHash) { throw 'Recorded configuration changed' }
        Set-App $target
        $stage = 'verify'
        Wait-App $target
        Assert-InfraIdentity $state.pendingInfra
        Assert-Recorded $target $targetHash $targetSchemaHash -RunningOnly -HistoryHash $targetHistoryHash
        Complete-Deployment $state $target $targetHash $targetSchemaHash $targetHistoryHash
        Write-Event 'deployed' $stage $target
    } catch {
        $reason = Get-FailureReason $_
        if ($lock -and -not ($state -and $state.pending) -and (Test-LookupUnavailable $reason)) {
            Write-Event 'deferred' $stage $target $reason
            return 1
        }
        if ($state -and $state.pending) {
            $state.hold = $true
            $state.quarantined = @(@($state.quarantined) + @('v' + $state.pending.version) | Select-Object -Unique)
            Write-State $state
        }
        $failedTarget = $null
        if ($state) { $failedTarget = $state.pending }
        if (-not $failedTarget) { $failedTarget = $target }
        if ($lock) { Write-Event 'failed' $stage $failedTarget (Get-FailureReason $_) } else { Write-Host 'Deployment startup failed' }
        return 1
    } finally {
        Clear-AppRuntime
        if ($lock) { $lock.Dispose() }
    }

    return 0
}

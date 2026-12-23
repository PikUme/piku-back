# 배포 진입점에서 불러와 릴리스와 데이터 호환성을 확인한다.
# 앱만 교체하고 실패하면 복구하며 실패 버전의 재시도를 차단한다.

function Test-LookupUnavailable {
    param([string]$Reason)
    return $Reason -in @('docker failed', 'Database query unavailable', 'Redis unavailable', 'Object read failed',
        'App verification timed out (docker failed)', 'App verification timed out (Database query unavailable)',
        'App verification timed out (Redis unavailable)', 'App verification timed out (Object read failed)',
        'App runtime unavailable', 'Firebase path missing', 'App database read failed')
}

function Test-StructuralFailure {
    param([string]$Reason, [bool]$Expired)
    if ($Reason -in @('Schema fingerprint changed', 'Schema fingerprint unavailable', 'Unknown app configuration',
        'Infrastructure containers changed', 'Unexpected data mount', 'Unexpected volume name', 'Unexpected bind source',
        'Unexpected infrastructure network', 'Unexpected infrastructure image', 'Unexpected Flyway history',
        'Migration changes require maintenance', 'App health status missing', 'Unexpected service container',
        'Image binding mismatch', 'Recorded configuration changed', 'Running configuration changed', 'Configuration changed')) { return $true }
    return ($Expired -and $Reason -in @('Expected exactly one service container', 'Image unavailable'))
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
    param($Manifest, [string]$Hash, [string]$SchemaHash, [switch]$RunningOnly)
    if (-not $RunningOnly) {
        $computed = Get-AppConfigHash (Get-ImageReference $Manifest)
        if ($computed -cne $Hash) { throw 'Recorded configuration changed' }
    }
    $app = Get-ServiceContainer 'app'
    if ($app.Config.Labels['com.docker.compose.config-hash'] -cne $Hash) { throw 'Running configuration changed' }
    Assert-App $Manifest -Proxied
    Assert-Infrastructure
    Assert-Schema $SchemaHash
    Assert-Migrations $Manifest -VerifiedBaseline
}


function Set-PendingRollback {
    param($State, [string]$Reason)
    $State['rollbackRequired'] = $true
    $State['rollbackReason'] = $Reason
    $State.quarantined = @(@($State.quarantined) + @('v' + $State.pending.version) | Select-Object -Unique)
    Write-State $State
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
            $state = @{ schema = 1; current = $manifest; configHash = $hash; schemaHash = $TrustedSchemaHash; quarantined = $quarantine; pending = $null; pendingInfra = $null; pendingSince = $null; hold = $false }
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
            Assert-Recorded $state.current $state.configHash $state.schemaHash
            if ($state.pending) { $state.quarantined = @(@($state.quarantined) + @('v' + $state.pending.version) | Select-Object -Unique) }
            $state.pending = $null
            $state['rollbackRequired'] = $false
            $state['rollbackReason'] = $null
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
            $recoveryReason = if ($state['rollbackRequired']) { $state['rollbackReason'] } else { 'Interrupted deployment' }
            if ($state.pendingSince -isnot [long] -and $state.pendingSince -isnot [int]) { throw 'Invalid pending timestamp' }
            $age = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds() - [long]$state.pendingSince
            if ($age -lt -60) { throw 'Invalid pending timestamp' }
            $expired = $age -ge 600
            try {
                Assert-AppRuntime
                Assert-InfraIdentity $state.pendingInfra
                Assert-Schema $state.schemaHash
                Assert-SameMigrations $state.current $target
                Assert-Migrations $state.current -VerifiedBaseline
                Assert-ReplacementTarget $state.current $target $state.configHash
                $status = Wait-PendingReady
            } catch {
                $reason = Get-FailureReason $_
                if (Test-StructuralFailure $reason $expired) { throw }
                Write-Event 'deferred' $stage $target $reason
                return 1
            }
            if ($status -eq 'starting' -and -not $expired) { Write-Event 'deferred' 'app starting' $target; return 1 }
            try {
                $app = Get-ServiceContainer 'app' -IncludeStopped
                $targetId = Assert-Image $target
                $previousId = Assert-Image $state.current
            } catch {
                $reason = Get-FailureReason $_
                if (Test-StructuralFailure $reason $expired) { throw }
                Write-Event 'deferred' $stage $target $reason
                return 1
            }
            if ($state['rollbackRequired'] -and $app.Image -ceq $targetId) { $status = 'rollback-required' }
            if (-not $state['rollbackRequired'] -and $app.Image -ceq $targetId -and
                $status -in @('unhealthy', 'stopped', 'starting')) {
                $reason = switch ($status) {
                    'starting' { 'App startup timed out' }
                    'stopped' { 'App stopped during deployment' }
                    default { 'App health status is not UP' }
                }
                $recoveryReason = $reason
                Set-PendingRollback $state $reason
            }
            if ($status -eq 'healthy') {
                $isTarget = $app.Image -ceq $targetId
                $isPrevious = $app.Image -ceq $previousId
                $verified = $false
                try {
                    if ($isTarget) {
                        $targetHash = Get-AppConfigHash (Get-ImageReference $target)
                        Assert-Recorded $target $targetHash $state.schemaHash
                        $verified = $true
                    } elseif ($isPrevious) {
                        Assert-Recorded $state.current $state.configHash $state.schemaHash
                        $verified = $true
                    }
                } catch {
                    $verificationReason = Get-FailureReason $_
                    $recoveryReason = $verificationReason
                    if (Test-LookupUnavailable $verificationReason) {
                        Write-Event 'deferred' $stage $target $verificationReason
                        return 1
                    }
                    if (Test-StructuralFailure $verificationReason $expired) { throw }
                    if (-not $isTarget) {
                        if ($expired) { throw 'Previous app verification timed out' }
                        Write-Event 'deferred' $stage $target (Get-FailureReason $_)
                        return 1
                    }
                    try {
                        if ($expired) { throw 'App verification timed out' }
                        Wait-App $target -TimeoutSeconds 30
                        $targetHash = Get-AppConfigHash (Get-ImageReference $target)
                        Assert-Recorded $target $targetHash $state.schemaHash
                        $verified = $true
                    } catch {
                        $reason = Get-FailureReason $_
                        if (Test-LookupUnavailable $reason) {
                            Write-Event 'deferred' $stage $target $reason
                            return 1
                        }
                        if (Test-StructuralFailure $reason $expired) { throw }
                        if ($expired) { Set-PendingRollback $state $reason }
                        try {
                            Assert-InfraIdentity $state.pendingInfra
                            Assert-Schema $state.schemaHash
                            Assert-Migrations $state.current -VerifiedBaseline
                            Assert-ReplacementTarget $state.current $target $state.configHash
                            $status = Wait-PendingReady
                        } catch {
                            $recheckReason = Get-FailureReason $_
                            if (Test-StructuralFailure $recheckReason $expired) { throw }
                            Write-Event 'deferred' $stage $target $recheckReason
                            return 1
                        }
                        if ($status -eq 'starting' -and -not $expired) { Write-Event 'deferred' 'app starting' $target; return 1 }
                        if (-not $expired) { Write-Event 'deferred' $stage $target $reason; return 1 }
                    }
                }
                if ($verified -and $isTarget -and -not $state['rollbackRequired']) {
                    $state.current = $target
                    $state.configHash = $targetHash
                    $state['rollbackRequired'] = $false
                    $state['rollbackReason'] = $null
                    $state.pending = $null
                    $state.pendingInfra = $null
                    $state.pendingSince = $null
                    Write-State $state
                    Write-Event 'recovered-success' $stage $target
                    return 0
                }
                if ($verified -and $isPrevious) {
                    $state.quarantined = @(@($state.quarantined) + @('v' + $target.version) | Select-Object -Unique)
                    $state['rollbackRequired'] = $false
                    $state['rollbackReason'] = $null
                    $state.pending = $null
                    $state.pendingInfra = $null
                    $state.pendingSince = $null
                    Write-State $state
                    Write-Event 'recovered-previous' $stage $target 'Previous app still running'
                    return 1
                }
            }
            if (-not $state['rollbackRequired'] -and $status -eq 'starting') { $recoveryReason = 'App startup timed out' }
            elseif (-not $state['rollbackRequired'] -and $status -eq 'stopped') { $recoveryReason = 'App stopped during deployment' }
            elseif (-not $state['rollbackRequired'] -and $status -ne 'healthy') { $recoveryReason = 'App health status is not UP' }
            $stage = 'recover-previous'
            try {
                Assert-InfraIdentity $state.pendingInfra
                Assert-Schema $state.schemaHash
                Assert-Migrations $state.current -VerifiedBaseline
                Assert-ReplacementTarget $state.current $target $state.configHash
                if ((Get-AppConfigHash (Get-ImageReference $state.current)) -cne $state.configHash) { throw 'Configuration changed' }
            } catch {
                $reason = Get-FailureReason $_
                if (Test-StructuralFailure $reason $expired) { throw }
                Write-Event 'deferred' $stage $target $reason
                return 1
            }
            Set-App $state.current
            try {
                Wait-App $state.current
                Assert-InfraIdentity $state.pendingInfra
            } catch {
                $reason = Get-FailureReason $_
                if (Test-LookupUnavailable $reason) {
                    Write-Event 'deferred' $stage $target $reason
                    return 1
                }
                throw
            }
            $state.quarantined = @(@($state.quarantined) + @('v' + $target.version) | Select-Object -Unique)
            $state['rollbackRequired'] = $false
            $state['rollbackReason'] = $null
            $state.pending = $null
            $state.pendingInfra = $null
            $state.pendingSince = $null
            Write-State $state
            Write-Event 'recovered-previous' $stage $target $recoveryReason
            return 1
        }
        $stage = 'preflight-current'
        Assert-Recorded $state.current $state.configHash $state.schemaHash -RunningOnly
        $stage = 'discover'
        $tag = Get-LatestTag $state.current.version $state.quarantined
        if (-not $tag) { return 0 }
        $target = Get-ReleaseManifest $tag
        Assert-Ancestry $state.current.commit $target.commit
        if ($target.deploymentMode -ne 'AUTO') { Write-Event 'maintenance-required' $stage $target; return 0 }
        Assert-SameMigrations $state.current $target
        $stage = 'preflight-app'
        Assert-AppRuntime
        Assert-Recorded $state.current $state.configHash $state.schemaHash
        $stage = 'pull'
        $env:APP_IMAGE = Get-ImageReference $target
        $null = Invoke-Compose @('pull', 'app')
        $null = Assert-Image $target
        $stage = 'preflight-target'
        Assert-Infrastructure
        Assert-Schema $state.schemaHash
        Assert-Migrations $target -VerifiedBaseline
        $targetHash = Get-AppConfigHash (Get-ImageReference $target)
        Assert-Recorded $state.current $state.configHash $state.schemaHash
        $stage = 'replace'
        Assert-Schema $state.schemaHash
        $state.pending = $target
        $state['rollbackRequired'] = $false
        $state['rollbackReason'] = $null
        $state.pendingSince = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
        $state.pendingInfra = Get-InfraIdentity
        Write-State $state
        try {
            $null = Invoke-Compose @('stop', '-t', '120', 'app')
            Set-App $target
            $stage = 'verify'
            Wait-App $target
            Assert-InfraIdentity $state.pendingInfra
        } catch {
            $failureReason = Get-FailureReason $_
            if (Test-LookupUnavailable $failureReason) {
                Write-Event 'deferred' $stage $target $failureReason
                return 1
            }
            if ($stage -eq 'verify') { Set-PendingRollback $state $failureReason }
            $stage = 'rollback'
            try {
                Assert-InfraIdentity $state.pendingInfra
                Assert-Schema $state.schemaHash
                Assert-Migrations $state.current -VerifiedBaseline
                Assert-ReplacementTarget $state.current $target $state.configHash
                if ((Get-AppConfigHash (Get-ImageReference $state.current)) -cne $state.configHash) { throw 'Configuration changed' }
                Set-App $state.current
                Wait-App $state.current
                Assert-InfraIdentity $state.pendingInfra
                $state.quarantined = @(@($state.quarantined) + @($tag) | Select-Object -Unique)
                $state.pending = $null
                $state['rollbackRequired'] = $false
                $state['rollbackReason'] = $null
                $state.pendingInfra = $null
                $state.pendingSince = $null
                Write-State $state
                Write-Event 'rolled-back' $stage $target $failureReason
                return 1
            } catch {
                $rollbackReason = Get-FailureReason $_
                if (Test-LookupUnavailable $rollbackReason) {
                    Write-Event 'deferred' $stage $target $rollbackReason
                    return 1
                }
                $state.hold = $true
                $state.quarantined = @(@($state.quarantined) + @('v' + $target.version) | Select-Object -Unique)
                Write-State $state
                Write-Event 'failed' $stage $target ("Original: $failureReason; rollback: $rollbackReason")
                return 1
            }
        }
        $state.current = $target
        $state.configHash = $targetHash
        $state.pending = $null
        $state['rollbackRequired'] = $false
        $state['rollbackReason'] = $null
        $state.pendingInfra = $null
        $state.pendingSince = $null
        Write-State $state
        Write-Event 'deployed' $stage $target
    } catch {
        $reason = Get-FailureReason $_
        if ($lock -and (Test-LookupUnavailable $reason)) {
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

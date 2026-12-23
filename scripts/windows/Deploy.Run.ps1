# 배포 진입점에서 불러와 릴리스와 데이터 호환성을 확인한다.
# 앱만 교체하고 실패하면 복구하며 실패 버전의 재시도를 차단한다.

function Test-LookupUnavailable {
    param([string]$Reason)
    return $Reason -in @('docker failed', 'Database query unavailable', 'Redis unavailable', 'Object read failed',
        'Runtime command failed', 'Runtime input unavailable', 'Runtime not ready',
        'App verification timed out (docker failed)', 'App verification timed out (Database query unavailable)',
        'App verification timed out (Redis unavailable)', 'App verification timed out (Object read failed)')
}

function Test-StructuralFailure {
    param([string]$Reason, [bool]$Expired)
    if ($Reason -in @('Schema fingerprint changed', 'Schema fingerprint unavailable', 'Unknown app configuration',
        'Infrastructure containers changed', 'Unexpected data mount', 'Unexpected volume name', 'Unexpected bind source',
        'Unexpected infrastructure network', 'Unexpected infrastructure image', 'Unexpected Flyway history',
        'Migration changes require maintenance', 'App health status missing', 'Unexpected service container',
        'Image binding mismatch', 'Recorded configuration changed', 'Running configuration changed', 'Configuration changed',
        'Runtime revision changed', 'Runtime target invalid', 'Previous app verification timed out')) { return $true }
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

function Assert-RecordedConfiguration {
    param($Manifest, [string]$Hash)
    $computed = Get-AppConfigHash (Get-ImageReference $Manifest)
    if ($computed -cne $Hash) { throw 'Recorded configuration changed' }
    $app = Get-ServiceContainer 'app'
    if ($app.Config.Labels['com.docker.compose.config-hash'] -cne $Hash) { throw 'Running configuration changed' }
}

function Assert-RecordedInfrastructure {
    param($Manifest, [string]$SchemaHash)
    Assert-Infrastructure
    Assert-Schema $SchemaHash
    Assert-Migrations $Manifest -VerifiedBaseline
}

function Assert-Recorded {
    param($Manifest, [string]$Hash, [string]$SchemaHash)
    Assert-RecordedConfiguration $Manifest $Hash
    Assert-RecordedInfrastructure $Manifest $SchemaHash
    Assert-App $Manifest -Proxied
}

function Get-PendingGraceUntil {
    param($State, $App, $Target, [bool]$Expired)
    $key = if ($App.Image -ceq (Assert-Image $Target)) { 'pendingGraceUntil' }
        elseif ($App.Image -ceq (Assert-Image $State.current)) { 'pendingPreviousGraceUntil' }
        else { throw 'Unknown app configuration' }
    if ($Expired -and $App.State.Running -and $App.State.ContainsKey('Health') -and $App.State.Health -and
        $App.State.Health.ContainsKey('Status') -and $App.State.Health.Status -ne 'healthy' -and -not $State[$key]) {
        try { $started = ([DateTimeOffset]$App.State.StartedAt).ToUnixTimeSeconds() }
        catch { throw 'Runtime target invalid' }
        $now = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
        if ($started -gt ($now + 60)) { throw 'Runtime target invalid' }
        $State[$key] = [Math]::Min([long]($started + 600), [long]($now + 600))
        Write-State $State
    }
    return [long]$State[$key]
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
        $script:ExpectedRuntimeRevision = if ($state -and $state.ContainsKey('runtimeRevision')) { $state.runtimeRevision } else { $null }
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
            $hash = Get-AppConfigHash (Get-ImageReference $manifest)
            if ($TrustedSchemaHash -cnotmatch '^[a-f0-9]{64}$') { throw 'Trusted schema fingerprint required' }
            Assert-RecordedConfiguration $manifest $hash
            Assert-RecordedInfrastructure $manifest $TrustedSchemaHash
            $script:ExpectedRuntimeRevision = Confirm-AppRuntime $manifest -Establish
            Wait-App $manifest
            Assert-RuntimePreflight $manifest
            $quarantine = @()
            if ($state) {
                $quarantine = @($state.quarantined)
                if ($state.pending) { $quarantine = @(@($quarantine) + @('v' + $state.pending.version) | Select-Object -Unique) }
            }
            $state = @{ schema = 1; current = $manifest; configHash = $hash; schemaHash = $TrustedSchemaHash; runtimeRevision = $script:ExpectedRuntimeRevision; quarantined = $quarantine; pending = $null; pendingInfra = $null; pendingSince = $null; hold = $false }
            Write-State $state
            Write-Event 'adopted' $stage
            return 0
        }
        if (-not $state -or $state.schema -ne 1) { throw 'Initialize verified running release first' }
        if ($script:ExpectedRuntimeRevision -cnotmatch '^[a-f0-9]{64}$') { throw 'Runtime revision changed' }
        if (-not (Test-ManifestRuntime $state.current) -or ($state.pending -and -not (Test-ManifestRuntime $state.pending))) {
            Write-Event 'held' 'incompatible deployment manifest'
            return 1
        }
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
            Assert-RecordedConfiguration $state.current $state.configHash
            Assert-RecordedInfrastructure $state.current $state.schemaHash
            $null = Confirm-AppRuntime $state.current $script:ExpectedRuntimeRevision
            Wait-App $state.current
            if ($state.pending) { $state.quarantined = @(@($state.quarantined) + @('v' + $state.pending.version) | Select-Object -Unique) }
            $state.pending = $null
            $state['rollbackRequired'] = $false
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
            $recoveryReason = if ($state['rollbackRequired'] -and $state['rollbackReason']) { $state['rollbackReason'] } else { 'Interrupted deployment' }
            if ($state.pendingSince -isnot [long] -and $state.pendingSince -isnot [int]) { throw 'Invalid pending timestamp' }
            $age = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds() - [long]$state.pendingSince
            if ($age -lt -60) { throw 'Invalid pending timestamp' }
            $expired = $age -ge 600
            try {
                Assert-InfraIdentity $state.pendingInfra
                Assert-Schema $state.schemaHash
                Assert-SameMigrations $state.current $target
                Assert-Migrations $state.current -VerifiedBaseline
                Assert-ReplacementTarget $state.current $target $state.configHash
                $observedApp = Get-ServiceContainer 'app' -IncludeStopped
                if ($state['rollbackRequired'] -and $observedApp.Image -ceq (Assert-Image $target)) {
                    $status = 'rollback-required'
                } else {
                    $grace = Get-PendingGraceUntil $state $observedApp $target $expired
                    $status = Wait-PendingReady $state.current $target -Expired:$expired -GraceUntil $grace
                }
            } catch {
                $reason = Get-FailureReason $_
                if (Test-StructuralFailure $reason $expired) { throw }
                Write-Event 'deferred' $stage $target $reason
                return 1
            }
            if ($status -eq 'restarting' -or ($status -eq 'starting' -and -not $expired)) { Write-Event 'deferred' 'app starting' $target; return 1 }
            try {
                $app = Get-ServiceContainer 'app' -IncludeStopped
                if ($app.Id -cne $observedApp.Id -or $app.Image -cne $observedApp.Image -or
                    $app.State.StartedAt -cne $observedApp.State.StartedAt) { throw 'Runtime target invalid' }
                $targetId = Assert-Image $target
                $previousId = Assert-Image $state.current
            } catch {
                $reason = Get-FailureReason $_
                if (Test-StructuralFailure $reason $expired) { throw }
                Write-Event 'deferred' $stage $target $reason
                return 1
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
                        if ($reason -like 'App verification timed out*' -or $reason -eq 'App health status is not UP') {
                            Set-PendingRollback $state $verificationReason
                        }
                        try {
                            Assert-InfraIdentity $state.pendingInfra
                            Assert-Schema $state.schemaHash
                            Assert-Migrations $state.current -VerifiedBaseline
                            Assert-ReplacementTarget $state.current $target $state.configHash
                            $recheckApp = Get-ServiceContainer 'app' -IncludeStopped
                            $grace = Get-PendingGraceUntil $state $recheckApp $target $expired
                            $status = Wait-PendingReady $state.current $target -Expired:$expired -GraceUntil $grace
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
                    $inputValues = Get-RuntimeInput
                    if ($inputValues.Revision -cne $script:ExpectedRuntimeRevision) { throw 'Runtime revision changed' }
                    $state.current = $target
                    $state.configHash = $targetHash
                    $state.pending = $null
                    $state['rollbackRequired'] = $false
                    $state.pendingInfra = $null
                    $state.pendingSince = $null
                    Write-State $state
                    Write-Event 'recovered-success' $stage $target
                    return 0
                }
                if ($verified -and $isPrevious) {
                    $state.quarantined = @(@($state.quarantined) + @('v' + $target.version) | Select-Object -Unique)
                    $state.pending = $null
                    $state['rollbackRequired'] = $false
                    $state.pendingInfra = $null
                    $state.pendingSince = $null
                    Write-State $state
                    Write-Event 'recovered-previous' $stage $target 'Previous app still running'
                    return 1
                }
            }
            if (-not $state['rollbackRequired']) {
                if ($status -eq 'starting') { $recoveryReason = 'App startup timed out' }
                elseif ($status -eq 'stopped') { $recoveryReason = 'App stopped during deployment' }
                elseif ($status -ne 'healthy') { $recoveryReason = 'App health status is not UP' }
            }
            if ($app.Image -ceq $targetId -and -not $state['rollbackRequired']) { Set-PendingRollback $state $recoveryReason }
            $stage = 'recover-previous'
            try {
                Assert-InfraIdentity $state.pendingInfra
                Assert-Schema $state.schemaHash
                Assert-Migrations $state.current -VerifiedBaseline
                Assert-ReplacementTarget $state.current $target $state.configHash
                if ((Get-AppConfigHash (Get-ImageReference $state.current)) -cne $state.configHash) { throw 'Configuration changed' }
                $inputValues = Get-RuntimeInput
                if ($inputValues.Revision -cne $script:ExpectedRuntimeRevision) { throw 'Runtime revision changed' }
                Assert-ObjectRead $inputValues.Values
                $currentApp = Get-ServiceContainer 'app' -IncludeStopped
                if ($currentApp.Id -cne $app.Id -or $currentApp.Image -cne $app.Image -or
                    $currentApp.State.StartedAt -cne $app.State.StartedAt) { throw 'Runtime target invalid' }
                if ($currentApp.State.Running -and $currentApp.Image -eq $previousId) {
                    if (-not $expired) { throw 'Runtime not ready' }
                    throw 'Previous app verification timed out'
                }
                Assert-ReplacementTarget $state.current $target $state.configHash
                $confirmedApp = Get-ServiceContainer 'app' -IncludeStopped
                if ($confirmedApp.Id -cne $app.Id -or $confirmedApp.Image -cne $app.Image -or
                    $confirmedApp.State.StartedAt -cne $app.State.StartedAt) { throw 'Runtime target invalid' }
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
            $state.pending = $null
            $state['rollbackRequired'] = $false
            $state.pendingInfra = $null
            $state.pendingSince = $null
            Write-State $state
            Write-Event 'recovered-previous' $stage $target $recoveryReason
            return 1
        }
        $stage = 'preflight-current'
        Assert-Recorded $state.current $state.configHash $state.schemaHash
        $stage = 'discover'
        $tag = Get-LatestTag $state.current.version $state.quarantined
        if (-not $tag) { return 0 }
        $target = Get-ReleaseManifest $tag
        Assert-Ancestry $state.current.commit $target.commit
        if ($target.deploymentMode -ne 'AUTO') { Write-Event 'maintenance-required' $stage $target; return 0 }
        Assert-SameMigrations $state.current $target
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
        Assert-RuntimePreflight $state.current
        $stage = 'replace'
        Assert-Schema $state.schemaHash
        $state.pending = $target
        $state['rollbackRequired'] = $false
        $state['rollbackReason'] = $null
        $state['pendingGraceUntil'] = $null
        $state['pendingPreviousGraceUntil'] = $null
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
        $script:RuntimeInput = $null
        if ($lock) { $lock.Dispose() }
    }


    return 0
}

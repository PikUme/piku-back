# 기동 입력을 메모리에서 검증하고 확인된 앱에 전달한다.
# 외부 프로세스의 입력과 출력에 제한을 적용한다.

function Test-ManifestRuntime {
    param($Manifest)
    return ($Manifest -is [System.Collections.IDictionary] -and $Manifest.Contains('minimumDeployerVersion') -and
        $Manifest.minimumDeployerVersion -ceq $script:DeployerVersion.ToString())
}

function Get-RuntimeInput {
    if ($script:RuntimeInput) { return $script:RuntimeInput }
    if (-not $script:RuntimeProvider) { throw 'Runtime input unavailable' }
    try {
        $results = @(& $script:RuntimeProvider 2>$null 3>$null 4>$null 5>$null 6>$null)
        if ($results.Count -ne 1 -or $results[0] -isnot [hashtable]) { throw 'Invalid input' }
        $inputValues = $results[0]
        $required = @('RUNTIME_REVISION', 'PROD_DB_USERNAME', 'PROD_DB_PASSWORD', 'STORAGE_ACCESS_KEY',
            'STORAGE_SECRET_KEY', 'JWT_KEY', 'ADMIN_OTP_ENCRYPTION_KEY', 'DISCORD_WEBHOOK_URL',
            'OUTBOUNDEMAIL_APIKEY', 'FIREBASE_CREDENTIALS_JSON')
        $allowed = $required + @('GEMINI_API_KEY')
        foreach ($key in $inputValues.Keys) {
            if ($key -isnot [string] -or $key -cnotin $allowed -or $inputValues[$key] -isnot [string]) { throw 'Invalid input' }
        }
        foreach ($key in $required) {
            if ($key -cnotin @($inputValues.Keys) -or [string]::IsNullOrWhiteSpace($inputValues[$key])) { throw 'Invalid input' }
        }
        if ($inputValues.RUNTIME_REVISION -cnotmatch '^[a-f0-9]{64}$') { throw 'Invalid input' }
        $json = ConvertTo-Json -InputObject $inputValues -Compress -Depth 4
        if ([Text.Encoding]::UTF8.GetByteCount($json) -gt 65536) { throw 'Invalid input' }
        $script:RuntimeInput = @{ Values = $inputValues; Json = $json; Revision = $inputValues.RUNTIME_REVISION }
        return $script:RuntimeInput
    } catch { throw 'Runtime input unavailable' }
}

function Invoke-RuntimeCommand {
    param([string]$ContainerId, [ValidateSet('status', 'send', 'check')][string]$Command, [string]$Json)
    if ($ContainerId -cnotmatch '^[a-f0-9]{64}$') { throw 'Runtime target invalid' }
    $process = [Diagnostics.Process]::new()
    $bytes = $null
    try {
        $start = [Diagnostics.ProcessStartInfo]::new()
        $start.FileName = 'docker'
        $start.UseShellExecute = $false
        $start.CreateNoWindow = $true
        $start.RedirectStandardOutput = $true
        $start.RedirectStandardError = $true
        $start.RedirectStandardInput = $true
        $start.StandardInputEncoding = [Text.UTF8Encoding]::new($false)
        $arguments = @('exec')
        if ($Command -ne 'status') { $arguments += '-i' }
        $arguments += @($ContainerId, '/app/runtime-input', $Command)
        foreach ($argument in $arguments) { [void]$start.ArgumentList.Add($argument) }
        $process.StartInfo = $start
        if (-not $process.Start()) { throw 'Process failed' }
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        if ($Command -ne 'status') {
            $bytes = [Text.Encoding]::UTF8.GetBytes($Json)
            if ($bytes.Length -gt 65536) { throw 'Input too large' }
            $write = $process.StandardInput.BaseStream.WriteAsync($bytes, 0, $bytes.Length)
            if (-not $write.Wait(15000)) { throw 'Input timed out' }
        }
        $process.StandardInput.Close()
        if (-not $process.WaitForExit(20000)) { throw 'Process timed out' }
        if (-not [Threading.Tasks.Task]::WaitAll(@($stdout, $stderr), 5000) -or $process.ExitCode -ne 0) { throw 'Process failed' }
        $output = $stdout.GetAwaiter().GetResult().Trim()
        if ($Command -eq 'status') {
            if ($output -cnotmatch '^(WAITING|NOT_READY|[a-f0-9]{64})$') { throw 'Invalid response' }
            return $output
        }
        if ($output.Length -ne 0) { throw 'Invalid response' }
    } catch { throw 'Runtime command failed' }
    finally {
        if ($bytes) { [Array]::Clear($bytes, 0, $bytes.Length) }
        try { if (-not $process.HasExited) { $process.Kill($true) } } catch {}
        $process.Dispose()
    }
}

function Get-TrustedAppTarget {
    param($Manifest)
    $imageId = Assert-Image $Manifest
    $hash = Get-AppConfigHash (Get-ImageReference $Manifest)
    $app = Get-ServiceContainer 'app'
    if ($app.Image -cne $imageId -or $app.Config.Labels['com.docker.compose.config-hash'] -cne $hash -or
        $app.Id -cnotmatch '^[a-f0-9]{64}$') { throw 'Runtime target invalid' }
    if (-not $app.State.StartedAt) { throw 'Runtime target invalid' }
    if (-not $app.ContainsKey('NetworkSettings') -or -not $app.NetworkSettings -or
        -not $app.NetworkSettings.ContainsKey('Networks') -or -not $app.NetworkSettings.Networks) { throw 'Runtime target invalid' }
    $networks = @($app.NetworkSettings.Networks.Keys)
    if ($networks.Count -ne 1 -or $networks[0] -cne 'pikume-prod_default') { throw 'Runtime target invalid' }
    return @{ Id = $app.Id; StartedAt = $app.State.StartedAt }
}

function Assert-SameRuntimeTarget {
    param($Manifest, $Target)
    $current = Get-TrustedAppTarget $Manifest
    if ($current.Id -cne $Target.Id -or $current.StartedAt -cne $Target.StartedAt) { throw 'Runtime target invalid' }
}

function Get-RuntimeStatus {
    param($Manifest, $Target, [switch]$AfterSend)
    $until = [DateTime]::UtcNow.AddSeconds(30)
    do {
        Assert-SameRuntimeTarget $Manifest $Target
        try { $status = Invoke-RuntimeCommand $Target.Id 'status' }
        catch {
            if ([DateTime]::UtcNow -ge $until) { throw 'Runtime command failed' }
            Start-Sleep -Milliseconds 500
            continue
        }
        if ($status -ne 'NOT_READY' -and (-not $AfterSend -or $status -ne 'WAITING')) { return $status }
        if ([DateTime]::UtcNow -ge $until) { throw 'Runtime not ready' }
        Start-Sleep -Milliseconds 500
    } while ($true)
}

function Confirm-AppRuntime {
    param($Manifest, [string]$ExpectedRevision, [switch]$Establish, [ref]$Delivered)
    if ($null -ne $Delivered) { $Delivered.Value = $false }
    $target = Get-TrustedAppTarget $Manifest
    $status = Get-RuntimeStatus $Manifest $target
    if ($status -eq 'WAITING' -or $Establish) {
        $inputValues = Get-RuntimeInput
        if ($ExpectedRevision -and $inputValues.Revision -cne $ExpectedRevision) { throw 'Runtime revision changed' }
        if ($status -eq 'WAITING') {
            Assert-SameRuntimeTarget $Manifest $target
            Invoke-RuntimeCommand $target.Id 'send' $inputValues.Json
            $status = Get-RuntimeStatus $Manifest $target -AfterSend
            if ($null -ne $Delivered) { $Delivered.Value = $true }
        }
        $ExpectedRevision = $inputValues.Revision
    }
    if (-not $ExpectedRevision -or $status -cne $ExpectedRevision) { throw 'Runtime revision changed' }
    return $ExpectedRevision
}

function Assert-RuntimePreflight {
    param($Manifest)
    $inputValues = Get-RuntimeInput
    if ($inputValues.Revision -cne $script:ExpectedRuntimeRevision) { throw 'Runtime revision changed' }
    $target = Get-TrustedAppTarget $Manifest
    if ((Invoke-RuntimeCommand $target.Id 'status') -cne $inputValues.Revision) { throw 'Runtime revision changed' }
    Assert-SameRuntimeTarget $Manifest $target
    Invoke-RuntimeCommand $target.Id 'check' $inputValues.Json
    Assert-SameRuntimeTarget $Manifest $target
    Assert-ObjectRead $inputValues.Values
}

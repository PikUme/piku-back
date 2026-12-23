# 기동 입력과 전달 대상 검증을 모의 상태로 검사한다.
# 입력 재조회와 중복 전달 방지 및 Compose 명령 제한을 확인한다.

[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot '../Deploy.Common.ps1')
. (Join-Path $PSScriptRoot '../Deploy.Runtime.ps1')
$script:Root = [IO.Path]::GetTempPath()
$script:RuntimeInput = $null
$script:RuntimeProvider = $null
$script:ExpectedRuntimeRevision = 'a' * 64

function Assert-That {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw $Message }
}
function Assert-Failure {
    param([scriptblock]$Operation, [string]$Reason)
    $caught = $false
    try { & $Operation | Out-Null } catch {
        $caught = $true
        Assert-That ($_.Exception.Message -ceq $Reason) 'Failure was not sanitized'
    }
    Assert-That $caught 'Expected failure'
}
function New-TestInput {
    return @{
        RUNTIME_REVISION = 'a' * 64
        PROD_DB_USERNAME = 'test-user'
        PROD_DB_PASSWORD = 'test-password'
        STORAGE_ACCESS_KEY = 'test-access'
        STORAGE_SECRET_KEY = 'test-secret'
        JWT_KEY = 'test-jwt'
        ADMIN_OTP_ENCRYPTION_KEY = 'test-otp'
        DISCORD_WEBHOOK_URL = 'test-url'
        OUTBOUNDEMAIL_APIKEY = 'test-mail'
        FIREBASE_CREDENTIALS_JSON = '{"type":"service_account"}'
    }
}

function Assert-Image { param($Manifest) return 'image' }
function Get-AppConfigHash { param($Reference) return 'hash' }
function Get-ImageReference { param($Manifest) return 'reference' }
function Get-ServiceContainer { param($Service) return $script:networkApp }
$script:networkApp = @{
    Id = 'b' * 64
    Image = 'image'
    Config = @{ Labels = @{ 'com.docker.compose.config-hash' = 'hash' } }
    State = @{ StartedAt = [DateTimeOffset]::UtcNow }
    NetworkSettings = @{ Networks = @{ 'pikume-prod_default' = @{} } }
}
Assert-That ((Get-TrustedAppTarget @{}).Id -ceq ('b' * 64)) 'Default network was rejected'
foreach ($networks in @(@{}, @{ other = @{} }, @{ 'pikume-prod_default' = @{}; other = @{} })) {
    $script:networkApp.NetworkSettings.Networks = $networks
    Assert-Failure { Get-TrustedAppTarget @{} } 'Runtime target invalid'
}
$script:networkApp.NetworkSettings.Networks = @{ 'pikume-prod_default' = @{} }
$script:networkApp.Config.Labels['com.docker.compose.config-hash'] = 'changed'
Assert-Failure { Get-TrustedAppTarget @{} } 'Runtime target invalid'
$script:networkApp.Config.Labels['com.docker.compose.config-hash'] = 'hash'

$script:providerCalls = 0
$script:values = New-TestInput
$script:RuntimeProvider = { $script:providerCalls++; return $script:values }
$inputValues = Get-RuntimeInput
Assert-That ($inputValues.Revision -ceq $script:ExpectedRuntimeRevision) 'Revision missing'
Assert-That ((ConvertFrom-Json -InputObject $inputValues.Json -AsHashtable).PROD_DB_USERNAME -ceq 'test-user') 'Input missing'
$null = Get-RuntimeInput
Assert-That ($script:providerCalls -eq 1) 'Input was queried twice'
foreach ($case in @('missing', 'extra', 'wrong-case', 'blank', 'wrong-type', 'revision', 'size', 'multiple', 'exception')) {
    $script:RuntimeInput = $null
    $script:values = New-TestInput
    $script:RuntimeProvider = { return $script:values }
    switch ($case) {
        'missing' { $script:values.Remove('JWT_KEY') }
        'extra' { $script:values.OTHER = 'test' }
        'wrong-case' { $script:values.Remove('JWT_KEY'); $script:values['jwt_key'] = 'test' }
        'blank' { $script:values.PROD_DB_PASSWORD = ' ' }
        'wrong-type' { $script:values.JWT_KEY = 123 }
        'revision' { $script:values.RUNTIME_REVISION = 'A' * 64 }
        'size' { $script:values.JWT_KEY = '한' * 22000 }
        'multiple' { $script:RuntimeProvider = { 'extra'; return $script:values } }
        'exception' { $script:RuntimeProvider = { throw 'test-sensitive-error' } }
    }
    Assert-Failure { Get-RuntimeInput } 'Runtime input unavailable'
}
$script:RuntimeInput = $null
$script:values = New-TestInput
$script:RuntimeProvider = { $script:providerCalls++; return $script:values }
$script:providerCalls = 0
$script:target = @{ Id = 'b' * 64; StartedAt = 'first' }
$script:status = 'a' * 64
$script:commands = @()
$script:checkFails = $false
$script:healthAfterSend = $null
function Get-TrustedAppTarget { param($Manifest) return $script:target.Clone() }
function Invoke-RuntimeCommand {
    param([string]$ContainerId, [string]$Command, [string]$Json)
    Assert-That ($ContainerId -ceq $script:target.Id) 'Unexpected target'
    $script:commands += $Command
    if ($Command -eq 'status') { return $script:status }
    if ($Command -eq 'send') {
        Assert-That ((ConvertFrom-Json -InputObject $Json -AsHashtable).RUNTIME_REVISION -ceq ('a' * 64)) 'Unexpected input'
        $script:status = 'a' * 64
        if ($script:healthAfterSend) { $script:networkApp.State.Health.Status = $script:healthAfterSend }
    }
    if ($Command -eq 'check' -and $script:checkFails) { throw 'Runtime command failed' }
}
$null = Confirm-AppRuntime @{} $script:ExpectedRuntimeRevision
Assert-That ($script:providerCalls -eq 0 -and ($script:commands -join ',') -ceq 'status') 'Healthy app queried input'
$script:status = 'WAITING'
$script:commands = @()
$null = Confirm-AppRuntime @{} $script:ExpectedRuntimeRevision
Assert-That ($script:providerCalls -eq 1 -and ($script:commands -join ',') -ceq 'status,send,status') 'Waiting input was not sent once'
$script:RuntimeInput = $null
$script:target.StartedAt = 'second'
$script:status = 'WAITING'
$script:commands = @()
$null = Confirm-AppRuntime @{} $script:ExpectedRuntimeRevision
Assert-That ($script:providerCalls -eq 2 -and ($script:commands -join ',') -ceq 'status,send,status') 'Restart input was not sent once'
$script:networkApp = @{
    Id = $script:target.Id
    Image = 'image'
    State = @{ Running = $true; StartedAt = $script:target.StartedAt; Health = @{ Status = 'unhealthy' } }
}
foreach ($health in @('unhealthy', 'healthy')) {
    $script:networkApp.State.Health.Status = 'unhealthy'
    $script:healthAfterSend = $health
    $script:status = 'WAITING'
    $script:commands = @()
    $result = Wait-PendingReady @{} @{}
    $expected = if ($health -eq 'healthy') { 'healthy' } else { 'restarting' }
    Assert-That ($result -ceq $expected -and ($script:commands -join ',') -ceq 'status,send,status') 'Health was not refreshed after input'
}
$script:healthAfterSend = $null
$script:objectChecks = 0
function Assert-ObjectRead {
    param([hashtable]$Values)
    Assert-That ($Values.STORAGE_ACCESS_KEY -ceq 'test-access') 'Object input missing'
    $script:objectChecks++
}
$script:commands = @()
Assert-RuntimePreflight @{}
Assert-That (($script:commands -join ',') -ceq 'status,check' -and $script:objectChecks -eq 1) 'Preflight did not check both services'
$script:checkFails = $true
Assert-Failure { Assert-RuntimePreflight @{} } 'Runtime command failed'
Assert-That ($script:objectChecks -eq 1) 'Object check ran after database failure'
$script:checkFails = $false
$script:RuntimeInput = $null
$script:status = 'WAITING'
$script:values.RUNTIME_REVISION = 'c' * 64
$script:commands = @()
Assert-Failure { Confirm-AppRuntime @{} $script:ExpectedRuntimeRevision } 'Runtime revision changed'
Assert-That (($script:commands -join ',') -ceq 'status') 'Rotated input was sent'
$script:status = 'c' * 64
Assert-Failure { Confirm-AppRuntime @{} $script:ExpectedRuntimeRevision } 'Runtime revision changed'
$script:RuntimeInput = $null
$script:values = New-TestInput
$script:status = 'WAITING'
$script:commands = @()
$script:targetCalls = 0
function Get-TrustedAppTarget {
    param($Manifest)
    $script:targetCalls++
    if ($script:targetCalls -ge 3) { return @{ Id = 'b' * 64; StartedAt = 'restarted' } }
    return @{ Id = 'b' * 64; StartedAt = 'first' }
}
Assert-Failure { Confirm-AppRuntime @{} $script:ExpectedRuntimeRevision } 'Runtime target invalid'
Assert-That (($script:commands -join ',') -ceq 'status') 'Changed process received input'

$script:composeCalls = 0
function Invoke-Tool {
    param([string]$Tool, [string[]]$Arguments)
    $script:composeCalls++
    Assert-That ($Tool -ceq 'docker' -and $Arguments[0] -ceq 'compose') 'Unexpected tool'
    foreach ($name in @('MYSQL_ROOT_PASSWORD', 'MINIO_ROOT_USER', 'MINIO_ROOT_PASSWORD')) {
        Assert-That (-not [string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable($name, 'Process'))) 'Missing interpolation value'
    }
    return 'ok'
}
$names = @('MYSQL_ROOT_PASSWORD', 'MINIO_ROOT_USER', 'MINIO_ROOT_PASSWORD')
$saved = @{}
foreach ($name in $names) {
    $saved[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
    [Environment]::SetEnvironmentVariable($name, $null, 'Process')
}
try {
    Assert-That ((Invoke-Compose @('config', '--hash', 'app')) -ceq 'ok') 'Allowed command failed'
    $null = Invoke-Compose @('ps', '-q', '-a', 'app')
    $null = Invoke-Compose @('exec', '-T', 'app', 'sh', '-c', $script:HealthProbe, 'sh', '/actuator/health')
    $null = Invoke-DatabaseQuery 'SELECT 1'
    $null = Invoke-Compose @('exec', '-T', 'redis', 'redis-cli', 'ping')
    $null = Invoke-Compose @('stop', '-t', '120', 'app')
    $null = Invoke-Compose @('up', '-d', '--no-deps', '--no-build', '--pull', 'never', 'app')
    $null = Invoke-Compose @('pull', 'app')
    foreach ($name in $names) {
        Assert-That ([string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable($name, 'Process'))) 'Temporary value persisted'
    }
    foreach ($command in @(@('up', '-d', 'prod-db'), @('up', '-d', '--no-deps', '--no-build', '--pull', 'never', 'redis'),
        @('down'), @('stop', '-t', '120', 'minio'), @('pull', 'prod-db'), @('run', 'app'),
        @('exec', '-T', 'prod-db', 'sh', '-c', 'unexpected'), @('exec', '-T', 'app', 'sh', '-c', 'unexpected', 'sh', '/actuator/health'))) {
        Assert-Failure { Invoke-Compose $command } 'Compose operation denied'
    }
    Assert-That ($script:composeCalls -eq 8) 'Denied command executed'
} finally {
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $saved[$name], 'Process') }
}
# 실제 앱 검증 함수를 사용하고 Docker와 프록시 응답만 대체한다.
function Confirm-AppRuntime { param($Manifest, $Revision) return $Revision }
function Assert-Image { param($Manifest) return 'image' }
function Get-ServiceContainer {
    param($Service)
    return @{ Image = 'image'; State = @{ Health = @{ Status = 'healthy' } } }
}
function Invoke-Compose { param([string[]]$Arguments) return '{"status":"UP"}' }
function Get-TrustedAppTarget {
    param($Manifest)
    $script:probeTargetCalls++
    $started = if ($script:probeCase -eq 'restart' -and $script:probeTargetCalls -ge 3) { 'second' } else { 'first' }
    $id = if ($script:probeCase -eq 'replaced' -and $script:probeTargetCalls -ge 3) { 'd' * 64 } else { 'b' * 64 }
    return @{ Id = $id; StartedAt = $started }
}
function Invoke-Tool {
    param([string]$Tool, [string[]]$Arguments)
    Assert-That ($Tool -ceq 'docker' -and $Arguments[0] -ceq 'exec' -and $Arguments[1] -ceq ('b' * 64) -and
        $Arguments[2] -ceq 'curl' -and $Arguments -ccontains '--max-time' -and $Arguments -ccontains '--no-location' -and
        $Arguments -cnotcontains 'sh') 'Unsafe local probe'
    $script:localUri = $Arguments[-1]
    $header = 'X-Deployment-Probe: ' + ('c' * 64)
    if ($script:probeCase -eq 'local-missing') { $header = '' }
    if ($script:probeCase -eq 'local-duplicate') { $header += "`n" + $header }
    return "HTTP/1.1 200 OK`n$header`n"
}
function Invoke-WebRequest {
    param($Uri, $Headers, $TimeoutSec, $MaximumRedirection)
    $nonce = [regex]::Match($Uri, 'deploymentProbe=([a-f0-9]{32})$').Groups[1].Value
    Assert-That ($nonce.Length -eq 32 -and $script:localUri.EndsWith('deploymentProbe=' + $nonce) -and
        $MaximumRedirection -eq 0 -and $TimeoutSec -eq 15) 'Probe nonce or limits differ'
    $headers = @{ 'Content-Type' = 'application/json'; 'X-Deployment-Probe' = ('c' * 64) }
    if ($script:probeCase -eq 'proxy-missing') { $headers.Remove('X-Deployment-Probe') }
    if ($script:probeCase -eq 'mismatch') { $headers['X-Deployment-Probe'] = 'd' * 64 }
    if ($script:probeCase -eq 'proxy-duplicate') { $headers['X-Deployment-Probe'] = @(('c' * 64), ('c' * 64)) }
    return @{ StatusCode = 200; Headers = $headers; Content = '[]' }
}
foreach ($script:probeCase in @('match', 'local-missing', 'local-duplicate', 'proxy-missing', 'proxy-duplicate', 'mismatch', 'restart', 'replaced')) {
    $script:probeTargetCalls = 0
    if ($script:probeCase -eq 'match') { Assert-App @{} -Proxied }
    elseif ($script:probeCase -in @('restart', 'replaced')) { Assert-Failure { Assert-App @{} -Proxied } 'Runtime target invalid' }
    else { Assert-Failure { Assert-App @{} -Proxied } 'Deployment probe mismatch' }
}
Write-Host 'Runtime input mock checks passed'

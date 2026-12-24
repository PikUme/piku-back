# Windows에서 정식 릴리스의 앱 컨테이너만 배포한다.
# 최초에는 태그를 명시하고 이후에는 마지막 교체 시도보다 높은 버전을 찾는다.

[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$StateDirectory,
    [string]$Tag,
    [scriptblock]$RuntimeProvider
)
. (Join-Path $PSScriptRoot 'Deploy.Common.ps1')
$script:Root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$script:StateDirectory = [IO.Path]::GetFullPath($StateDirectory)
$script:RuntimeProvider = $RuntimeProvider

# 마지막 교체 시도만 저장해 같은 버전의 자동 재배포를 막는다.
function Save-DeploymentAttempt {
    param($Manifest)
    $record = @{ version = $Manifest.version; commit = $Manifest.commit; digest = $Manifest.digest }
    $temp = Join-Path $script:StateDirectory ([guid]::NewGuid().ToString() + '.tmp')
    try {
        [IO.File]::WriteAllText($temp, ($record | ConvertTo-Json -Compress), [Text.UTF8Encoding]::new($false))
        [IO.File]::Move($temp, (Join-Path $script:StateDirectory 'attempt.json'), $true)
    } finally { if (Test-Path -LiteralPath $temp) { Remove-Item -LiteralPath $temp -Force } }
}

# 교체 시도와 결과에 필요한 비민감 정보만 남긴다.
function Write-DeploymentEvent {
    param([string]$Result, [string]$Stage, $Manifest, [string]$Reason)
    $event = @{ utc = [DateTime]::UtcNow.ToString('o'); result = $Result; stage = $Stage }
    if ($Manifest) { $event.version = $Manifest.version; $event.digest = $Manifest.digest }
    if ($Reason) { $event.reason = $Reason }
    $line = $event | ConvertTo-Json -Compress
    [IO.File]::AppendAllText((Join-Path $script:StateDirectory 'events.jsonl'), $line + [Environment]::NewLine)
    Write-Host $line
}

# 최초 배포와 예약 배포가 같은 사전 검사와 교체 절차를 사용한다.
function Invoke-Deployment {
    param([string]$Tag)
    $lock = $null
    $target = $null
    $stage = 'startup'
    $originalImage = [Environment]::GetEnvironmentVariable('APP_IMAGE', 'Process')
    try {
        [void][IO.Directory]::CreateDirectory($script:StateDirectory)
        $stage = 'lock'
        try {
            $lock = [IO.File]::Open((Join-Path $script:StateDirectory 'deploy.lock'), [IO.FileMode]::OpenOrCreate,
                [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
        } catch [IO.IOException] { Write-Host 'Deployment already running'; return 0 }
        $stage = 'discover'
        $record = $null
        $path = Join-Path $script:StateDirectory 'attempt.json'
        if (Test-Path -LiteralPath $path) {
            try { $record = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable }
            catch { throw 'Invalid deployment record' }
            if ($record -isnot [Collections.IDictionary] -or
                $record.version -cnotmatch '^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$' -or
                $record.commit -cnotmatch '^[a-f0-9]{40}$' -or $record.digest -cnotmatch '^sha256:[a-f0-9]{64}$') {
                throw 'Invalid deployment record'
            }
            try { $current = [version]$record.version } catch { throw 'Invalid deployment record' }
            if (-not $Tag) { $Tag = Get-LatestTag $record.version }
            if (-not $Tag) { return 0 }
        } elseif (-not $Tag) { throw 'Initial release tag required' }
        if ($Tag -cnotmatch '^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$') { throw 'Invalid release tag' }
        try { $tagVersion = [version]$Tag.Substring(1) } catch { throw 'Invalid release tag' }
        if ($record -and $tagVersion -le $current) {
            if ($tagVersion -eq $current) { return 0 }
            throw 'Release is not newer'
        }
        $target = Get-ReleaseManifest $Tag
        if ($record) { Assert-Ancestry $record.commit $target.commit }
        $env:APP_IMAGE = Get-ImageReference $target
        $stage = 'preflight'
        Initialize-AppRuntime
        Assert-AppRuntime
        $infra = Get-InfraIdentity
        $stage = 'pull'
        $null = Invoke-Compose @('pull', 'app')
        $null = Assert-Image $target
        $hash = Get-AppConfigHash (Get-ImageReference $target)
        $stage = 'replace'
        Save-DeploymentAttempt $target
        Set-App $target
        $stage = 'verify'
        Wait-App $target
        if ((Get-AppConfigHash (Get-ImageReference $target)) -cne $hash) { throw 'Running configuration changed' }
        Assert-AppConfiguration $target $hash
        Assert-Infrastructure
        if ((Get-InfraIdentity) -cne $infra) { throw 'Unexpected service container' }
        Write-DeploymentEvent 'deployed' $stage $target ''
        return 0
    } catch {
        $reason = Get-FailureReason $_
        if ($lock) {
            try { Write-DeploymentEvent 'failed' $stage $target $reason }
            catch { Write-Host 'Deployment event could not be saved' }
        } else { Write-Host 'Deployment startup failed' }
        return 1
    } finally {
        Clear-AppRuntime
        [Environment]::SetEnvironmentVariable('APP_IMAGE', $originalImage, 'Process')
        if ($lock) { $lock.Dispose() }
    }
}

if ($MyInvocation.InvocationName -ne '.') { exit (Invoke-Deployment -Tag $Tag) }

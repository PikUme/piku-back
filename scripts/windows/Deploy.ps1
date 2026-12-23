# Windows에서 배포 작업을 시작할 때 실행한다.
# 공통 함수와 실행 흐름을 불러와 요청한 작업을 수행한다.

[CmdletBinding()]
param(
    [ValidateSet('Run', 'Initialize', 'Adopt', 'ClearFailure', 'Resume', 'InspectSchema')]
    [string]$Action = 'Run',
    [Parameter(Mandatory)][string]$StateDirectory,
    [string]$Tag,
    [string]$TrustedSchemaHash,
    [scriptblock]$RuntimeProvider
)
. (Join-Path $PSScriptRoot 'Deploy.Common.ps1')
. (Join-Path $PSScriptRoot 'Deploy.Runtime.ps1')
$script:Root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$script:StateDirectory = [IO.Path]::GetFullPath($StateDirectory)
$script:RuntimeProvider = $RuntimeProvider
$script:RuntimeInput = $null
$script:ExpectedRuntimeRevision = $null

. (Join-Path $PSScriptRoot 'Deploy.Run.ps1')
exit (Invoke-Deployment -Action $Action -Tag $Tag -TrustedSchemaHash $TrustedSchemaHash)

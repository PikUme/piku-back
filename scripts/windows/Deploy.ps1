[CmdletBinding()]
param(
    [ValidateSet('Run', 'Initialize', 'Adopt', 'ClearFailure', 'Resume', 'InspectSchema')]
    [string]$Action = 'Run',
    [Parameter(Mandatory)][string]$StateDirectory,
    [string]$Tag,
    [string]$TrustedSchemaHash
)
. (Join-Path $PSScriptRoot 'Deploy.Common.ps1')
$script:Root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$script:StateDirectory = [IO.Path]::GetFullPath($StateDirectory)

. (Join-Path $PSScriptRoot 'Deploy.Run.ps1')
exit (Invoke-Deployment -Action $Action -Tag $Tag -TrustedSchemaHash $TrustedSchemaHash)

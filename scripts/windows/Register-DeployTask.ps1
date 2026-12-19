[CmdletBinding(SupportsShouldProcess)]
param(
    [Parameter(Mandatory)][object]$Action,
    [string]$TaskName = 'PikUme Production Deploy',
    [switch]$Replace
)
$ErrorActionPreference = 'Stop'
$existing = Get-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue
if ($existing -and -not $Replace) { throw 'Task exists; use Replace to update it' }
$trigger = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) -RepetitionInterval (New-TimeSpan -Minutes 2)
$settings = New-ScheduledTaskSettingsSet -MultipleInstances IgnoreNew -StartWhenAvailable -ExecutionTimeLimit (New-TimeSpan -Hours 1)
$user = (whoami).Trim()
if ($LASTEXITCODE -ne 0 -or -not $user) { throw 'Cannot determine task user' }
$principal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Limited
if ($PSCmdlet.ShouldProcess($TaskName, 'Register deployment task')) {
    Register-ScheduledTask -TaskName $TaskName -Action $Action -Trigger $trigger -Settings $settings -Principal $principal -Force:$Replace | Out-Null
}

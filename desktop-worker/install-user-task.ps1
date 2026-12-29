param(
    [Parameter(Mandatory=$true)][string]$Config,
    [Parameter(Mandatory=$true)][string]$PythonExe,
    [string]$TaskName = 'Vox Call Transcript Worker',
    [switch]$ReplaceExisting
)
$ErrorActionPreference = 'Stop'
$configPath = (Resolve-Path -LiteralPath $Config).Path
$python = (Resolve-Path -LiteralPath $PythonExe).Path
if ([System.IO.Path]::GetFileName($python) -notin @('python.exe', 'pythonw.exe')) {
    throw 'PythonExe must identify the intended absolute python.exe or pythonw.exe.'
}
& $python -c 'import vox_call_worker' | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'The selected Python cannot import vox_call_worker.' }
$existing = Get-ScheduledTask -TaskName $TaskName -ErrorAction SilentlyContinue
if ($null -ne $existing -and -not $ReplaceExisting) {
    throw "Task '$TaskName' already exists. Inspect it first or rerun with -ReplaceExisting."
}
$arguments = '-m vox_call_worker --config "' + $configPath + '" serve'
$action = New-ScheduledTaskAction -Execute $python -Argument $arguments -WorkingDirectory $PSScriptRoot
$trigger = New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME
$settings = New-ScheduledTaskSettingsSet -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1) -ExecutionTimeLimit (New-TimeSpan -Seconds 0)
$principal = New-ScheduledTaskPrincipal -UserId ([System.Security.Principal.WindowsIdentity]::GetCurrent().Name) -LogonType Interactive -RunLevel Limited
$registration = @{
    TaskName = $TaskName; Action = $action; Trigger = $trigger
    Settings = $settings; Principal = $principal
}
if ($ReplaceExisting) { $registration['Force'] = $true }
Register-ScheduledTask @registration | Out-Null
Write-Output "Installed hidden normal-user task: $TaskName"

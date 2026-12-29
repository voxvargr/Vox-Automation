# Registers the Vox LLM kill switch tray app to start at sign-in. GPL-3.0-or-later
$ErrorActionPreference = 'Stop'
$taskName = 'Vox LLM Kill Switch Tray'
$scriptPath = 'F:\Vox-Automation\vox-tray-switch\vox_tray_switch.py'
$pythonw = 'F:\VoxCallData\python\Scripts\pythonw.exe'

if (-not (Test-Path $scriptPath)) { throw "Script missing: $scriptPath" }
if (-not (Test-Path $pythonw)) { throw "pythonw missing: $pythonw" }

$action = New-ScheduledTaskAction -Execute $pythonw -Argument "`"$scriptPath`"" `
    -WorkingDirectory 'F:\Vox-Automation\vox-tray-switch'
$trigger = New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
    -ExecutionTimeLimit (New-TimeSpan -Days 0) -MultipleInstances IgnoreNew

$existing = Get-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue
if ($existing) {
    Set-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger -Settings $settings | Out-Null
    Write-Host "Updated task '$taskName'."
} else {
    Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger `
        -Settings $settings -Description 'Tray kill switch for Vox AI Chat + Call Transcript helpers.' | Out-Null
    Write-Host "Registered task '$taskName'."
}

Write-Host 'Starting now...'
Start-ScheduledTask -TaskName $taskName
Write-Host "Done. Look for the tray icon near the clock. State file: F:\VoxDesktopWatchdog\tray-switch-state.json"

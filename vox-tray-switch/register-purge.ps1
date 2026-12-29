# One-time elevated registration of the Backblaze purge helper task.
# Registers 'VoxGamingPurgeBackblaze' under the interactive user with S4U
# logon + Highest run level: the task EXECUTES elevated (can stop services)
# while remaining STARTABLE by the unelevated tray app.
$ErrorActionPreference = 'Stop'
$taskName = 'VoxGamingPurgeBackblaze'
$action = New-ScheduledTaskAction -Execute 'powershell.exe' `
    -Argument '-NoProfile -ExecutionPolicy Bypass -File "F:\Vox-Automation\vox-tray-switch\purge-backblaze.ps1"'
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
    -ExecutionTimeLimit (New-TimeSpan -Minutes 5)
$trigger = New-ScheduledTaskTrigger -Once -At '2020-01-01'

$result = 'FAILED: unreachable'
try {
    Unregister-ScheduledTask -TaskName $taskName -Confirm:$false -ErrorAction SilentlyContinue
    $principal = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" `
        -LogonType S4U -RunLevel Highest
    Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger `
        -Principal $principal -Settings $settings -Force | Out-Null
    $result = 'REGISTERED-OK (USER-S4U-HIGHEST)'
} catch {
    $result = 'FAILED: ' + $_.Exception.Message
}
$result | Set-Content F:\regtest.txt

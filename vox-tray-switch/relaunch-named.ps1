$ErrorActionPreference = 'SilentlyContinue'
$dir = 'F:\Vox-Automation\vox-tray-switch'

# 1. Named interpreter copy (app is stdlib-only; base Python314 is installed)
Copy-Item 'C:\Users\Vox\AppData\Local\Programs\Python\Python314\pythonw.exe' `
    "$dir\VoxLLMKillSwitch.exe" -Force

# 2. Kill every process running the tray script (old anonymous instances)
Get-CimInstance Win32_Process | Where-Object {
    $_.CommandLine -like '*vox_tray_switch.py*'
} | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }
Start-Sleep -Seconds 1

# 3. Point the autostart task at the named exe
$action = New-ScheduledTaskAction -Execute "$dir\VoxLLMKillSwitch.exe" `
    -Argument "`"$dir\vox_tray_switch.py`"" -WorkingDirectory $dir
Set-ScheduledTask -TaskName 'Vox LLM Kill Switch Tray' -Action $action | Out-Null

# 4. Start it and verify
Start-ScheduledTask -TaskName 'Vox LLM Kill Switch Tray'
Start-Sleep -Seconds 8

$out = @()
$out += (Get-CimInstance Win32_Process | Where-Object {
    $_.CommandLine -like '*vox_tray_switch.py*'
} | Select-Object ProcessId, Name, CommandLine | Format-List | Out-String)
$out += '--- log tail ---'
$out += (Get-Content F:\VoxDesktopWatchdog\tray-switch-log.txt | Select-Object -Last 4)
$out | Set-Content F:\verify-named.txt

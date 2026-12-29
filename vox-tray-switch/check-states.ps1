$ErrorActionPreference = 'SilentlyContinue'
Get-Process pythonw | Where-Object {
    $_.Path -eq 'F:\VoxCallData\python\Scripts\pythonw.exe' -and
    $_.StartTime -gt (Get-Date).AddHours(-2)
} | Stop-Process -Force
Start-Sleep -Seconds 1
Start-Process -FilePath 'F:\VoxCallData\python\Scripts\pythonw.exe' `
    -ArgumentList 'F:\Vox-Automation\vox-tray-switch\vox_tray_switch.py' -WindowStyle Hidden
Start-Sleep -Seconds 10
Get-ScheduledTask -TaskName 'Vox LLM Kill Switch Tray','Vox AI Chat Helper','Vox Call Transcript Worker','Vox Desktop Helper Watchdog' |
    Select-Object TaskName, State | Format-Table -AutoSize | Out-String |
    Set-Content -Path F:\task-states.txt
Get-Process pythonw -ErrorAction SilentlyContinue |
    Select-Object Id, StartTime, Path | Format-Table -AutoSize | Out-String |
    Add-Content -Path F:\task-states.txt
Get-Content F:\VoxDesktopWatchdog\tray-switch-log.txt -ErrorAction SilentlyContinue |
    Select-Object -Last 3 | Add-Content -Path F:\task-states.txt

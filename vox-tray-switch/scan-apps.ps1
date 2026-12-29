$ErrorActionPreference = 'SilentlyContinue'
Set-Content -Path 'F:\VoxDesktopWatchdog\purge-mode.txt' -Value 'stop'
Start-ScheduledTask -TaskName 'VoxGamingPurgeBackblaze'
Start-Sleep -Seconds 15
$out = @()
$out += '=== service state ==='
$out += (sc.exe query bzserv | Select-String 'STATE')
$out += (sc.exe qc bzserv | Select-String 'START_TYPE')
$out += '=== remaining bz processes ==='
$left = Get-CimInstance Win32_Process | Where-Object {
    $_.Name -like 'bz*' -or $_.ExecutablePath -like 'C:\Program Files\Backblaze\*'
}
if ($left) { $left | ForEach-Object { $out += "$($_.Name) pid=$($_.ProcessId)" } }
else { $out += 'NONE' }
$out += '=== log tail ==='
$out += (Get-Content F:\VoxDesktopWatchdog\tray-switch-log.txt | Select-Object -Last 12)
$out | Set-Content F:\purgtest.txt

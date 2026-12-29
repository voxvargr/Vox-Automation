# Elevated Backblaze purge/restore for the Vox tray switch. Runs as SYSTEM via
# scheduled task "VoxGamingPurgeBackblaze". Mode comes from a file written by
# the tray app (scheduled tasks cannot take parameters on /run):
#   F:\VoxDesktopWatchdog\purge-mode.txt  ->  'stop' or 'start'
# GPL-3.0-or-later
$ErrorActionPreference = 'SilentlyContinue'
$log = 'F:\VoxDesktopWatchdog\tray-switch-log.txt'
$modeFile = 'F:\VoxDesktopWatchdog\purge-mode.txt'
$mode = 'stop'
if (Test-Path $modeFile) { $mode = (Get-Content $modeFile -Raw).Trim() }
if ($mode -ne 'start' -and $mode -ne 'stop') { $mode = 'stop' }
function Log($msg) {
    Add-Content -Path $log -Value ("{0}  {1}" -f (Get-Date).ToString('o'), $msg)
}
Log "bg purge task run, mode=$mode"

if ($mode -eq 'stop') {
    # Disable so nothing (boot, service monitor) respawns it while gaming.
    sc.exe config bzserv start= disabled | Out-Null
    Log ("bg service disable rc: " + $LASTEXITCODE)
    foreach ($svc in (Get-Service | Where-Object {
            $_.Name -like 'bz*' -or $_.DisplayName -like '*Backblaze*' })) {
        if ($svc.Status -ne 'Stopped') {
            try { Stop-Service -Name $svc.Name -Force -ErrorAction Stop
                  Log "bg service stop: $($svc.Name)" }
            catch { Log "bg service stop FAILED: $($svc.Name) :: $($_.Exception.Message)" }
        }
    }
    # Kill all remaining Backblaze processes (elevated: Path/everything works now)
    Get-CimInstance Win32_Process | Where-Object {
        $_.Name -like 'bz*' -or $_.ExecutablePath -like 'C:\Program Files\Backblaze\*'
    } | ForEach-Object {
        try { Stop-Process -Id $_.ProcessId -Force -ErrorAction Stop
              Log "bg kill: $($_.Name) ($($_.ProcessId))" }
        catch { Log "bg kill FAILED: $($_.Name) ($($_.ProcessId))" }
    }
    Start-Sleep -Seconds 3
    $left = @(Get-CimInstance Win32_Process | Where-Object {
        $_.Name -like 'bz*' -or $_.ExecutablePath -like 'C:\Program Files\Backblaze\*'
    })
    if ($left.Count -gt 0) {
        Log ("bg WARNING: {0} Backblaze processes survived: {1}" -f
             $left.Count, (($left | ForEach-Object { $_.Name }) -join ', '))
        $left | ForEach-Object { try { Stop-Process -Id $_.ProcessId -Force } catch {} }
    } else {
        Log "bg verified: no Backblaze processes remain"
    }
} else {
    # Restore: re-enable AUTO_START and start the service; workers respawn.
    sc.exe config bzserv start= auto | Out-Null
    Log ("bg service enable rc: " + $LASTEXITCODE)
    try { Start-Service -Name bzserv -ErrorAction Stop
          Log "bg service start: bzserv" }
    catch { Log "bg service start FAILED: :: $($_.Exception.Message)" }
}

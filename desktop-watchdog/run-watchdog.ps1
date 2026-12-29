# SPDX-License-Identifier: GPL-3.0-or-later
param(
    [Parameter(Mandatory=$true)][string]$ConfigPath,
    [Parameter(Mandatory=$true)][string]$PythonExe
)

$ErrorActionPreference = 'Stop'

function ConvertTo-VoxNativeArgument {
    param([string]$Value)
    if ($Value -match '[\x00-\x1f]') { throw 'Invalid native argument.' }
    # CommandLineToArgvW quoting; handles embedded quotes and trailing backslashes.
    return '"' + [regex]::Replace([regex]::Replace($Value, '(\\*)"', '$1$1\"'), '(\\+)$', '$1$1') + '"'
}

function Get-VoxWatchdogStatusPath {
    param([string]$Path)
    $status = Join-Path (Split-Path -Parent $Path) 'state\status.txt'
    try {
        $configFile = Get-Item -LiteralPath $Path
        if ($configFile.Length -le 65536) {
            $config = [System.IO.File]::ReadAllText($configFile.FullName) | ConvertFrom-Json
            if ([System.IO.Path]::IsPathRooted([string]$config.state_dir)) { $status = Join-Path $config.state_dir 'status.txt' }
        }
    } catch { }
    return $status
}

function Send-VoxWatchdogBootstrapNotice {
    param([string]$Status, [string]$Code)
    & (Join-Path $PSScriptRoot 'windows-host.ps1') -Operation Notify -StatusPath $Status `
        -Message ('The helper watchdog could not complete its check (' + $Code + ').') | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Desktop notice could not be displayed.' }
}

function Clear-VoxWatchdogBootstrapIncident {
    param([string]$Path)
    try {
        $marker = Join-Path (Split-Path -Parent (Get-VoxWatchdogStatusPath -Path $Path)) 'bootstrap-state.json'
        if (Test-Path -LiteralPath $marker -PathType Leaf) { Remove-Item -LiteralPath $marker -Force }
    } catch { }
}

function Write-VoxWatchdogBootstrapFailure {
    param([string]$Path, [string]$Code)
    $status = Get-VoxWatchdogStatusPath -Path $Path
    $folder = Split-Path -Parent $status
    try {
        if (Test-Path -LiteralPath $folder -PathType Container) {
            $content = "Vox Desktop Helper Watchdog`r`nChecked (UTC): " + [DateTime]::UtcNow.ToString('o') +
                "`r`nATTENTION: Watchdog could not complete: " + $Code + ".`r`nThe existing helper processes were not stopped.`r`n"
            [System.IO.File]::WriteAllText($status, $content, (New-Object System.Text.UTF8Encoding($false)))
        }
    } catch { }
    $marker = Join-Path $folder 'bootstrap-state.json'
    $now = [DateTimeOffset]::UtcNow
    try {
        if ((Get-Item -LiteralPath $marker -ErrorAction SilentlyContinue).Length -le 8192 -and (Test-Path -LiteralPath $marker)) {
            $previous = [System.IO.File]::ReadAllText($marker) | ConvertFrom-Json
            $lastNotice = [DateTimeOffset]::Parse([string]$previous.notified_at_utc)
            if ($previous.schema -eq 1 -and $previous.code -eq $Code -and $lastNotice -le $now `
                -and ($now - $lastNotice).TotalHours -lt 24) { return }
        }
    } catch { }
    try {
        Send-VoxWatchdogBootstrapNotice -Status $status -Code $Code
        $value = @{ schema = 1; code = $Code; notified_at_utc = $now.ToString('o') }
        [System.IO.File]::WriteAllText($marker, ($value | ConvertTo-Json -Compress), (New-Object System.Text.UTF8Encoding($false)))
    } catch { }
}

function New-VoxWatchdogProcess {
    param([System.Diagnostics.ProcessStartInfo]$StartInfo)
    $process = New-Object System.Diagnostics.Process
    $process.StartInfo = $StartInfo
    return $process
}

function Stop-VoxWatchdogProcess {
    param($Process)
    if (-not $Process.HasExited) {
        & (Join-Path $env:SystemRoot 'System32\taskkill.exe') /PID $Process.Id /T /F 2>$null | Out-Null
    }
}

function Start-VoxWatchdogCycle {
    param([string]$Path, [string]$PythonPath)
    $process = $null
    try {
        $config = (Get-Item -LiteralPath $Path).FullName
        $python = Get-Item -LiteralPath $PythonPath
        if ($python.PSIsContainer -or $python.Name -ne 'python.exe') { throw 'Use the selected python.exe.' }
        $scriptFile = (Get-Item -LiteralPath (Join-Path $PSScriptRoot 'watchdog.py')).FullName
        $info = New-Object System.Diagnostics.ProcessStartInfo
        $info.FileName = $python.FullName
        $info.Arguments = (ConvertTo-VoxNativeArgument $scriptFile) + ' --config ' + (ConvertTo-VoxNativeArgument $config)
        $info.WorkingDirectory = $PSScriptRoot
        $info.UseShellExecute = $false
        $info.CreateNoWindow = $true
        # No inherited console or buffered child output can block a scheduled launch.
        $info.RedirectStandardInput = $true
        $info.RedirectStandardOutput = $true
        $info.RedirectStandardError = $true
        $process = New-VoxWatchdogProcess -StartInfo $info
        if (-not $process.Start()) { throw 'Watchdog process did not start.' }
        $process.StandardInput.Close()
        $output = $process.StandardOutput.ReadToEndAsync()
        $errors = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit(600000)) {
            # The venv launcher may own a second Python process. End this watchdog's
            # process tree only; helpers start independently through Task Scheduler.
            Stop-VoxWatchdogProcess -Process $process
            Write-VoxWatchdogBootstrapFailure -Path $Path -Code 'check_timeout'
            return 2
        }
        $code = $process.ExitCode
        if ($code -notin @(0,1)) {
            Write-VoxWatchdogBootstrapFailure -Path $Path -Code 'check_failed'
            return 2
        }
        # Exit 1 means the core already recorded/notified a helper incident.
        Clear-VoxWatchdogBootstrapIncident -Path $Path
        return $code
    } catch {
        Write-VoxWatchdogBootstrapFailure -Path $Path -Code 'startup_failed'
        return 2
    } finally {
        if ($null -ne $process) { $process.Dispose() }
    }
}

if ($MyInvocation.InvocationName -ne '.') {
    exit (Start-VoxWatchdogCycle -Path $ConfigPath -PythonPath $PythonExe)
}

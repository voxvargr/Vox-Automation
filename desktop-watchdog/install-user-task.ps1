# SPDX-License-Identifier: GPL-3.0-or-later
param(
    [string]$RuntimeDirectory = 'F:\VoxDesktopWatchdog',
    [string]$PythonExe = (Join-Path $PSScriptRoot '..\desktop-chat\.venv\Scripts\python.exe'),
    [string]$ChatConfig = 'F:\VoxChatData\chat-config.json',
    [string]$WorkerConfig = 'F:\VoxCallData\production\worker-config.json',
    [string]$WorkerPython = 'F:\VoxCallData\python\Scripts\pythonw.exe',
    [switch]$ReplaceExisting
)

$ErrorActionPreference = 'Stop'
# Dot-sourced script parameters share this scope. Keep the selected interpreter
# instead of replacing the installer's own PythonExe parameter with a sentinel.
. (Join-Path $PSScriptRoot 'run-watchdog.ps1') -ConfigPath 'unused' -PythonExe $PythonExe

function Protect-VoxWatchdogPath {
    param([string]$Path)
    $identity = [System.Security.Principal.WindowsIdentity]::GetCurrent()
    $file = Get-Item -LiteralPath $Path
    $permission = '*' + $identity.User.Value + $(if ($file.PSIsContainer) { ':(OI)(CI)F' } else { ':F' })
    & (Join-Path $env:SystemRoot 'System32\icacls.exe') $file.FullName /inheritance:r /grant:r $permission 2>$null | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Watchdog private file permissions could not be applied.' }
}

function Set-VoxWatchdogStatusShortcut {
    param([string]$StatusPath, [switch]$CheckOnly)
    $desktop = [Environment]::GetFolderPath('DesktopDirectory')
    if ([string]::IsNullOrWhiteSpace($desktop)) { return }
    $shortcutPath = Join-Path $desktop 'Vox Helper Watchdog Status.lnk'
    $shell = New-Object -ComObject WScript.Shell
    $shortcut = $shell.CreateShortcut($shortcutPath)
    $expectedTarget = Join-Path $env:SystemRoot 'System32\notepad.exe'
    $expectedArguments = ConvertTo-VoxNativeArgument $StatusPath
    if ((Test-Path -LiteralPath $shortcutPath) -and ($shortcut.TargetPath -ne $expectedTarget -or $shortcut.Arguments -ne $expectedArguments)) {
        throw 'An unrelated shortcut already uses the watchdog status name.'
    }
    if (-not $CheckOnly) {
        $shortcut.TargetPath = $expectedTarget
        $shortcut.Arguments = $expectedArguments
        $shortcut.Description = 'Latest Vox desktop-helper watchdog status'
        $shortcut.Save()
    }
}

function Install-VoxWatchdogTask {
    param([string]$Directory, [string]$PythonPath, [string]$ChatPath, [string]$WorkerPath, [string]$WorkerPythonPath, [switch]$Replace)
    $taskName = 'Vox Desktop Helper Watchdog'
    $existing = Get-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue
    if ($null -ne $existing -and -not $Replace) { throw "Task '$taskName' already exists; inspect it or explicitly use -ReplaceExisting." }
    $python = (Get-Item -LiteralPath $PythonPath).FullName
    $workerPythonFile = (Get-Item -LiteralPath $WorkerPythonPath).FullName
    $chat = (Get-Item -LiteralPath $ChatPath).FullName
    $worker = (Get-Item -LiteralPath $WorkerPath).FullName
    if ([System.IO.Path]::GetFileName($python) -ne 'python.exe' `
        -or [System.IO.Path]::GetFileName($workerPythonFile) -notin @('python.exe','pythonw.exe')) {
        throw 'Choose the existing helper Python interpreters.'
    }
    foreach ($required in @('Vox AI Chat Helper','Vox Call Transcript Worker')) {
        Get-ScheduledTask -TaskName $required -ErrorAction Stop | Out-Null
    }
    $wrapper = (Get-Item -LiteralPath (Join-Path $PSScriptRoot 'run-watchdog.ps1')).FullName
    Get-Item -LiteralPath (Join-Path $PSScriptRoot 'watchdog.py') -ErrorAction Stop | Out-Null
    if (-not [System.IO.Path]::IsPathRooted($Directory)) { throw 'RuntimeDirectory must be absolute.' }
    $directoryPath = [System.IO.Path]::GetFullPath($Directory)
    if ($directoryPath.TrimEnd('\') -eq [System.IO.Path]::GetPathRoot($directoryPath).TrimEnd('\')) {
        throw 'RuntimeDirectory must be a dedicated watchdog folder, not a drive root.'
    }
    $configPath = Join-Path $directoryPath 'watchdog-config.json'
    if ((Test-Path -LiteralPath $directoryPath) -and -not (Test-Path -LiteralPath $configPath) `
        -and @(Get-ChildItem -LiteralPath $directoryPath -Force).Count -ne 0) {
        throw 'RuntimeDirectory must be empty or already owned by this watchdog.'
    }
    New-Item -ItemType Directory -Path $directoryPath -Force | Out-Null
    Protect-VoxWatchdogPath $directoryPath
    $statePath = Join-Path $directoryPath 'state'
    New-Item -ItemType Directory -Path $statePath -Force | Out-Null
    Protect-VoxWatchdogPath $statePath
    $value = [ordered]@{
        schema = 1; state_dir = $statePath
        startup_wait_seconds = 180; probe_timeout_seconds = 10; poll_seconds = 10; reminder_hours = 24
        helpers = [ordered]@{
            chat = [ordered]@{ task_name = 'Vox AI Chat Helper'; config_path = $chat; python_path = $python; module = 'vox_chat' }
            transcripts = [ordered]@{ task_name = 'Vox Call Transcript Worker'; config_path = $worker; python_path = $workerPythonFile; module = 'vox_call_worker' }
        }
    }
    $encoding = New-Object System.Text.UTF8Encoding($false)
    if (Test-Path -LiteralPath $configPath) {
        # Reinstalling a task preserves its separately maintained private configuration.
        $old = [System.IO.File]::ReadAllText($configPath) | ConvertFrom-Json
        if ($old.schema -ne 1 -or $old.state_dir -ne $statePath) { throw 'Existing watchdog configuration requires explicit recovery.' }
    } else {
        [System.IO.File]::WriteAllText($configPath, ($value | ConvertTo-Json -Depth 5), $encoding)
    }
    Protect-VoxWatchdogPath $configPath
    $statusPath = Join-Path $statePath 'status.txt'
    if (-not (Test-Path -LiteralPath $statusPath)) {
        [System.IO.File]::WriteAllText($statusPath, "Vox Desktop Helper Watchdog`r`nInstalled; awaiting its first check.`r`n", $encoding)
    }
    Protect-VoxWatchdogPath $statusPath
    $powershell = (Get-Item -LiteralPath (Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe')).FullName
    $arguments = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File ' +
        (ConvertTo-VoxNativeArgument $wrapper) + ' -ConfigPath ' + (ConvertTo-VoxNativeArgument $configPath) +
        ' -PythonExe ' + (ConvertTo-VoxNativeArgument $python)
    # A headless console host prevents Windows Terminal delegation at sign-in.
    $consoleHost = (Get-Item -LiteralPath (Join-Path $env:SystemRoot 'System32\conhost.exe')).FullName
    $arguments = '--headless ' + $powershell + ' ' + $arguments
    $action = New-ScheduledTaskAction -Execute $consoleHost -Argument $arguments -WorkingDirectory $PSScriptRoot
    $identity = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
    $logon = New-ScheduledTaskTrigger -AtLogOn -User $identity
    $logon.Delay = 'PT30S'
    $hourly = New-ScheduledTaskTrigger -Once -At ((Get-Date).AddMinutes(1)) -RepetitionInterval ([TimeSpan]::FromHours(1))
    $settings = New-ScheduledTaskSettingsSet -Hidden -MultipleInstances IgnoreNew -StartWhenAvailable `
        -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit ([TimeSpan]::FromMinutes(12))
    $settings.Priority = 4
    $principal = New-ScheduledTaskPrincipal -UserId $identity -LogonType Interactive -RunLevel Limited
    Set-VoxWatchdogStatusShortcut -StatusPath $statusPath -CheckOnly
    $registration = @{ TaskName=$taskName; Action=$action; Trigger=@($logon,$hourly); Settings=$settings; Principal=$principal }
    if ($Replace) { $registration['Force'] = $true }
    Register-ScheduledTask @registration | Out-Null
    Set-VoxWatchdogStatusShortcut -StatusPath $statusPath
    Write-Output "Installed hidden hourly and sign-in task: $taskName"
    Write-Output "Status: $statusPath"
}

if ($MyInvocation.InvocationName -ne '.') {
    Install-VoxWatchdogTask -Directory $RuntimeDirectory -PythonPath $PythonExe -ChatPath $ChatConfig `
        -WorkerPath $WorkerConfig -WorkerPythonPath $WorkerPython -Replace:$ReplaceExisting
}

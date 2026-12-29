# SPDX-License-Identifier: GPL-3.0-or-later
param(
    [Parameter(Mandatory=$true)][ValidateSet('Snapshot','Start','Notify')][string]$Operation,
    [string]$ConfigPath,
    [ValidateSet('chat','transcripts')][string]$Helper,
    [string]$StatusPath,
    [string]$Message,
    [string]$NoticeTitle = 'Vox desktop helpers need attention'
)

$ErrorActionPreference = 'Stop'

function Read-VoxWatchdogConfig {
    param([string]$Path)
    $file = Get-Item -LiteralPath $Path
    if ($file.PSIsContainer -or $file.Length -gt 65536) { throw 'Invalid watchdog configuration.' }
    $value = [System.IO.File]::ReadAllText($file.FullName) | ConvertFrom-Json
    if ($value.schema -ne 1 -or $null -eq $value.helpers) { throw 'Invalid watchdog configuration.' }
    $helperKeys = @($value.helpers.PSObject.Properties.Name)
    if ('chat' -cnotin $helperKeys -or @($helperKeys | Where-Object {$_ -cnotin @('chat','transcripts')}).Count -ne 0) {
        throw 'Invalid watchdog helper selection.'
    }
    foreach ($key in $helperKeys) {
        $entry = $value.helpers.$key
        $expectedTask = if ($key -eq 'chat') { 'Vox AI Chat Helper' } else { 'Vox Call Transcript Worker' }
        $expectedModule = if ($key -eq 'chat') { 'vox_chat' } else { 'vox_call_worker' }
        if ($null -eq $entry -or $entry.task_name -ne $expectedTask -or $entry.module -ne $expectedModule `
            -or -not [System.IO.Path]::IsPathRooted([string]$entry.config_path)) {
            throw 'Invalid watchdog helper binding.'
        }
    }
    return $value
}

function Show-VoxWatchdogNotice {
    param([string]$Text, [string]$Report, [string]$Title = 'Vox desktop helpers need attention')
    if ([string]::IsNullOrWhiteSpace($Text) -or $Text.Length -gt 400 -or $Text -match '[\x00-\x1f]') {
        throw 'Invalid desktop notice.'
    }
    if (-not [System.IO.Path]::IsPathRooted($Report)) { throw 'Invalid status path.' }
    if ([string]::IsNullOrWhiteSpace($Title) -or $Title.Length -gt 80 -or $Title -match '[\x00-\x1f]') { throw 'Invalid notice title.' }
    Add-Type -AssemblyName System.Windows.Forms
    Add-Type -AssemblyName System.Drawing
    $icon = New-Object System.Windows.Forms.NotifyIcon
    try {
        $icon.Icon = [System.Drawing.SystemIcons]::Warning
        $icon.Text = 'Vox Desktop Helper Watchdog'
        $icon.Visible = $true
        $icon.BalloonTipTitle = $Title
        $icon.BalloonTipText = $Text + ' Open the Vox Helper Watchdog Status desktop shortcut for details.'
        $icon.BalloonTipIcon = [System.Windows.Forms.ToolTipIcon]::Warning
        $icon.ShowBalloonTip(12000)
        # A live tray icon is required while Windows displays its notification.
        $until = [DateTime]::UtcNow.AddSeconds(13)
        while ([DateTime]::UtcNow -lt $until) {
            [System.Windows.Forms.Application]::DoEvents()
            Start-Sleep -Milliseconds 100
        }
    } finally {
        $icon.Visible = $false
        $icon.Dispose()
    }
}

function Invoke-VoxWatchdogWindows {
    param([string]$Action, [string]$Path, [string]$SelectedHelper, [string]$Text, [string]$Report, [string]$Title = 'Vox desktop helpers need attention')
    if ($Action -eq 'Notify') {
        Show-VoxWatchdogNotice -Text $Text -Report $Report -Title $Title
        return
    }
    $config = Read-VoxWatchdogConfig -Path $Path
    if ($Action -eq 'Start') {
        if ($SelectedHelper -notin @('chat','transcripts')) { throw 'Choose a known helper.' }
        if ($null -eq $config.helpers.$SelectedHelper) { throw 'Helper monitoring is retired or not configured.' }
        $taskName = $config.helpers.$SelectedHelper.task_name
        $task = Get-ScheduledTask -TaskName $taskName -ErrorAction Stop
        if ($task.State.ToString() -notin @('Running','Queued')) {
            Start-ScheduledTask -TaskName $taskName -ErrorAction Stop
        }
        [pscustomobject]@{ requested = $true } | ConvertTo-Json -Compress
        return
    }
    $tasks = @{}
    $bindings = @()
    foreach ($key in $config.helpers.PSObject.Properties.Name) {
        $entry = $config.helpers.$key
        $task = Get-ScheduledTask -TaskName $entry.task_name -ErrorAction SilentlyContinue
        $tasks[$key] = @{ exists = ($null -ne $task); state = $(if ($null -eq $task) { 'Missing' } else { $task.State.ToString() }) }
        $helperFile = Get-Item -LiteralPath $entry.config_path
        if ($helperFile.PSIsContainer -or $helperFile.Length -gt 65536) { throw 'Invalid helper configuration.' }
        $helperConfig = [System.IO.File]::ReadAllText($helperFile.FullName) | ConvertFrom-Json
        $ip = $null
        $port = if ($key -eq 'chat') { 8767 } else { 8766 }
        if (-not [System.Net.IPAddress]::TryParse([string]$helperConfig.listen, [ref]$ip) `
            -or $ip.AddressFamily -ne [System.Net.Sockets.AddressFamily]::InterNetwork `
            -or $ip.GetAddressBytes()[0] -ne 100 -or $ip.GetAddressBytes()[1] -lt 64 `
            -or $ip.GetAddressBytes()[1] -gt 127 -or $helperConfig.port -ne $port) {
            throw 'Invalid private helper listener.'
        }
        $bindings += @{ address = $ip.ToString(); port = $port }
    }
    $listeners = @()
    foreach ($connection in @(Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue)) {
        $matches = @($bindings | Where-Object { $_.address -eq $connection.LocalAddress -and $_.port -eq $connection.LocalPort })
        if ($matches.Count -eq 0) { continue }
        $process = Get-CimInstance Win32_Process -Filter ('ProcessId=' + [int]$connection.OwningProcess) -ErrorAction SilentlyContinue
        $commandLine = ''
        # Do not return arbitrary unrelated process arguments, which may contain secrets.
        if ($null -ne $process -and $process.CommandLine -match '(?i)(?:^|\s)-m\s+vox_(?:chat|call_worker)(?:\s|$)') {
            $commandLine = [string]$process.CommandLine
        }
        $listeners += @{
            address = [string]$connection.LocalAddress; port = [int]$connection.LocalPort
            pid = [int]$connection.OwningProcess; executable = [string]$process.ExecutablePath
            command_line = $commandLine
        }
    }
    [pscustomobject]@{ tasks = $tasks; listeners = @($listeners) } | ConvertTo-Json -Depth 5 -Compress
}

if ($MyInvocation.InvocationName -ne '.') {
    try {
        Invoke-VoxWatchdogWindows -Action $Operation -Path $ConfigPath -SelectedHelper $Helper -Text $Message -Report $StatusPath -Title $NoticeTitle
        exit 0
    } catch {
        # Never emit private config contents, raw subprocess arguments or exception text.
        Write-Output 'watchdog_windows_operation_failed'
        exit 1
    }
}

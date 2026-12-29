# SPDX-License-Identifier: GPL-3.0-or-later
# Run with Windows PowerShell 5.1. No real task registration, helper start/stop,
# desktop notice, model call or private helper configuration is used.
$ErrorActionPreference = 'Stop'
$watchdogRoot = Split-Path -Parent $PSScriptRoot

function Assert-VoxWatchdog {
    param([bool]$Condition, [string]$Description)
    if (-not $Condition) { throw $Description }
}

foreach ($name in @('windows-host.ps1','run-watchdog.ps1','install-user-task.ps1')) {
    $tokens = $null; $parseErrors = $null
    [System.Management.Automation.Language.Parser]::ParseFile((Join-Path $watchdogRoot $name), [ref]$tokens, [ref]$parseErrors) | Out-Null
    Assert-VoxWatchdog ($parseErrors.Count -eq 0) ('Parse error in ' + $name)
}

$testParent = [System.IO.Path]::GetFullPath((Join-Path $watchdogRoot '..\build\watchdog-script-tests'))
$fixture = Join-Path $testParent ([Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $fixture -Force | Out-Null
$encoding = New-Object System.Text.UTF8Encoding($false)
$chatPath = Join-Path $fixture 'chat config.json'
$callPath = Join-Path $fixture 'call config.json'
$fixtureConfig = Join-Path $fixture 'watchdog config.json'
$state = Join-Path $fixture 'state'
New-Item -ItemType Directory -Path $state | Out-Null
[System.IO.File]::WriteAllText($chatPath, '{"listen":"100.64.1.2","port":8767}', $encoding)
[System.IO.File]::WriteAllText($callPath, '{"listen":"100.64.1.2","port":8766}', $encoding)
$value = @{
    schema = 1; state_dir = $state
    helpers = @{
        chat = @{ task_name='Vox AI Chat Helper'; module='vox_chat'; config_path=$chatPath; python_path='C:\fixture\python.exe' }
        transcripts = @{ task_name='Vox Call Transcript Worker'; module='vox_call_worker'; config_path=$callPath; python_path='C:\fixture\pythonw.exe' }
    }
}
[System.IO.File]::WriteAllText($fixtureConfig, ($value | ConvertTo-Json -Depth 5), $encoding)

try {
    & {
        . (Join-Path $watchdogRoot 'windows-host.ps1') -Operation Snapshot
        $script:starts = 0
        $script:taskState = 'Running'
        function Get-ScheduledTask { param($TaskName,$ErrorAction); return [pscustomobject]@{State=$script:taskState} }
        function Start-ScheduledTask { param($TaskName,$ErrorAction); $script:starts++ }
        function Get-NetTCPConnection {
            param($State,$ErrorAction)
            [pscustomobject]@{LocalAddress='100.64.1.2';LocalPort=8767;OwningProcess=101}
            [pscustomobject]@{LocalAddress='100.64.1.2';LocalPort=8766;OwningProcess=102}
            [pscustomobject]@{LocalAddress='172.29.1.1';LocalPort=8766;OwningProcess=103}
        }
        function Get-CimInstance {
            param($ClassName,$Filter,$ErrorAction)
            if ($Filter -eq 'ProcessId=101') {
                return [pscustomobject]@{ExecutablePath='C:\python.exe';CommandLine='python.exe -m vox_chat --config fixture serve'}
            }
            return [pscustomobject]@{ExecutablePath='C:\unrelated.exe';CommandLine='unrelated.exe --secret PRIVATE_FIXTURE'}
        }
        $raw = Invoke-VoxWatchdogWindows -Action Snapshot -Path $fixtureConfig
        $snapshot = $raw | ConvertFrom-Json
        Assert-VoxWatchdog ($snapshot.tasks.chat.exists -and $snapshot.tasks.chat.state -eq 'Running') 'Task state missing from snapshot'
        Assert-VoxWatchdog ($snapshot.listeners.Count -eq 2) 'Unrelated interface was included'
        $foreign = @($snapshot.listeners | Where-Object {$_.pid -eq 102})
        Assert-VoxWatchdog ($foreign[0].command_line -eq '' -and -not $raw.Contains('PRIVATE_FIXTURE')) 'Unrelated arguments leaked'
        Invoke-VoxWatchdogWindows -Action Start -Path $fixtureConfig -SelectedHelper chat | Out-Null
        Assert-VoxWatchdog ($script:starts -eq 0) 'Running helper was started again'
        $script:taskState = 'Queued'
        Invoke-VoxWatchdogWindows -Action Start -Path $fixtureConfig -SelectedHelper chat | Out-Null
        Assert-VoxWatchdog ($script:starts -eq 0) 'Queued helper was started again'
        $script:taskState = 'Ready'
        Invoke-VoxWatchdogWindows -Action Start -Path $fixtureConfig -SelectedHelper transcripts | Out-Null
        Assert-VoxWatchdog ($script:starts -eq 1) 'Stopped helper was not started exactly once'
        $invalid = $value | ConvertTo-Json -Depth 5 | ConvertFrom-Json
        $invalid.helpers.chat.task_name = 'Unrelated Task'
        $invalidPath = Join-Path $fixture 'invalid.json'
        [System.IO.File]::WriteAllText($invalidPath, ($invalid | ConvertTo-Json -Depth 5), $encoding)
        $refused = $false
        try { Invoke-VoxWatchdogWindows -Action Start -Path $invalidPath -SelectedHelper chat | Out-Null } catch { $refused = $true }
        Assert-VoxWatchdog ($refused -and $script:starts -eq 1) 'Arbitrary task name was allowed'

        $chatOnly = $value | ConvertTo-Json -Depth 5 | ConvertFrom-Json
        $chatOnly.helpers.PSObject.Properties.Remove('transcripts')
        $chatOnlyPath = Join-Path $fixture 'chat-only.json'
        [System.IO.File]::WriteAllText($chatOnlyPath, ($chatOnly | ConvertTo-Json -Depth 5), $encoding)
        $script:queriedTasks = @()
        function Get-ScheduledTask {
            param($TaskName,$ErrorAction)
            $script:queriedTasks += $TaskName
            if ($TaskName -ne 'Vox AI Chat Helper') { throw 'Retired worker was queried' }
            return [pscustomobject]@{State='Running'}
        }
        $chatSnapshot = Invoke-VoxWatchdogWindows -Action Snapshot -Path $chatOnlyPath | ConvertFrom-Json
        Assert-VoxWatchdog ($chatSnapshot.tasks.PSObject.Properties.Name.Count -eq 1) 'Retired task leaked into snapshot'
        Assert-VoxWatchdog ($chatSnapshot.listeners.Count -eq 1 -and $chatSnapshot.listeners[0].port -eq 8767) 'Retired port was monitored'
        $refused = $false
        try { Invoke-VoxWatchdogWindows -Action Start -Path $chatOnlyPath -SelectedHelper transcripts | Out-Null } catch { $refused = $true }
        Assert-VoxWatchdog ($refused -and $script:starts -eq 1) 'Retired worker was allowed to restart'
        Assert-VoxWatchdog (@($script:queriedTasks | Where-Object {$_ -ne 'Vox AI Chat Helper'}).Count -eq 0) 'Retired task was accessed'
    }
    Write-Output 'PASS: backend ownership, exact task start, duplicate suppression and binding validation'

    & {
        . (Join-Path $watchdogRoot 'run-watchdog.ps1') -ConfigPath unused -PythonExe unused
        $python = (Get-Item -LiteralPath (Join-Path $watchdogRoot '..\desktop-chat\.venv\Scripts\python.exe')).FullName
        $samples = @('simple','F:\Path with space\config.json','F:\quoted"file\','C:\trailing\','snow 雪')
        $info = New-Object System.Diagnostics.ProcessStartInfo
        $info.FileName = $python
        $info.Arguments = (ConvertTo-VoxNativeArgument '-c') + ' ' +
            (ConvertTo-VoxNativeArgument 'import json,sys;print(json.dumps(sys.argv[1:]))') + ' ' +
            (($samples | ForEach-Object { ConvertTo-VoxNativeArgument $_ }) -join ' ')
        $info.UseShellExecute=$false; $info.CreateNoWindow=$true
        $info.RedirectStandardOutput=$true; $info.RedirectStandardError=$true
        $process = New-VoxWatchdogProcess -StartInfo $info
        try {
            Assert-VoxWatchdog $process.Start() 'Native quote fixture did not start'
            $stdout = $process.StandardOutput.ReadToEndAsync()
            $stderr = $process.StandardError.ReadToEndAsync()
            if (-not $process.WaitForExit(30000)) {
                Stop-VoxWatchdogProcess -Process $process
                throw 'Native quote fixture timed out'
            }
            Assert-VoxWatchdog ($process.ExitCode -eq 0) 'Native quote fixture failed'
            $actual = $stdout.Result | ConvertFrom-Json
            Assert-VoxWatchdog ($actual.Count -eq $samples.Count) 'Native argument count changed'
            for ($i=0; $i -lt $samples.Count; $i++) {
                Assert-VoxWatchdog ($actual[$i] -ceq $samples[$i]) 'Native argument text changed'
            }
        } finally { $process.Dispose() }
    }
    Write-Output 'PASS: real Windows PowerShell 5.1/.NET/Python argument round trip'

    & {
        . (Join-Path $watchdogRoot 'run-watchdog.ps1') -ConfigPath unused -PythonExe unused
        $script:notices = @()
        function Send-VoxWatchdogBootstrapNotice { param($Status,$Code); $script:notices += $Code }
        Write-VoxWatchdogBootstrapFailure -Path $fixtureConfig -Code startup_failed
        Write-VoxWatchdogBootstrapFailure -Path $fixtureConfig -Code startup_failed
        Assert-VoxWatchdog ($script:notices.Count -eq 1) 'Duplicate bootstrap incident was not suppressed'
        Write-VoxWatchdogBootstrapFailure -Path $fixtureConfig -Code check_timeout
        Assert-VoxWatchdog ($script:notices.Count -eq 2) 'Changed bootstrap incident was suppressed'
        $marker = Join-Path $state 'bootstrap-state.json'
        $old = @{schema=1;code='check_timeout';notified_at_utc=[DateTimeOffset]::UtcNow.AddHours(-25).ToString('o')}
        [System.IO.File]::WriteAllText($marker, ($old | ConvertTo-Json -Compress), $encoding)
        Write-VoxWatchdogBootstrapFailure -Path $fixtureConfig -Code check_timeout
        Assert-VoxWatchdog ($script:notices.Count -eq 3) 'Daily bootstrap reminder was not sent'
        Clear-VoxWatchdogBootstrapIncident -Path $fixtureConfig
        Assert-VoxWatchdog (-not (Test-Path -LiteralPath $marker)) 'Recovery did not clear bootstrap suppression'
        Write-VoxWatchdogBootstrapFailure -Path $fixtureConfig -Code check_timeout
        Assert-VoxWatchdog ($script:notices.Count -eq 4) 'A new incident after recovery was suppressed'

        $fakePython = Join-Path $fixture 'python.exe'
        [System.IO.File]::WriteAllText($fakePython, '', $encoding)
        $script:fakeExit = 0; $script:fakeWait = $true; $script:killed = 0; $script:waitLimit = 0
        function New-VoxWatchdogProcess {
            param($StartInfo)
            Assert-VoxWatchdog (-not $StartInfo.UseShellExecute -and $StartInfo.CreateNoWindow) 'Runner could expose a console'
            $fake = [pscustomobject]@{ExitCode=$script:fakeExit;HasExited=$false;Id=12345}
            $input = New-Object PSObject
            $input | Add-Member ScriptMethod Close { }
            $output = New-Object PSObject
            $output | Add-Member ScriptMethod ReadToEndAsync { return '' }
            $fake | Add-Member NoteProperty StandardInput $input
            $fake | Add-Member NoteProperty StandardOutput $output
            $fake | Add-Member NoteProperty StandardError $output
            $fake | Add-Member ScriptMethod Start { return $true }
            $fake | Add-Member ScriptMethod WaitForExit { param($Milliseconds); $script:waitLimit=$Milliseconds; return $script:fakeWait }
            $fake | Add-Member ScriptMethod Dispose { }
            return $fake
        }
        function Stop-VoxWatchdogProcess { param($Process); Assert-VoxWatchdog ($Process.Id -eq 12345) 'Wrong process selected for timeout'; $script:killed++ }
        foreach ($exit in @(0,1)) {
            $script:fakeExit = $exit
            $before = $script:notices.Count
            $actual = Start-VoxWatchdogCycle -Path $fixtureConfig -PythonPath $fakePython
            Assert-VoxWatchdog ($actual -eq $exit -and $script:notices.Count -eq $before) 'Core-handled exit caused a duplicate notice'
            Assert-VoxWatchdog (-not (Test-Path -LiteralPath $marker)) 'Core recovery did not clear bootstrap state'
        }
        $script:fakeExit=2
        Assert-VoxWatchdog ((Start-VoxWatchdogCycle -Path $fixtureConfig -PythonPath $fakePython) -eq 2) 'Bootstrap exit did not fail'
        Assert-VoxWatchdog ($script:notices[-1] -eq 'check_failed') 'Bootstrap exit did not notify'
        $script:fakeWait=$false
        Assert-VoxWatchdog ((Start-VoxWatchdogCycle -Path $fixtureConfig -PythonPath $fakePython) -eq 2) 'Timeout did not fail'
        Assert-VoxWatchdog ($script:killed -eq 1 -and $script:waitLimit -eq 600000) 'Timeout did not bound and stop its own child'
        Assert-VoxWatchdog ($script:notices[-1] -eq 'check_timeout') 'Timeout did not notify'
    }
    Write-Output 'PASS: bootstrap incident suppression, reminder, recovery and bounded hidden process outcomes'

    & {
        . (Join-Path $watchdogRoot 'install-user-task.ps1')
        $script:registration = $null
        $script:existing = $false
        $script:action = $null
        $script:settings = $null
        $script:principal = $null
        function Protect-VoxWatchdogPath { param($Path) }
        function Set-VoxWatchdogStatusShortcut { param($StatusPath,[switch]$CheckOnly) }
        function Get-ScheduledTask {
            param($TaskName,$ErrorAction)
            if ($TaskName -ne 'Vox Desktop Helper Watchdog' -or $script:existing) { return [pscustomobject]@{TaskName=$TaskName} }
        }
        function New-ScheduledTaskAction { param($Execute,$Argument,$WorkingDirectory); $script:action=$PSBoundParameters; return [pscustomobject]@{} }
        function New-ScheduledTaskTrigger {
            param([switch]$AtLogOn,$User,[switch]$Once,$At,$RepetitionInterval)
            if ($AtLogOn) { return [pscustomobject]@{Kind='logon';Delay='';User=$User} }
            return [pscustomobject]@{Kind='hourly';Interval=$RepetitionInterval}
        }
        function New-ScheduledTaskSettingsSet {
            param([switch]$Hidden,$MultipleInstances,[switch]$StartWhenAvailable,[switch]$AllowStartIfOnBatteries,[switch]$DontStopIfGoingOnBatteries,$ExecutionTimeLimit)
            $script:settings=$PSBoundParameters
            return [pscustomobject]@{Priority=7}
        }
        function New-ScheduledTaskPrincipal { param($UserId,$LogonType,$RunLevel);$script:principal=$PSBoundParameters;return [pscustomobject]@{} }
        function Register-ScheduledTask { param($TaskName,$Action,$Trigger,$Settings,$Principal,[switch]$Force);$script:registration=$PSBoundParameters }
        $runtime = Join-Path $fixture 'runtime'
        $workerPython = Join-Path $fixture 'pythonw.exe'
        [System.IO.File]::WriteAllText($workerPython, '', $encoding)
        Install-VoxWatchdogTask -Directory $runtime -PythonPath (Join-Path $fixture 'python.exe') -ChatPath $chatPath -WorkerPath $callPath -WorkerPythonPath $workerPython | Out-Null
        Assert-VoxWatchdog ($script:registration.TaskName -eq 'Vox Desktop Helper Watchdog') 'Wrong task was registered'
        Assert-VoxWatchdog ($script:registration.Trigger.Count -eq 2) 'Hourly and logon triggers are required'
        Assert-VoxWatchdog ($script:registration.Trigger[0].Delay -eq 'PT30S' -and $script:registration.Trigger[1].Interval -eq [TimeSpan]::FromHours(1)) 'Schedule interval/delay mismatch'
        Assert-VoxWatchdog ($script:registration.Settings.Priority -eq 4) 'Watchdog priority mismatch'
        Assert-VoxWatchdog ($script:principal.LogonType -eq 'Interactive' -and $script:principal.RunLevel -eq 'Limited') 'Wrong privilege or logon type'
        foreach ($flag in @('Hidden','StartWhenAvailable','AllowStartIfOnBatteries','DontStopIfGoingOnBatteries')) {
            Assert-VoxWatchdog ([bool]$script:settings[$flag]) ('Missing task flag ' + $flag)
        }
        Assert-VoxWatchdog ($script:settings.MultipleInstances -eq 'IgnoreNew' -and $script:settings.ExecutionTimeLimit -eq [TimeSpan]::FromMinutes(12)) 'Task instance/runtime limits mismatch'
        Assert-VoxWatchdog ($script:action.Argument.Contains('-WindowStyle Hidden') -and $script:action.Argument.Contains('-ConfigPath "')) 'Task action visibility/quoting mismatch'
        $script:existing=$true
        $refused=$false
        try { Install-VoxWatchdogTask -Directory $runtime -PythonPath (Join-Path $fixture 'python.exe') -ChatPath $chatPath -WorkerPath $callPath -WorkerPythonPath $workerPython | Out-Null } catch {$refused=$true}
        Assert-VoxWatchdog $refused 'Existing task was silently replaced'
        $before = [System.IO.File]::ReadAllText((Join-Path $runtime 'watchdog-config.json'))
        Install-VoxWatchdogTask -Directory $runtime -PythonPath (Join-Path $fixture 'python.exe') -ChatPath $chatPath -WorkerPath $callPath -WorkerPythonPath $workerPython -Replace | Out-Null
        Assert-VoxWatchdog $script:registration.Force 'Explicit replacement was not forwarded'
        Assert-VoxWatchdog ($before -eq [System.IO.File]::ReadAllText((Join-Path $runtime 'watchdog-config.json'))) 'Replacement rewrote private configuration'
    }
    Write-Output 'PASS: mocked installation schedule, privilege, quoting, duplicate protection and config preservation'

    & {
        # Exercise the script entry point itself, rather than its function alone.
        # Dot-sourced parameter declarations can overwrite caller-scope parameters.
        $entryCapture = [pscustomobject]@{Python=$null}
        $expectedPython = 'C:\fixture\explicit-watchdog\python.exe'
        $entryRuntime = Join-Path $fixture 'entry-point-must-not-be-created'
        function Get-ScheduledTask { param($TaskName,$ErrorAction); return $null }
        function Get-Item {
            param($LiteralPath,$ErrorAction)
            $entryCapture.Python = [string]$LiteralPath
            throw 'watchdog_entry_point_read_only_stop'
        }
        $stopped = $false
        try {
            & (Join-Path $watchdogRoot 'install-user-task.ps1') -RuntimeDirectory $entryRuntime `
                -PythonExe $expectedPython -ChatConfig 'C:\fixture\chat.json' `
                -WorkerConfig 'C:\fixture\worker.json' -WorkerPython 'C:\fixture\worker\pythonw.exe'
        } catch {
            if ($_.Exception.Message -ne 'watchdog_entry_point_read_only_stop') { throw }
            $stopped = $true
        }
        Assert-VoxWatchdog ($stopped -and $entryCapture.Python -ceq $expectedPython) 'Installer entry-point PythonExe was clobbered while loading its runner'
        Assert-VoxWatchdog (-not (Test-Path -LiteralPath $entryRuntime)) 'Read-only entry-point fixture mutated runtime storage'
    }
    Write-Output 'PASS: actual installer entry-point PythonExe survives dot-sourced runner parameters'
} finally {
    $resolved = [System.IO.Path]::GetFullPath($fixture)
    if (-not $resolved.StartsWith($testParent + [System.IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Unsafe test cleanup path.'
    }
    Remove-Item -LiteralPath $resolved -Recurse -Force
}

Write-Output 'All watchdog Windows script checks passed.'

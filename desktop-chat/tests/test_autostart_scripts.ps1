# No scheduled task, serve process, LM Studio call or private configuration is used.
$ErrorActionPreference = 'Stop'
$chatRoot = Split-Path -Parent $PSScriptRoot
foreach ($name in @('start-helper.ps1','install-user-task.ps1')) {
    $tokens = $null; $parseErrors = $null
    [System.Management.Automation.Language.Parser]::ParseFile((Join-Path $chatRoot $name), [ref]$tokens, [ref]$parseErrors) | Out-Null
    if ($parseErrors.Count -ne 0) { throw "Parse errors in $name" }
}

& {
    . (Join-Path $chatRoot 'install-user-task.ps1') -Config 'fixture-config.json'
    $script:captured = @{}
    $script:existing = $false
    function Get-VoxChatRuntime { return [pscustomobject]@{ Config = 'C:\Private Test\chat-config.json'; Python = 'F:\Fake Helper\.venv\Scripts\python.exe' } }
    function Get-ScheduledTask { param($TaskName,$ErrorAction); if ($script:existing) { return [pscustomobject]@{ TaskName = $TaskName } } }
    function New-ScheduledTaskAction { param($Execute,$Argument,$WorkingDirectory); $script:captured.Action = @{} + $PSBoundParameters; return [pscustomobject]@{ Type = 'action' } }
    function New-ScheduledTaskTrigger { param([switch]$AtLogOn,$User); $script:captured.TriggerUser = $User; return [pscustomobject]@{ Delay = '' } }
    function New-ScheduledTaskSettingsSet {
        param([switch]$Hidden,$MultipleInstances,[switch]$StartWhenAvailable,[switch]$AllowStartIfOnBatteries,[switch]$DontStopIfGoingOnBatteries,$RestartCount,$RestartInterval,$ExecutionTimeLimit)
        $script:captured.Settings = @{} + $PSBoundParameters
        return [pscustomobject]@{ Type = 'settings' }
    }
    function New-ScheduledTaskPrincipal { param($UserId,$LogonType,$RunLevel); $script:captured.Principal = @{} + $PSBoundParameters; return [pscustomobject]@{ Type = 'principal' } }
    function Register-ScheduledTask { param($TaskName,$Action,$Trigger,$Settings,$Principal,[switch]$Force); $script:captured.Registration = @{} + $PSBoundParameters }
    Install-VoxChatUserTask -ConfigPath 'fixture-config.json' | Out-Null
    if ($script:captured.Registration.TaskName -ne 'Vox AI Chat Helper' -or $script:captured.Registration.Trigger.Delay -ne 'PT30S') { throw 'Task identity/delay mismatch' }
    if ($script:captured.Principal.LogonType -ne 'Interactive' -or $script:captured.Principal.RunLevel -ne 'Limited') { throw 'Task privilege mismatch' }
    $settings = $script:captured.Settings
    foreach ($flag in @('Hidden','StartWhenAvailable','AllowStartIfOnBatteries','DontStopIfGoingOnBatteries')) {
        if (-not $settings[$flag]) { throw "Missing task setting $flag" }
    }
    if ($settings.MultipleInstances -ne 'IgnoreNew' -or $settings.ExecutionTimeLimit -ne [TimeSpan]::Zero -or $settings.RestartCount -ne 3 -or $settings.RestartInterval -ne [TimeSpan]::FromMinutes(1)) { throw 'Restart/instance/runtime mismatch' }
    $arguments = $script:captured.Action.Argument
    if ($arguments -notmatch '-WindowStyle Hidden' -or -not $arguments.Contains('-Config "C:\Private Test\chat-config.json"') -or -not $arguments.Contains('-PythonExe "F:\Fake Helper\.venv\Scripts\python.exe"')) { throw 'Action argument quoting mismatch' }
    $script:existing = $true; $refused = $false
    try { Install-VoxChatUserTask -ConfigPath 'fixture-config.json' | Out-Null } catch { $refused = $true }
    if (-not $refused) { throw 'Existing task was silently replaced' }
    Install-VoxChatUserTask -ConfigPath 'fixture-config.json' -Replace | Out-Null
    if (-not $script:captured.Registration.Force) { throw 'Explicit replacement was not forwarded' }
}

& {
    . (Join-Path $chatRoot 'start-helper.ps1') -Config 'fixture-config.json'
    function Get-VoxChatRuntime { return [pscustomobject]@{ Config = 'fixture-config.json'; Python = 'fixture-python.exe' } }
    $script:phases = @(); $script:attempt = 0
    function Write-VoxChatStartupStatus { param($ConfigPath,$Status,$Code,$Visible); $script:phases += $Status }
    function Start-Sleep { param($Seconds) }
    function Invoke-VoxChatProcess {
        $script:attempt++
        if ($script:attempt -eq 1) { return [pscustomobject]@{ ExitCode = 1; Reason = 'tailnet_binding_unverified' } }
        return [pscustomobject]@{ ExitCode = 1; Reason = 'helper_already_running' }
    }
    if ((Start-VoxChatHelper -ConfigPath 'fixture-config.json') -ne 0 -or $script:attempt -ne 2 -or 'waiting_for_tailscale' -notin $script:phases -or 'already_running' -notin $script:phases) { throw 'Readiness retry/already-running behavior failed' }
    function Invoke-VoxChatProcess { return [pscustomobject]@{ ExitCode = 1; Reason = 'tailnet_binding_unverified' } }
    if ((Start-VoxChatHelper -ConfigPath 'fixture-config.json' -WaitSeconds 0) -ne 1 -or $script:phases[-1] -ne 'startup_timeout') { throw 'Readiness timeout did not fail visibly' }
    function Invoke-VoxChatProcess { return [pscustomobject]@{ ExitCode = 2; Reason = 'invalid_config' } }
    if ((Start-VoxChatHelper -ConfigPath 'fixture-config.json') -ne 2 -or $script:phases[-1] -ne 'helper_failed') { throw 'Permanent failure was retried or hidden' }
}

# Exercise actual native argument binding under Windows PowerShell 5.1. Mocking
# Get-VoxChatRuntime alone misses its legacy handling of quotes in Python -c.
$fixtureRoot = Join-Path ([System.IO.Path]::GetTempPath()) ('Vox Chat Startup Fixture ' + [Guid]::NewGuid().ToString('N'))
$fixtureConfig = Join-Path $fixtureRoot 'fixture config.json'
$fixtureDriver = Join-Path $fixtureRoot 'preflight.ps1'
$utf8 = New-Object System.Text.UTF8Encoding($false)
New-Item -ItemType Directory -Path $fixtureRoot | Out-Null
try {
    $fixture = @{
        schema = 1; local_only = $true; listen = '127.0.0.1'; port = 8767
        token = ('a' * 48); allowed_peer_ids = @(); desktop_peer_id = ''
        lmstudio_url = 'http://127.0.0.1:9/v1'; data_dir = (Join-Path $fixtureRoot 'unused-data')
        coordination_lock = (Join-Path $fixtureRoot 'must-not-exist.lock')
    }
    [System.IO.File]::WriteAllText($fixtureConfig, ($fixture | ConvertTo-Json -Compress), $utf8)
    $driver = @'
param([string]$ConfigPath,[string]$WrapperPath,[string]$PythonPath)
$ErrorActionPreference='Stop'
. $WrapperPath -Config $ConfigPath -PythonExe $PythonPath
$runtime=Get-VoxChatRuntime -ConfigPath $ConfigPath -PythonPath $PythonPath
if ($runtime.Config -ne $ConfigPath -or $runtime.Python -ne $PythonPath) { throw 'Real runtime path validation mismatch' }
Write-VoxChatStartupStatus -ConfigPath $ConfigPath -Status starting_helper
$log=Join-Path (Split-Path -Parent $ConfigPath) 'startup-status.log'
[System.IO.File]::WriteAllText($log, ('x' * 32760))
Write-VoxChatStartupStatus -ConfigPath $ConfigPath -Status helper_exited
if ((Get-Item -LiteralPath $log).Length -gt 32768) { throw 'Startup log exceeded its byte limit' }
$acl=Get-Acl -LiteralPath $log
$rules=@($acl.GetAccessRules($true,$true,[System.Security.Principal.SecurityIdentifier]))
$sid=[System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value
if (-not $acl.AreAccessRulesProtected -or $rules.Count -ne 1 -or $rules[0].IdentityReference.Value -ne $sid -or $rules[0].IsInherited) { throw 'Startup log ACL is not private' }
'@
    [System.IO.File]::WriteAllText($fixtureDriver, $driver, $utf8)
    $ps51 = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
    $python = (Resolve-Path -LiteralPath (Join-Path $chatRoot '.venv\Scripts\python.exe')).Path
    & $ps51 -NoProfile -NonInteractive -ExecutionPolicy Bypass -File $fixtureDriver `
        -ConfigPath $fixtureConfig -WrapperPath (Join-Path $chatRoot 'start-helper.ps1') -PythonPath $python
    if ($LASTEXITCODE -ne 0) { throw 'Real Windows PowerShell 5.1 preflight failed' }
    if ((Test-Path -LiteralPath $fixture.data_dir) -or (Test-Path -LiteralPath $fixture.coordination_lock)) {
        throw 'Preflight unexpectedly created data or an inference reservation'
    }
} finally {
    Remove-Item -LiteralPath $fixtureConfig,$fixtureDriver,(Join-Path $fixtureRoot 'startup-status.log') -Force -ErrorAction SilentlyContinue
    if ([System.IO.Directory]::GetFileSystemEntries($fixtureRoot).Length -eq 0) { Remove-Item -LiteralPath $fixtureRoot -Force }
}

Write-Output 'Autostart scripts: parser, mocked scheduler/readiness, real PS5.1 preflight and private bounded log passed; no task registered.'

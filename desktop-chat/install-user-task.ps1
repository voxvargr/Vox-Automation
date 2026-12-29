param(
    [Parameter(Mandatory=$true)][string]$Config,
    [string]$PythonExe,
    [switch]$ReplaceExisting
)

. (Join-Path $PSScriptRoot 'start-helper.ps1') -Config $Config -PythonExe $PythonExe

function Install-VoxChatUserTask {
    param([string]$ConfigPath, [string]$PythonPath, [switch]$Replace)
    $ErrorActionPreference = 'Stop'
    $wrapper = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot 'start-helper.ps1')).Path
    $runtime = Get-VoxChatRuntime -ConfigPath $ConfigPath -PythonPath $PythonPath
    $taskName = 'Vox AI Chat Helper'
    $existing = Get-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue
    if ($null -ne $existing -and -not $Replace) {
        throw "Task '$taskName' already exists. Inspect it first or explicitly use -ReplaceExisting."
    }
    $powershell = (Resolve-Path -LiteralPath (Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe')).Path
    $user = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
    $arguments = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File "' + $wrapper +
                 '" -Config "' + $runtime.Config + '" -PythonExe "' + $runtime.Python + '"'
    # A headless console host prevents Windows Terminal delegation at sign-in.
    $consoleHost = (Resolve-Path -LiteralPath (Join-Path $env:SystemRoot 'System32\conhost.exe')).Path
    $arguments = '--headless ' + $powershell + ' ' + $arguments
    $action = New-ScheduledTaskAction -Execute $consoleHost -Argument $arguments -WorkingDirectory $PSScriptRoot
    $trigger = New-ScheduledTaskTrigger -AtLogOn -User $user
    $trigger.Delay = 'PT30S'
    $settings = New-ScheduledTaskSettingsSet -Hidden -MultipleInstances IgnoreNew -StartWhenAvailable `
        -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
        -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1) -ExecutionTimeLimit ([TimeSpan]::Zero)
    $principal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Limited
    $registration = @{ TaskName = $taskName; Action = $action; Trigger = $trigger; Settings = $settings; Principal = $principal }
    if ($Replace) { $registration['Force'] = $true }
    Register-ScheduledTask @registration | Out-Null
    Write-Output "Installed hidden current-user sign-in task: $taskName"
}

if ($MyInvocation.InvocationName -ne '.') {
    Install-VoxChatUserTask -ConfigPath $Config -PythonPath $PythonExe -Replace:$ReplaceExisting
}

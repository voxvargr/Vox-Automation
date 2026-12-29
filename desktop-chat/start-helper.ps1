param(
    [Parameter(Mandatory=$true)][string]$Config,
    [string]$PythonExe,
    [ValidateRange(0,1800)][int]$StartupWaitSeconds = 600,
    [switch]$ShowStatus
)

function Get-VoxChatRuntime {
    param([string]$ConfigPath, [string]$PythonPath)
    $ErrorActionPreference = 'Stop'
    if ([string]::IsNullOrWhiteSpace($PythonPath)) {
        $PythonPath = Join-Path $PSScriptRoot '.venv\Scripts\python.exe'
    }
    $configFile = Get-Item -LiteralPath (Resolve-Path -LiteralPath $ConfigPath).Path
    $pythonFile = Get-Item -LiteralPath (Resolve-Path -LiteralPath $PythonPath).Path
    if ($configFile.PSIsContainer -or $pythonFile.PSIsContainer -or $pythonFile.Name -ne 'python.exe') {
        throw 'Config must be an existing file and PythonExe an absolute python.exe from the helper virtual environment.'
    }
    $check = @'
import sys
from pathlib import Path
import vox_chat
from vox_chat.config import load_config
if Path(vox_chat.__file__).resolve().parent != (Path(sys.argv[2]) / 'vox_chat').resolve():
    raise SystemExit(3)
load_config(Path(sys.argv[1]))
'@
    & $pythonFile.FullName -c $check $configFile.FullName $PSScriptRoot 2>$null | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'The selected Python/configuration failed the helper-local read-only validation.' }
    return [pscustomobject]@{ Config = $configFile.FullName; Python = $pythonFile.FullName }
}

function Write-VoxChatStartupStatus {
    param([string]$ConfigPath, [string]$Status, [int]$Code = 0, [bool]$Visible = $false)
    if ($Status -notin @('starting_helper','waiting_for_tailscale','already_running','helper_exited','helper_failed','startup_timeout','startup_validation_failed')) {
        throw 'Unknown startup status.'
    }
    $line = [DateTime]::UtcNow.ToString('o') + ' ' + $Status + ' exit=' + $Code + [Environment]::NewLine
    $logPath = Join-Path (Split-Path -Parent $ConfigPath) 'startup-status.log'
    $encoding = New-Object System.Text.UTF8Encoding($false)
    if (-not (Test-Path -LiteralPath $logPath)) {
        [System.IO.File]::WriteAllText($logPath, '', $encoding)
    }
    # Only the current account receives access. No child output, credentials or chat content is logged.
    $identity = [System.Security.Principal.WindowsIdentity]::GetCurrent()
    $aclTool = Join-Path $env:SystemRoot 'System32\icacls.exe'
    $permission = '*' + $identity.User.Value + ':F'
    & $aclTool $logPath /inheritance:r /grant:r $permission 2>$null | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Private startup log ACL could not be applied.' }
    if ((Get-Item -LiteralPath $logPath).Length + $encoding.GetByteCount($line) -gt 32768) {
        [System.IO.File]::WriteAllText($logPath, '', $encoding)
    }
    [System.IO.File]::AppendAllText($logPath, $line, $encoding)
    if ($Visible) { Write-Host ($Status + ' (exit ' + $Code + ')') }
}

function Invoke-VoxChatProcess {
    param([string]$PythonPath, [string]$ConfigPath)
    $observed = @{ Reason = '' }
    # Stream and discard output; retain only these exact non-sensitive startup result codes.
    & $PythonPath -m vox_chat --config $ConfigPath serve 2>$null | ForEach-Object {
        if ($_ -in @('tailnet_binding_unverified','helper_already_running','invalid_config','private_acl_failed','local_operation_failed')) {
            $observed.Reason = [string]$_
        }
    }
    return [pscustomobject]@{ ExitCode = [int]$LASTEXITCODE; Reason = $observed.Reason }
}

function Start-VoxChatHelper {
    param([string]$ConfigPath, [string]$PythonPath, [int]$WaitSeconds = 600, [bool]$Visible = $false)
    $ErrorActionPreference = 'Stop'
    try { $runtime = Get-VoxChatRuntime -ConfigPath $ConfigPath -PythonPath $PythonPath }
    catch {
        if ($Visible) { Write-Host 'Startup validation failed. Check the configured paths and helper environment.' }
        return 1
    }
    $elapsed = [System.Diagnostics.Stopwatch]::StartNew()
    try {
        while ($true) {
            Write-VoxChatStartupStatus -ConfigPath $runtime.Config -Status starting_helper -Visible $Visible
            $result = Invoke-VoxChatProcess -PythonPath $runtime.Python -ConfigPath $runtime.Config
            if ($result.Reason -eq 'helper_already_running') {
                Write-VoxChatStartupStatus -ConfigPath $runtime.Config -Status already_running -Visible $Visible
                return 0
            }
            if ($result.ExitCode -eq 0) {
                Write-VoxChatStartupStatus -ConfigPath $runtime.Config -Status helper_exited -Visible $Visible
                return 0
            }
            if ($result.Reason -ne 'tailnet_binding_unverified') {
                Write-VoxChatStartupStatus -ConfigPath $runtime.Config -Status helper_failed -Code $result.ExitCode -Visible $Visible
                return $result.ExitCode
            }
            if ($elapsed.Elapsed.TotalSeconds -ge $WaitSeconds) {
                Write-VoxChatStartupStatus -ConfigPath $runtime.Config -Status startup_timeout -Code 1 -Visible $Visible
                return 1
            }
            Write-VoxChatStartupStatus -ConfigPath $runtime.Config -Status waiting_for_tailscale -Code $result.ExitCode -Visible $Visible
            Start-Sleep -Seconds ([Math]::Min(15, [Math]::Max(1, [int]($WaitSeconds - $elapsed.Elapsed.TotalSeconds))))
        }
    } catch {
        if ($Visible) { Write-Host 'Helper startup failed. Use the documented visible Python command for diagnosis.' }
        return 1
    }
}

if ($MyInvocation.InvocationName -ne '.') {
    exit (Start-VoxChatHelper -ConfigPath $Config -PythonPath $PythonExe -WaitSeconds $StartupWaitSeconds -Visible ([bool]$ShowStatus))
}

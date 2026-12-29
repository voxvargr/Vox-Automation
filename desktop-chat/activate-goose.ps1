param(
    [string]$Config = 'F:\VoxChatData\chat-config.json',
    [string]$PendingConfig = 'F:\VoxChatData\chat-config.goose.pending.json',
    [string]$RollbackName = 'chat-config.before-goose.json',
    [switch]$Activate
)
$ErrorActionPreference = 'Stop'
$python = Join-Path $PSScriptRoot '.venv\Scripts\python.exe'
$check = @'
import json, sqlite3, sys
from pathlib import Path
from vox_chat.config import load_config, validate_tailnet_binding
from vox_chat.prompts import PromptSettings
live, pending = map(Path, sys.argv[1:3])
a, b = load_config(live), load_config(pending)
allowed = {'text_backend', 'goose_executable', 'goose_timeout_seconds',
           'goose_model_aliases', 'knowledge_search_mode', 'lmstudio_url', 'inference_coordination',
           'dnd_grounding_review', 'dnd_review_max_tokens'}
if {k:v for k,v in a.items() if k not in allowed} != {k:v for k,v in b.items() if k not in allowed}:
    raise SystemExit('Unrelated runtime settings changed; rebuild the pending configuration first.')
if b.get('text_backend') != 'goose':
    raise SystemExit('Pending configuration must explicitly select Goose.')
validate_tailnet_binding(b)
PromptSettings(b).load()
db = Path(a['data_dir']) / 'chat.sqlite'
with sqlite3.connect('file:' + db.as_posix() + '?mode=ro', uri=True) as connection:
    count = connection.execute("SELECT COUNT(*) FROM runs WHERE status NOT IN ('completed','failed','cancelled','interrupted')").fetchone()[0]
if count:
    raise SystemExit('Chat has unfinished runs. Finish or cancel them before activation.')
if Path(a['coordination_lock']).exists():
    raise SystemExit('Shared inference reservation exists. Do not clear it automatically.')
print('Configuration, tailnet binding and idle-state checks passed.')
'@
Push-Location $PSScriptRoot
try {
    & $python -c $check $Config $PendingConfig
    if ($LASTEXITCODE -ne 0) { throw 'Activation validation failed.' }
    if (-not $Activate) { return }
    $task = Get-ScheduledTask -TaskName 'Vox AI Chat Helper'
    if ($task.State -notin @('Running', 'Ready')) { throw 'Expected the existing enabled helper task.' }
    if ($task.State -eq 'Running') { Stop-ScheduledTask -TaskName 'Vox AI Chat Helper' }
    $deadline = [DateTime]::UtcNow.AddSeconds(15)
    do {
        $listener = Get-NetTCPConnection -State Listen -LocalPort 8767 -ErrorAction SilentlyContinue
        if (-not $listener) { break }
        Start-Sleep -Milliseconds 250
    } while ([DateTime]::UtcNow -lt $deadline)
    if ($listener) {
        # The historical headless conhost task can leave its Python child alive.
        # Recheck idle state and terminate only the exact configured helper.
        & $python -c $check $Config $PendingConfig
        if ($LASTEXITCODE -ne 0) {
            Start-ScheduledTask -TaskName 'Vox AI Chat Helper'
            throw 'Helper stopped being idle; configuration was not changed.'
        }
        $owners = @($listener | Select-Object -ExpandProperty OwningProcess -Unique)
        if ($owners.Count -ne 1) { throw 'Ambiguous old listener ownership.' }
        $oldHelper = Get-CimInstance Win32_Process -Filter ('ProcessId=' + $owners[0])
        if (-not $oldHelper -or $oldHelper.Name -notin @('python.exe','pythonw.exe') -or
            -not $oldHelper.CommandLine.Contains('-m vox_chat') -or
            $oldHelper.CommandLine.IndexOf($Config, [StringComparison]::OrdinalIgnoreCase) -lt 0 -or
            $oldHelper.CommandLine.IndexOf($python, [StringComparison]::OrdinalIgnoreCase) -lt 0) {
            Start-ScheduledTask -TaskName 'Vox AI Chat Helper'
            throw 'Old listener is not the expected helper. Configuration was not changed.'
        }
        Stop-Process -Id $owners[0] -Force
        Start-Sleep -Milliseconds 500
        if (Get-NetTCPConnection -State Listen -LocalPort 8767 -ErrorAction SilentlyContinue) {
            Start-ScheduledTask -TaskName 'Vox AI Chat Helper'
            throw 'Listener did not stop. Configuration was not changed.'
        }
    }
    $apply = @'
import os, shutil, sys, tempfile
from pathlib import Path
from vox_chat.config import protect
live, pending = map(Path, sys.argv[1:3])
rollback = live.with_name(sys.argv[3])
if rollback.exists():
    raise SystemExit('Rollback configuration already exists; preserve and review it first.')
shutil.copy2(live, rollback)
protect(rollback)
fd, temporary = tempfile.mkstemp(prefix='.goose-activate-', dir=live.parent)
try:
    with os.fdopen(fd, 'wb') as stream:
        stream.write(pending.read_bytes())
        stream.flush()
        os.fsync(stream.fileno())
    protect(Path(temporary))
    os.replace(temporary, live)
finally:
    Path(temporary).unlink(missing_ok=True)
print('Applied Goose configuration; private rollback retained.')
'@
    try {
        & $python -c $apply $Config $PendingConfig $RollbackName
        if ($LASTEXITCODE -ne 0) { throw 'Configuration activation failed.' }
    } finally {
        Start-ScheduledTask -TaskName 'Vox AI Chat Helper'
    }
    $deadline = [DateTime]::UtcNow.AddSeconds(45)
    do {
        $listener = Get-NetTCPConnection -State Listen -LocalPort 8767 -ErrorAction SilentlyContinue
        if ($listener) { break }
        Start-Sleep -Milliseconds 500
    } while ([DateTime]::UtcNow -lt $deadline)
    if (-not $listener) { throw 'Helper did not restore its listener. Inspect the private startup status.' }
    Write-Output 'Helper restarted and its listener is active. Phone-peer authenticated acceptance remains separate.'
} finally {
    Pop-Location
}

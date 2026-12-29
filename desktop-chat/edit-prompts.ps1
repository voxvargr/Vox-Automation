param([string]$Config = 'F:\VoxChatData\chat-config.json')
$ErrorActionPreference = 'Stop'
$pythonWindowed = Join-Path $PSScriptRoot '.venv\Scripts\pythonw.exe'
if (-not (Test-Path -LiteralPath $pythonWindowed -PathType Leaf)) { throw 'Set up the Vox chat helper environment first.' }
$configPath = (Resolve-Path -LiteralPath $Config).Path
if ($configPath.Contains('"')) { throw 'The configuration path cannot contain quotes.' }
# This is an interactive editor the user explicitly opens; pythonw avoids a console.
Start-Process -FilePath $pythonWindowed -ArgumentList @('-m','vox_chat.prompt_editor','--config',('"' + $configPath + '"')) -WorkingDirectory $PSScriptRoot -WindowStyle Normal

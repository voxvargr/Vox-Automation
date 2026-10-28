param([string]$DesktopPath = [Environment]::GetFolderPath('Desktop'))
$ErrorActionPreference = 'Stop'
$source = Join-Path (Split-Path $PSScriptRoot -Parent) 'VOX_AUTOMATION_CODEX_HANDOFF.txt'
if (-not (Test-Path -LiteralPath $source -PathType Leaf)) { throw "Handoff missing: $source" }
if ([string]::IsNullOrWhiteSpace($DesktopPath) -or -not (Test-Path -LiteralPath $DesktopPath -PathType Container)) {
    throw 'Desktop not found; pass -DesktopPath with the actual Desktop directory.'
}
$destination = Join-Path $DesktopPath 'VOX_AUTOMATION_CODEX_HANDOFF.txt'
Copy-Item -LiteralPath $source -Destination $destination -Force
if ((Get-FileHash -LiteralPath $source -Algorithm SHA256).Hash -ne
    (Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash) { throw 'Desktop handoff hash mismatch' }
Write-Output "Saved and verified: $destination"

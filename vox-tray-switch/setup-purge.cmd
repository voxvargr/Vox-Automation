@echo off
REM One-time setup: register the elevated Backblaze purge task (needs UAC Yes).
echo Requesting administrator access to register the gaming-mode purge task...
powershell -NoProfile -Command "Start-Process powershell -Verb RunAs -ArgumentList '-NoProfile -ExecutionPolicy Bypass -File \"F:\Vox-Automation\vox-tray-switch\register-purge.ps1\"' -Wait"
type F:\regtest.txt
pause

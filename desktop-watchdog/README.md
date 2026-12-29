# Vox desktop helper watchdog

**2026-12-29 retirement:** the local Windows call-transcript worker is stopped
and its scheduled task is disabled at the user's request. The live watchdog
configuration now contains only `helpers.chat`; transcript processing, retries,
restart checks and related failure notices are inactive. Chat retains its existing
hourly/logon watchdog. Both the Python loader and PowerShell backend support this
chat-only selection and refuse starts of a helper omitted from the configuration.
Private task/config before-images remain under
`F:\VoxCallData\retirement-20261229-173740\`. The sections below describe the
original two-helper installation; do not re-enable transcription during repair.

An hourly, finite Windows Task Scheduler check for the existing **Vox AI Chat
Helper** and **Vox Call Transcript Worker** tasks. Uses Python's standard library,
Windows PowerShell 5.1 and native Windows desktop notifications. No extra package
or subscription is required. Licensed under GPL-3.0-or-later.

## What it does

- Checks the configured desktop Tailscale identity and private address.
- Checks each existing startup task and verifies that the expected Python
  interpreter, helper module and private configuration own its listening port.
- Starts a stopped helper through its existing task, once per check, and allows
  up to three minutes for startup and a responsive HTTP application.
- Gives an already-running helper the same startup grace period. It never kills
  or restarts a running helper, model process or inference reservation.
- Records a failure and requests a Windows tray notification if a helper cannot
  start, does not respond, returns an unexpected response, has a conflicting port,
  or its task/configuration/Tailscale connection needs attention.
- Updates a persistent status report and a bounded history. Identical incidents
  notify once, then remind after 24 hours; changed failures notify immediately.
  Successful checks stay quiet. Recovery resets notification suppression.

The watchdog task runs hourly and 30 seconds after sign-in, as the normal signed-in
user, hidden, with no duplicate overlapping checks. Missed checks can run when the
PC becomes available. It does not wake a sleeping PC. Both existing helper login
tasks remain installed and unchanged.

## Install on the configured PC

The default paths match this workstation's existing helpers. The installer creates
private runtime files under `F:\VoxDesktopWatchdog` and the task **Vox Desktop
Helper Watchdog**. It refuses an existing watchdog task unless explicitly given
`-ReplaceExisting`.

```powershell
& 'F:\Vox-Automation\desktop-watchdog\install-user-task.ps1'
Start-ScheduledTask -TaskName 'Vox Desktop Helper Watchdog'
```

The desktop shortcut **Vox Helper Watchdog Status** opens the latest report at
`F:\VoxDesktopWatchdog\state\status.txt`. Windows notification preferences can
suppress a banner; the report remains available. Runtime configuration, status
and history stay outside the source repository and contain no phone/chat/call
contents or helper credentials. The watchdog reads only the connection metadata
needed from the existing private helper configuration files.

Inspect or disable the watchdog with Windows Task Scheduler, or:

```powershell
Get-ScheduledTask -TaskName 'Vox Desktop Helper Watchdog'
Disable-ScheduledTask -TaskName 'Vox Desktop Helper Watchdog'
```

Disabling the watchdog leaves both helper startup tasks in place.

## Meaning of a successful check

The HTTP probe sends a deliberately invalid credential and requires the exact
expected JSON rejection from the verified helper process. It bypasses proxies,
follows no redirects and bounds time and response size. This confirms that the
actual HTTP application responds without granting this PC phone authority,
copying any real token or weakening the helpers' authentication rules.

The probe does not send a chat, upload audio, load models or test a phone's actual
tailnet route. It does not verify LM Studio availability, answer quality or an
individual recording's result. Existing per-job failure handling remains in the
helpers and phone app. A running but unresponsive helper triggers a notice so an
operator can recover it without automatically interrupting accepted work.

The PowerShell parent also reports watchdog bootstrap failures and bounds a whole
check at ten minutes. Task Scheduler provides a twelve-minute outer limit.

## Checks

```powershell
& 'F:\Vox-Automation\desktop-chat\.venv\Scripts\python.exe' -m unittest discover -s desktop-watchdog/tests -v
& "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -ExecutionPolicy Bypass -File desktop-watchdog/tests/test_autostart_scripts.ps1
```

Automated recovery tests use fixtures. A production check verifies existing
listeners without stopping a helper or submitting inference work.

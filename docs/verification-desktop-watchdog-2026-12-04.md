# Windows desktop helper watchdog verification

December 4, 2026 (America/Chicago). The user requested an hourly Windows watchdog
for AI Chat and call transcripts, with bounded recovery and a desktop failure
notice. Android remains 0.9.8/code 33; no APK change was needed.

## Installed behavior

Task **Vox Desktop Helper Watchdog** is installed for the current Windows user.
It runs hidden, with Interactive/Limited privileges, 30 seconds after sign-in and
hourly indefinitely. Read-back of its exported task XML confirmed `PT1H` with no
repetition end/duration, `IgnoreNew`, `StartWhenAvailable`, battery operation,
normal priority 4, no wake request and a twelve-minute execution limit. Its
PowerShell parent bounds the check at ten minutes; normal startup grace is three
minutes shared by both helpers.

The check validates live Tailscale desktop identity/address, listener process and
configuration ownership, and the expected HTTP application's bounded response.
Stopped helpers are started once through their existing scheduled tasks. Running
or queued tasks receive startup grace without a duplicate launch. A running,
unresponsive helper is reported rather than killed or restarted.

Failures request a native Windows tray notification and remain in a persistent
status report. The same incident reminds after 24 hours, changed incidents notify
immediately, and recovery resets suppression. The parent also records/notifies
bootstrap failures if the core cannot run. Windows can suppress notification
banners; report persistence does not depend on banner visibility.

Private runtime: `F:\VoxDesktopWatchdog`. Desktop shortcut:
**Vox Helper Watchdog Status**, opening `state\status.txt`. Runtime directory,
configuration and resulting state/report ACLs were checked: only the current
user SID had access. No helper token is copied into watchdog configuration,
reports or logs. Source and GPL license are under `desktop-watchdog/`.

## Fresh verification

- **37 Python tests passed**, including actual ephemeral local HTTP fixtures,
  proxy bypass, timeout/redirect/error/body limits, exact Windows Python/venv
  listener ownership, recovery/start-once behavior, task failure, lock contention,
  notice suppression/recovery, invalid configuration and corrupted incident state.
- **Five Windows PowerShell 5.1 test groups passed**: task/listener/start bindings;
  real .NET/Python native argument round trip; bootstrap suppression/recovery and
  bounded runner outcomes; mocked registration/schedule/settings/config retention;
  actual installer entry-point parameter retention. The live installer initially
  exposed a dot-sourcing parameter collision; it was corrected before registration
  and the entry-point regression now covers it.
- First actual scheduled on-demand run at approximately **07:40 CST** completed
  with exit **0**, reporting both helpers healthy and `started: false`.
- The first automatic time trigger at **07:41:27 CST** also completed with exit
  **0**. Both helpers remained healthy, neither was launched/restarted, and the
  next task run read back as **08:41:27 CST**.
- An explicitly labeled **Vox watchdog test** desktop notice was requested through
  the real Windows notification path and completed with exit **0**. Visual banner
  delivery was not independently confirmed.
- SHA-256 comparisons confirmed both original helper task definitions and both
  private helper configuration files were unchanged by installation. The status
  desktop shortcut's target and arguments were read back successfully.

No production helper was stopped to test failure recovery. Those branches use
fixtures; live checks exercised the healthy installed services. No chat/audio
submission, synthetic inference, credential change, inference-lock removal,
LM Studio/Hermes/AutoDev setting change, phone installation or publication was
performed. The HTTP check confirms local service responsiveness; it does not
prove phone connectivity, model availability/quality or recording completion.

Setup, checks and disable instructions: [watchdog guide](../desktop-watchdog/README.md).

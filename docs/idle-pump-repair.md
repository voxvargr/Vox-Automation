# Idle pump recovery

The cooling service previously skipped hardware writes when the saved cooling
level had not changed. A firmware or screen-off pump shutdown could therefore
leave the saved idle level at zero while the actual pump was off.

## Changes

- Run a separate pump-state reconciliation on the existing cooling worker even
  when the normal level-based update makes no change.
- When the requested level is idle, all three controls are enabled, the phone is
  unplugged, and no boost is active, verify the real pump enabled state and speed.
- Restore the existing minimum speed of 30 only when needed. Do not lower a
  higher observed speed. Do not write the fan, LEDs, vendor icon settings, or
  sleep settings in the repair command.
- Read back after a repair. Missing nodes, malformed values, failed writes, and
  unsuccessful readback produce a failure, not a false success. Repeated failures
  are logged once until a successful check resets the suppression.
- Coalesce screen on/off, unlock, device-idle, and power-transition rechecks.
  Normal checks use the existing polling cadence, with a five-second minimum
  between checks; a transition or explicit start can reset that cooldown.
- Serialize the repair with service stop/boost/battery state changes. Recheck
  enable preferences under the existing hardware command lock so a queued
  repair cannot undo a completed device-disable cleanup.

Charging ownership, temperature thresholds, boost settings, and the existing
icon-hiding implementation are unchanged. No permanent wake lock, global Doze
change, or new alarm is introduced. Handler callbacks still wait for the CPU to
resume: this repairs state drift when code runs, not uninterrupted operation
through hardware suspend or a killed application process.

## Host regression checks

From the repository root, with JDK 17+, Python 3, and a POSIX shell available:

```sh
python3 tests/test_idle_pump_repair.py
python3 tests/test_cooling_service_host.py
```

The first suite compiles the production helper and executes its generated shell
against temporary files. It includes 11 tests, with 224 eligibility combinations
and five invalid-input cases covered by the policy test. The second compiles the
modified service with mocked Android/project collaborators and runs 23 checks,
including charging, disabled controls, boost, rate limiting, logging, queued
polls after stop, restart, transition registration, and cleanup.

These tests do not constitute an Android SDK/Gradle build or a real-device test.
Build and sign an updated APK using the project's existing Android build setup
and signing key to update the installed app without losing its data. No APK or
phone settings were changed as part of this source repair.

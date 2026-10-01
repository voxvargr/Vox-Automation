# Idle pump recovery

The cooling service previously skipped hardware writes when the saved cooling
level had not changed. A firmware or screen-off pump shutdown could therefore
leave the saved idle level at zero while the actual pump was off.

The repair is integrated into the recovered working 0.2.0 source rather than the
older source used for its original development. The recovered backup APK and
settings controls remain present. This integration is released as 0.2.1 (code 3)
so it can update the recovered 0.2.0 APK in place.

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

Charging ownership, temperature thresholds, boost settings, and the recovered
icon-hiding implementation are unchanged. In particular, both settings observers,
coalesced icon repairs, periodic guard, and source-observer-aware refreshes are
retained. No permanent wake lock, global Doze
change, or new alarm is introduced. Handler callbacks still wait for the CPU to
resume: this repairs state drift when code runs, not uninterrupted operation
through hardware suspend or a killed application process.

## Host regression checks

From the repository root, with JDK 17+, Python 3, and a POSIX shell available:

```sh
python3 tests/test_idle_pump_repair.py
python3 tests/test_cooling_service_host.py
```

On Windows use `python` in place of `python3`. The tests find Java through
`JAVA_HOME`, `PATH`, or Android Studio's bundled JBR, and use Git for Windows'
POSIX shell when installed in Program Files. `VOX_TEST_SH` may select another
shell that supports the host's filesystem paths. Temporary pump-node paths are
POSIX-quoted, including spaces and apostrophes.

The first suite compiles the production helper and executes its generated shell
against temporary files. It includes 11 tests, with 224 eligibility combinations
and five invalid-input cases covered by the policy test. The second compiles the
modified service with mocked Android/project collaborators and runs 32 checks,
including charging, disabled controls, boost, rate limiting, logging, queued
polls after stop, restart, transition registration, and cleanup. Nine checks
cover preservation of icon observer registration, repair callbacks, refresh
source identity, disabled-icon behavior, periodic guard, and teardown.

Both host suites passed on Windows on 2026-10-01 after integration: 11 command
tests (including 229 policy/input cases) and 32 service checks. The service suite
mocks Android and `RedMagicCoolingStatus`, so it verifies service decisions and
lifecycle calls rather than Android provider or real hardware behavior. It does
not exercise the production wrapper's inside-lock preference recheck.

The 0.2.1 APK also passed a clean Android build, all 20 existing unit tests, and
lint with zero errors and 58 warnings. APK signature and alignment checks passed;
the signing certificate matches the supplied working 0.2.0 backup, allowing an
in-place update that preserves app data.

Real-phone screen-off/idle behavior still requires the
user's test; a host test or successful build cannot prove that firmware will
keep the pump running while the application or CPU is suspended.

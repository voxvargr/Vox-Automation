# Vox Automation 0.7.1 verification

Fresh local verification on 2026-11-01 (America/Chicago). Implements the user's
90% starting levels, notification fade to 25%, and ambient hourly idle fade with
reset on use. Existing dirty work was preserved. No physical-phone installation,
Git commit/push or release publication occurred.

## Artifact

- Package `dev.voxvargr.automation`, **0.7.1 / code 21**, debug.
- Minimum API 31, compile/target 36; optional Pixel ring requires API 37.
- Canonical: `app/build/outputs/apk/debug/app-debug.apk`.
- Delivery: `VoxAutomation-0.7.1-debug.apk`, **92,528,059 bytes**.
- SHA-256: `220496447e6979284225b76b8fe961b97b967d337f95900054851eef29d123a3`.
- Certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.

Signature, 16 KiB ZIP alignment and package badging passed; canonical/delivery
hashes match. Signer matches the preceding workstation Pixel builds. Native AAR
remained the normal up-to-date source-build prerequisite. Comparison with the
0.7.0 APK found no added/missing ZIP entries, all four native ABIs retained and
identical native library contents. Only the manifest and app DEX contents changed.
Reduced APK container overhead explains the smaller delivery size. No installed
physical APK was inspected.

## Behavior

Defaults and one atomic local upgrade set global/split/ambient brightness to 90,
plus existing app/rule/call/DND brightness overrides. All other choices/switches
and private authority/ownership records are retained. Malformed settings remain
untouched with an Off fallback. Later explicit saves/imports retain customization;
import still forces lighting Off.

Finite effects drop 10 percentage points per completed 10 seconds:
90 → 80 → 70 → 60 → 50 → 40 → 30 → 25, reaching the floor after 70 seconds. Event ID/post
time distinguishes fresh notifications. Unchanged callbacks, cycling and ambient
interruptions do not restart an existing notification's age. Explicit levels
below 25 are never raised. Existing finite leases, rolling budget, guards and
terminal-black rules remain.

Ambient starts/caps at 90; helper independently caps channels at 230. It follows
the same curve per completed idle hour, reaching 25 after 7 hours. Elapsed realtime
includes sleep. Screen-off, locked or device-idle states continue the idle session;
interactive unlocked use resets it. Alert preemption preserves ambient age and
queues the current dimmed baseline. Full app-process restart or explicit master
disable starts a new idle session because intervening use cannot be inferred.
Bounded helper recovery in the same runtime retains the idle timer.

Existing sparse allow-while-idle alarms cover hourly/policy boundaries. Hourly
dimming deadlines stop at the floor; unknown camera guards, master stop and
failure cancel the owned alarm. Without exact-alarm access, timing is best effort;
delayed evaluations catch up completed hours. No frame loop/permanent wake lock.

## Fresh checks

JDK 21 and the included wrapper:

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug --console plain
python tests/test_idle_pump_repair.py
python tests/test_cooling_service_host.py
```

- **201 JVM tests passed**, zero failures/errors: curve boundaries, delayed
  catch-up, low levels, overflow, migration preservation and cap checks.
- Lint: **zero errors, 190 warnings**, no added baseline/suppression.
- **11 pump regressions and 32 mocked cooling checks passed**.
- Isolated API 37 `VoxPixelApi37Compat`, exact serial `emulator-5588`: Pixel light
  integration/runtime classes discovered 25 tests: **24 passed, 1 expected SDK<37
  assumption skip**, zero failures. Runner prints `OK (25 tests)`. Real Android
  preferences/import/panel construction and validating fake output cover migration,
  hourly/notification curves, unlock, catch-up, fresh runtime, preemption and stop
  cleanup. Synthetic elapsed time is not a multi-hour device soak.
- Signature, badging, 16 KiB alignment and copied-byte hash passed.
- `git diff --check` passed with existing CRLF checkout advisories.

Ignored logs: `build/pixel-071-gradle.log`, `build/pixel-071-api37.log`,
`build/pixel-071-emulator.log`, `build/pixel-071-emulator-error.log`.
API 31/36 instrumentation was not rerun. No physical instrumentation/root/light
output was used for these checks.

## Remaining physical gates

Actual optical brightness/color, alarm/helper completion in deep Doze, natural
fallback expiry, overnight power/thermal behavior and physical unlock/posture/
camera transitions require this new APK on the Fold. The 90% cap is a commanded
level, not measured optical/power output or a manufacturer thermal rating.
Earlier 0.7.0 physical evidence does not validate this brighter ambient behavior.

# Vox Automation 0.4.5 Tailscale advisory checker

Fresh local checks on October 29, 2026. The user explicitly requested implementing
the previously deferred checker, followed by research and a plan for desktop call
transcription. Existing dirty brightness/notification work was preserved. No
physical phone or TV was installed, reset, enrolled or otherwise changed. No
release was published or source pushed.

## Delivered artifact

- Package `dev.voxvargr.automation`, **0.4.5 / code 11**, debug.
- Delivery: `F:\Vox-Automation\VoxAutomation-0.4.5-debug.apk`.
- Canonical build: `app/build/outputs/apk/debug/app-debug.apk`.
- Both copies: **89,879,872 bytes**, matching SHA-256:
  `c946b42ebaa99883ed67468a02383e4515c1db2297254754eaf624860fb74ca6`.
- Certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
  This matches the documented local 0.4.4 identity and differs from the original
  machine key in `building.md`. Existing-installation compatibility still depends
  on the installed certificate; no phone installation was attempted.
- SDK `apksigner` verification passed (v1/v2); 16 KiB ZIP alignment passed.
  Apksigner reports the ordinary unsigned `META-INF/.../app-metadata.properties`
  entry warning; verification succeeds. No signing configuration was changed.
- Manifest: minimum API 23, target/compile API 36, unchanged package ID.
- Exactly one `assets/embedded-transport-versions.json` is packaged. It reports
  bundled **Tailscale v1.104.2**, generated from the existing native build metadata.
  Four native ABIs remain present: arm64-v8a, armeabi-v7a, x86, x86_64.

The checker advises on official stable releases. It does not update the embedded
component, install another Tailscale client, or install an APK. See
[checker behavior](tailscale-update-checker.md).

## Build and host verification

Used JDK 21 at `F:\Android\jbr`, SDK 36/build-tools 36.0.0, the included wrapper,
and the existing real source-built native bridge. Scoped build environment:
`.tools/local-build-env.ps1`.

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug --console=plain
python tests/test_idle_pump_repair.py
python tests/test_cooling_service_host.py
```

- **103 JVM tests passed**, zero failures/errors/skips, including nine new checker
  policy tests for numeric release ordering, stable-only metadata, daily admission,
  cached announcement suppression, clock correction and bounded response reads.
- **11 idle-pump regressions passed**.
- **32 mocked cooling-service checks passed**; these are host collaborator tests,
  not physical cooling evidence.
- Lint: **zero errors, 90 warnings**. No baseline or error suppression was added.
- `git diff --check` passed; Git also reports existing working-copy EOL warnings.
- Native source/pins are unchanged. Its Gradle prerequisite was up to date; Go
  host/network tests were not rerun for this Java/build-metadata change.

The generated asset task uses AGP's variant generated-assets API and the native
metadata producer dependency. Initial validation exposed an incompatible old
source-set Provider registration; the final variant API wiring built successfully.

## Isolated Android framework verification

Created a dedicated headless AVD `vox_update_checker_api36`, serial
**emulator-5584**, AOSP Android 16/API 36 x86_64, build
**BE2A.250530.026.D1**, **4 KiB pages**. All install/instrument commands explicitly
selected that serial. The unrelated attached TV was not operated.

- Focused checker suite: **7 tests passed**, no failures/skips.
- Full instrumentation suite: **49 tests passed**, no failures/skips. This includes
  existing forwarding/storage, brightness journal, shared service/job notification
  ownership and actual packaged JNI smoke coverage.
- Checker framework tests use injected release sources with real preferences,
  actual NotificationManager posting/permission state and AlarmManager registration.
  They establish durable daily/no-repeat state, offline/error behavior, concurrent
  admission, permission-blocked caching/recovery, private receiver registration,
  a daily **non-wakeup ELAPSED_REALTIME** alarm, and packaged version metadata.
- Android 16's alarm dump uses symbolic `ELAPSED`; the assertion scopes to that
  alarm's own type line and daily interval. Notification permission testing uses
  AOSP's no-kill test API, gated to this exact API/build/emulator and its primary
  user. It verifies actual permission denial before exercising the checker and
  restores the grant afterward. This test mechanism is not production code.

After the suites, the actual APK's main activity was opened on this emulator.
Its production checker fetched the official HTTPS metadata without an injected
source, persisted `latest_stable=1.104.4` and
`highest_notified_stable=1.104.4`, and posted notification ID 7045 on the
`vox_component_updates` channel. A separate desktop HTTPS check returned HTTP 200,
3,372 response bytes, and stable core version 1.104.4. This confirms the live
metadata path on the emulator; no production tailnet enrollment was used.

## Evidence boundaries and separate transcription proposal

Physical Pixel/RedMagic notification behavior, real screen-off/overnight Doze,
reboot/vendor scheduling and API 26-35 devices were not tested in this change.
Non-wakeup scheduling intentionally permits delay; no precise daily-time promise
or phone-wake mechanism was introduced. 16 KiB ZIP/native alignment is distinct
from actually executing on a 16 KiB Android device.

The call-transcription feature remains a researched proposal at
[`requirements/CALL_TRANSCRIPTION_DESKTOP_PLAN.txt`](requirements/CALL_TRANSCRIPTION_DESKTOP_PLAN.txt).
Source and desktop inventory were read only. No call audio was transcribed,
model downloaded, Windows worker/task installed, companion fork changed, Proton
backup uploaded, or phone modified for that proposal.

Ignored logs: `build/update-checker-gradle.log`,
`build/update-checker-instrumentation.txt`,
`build/update-checker-full-instrumentation.txt`, and emulator logs. Generated
assets/APKs/AVD state remain ignored. The task-created emulator was stopped after
validation.

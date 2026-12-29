# Vox Automation 0.4.0 verification

Fresh local checks on October 28, 2026. Physical phone brightness behavior is
still unverified. Earlier 0.3.0 and starter validation reports remain historical.

## Artifact

- Package `dev.voxvargr.automation`, version `0.4.0`, code `6`, debug variant.
- APK: `app/build/outputs/apk/debug/app-debug.apk`, **90,111,992 bytes**.
- SHA-256: `68b296fa64a82dbd3aea89a9566da79499d4a7ebf98da413d17d24f29438b668`.
- Signing certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
- SDK `apksigner verify --verbose --print-certs` passed (v1/v2).
- SDK `zipalign -c -P 16 -v 4` passed.
- All four existing native ABIs remain packaged. The helper and its backend,
  codec, provenance reader, and process runner are present in the base DEX.

This machine's debug certificate differs from the original installation key
documented in `building.md`. This APK cannot update an original-key installation
in place. Rebuild with the original private signing backup for that use case.
No personal phone was installed, uninstalled, reset, or enrolled.

## Build and host checks

JBR 21.0.10, included Gradle 9.4.1 wrapper, SDK/build tools 36, and the configured
NDK 28.2.13676358 were used. The final command passed:

```powershell
$env:JAVA_HOME = 'F:\Android\jbr'
$env:ANDROID_HOME = 'F:\AndroidSdk'
$env:TEMP = 'F:\Vox-Automation\build\local-temp'
$env:TMP = $env:TEMP
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
```

- **74 JVM tests passed**, zero failures/errors: 39 existing tests, 23 new
  coordinator tests, six backend policy/shape fixtures, five real host subprocess
  tests, and the math-suite wrapper.
- The math wrapper runs the original **14 groups / 675,806 checks**: exact
  neutral values, noncompounding, gain vectors, floor constraints, malformed
  curves, overflow, defensive copying, and monotonicity.
- Coordinator checks include durable preparation, timeout-after-setter recovery,
  repeated-weight no-op, full metadata/default restoration with a fake backend,
  independent panel baselines/weights, partial rollback to a previous weight,
  external configuration/attribution changes, adoption, missing minimums, corrupt
  journals, changed build identity, inactive-to-active status without reapply,
  and a changed global fallback while Vox still owns the per-display output.
- Host subprocess tests verify bounded output, nonzero/nonce rejection, timeout,
  cancellation, and child termination. These are actual host child processes,
  not KernelSU acceptance tests.
- **11 existing idle-pump tests** and **32 mocked cooling-service checks** passed.
- Lint: **zero errors, 75 warnings**. Warnings include existing issues, deliberate
  hidden-platform reflection, and programmatic UI text. No lint baseline was added.
- `git diff --check` passed.

The normal native build prerequisite was **up to date**, using the existing real
source-built AAR; no replacement or stub was introduced. Fresh
`python native/verify_aar.py` passed all four ELF LOAD alignment checks (at least
16,384 bytes). AAR SHA-256:
`cb1f55e50dfde8c3061f06a3a195de7c779dd824ea35a73d542d954ecfead22e`.
The Go host/network suite was not rerun for these Java-only changes.

The original starter was safely extracted from the user's local ZIP, SHA-256
`0eabb006dd191035c9298ddaf4898608b87ad979261c47c33a4e048918a0f6d9`.
Its untouched runner uses `--release 8 -Werror`, which JDK 21 rejects because of
obsolete-option warnings. The same four original Java sources were instead
compiled with `--release 17 -Xlint:all -Werror`: both original test entry points
passed. The imported production math is also tested by Gradle.

## Isolated Android evidence

Only the newly created disposable **`emulator-5582`** was installed or operated.
It used the local Android 16 / API 36 default x86_64 image, build
`BE2A.250530.026.D1`, **4 KiB pages**. The already-connected TV was left untouched.

- **31 instrumentation tests passed** against the final APK/test APK: all 28
  existing forwarding, file-storage, and actual native JNI smoke checks, plus
  three new brightness `AtomicFile` checks.
- New storage tests use isolated app-private test directories. They prove durable
  identity/settings round trips, retention of the previous committed journal
  after an incomplete atomic write, and corrupt-journal preservation with zero
  native backend calls.
- A test-APK-only `app_process` fixture, running as UID 0, passed **28 checks**
  against the actual Android framework: complete configuration reconstruction,
  package/category corrections, color collection, learning timeout, lower/upper
  multipliers including default NaN, and XML **and ABX** parsing of synthetic
  default/per-display/global provenance. It never invokes a display setter.
- The packaged production helper ran a real read-only root `PROBE`. It discovered
  the internal physical display and returned readable diagnostics with changes
  unsupported because this emulator has no usable native brightness configuration.
  `writeSupported=false` and `restoreSupported=false` were confirmed.
- The finite helper exited; no brightness helper remained in the process list.
- The main screen was launched and visually inspected. Adaptive brightness is
  directly inside the first options panel, outside RedMagic and Work Phone sections;
  its Enable switch starts off and the weight starts Neutral.

Ignored local evidence: `build/brightness-gradle.log`,
`build/brightness-instrumentation.txt`, `build/brightness-native-fixture.txt`,
`build/brightness-emulator-probe.txt`, `build/brightness-starter-tests.json`,
`build/brightness-main.png`, `build/brightness-ui.xml`, and signature/alignment logs.

## Remaining physical acceptance

No native brightness configuration was applied to a real device. Pixel Fold
Android 17 / KernelSU support, actual direction in comparable light, continuing
native learning/manual adjustment, both physical panels and transitions,
minimum-limited dimming, and original override/default restoration require the
explicit device checks in `brightness-compatibility.md`. Exit/reboot retention
and 16 KiB Android execution also remain unverified. Automated success does not
establish those outcomes or broad OEM compatibility.

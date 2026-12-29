# Vox Automation 0.8.1 received-file notifications

Date: 2026-11-03. Package `dev.voxvargr.automation`, version 0.8.1/code 23.
Android minimum/target remain API 31/36.

## Behavior

Tapping a completed Taildrop file notification now launches Android's standard
file-opening chooser directly. It uses the same MIME type, exact content URI,
and read-only URI grant as Open in transfer history. Private inbox files use
the existing received-file provider; exported files use their saved document URI.
Each outer chooser has a full receipt identifier, so even colliding Java ID
hashes cannot retarget another notification. Receipt/save ownership, notification
channels, native transport, and file providers are unchanged.

References: [Android chooser and URI grant behavior](https://developer.android.com/reference/android/content/Intent#createChooser(android.content.Intent,%20java.lang.CharSequence))
and [Android 12 notification activity restrictions](https://developer.android.com/about/versions/12/behavior-changes-12#notification-trampolines).

## New verification

The scoped JDK 21/SDK 36/NDK 28.2 build environment was used:

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
python tests/test_idle_pump_repair.py
python tests/test_cooling_service_host.py
```

- Build and test APK assembly passed; 225 JVM tests passed without skips.
- Lint passed with zero errors and 200 warnings, unchanged from 0.8.0.
- Eleven pump regressions and 32 mocked cooling checks passed.
- Isolated API 36 `emulator-5584` and API 31 `emulator-5586`: focused
  `FileTransferStorageTest` suite passed on each, `OK (7 tests)`.
- The new regression drives real private-inbox receipt completion and Android
  notification posting for colliding IDs `Aa` and `BB`. It sends both immutable
  activity PendingIntents after both notifications post and captures the framework
  callbacks, verifying separate exact file URIs, VIEW action, MIME type, and
  read-only ClipData grants on both chooser and target intents.
- Native sources were unchanged; Gradle's real source-built native prerequisite
  was up-to-date. No new Go host suite or tailnet transfer was run.
- APK signature, package/version, 16 KiB ZIP alignment, copied artifact hash,
  and `git diff --check` passed.

The notification fixtures use isolated storage contexts. They verify notification
dispatch and intent grants, not a selected external viewer reading file bytes.
Actual phone/OEM presentation, external provider/viewer behavior, deleted files,
and revoked folder access remain physical acceptance checks. Android controls
the presentation when only one or no compatible app is installed.

## Artifact

- `F:\Vox-Automation\VoxAutomation-0.8.1-debug.apk`, 92,560,919 bytes.
- SHA-256: `0f536a224ebdb692d83089a61f7d04f6871aeb016f4caa565dec0a0e8c4d0d67`.
- Identical to `app/build/outputs/apk/debug/app-debug.apk`.
- Signing certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`,
  matching the preceding workstation-built 0.8.0 APK.

Ignored logs: `build/received-open-gradle.log`,
`build/received-open-api36-tests.log`, `build/received-open-api31-tests.log`,
`build/received-open-signature.log`, `build/received-open-pump.log`, and
`build/received-open-cooling.log`.

No physical phone installation, reset, enrollment, worker change, commit, push,
or release publication was performed. Existing unrelated work was preserved.

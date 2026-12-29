# Vox Automation 0.4.1 compatibility repair

Fresh local verification on October 28, 2026. This follows a phone diagnostic
from 0.4.0; it does not claim that 0.4.1 has run on that physical phone.

## Observed problem and scope

The supplied phone diagnostic reads both internal displays' full curves and
native minimum samples, but reports `UNKNOWN` provenance and
`Unsupported internal display store schema`. Both write/restore capability flags
are false. The reported operation is refused before native mutation.

The original error omits the rejected tag, so its exact on-device cause cannot
be established from that JSON alone. Source inspection found a concrete
compatibility omission: AOSP Android 16 QPR2 writes the independent integer
`connection-preference` field for every saved display. The 0.4.0 reader rejected
that sibling. Verified source:
[PersistentDataStore at commit 45034f0663f960d9ee5fb0a101a4732b71f6e2f4](https://android.googlesource.com/platform/frameworks/base/+/45034f0663f960d9ee5fb0a101a4732b71f6e2f4/services/core/java/com/android/server/display/PersistentDataStore.java),
declaration line 138, loading lines 825-828, and saving lines 849-851.

The repair explicitly recognizes that field without disabling schema,
ownership, metadata, mapper, or restore checks. Scalar settings cannot conceal
nested configurations. Duplicate/missing identities, duplicate containers, and
invalid user identities fail closed. The native XML loader must return at the
expected element/depth. Future unsupported schema errors include bounded,
sanitized tag paths; they omit attribute/text values.

No automation, networking, cooling, root policy, brightness weight, or state
schema was changed. The app remains `dev.voxvargr.automation`, version
**0.4.1 / code 7**, with the same signing certificate as the locally built 0.4.0.
No personal phone/TV was modified, installed, reset, or enrolled.

## Fresh validation

Normal Gradle build, test-APK build, JVM tests, and lint passed using JBR 21,
SDK/build tools 36, and the existing pinned source-built native AAR:

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
```

- **74 JVM tests passed**, zero failures/errors.
- Lint: **zero errors, 75 warnings**; no baseline or error suppression added.
- **31 Android instrumentation tests passed** on isolated `emulator-5582`
  (Android 16/API 36, x86_64, 4 KiB pages), including all existing storage/JNI
  regression tests and the private brightness journal tests.
- **132 real-framework XML/ABX/metadata fixture checks passed** as UID 0 on that
  emulator. No display setter is called by the fixture. Expanded cases cover
  full display settings including `connection-preference`, surrounding displays
  and users, per-display/global precedence, leading-zero numeric user identities,
  malformed/duplicate identities and containers, unknown brightness structures,
  nested scalar curves, invalid scalar values, stored/effective disagreement,
  and diagnostics that include schema paths without leaking field values.
- SDK `apksigner verify --verbose --print-certs` passed (v1/v2).
- SDK `zipalign -c -P 16 -v 4` passed.
- `git diff --check` passed.

Logs are ignored under `build/brightness-0.4.1-*`. Earlier pump/cooling/native
host checks and 0.4.0 results remain historical; they were not rerun for this
scoped Java parser repair. The native Gradle prerequisite was up to date.

## APK and next device check

- Canonical APK: `app/build/outputs/apk/debug/app-debug.apk`.
- Versioned delivery copy: `build/VoxAutomation-0.4.1-debug.apk`.
- Size: **89,846,279 bytes**.
- SHA-256: `4a6484ededde56649387b608da29f37d35271f6476cc29b2ea7e7657cdddc407`.
- Certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.

Install as an update to the local 0.4.0 build and run **Check status** first.
The same key allows that update to retain app data. An original-key installation
still requires its original private signing key as described in `building.md`.

This repair removes a verified parser incompatibility, but a live phone may
expose another unsupported tag or a separate provenance/restore restriction.
Global fallback, unknown ownership, or unverified mapper behavior must remain
read-only. Actual Pixel foldable application, native adaptation, and restoration
remain device-unverified until intentionally tested on that phone.

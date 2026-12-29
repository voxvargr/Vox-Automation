# Vox Automation 0.6.0 verification

Fresh local verification on 2026-10-31. This implements the optional Pixel
lighting plan using original Java code and FOSS privilege libraries. The user
then explicitly set Android 12 as the minimum; no compatibility work below API31
is required. Existing dirty source and unrelated feature work were preserved.

## Delivered artifact

- Package `dev.voxvargr.automation`, **0.6.0 / code 18**, debug.
- Android minimum **31**, target/compile **36**; Pixel ring backend needs API37.
- Canonical APK: `app/build/outputs/apk/debug/app-debug.apk`.
- Delivery copy: `VoxAutomation-0.6.0-debug.apk` in the repository root.
- Size: **93,468,784 bytes**.
- SHA-256: `239027a00584e24748dcd4bd21c775c44b36d56a5466de0ccc9ec7ca1420fcba`.
- Signing certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
  This is the workstation identity used by the preceding local builds, not the
  original-machine certificate documented in the migration's historical section.

Final signature and 16 KiB ZIP alignment checks passed. Package badging confirmed
the version, package and SDK levels. The real native source-built AAR was reused
through its normal up-to-date Gradle prerequisite; no native inputs were edited
for Pixel lighting. No physical phone was installed, reset or enrolled.

## Automated checks

JDK21, Java17, SDK/build tools36, NDK28.2.13676358 and the included Gradle wrapper:

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
python tests/test_idle_pump_repair.py
python tests/test_cooling_service_host.py
```

- **169 JVM tests passed**, zero failures/errors. This includes original-policy,
  33-look compiler, finite payload validation, identity matching, schedules,
  DND transitions, charging, rolling-budget and malformed-input checks.
- Lint: **zero errors, 183 warnings**. No lint baseline/error suppression was added.
  Warnings include existing code, newly obsolete lower-SDK guards after raising
  the app minimum, and UI/deprecation advisories.
- **11 idle-pump regressions** and **32 mocked cooling service checks** passed.
  Those host checks do not prove actual fan/pump behavior.
- Final `git diff --check` passed; pre-existing CRLF checkout advisories remain.

## Isolated emulator checks

Only exact emulator serials were installed/operated. Production phones and the
desktop transcript worker were not changed.

| Emulator | Final-package verification |
| --- | --- |
| API36 `emulator-5584`, existing project-isolated `vox_update_checker_api36` | **All 83 instrumentation tests passed**, including eight new Pixel integration cases plus existing pairing/forwarding/storage/JNI/shared-notification checks. |
| API31 `emulator-5586`, dedicated `VoxPixelApi31Compat` | **All eight Pixel integration cases passed**, validating Android12 loading, settings/UI and rejection of unsupported ring APIs. |
| API37 `emulator-5588`, dedicated `VoxPixelApi37Compat` | **Seven Pixel integration cases passed**, one expected assumption skip for the test restricted to SDK<37; no failures. |

The Pixel integration cases use actual Android preferences/content providers,
schema4/5 imports, forced-Off migration, preserved local stock recovery, explicit
forwarded source identity/removal, quiet forwarding, listener reconciliation,
panel construction and independent helper payload validation. They do not start a
privileged light helper, grant root/Shizuku, take over stock lighting or emulate
optical LED output. Provider initialization on API37 is distinct from privilege
authorization and hardware support.

Final logs are ignored local build artifacts:
`build/pixel-lights-gradle.log` and
`build/pixel-lights-api{31,36,37}-final-instrumentation.log`.
Predecessor-candidate screenshots/logs have their own hashes and are not evidence
of final APK bytes. API37 required a GPU/Vulkan-disabled emulator launch; its guest
System UI also showed an ANR during a separate UI review. Targeted tests completed
without Vox test failures; this does not establish a stable physical-phone UI.

## Remaining physical gates

Persistent lighting starts Off and requires user-recorded hardware checks scoped
to exact firmware/user/access/helper UID/ring capabilities. Nothing in this
verification pre-populates acceptance on a phone.

- Root and Shizuku lights-service authority on the real firmware/SELinux domains.
- Eight-light identity/order folded and unfolded; real color/brightness/timing.
- Finite expiry ending dark, helper/app death, immediate stop, stock restoration,
  competing lighting, and light-service restart.
- Call identity/redaction, contacts, posture/pocket, actual camera/microphone
  activity/initial state, installed Gemini transitions and package updates.
- Reboot/unlock, screen-off/Doze, background service behavior, and measured
  idle/active/overnight power use. No battery-efficiency measurement is claimed.

See [feature behavior and setup](pixel-lights.md) and
[reference provenance](pixel-light-research.md). No Git commit, push, publication
or physical-phone deployment was performed.

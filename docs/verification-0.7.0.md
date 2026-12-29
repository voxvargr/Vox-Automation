# Vox Automation 0.7.0 verification

Fresh verification on 2026-10-31. Adds optional ambient Pixel lighting and fixes
effect resubmission, finite-lease renewal and runtime diagnostics after the user
reported that only the preview worked. Existing dirty source and unrelated work
were preserved. No Git commit, push or release publication was performed.

## Final artifact and update

- Package `dev.voxvargr.automation`, **0.7.0 / code 20**, debug.
- Minimum API **31 / Android 12**, target/compile **36**; ring backend needs API37.
- Canonical APK: `app/build/outputs/apk/debug/app-debug.apk`.
- Delivery copy: `VoxAutomation-0.7.0-debug.apk`, **93,530,892 bytes**.
- SHA-256: `55027e185e43da0749f330fa42a375591c0588787c9a3c0976aa54081f085a3d`.
- Signing certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
  This matches the installed workstation-signed app and the preceding local builds.

Signature verification and 16 KiB ZIP alignment passed. The delivery copy matches
the canonical APK. The real native AAR remained the normal up-to-date build
prerequisite; this feature did not change native Go inputs. A compatible
`adb install -r` installed this APK on the user's identified Pixel, preserving
app data, notification access, pairing and the hardware-acceptance record.
No uninstall, identity reset, tailnet enrollment or desktop-worker change occurred.

## Implemented behavior

Ambient starts Off, independently of notification app choices. Its own appearance,
screen condition, quiet-hours and DND choices provide the baseline between enabled
alerts. Brightness defaults to 10 with a software maximum of 25; neither value is
a measured power percentage or a manufacturer-certified thermal limit. Shared
master, pause, Battery Saver, camera and selected posture/pocket guards still apply.
Unplugged ambient also pauses below the configured battery cutoff (default 15%);
the current UI labels that field as a notification-light cutoff.

The backend separately validates finite alerts and continuous closed ambient
loops. A finite alert can queue ambient in the hardware session. Stop/close
replace pending and active effects with black so queued ambient cannot restart
after stop. The implementation follows the documented
[MultiLightEffect queue and iteration semantics](https://developer.android.com/reference/android/hardware/lights/MultiLightEffect.Builder).
There is no CPU frame-rendering loop or permanent wake lock. Ambient does not
consume the rolling alert budget; unchanged ambient is not periodically resubmitted.
Quiet/pause boundaries use sparse wakeup alarms, exact when existing permission
allows, otherwise best effort. Hardware-stop failure remains explicitly uncertain.

## Automated checks

JDK21, Java17, SDK/build tools36 and the included Gradle wrapper:

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug --console plain
python tests/test_idle_pump_repair.py
python tests/test_cooling_service_host.py
```

- **194 JVM tests passed**, zero failures/errors. Covers ambient defaults/import,
  policy priority and guards, quiet/DND boundaries, payload limits and rejection,
  dispatch/queue-clear ordering, playback deduplication, renewal and budget bounds.
- Lint: **zero errors, 190 warnings**; no new baseline or error suppression.
- **11 idle-pump regressions** and **32 mocked cooling checks** passed.
- Final `git diff --check` passed. Checkout line-ending advisories are separate.
- API36 isolated `vox_update_checker_api36`: **all 91 instrumentation tests passed**.
- API37 isolated `VoxPixelApi37Compat`: **15 passed, one expected SDK<37 assumption
  skip**, zero failures (runner reports 16 discovered).

Eight runtime regressions cover screen gating, explicit source selection,
unchanged battery callbacks, ambient override/return and budget independence,
unknown camera guard stopping ambient, ambient-only posture-sensor demand and
truthful failed-stop state. Emulator output is mocked at the light-output boundary;
it does not establish physical illumination. API31 was tested for 0.6.0 and was
not rerun for this revision. No instrumentation fixtures ran on the user's phone.
Ignored local logs: `build/pixel-070-gradle.log`,
`build/pixel-070-api36-final.log`, `build/pixel-070-api37-final.log`.

## Physical-device checks and their scope

The user authorized connection to the supplied wireless-debugging endpoint.
Device identity was verified as **Google Pixel 11 Pro Fold**, Android17/API37,
fingerprint `google/yogi/yogi:17/CD1A.261005.003/16262255:user/release-keys`, root UID0.
The earlier installed 0.6.0 bytes matched the documented artifact. Notification
access and helper connectivity were available; no notification apps or rules had
been selected and the screen-on gate was active. A temporary synthetic source
exercised the normal notification path, after which the user confirmed visible
light operation. This confirmation concerns ordinary lighting, not measured
ambient brightness, color or power.

Protected debug-only probes used a nonce and reversible journal for a temporary
`com.android.shell` source and ambient settings. They never selected personal apps
or copied private notification/contact identities. The synthetic notification had
an exact owned tag; cleanup cancelled only that notification.

- Candidate `61f74d186a46ab8dc2642f75917adb5c4d86c4d61f9fca23cc2cb229ce4941ac`
  remained ambient-active through **63 seconds screen-off without ADB polling**,
  with unchanged apply timestamp and unchanged alert budget. A synthetic alert
  took priority and ambient returned after dismissal. Deliberately stopping the
  dedicated helper triggered bounded recovery. This longer observation preceded
  final camera/sensor cleanup and diagnostic fixes; it is not final-byte evidence.
- Final **55027e...f085a3d** APK repeated a short screen-off interval without
  resubmission, dedicated-helper recovery and cleanup. A separate unique synthetic
  notification then confirmed the normal listener path: pending count 1,
  `submitted_with_ambient_fallback`, ambient inactive/queued during the alert;
  dismissal produced pending count 0 and `ambient_submitted`/ambient active.
  No hardware-stop uncertainty was reported. The first immediate synthetic poll
  had not observed preemption; the distinct rerun supplied the stated evidence.
- Final cleanup confirmed ambient restored **Off**, temporary source absent,
  restore journal absent and **zero** owned synthetic notifications remaining.
  Other configured choices were preserved; the user can now choose ambient's look.

Local logs: `build/pixel-070-physical.log`,
`build/pixel-070-physical-final.log`, `build/pixel-070-preemption-final.log`.
These establish controller/native submission and lifecycle observations on real
firmware. They do not independently observe rear LEDs or prove autonomous return
at natural alert expiry while the CPU is fully asleep.

## Remaining acceptance

Actual ambient color/order/brightness, natural queued return during deep sleep,
overnight Doze and power/thermal measurements remain unmeasured. Reboot/unlock,
quiet-hour wakeup timing, physical posture/camera/microphone/Gemini transitions,
stock restoration under competing changes, and the Shizuku hardware path need
their own acceptance. The software brightness cap is not a hardware safety rating.
See [setup and behavior](pixel-lights.md) and
[reference provenance](pixel-light-research.md).

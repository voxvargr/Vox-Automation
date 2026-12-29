# Places vibrate mode - 0.9.9/code 34

## Setup and behavior

Expand **Places**. Add Home, Work or Quiet locations using the current location
or the existing map picker. Choose **Vibrate here** for each desired place, then
enable **Vibrate at selected places**. The master starts Off. Existing Home and
Work places stay unselected; new Quiet places start selected.

This setting is independent of the original Home/night/work profiles. Arrival
sets Android's ringer mode to vibrate, silencing ringtone, notification and
system sounds. It never changes alarm settings, media or in-call audio.
Notifications still need their own vibration enabled;
Android's vibrate mode does not force a silent channel to vibrate. Alarm apps
retain their own vibration behavior.

The user explicitly selected **normal Vibrate; keep alarms audible** on
2026-12-06. Direct alarm-volume/mute experiments were discarded: the tested
Android 12 and 16 builds enforce a minimum alarm index of 1 and reject direct
alarm mute. A DND alarm restriction can also suppress ordinary notification
vibration. The final implementation contains no alarm writes or DND rule.

Grant precise location and **Allow all the time** for automatic background entry
and exit. **Sound control access** opens Android's Do Not Disturb access settings
if the firmware blocks sound-mode changes. Vox does not create a DND rule or set
the global interruption filter. It uses the existing proximity alerts and finite
location refresh service, with no new polling service.

The first entry durably records the original ringer mode before
changing Android audio. Overlapping selected places share that record. Leaving
the last selected place, disabling the master, deselecting the last active place,
removing it or importing new places restores the saved settings. A manual change
to a setting that no longer equals Vox's applied value is preserved on release.
While still inside, later place/profile/runtime events reapply vibrate mode.
An unfinished or denied restore retains its record for a later retry. The original
sound profiles cannot overwrite the restore in the same event. Existing screen
timeout and Truck media behavior remain active; a Truck connection cannot save a
temporary muted notification index and reapply it after quiet mode ends.

Partial Wi-Fi scans preserve an unresolved nearby selected place's prior state
and keep the finite GPS fallback available. A distant matched place can establish
exit. This avoids interpreting missing scan results as a definitive boundary.

Settings exports use schema 6 and include the master and per-place selection.
Schemas 1-5 remain accepted with the new master Off and old Home/Work places
unselected. The sound recovery record is phone-local runtime data and is never
included in portable settings.

## Fresh validation

Fresh Windows/JDK 21 checks on 2026-12-06:

- Debug APK, instrumentation APK, JVM tests and lint tasks passed. **263 JVM
  tests passed**, including 14 sound-ownership/recovery cases and four Place
  JSON compatibility cases. Lint: **0 errors, 224 warnings**.
- Fresh isolated API 31 `emulator-5624` and API 36 `emulator-5626`: **22 tests
  passed on each**, zero failures/skips. Each run includes 11 new Places tests
  and 11 existing Pixel-light/settings integration tests. Synthetic place flags
  and real Android audio verify ring/notification/system silence, preserved
  media and alarm volume/mute state, overlaps, last-exit/disable/remove restores,
  enabled legacy profile precedence, Truck snapshots, stale events, partial
  Wi-Fi evidence, schema 6 and older schema 5 import defaults.
- API 31 Places UI and Quiet map selection inspected. Final explanatory text
  correctly says media and alarms stay unchanged. Master remains Off by default.
  Screenshots: `build/place-sound-0.9.9-api31-places-final.png` and
  `build/place-sound-0.9.9-api31-quiet-map.png`.
- Final APK signature, ZIP CRC, four ABI payloads and 16 KiB ZIP alignment passed.
  The actual local 0.9.8 APK and new APK share signer SHA-256
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
- Existing source-built native bridge was reused by Gradle's up-to-date task;
  no native source or pins changed. Metadata remains Tailscale v1.104.7,
  Go 1.27.4, NDK 28.2.13676358 and minimum ELF alignment 16384.

Artifact: `F:\Vox-Automation\VoxAutomation-0.9.9-debug.apk`, **94,799,489 bytes**.
Its hash matches `app/build/outputs/apk/debug/app-debug.apk`:

```text
f69eeb46c267cca391748bf2853f0d5d18175950d0c46cfbab74de3f7c19afcb
```

Final logs are under `build/place-sound-0.9.9-gradle-final.log` and
`build/place-sound-0.9.9-api{31,36}-tests-final.log`. Earlier development logs
include the discarded alarm-muting experiments and are not final acceptance.
Both task-owned emulators were stopped after verification. No physical phone
installation, data reset, enrollment, commit, push or release publication occurred.

## Remaining physical acceptance

An emulator cannot establish actual phone vibration, audible output,
background arrival latency, Doze or reboot recovery. Check entry and exit with
the feature enabled on each intended phone. App channels that play audio as
media retain Android's own behavior. No physical phone update or reset
is part of this source/build change.

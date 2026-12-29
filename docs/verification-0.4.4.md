# Vox Automation 0.4.4 notification consolidation

Fresh local checks on October 28, 2026. The user requested saving the APK at the
repository root and explicitly prohibited phone installation. Only the existing
isolated project emulator was installed/operated. No physical phone or TV was
changed, and no release was published.

## Result and artifact

- Package `dev.voxvargr.automation`, **0.4.4 / code 10**, debug.
- Requested delivery: **`VoxAutomation-0.4.4-debug.apk`** at the repository root.
- Canonical build: `app/build/outputs/apk/debug/app-debug.apk`.
- Both copies: **90,150,772 bytes**, matching SHA-256:
  `0db684ebbfd7f982c2f8cded08c415270a7dbc9015787b9482cadc91a09a4d8e`.
- Certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
  This matches the locally built 0.4.0-0.4.3 signing identity; it differs from
  the original-machine identity in `building.md`.
- SDK `apksigner` verification passed (v1/v2); 16 KiB APK ZIP alignment passed.
- Manifest checked: minimum API 23, target/compile API 36, same package ID.

Persistent services and outgoing transfer jobs now share one notification ID and
one silent channel. Forwarded notification events, received-file alerts, and
dashcam reminders retain separate identities and existing behavior. The new
settings button opens Android's controls for only **Ongoing activity**. Android's
internal foreground notification requirement remains; no root hiding workaround
or framework modification was added. See [behavior and lifecycle limits](ongoing-notification.md).

## Build and host results

JBR 21 at `F:\Android\jbr`, SDK/build tools 36 at `F:\AndroidSdk`, the included
Gradle wrapper, and the existing pinned real native bridge were used:

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
python tests/test_idle_pump_repair.py
python tests/test_cooling_service_host.py
```

- **94 JVM tests passed**, zero failures/errors/skips.
- **11 idle-pump regressions passed**.
- **32 mocked cooling-service checks passed**; the harness uses a minimal
  notification collaborator mock and does not establish Android notification behavior.
- Lint: **zero errors, 89 warnings**; no new baseline or error suppression.
- `git diff --check` passed. Existing brightness/concurrent source work was retained.
- Native source/build prerequisite was unchanged and up to date; Go host/network
  tests were not rerun for this Java-only change.

## Actual Android framework checks

**42 instrumentation tests passed** on the dedicated **`emulator-5582`**,
Android 16/API 36 x86_64, build `BE2A.250530.026.D1`, **4 KiB pages**.
This includes the existing forwarding/file storage, brightness journal, and
actual packaged JNI smoke tests. No fixture ran on a personal device.

The **11 new notification tests** also passed as a focused suite. Hardware-free,
unexported debug fixture services and a visible debug activity exercised actual
foreground-service and user-initiated JobScheduler ownership:

- Two/three services produce exactly one status card with combined content.
- Both stop orders, repeated starts, live updates, mixed teardown, last-owner
  removal, and a new service session preserve correct aggregate content.
- Finishing a UIDT job preserves an active service's card; stopping a service
  preserves the remaining job's card.
- Concurrent UIDT jobs share one card and finish independently.
- Actual `JobScheduler.cancel()` callbacks remove the correct owner despite
  receiving new Parcelable parameter instances, including the last owner.
- Queued progress followed immediately by completion does not recreate a card.
- Late worker callbacks from an old run cannot update/finish a replacement job
  with the same ID.

Early instrumentation exposed a test permission-identity problem, then Android's
notification update rate limit. Tests now use the real foreground app UID, and
ordinary aggregate updates are coalesced to at most twice per second. The final
focused and full suites both passed after those corrections.

The channel-settings UI, physical Pixel/RedMagic notification shade, root access,
reboot/Doze/vendor process management, and broad OEM behavior were not tested in
this task. The feature does not change brightness or its previous physical
acceptance record. A killed process can leave detached job status until its next
startup; startup cleanup is implemented, while no cleanup is promised during
process death. Actual 16 KiB Android execution remains untested.

Ignored logs: `build/notifications-gradle.log`,
`build/notifications-instrumentation.txt`,
`build/notifications-full-instrumentation.txt`, and signature/alignment logs.
Generated APKs remain ignored and were not committed or published.

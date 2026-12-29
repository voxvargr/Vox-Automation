# Vox Automation 0.5.4 verification

Validated locally October 29, 2026. This changes notification pairing only;
physical phone pairing and OEM background behavior remain separate checks.

## Artifact

- Package `dev.voxvargr.automation`, version `0.5.4`, code `16`.
- APK: `F:\Vox-Automation\VoxAutomation-0.5.4-debug.apk`.
- Size: `90,410,863` bytes.
- SHA-256: `6f50af029863849fa018b81705e09efe5c590ca64773e35837d26ed76c924c67`.
- Debug certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
  This matches the workstation's documented 0.5.2/0.5.3 artifacts, rather than
  the original migration record's private release certificate.
- `aapt2` confirmed version/code, minimum API 23 and target API 36.
- `apksigner verify --verbose --print-certs` and
  `zipalign -c -P 16 4` passed. The root copy matched the build output's hash.

## Resulting flow

Choose Sender on one device and Receiver on the other. Either side can choose
**Choose Tailscale device and pair**, then select any visible tailnet device.
The selected device must run compatible Vox, be reachable, and have the opposite
role. It displays a **Device pairing requests** notification containing the
WhoIs-authenticated device name; review shows StableID and both roles.
Approval completes automatically on the requester. There is no invitation copy
or manual completion button. Existing approved event-protocol-1 pairs survive.

Pairing does not enable forwarding, choose source apps, or change schedules.
The standalone Tailscale installation and Vox's embedded node on one phone
remain different peers. The picker includes both if both are visible; a
non-Vox target returns an explanation rather than reporting success.

Requests bind both installation identities, local and remote StableIDs, roles,
configuration, an exact request UUID and a private 256-bit temporary credential.
They expire after ten minutes. Approval mints a separate permanent credential.
Wrong-target attempts preserve the active pair; approving a replacement cancels
unsent events instead of redirecting them. Duplicate/lost-response retries reuse
the request, and stale/declined/expired/mismatched responses cannot authorize it.

HTTP waits run outside the pairing monitor. Response commits recheck state
inside the SQLite transaction. A finite session holds the node through the
approval-result poll even with forwarding Off; losing the foreground service
closes a connection used only by background/setup/pairing demands. Manual
transfer demands retain their independent lifecycle.

The approval activity is nonexported and uses immutable request-specific
PendingIntents. Pairing notices have their own category and ID, with timeout and
dismissal suppression; they do not reuse or clear the shared ongoing status.
Selecting a role requests Android posting permission when needed. If permission
or the category is blocked, the pending request remains reviewable inside Vox.

## Fresh automated checks

Used JDK 21, SDK 36, NDK 28.2.13676358, the included wrapper, and the actual
source-built native bridge:

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug --console=plain
```

- JVM: **118 passed**, no failures, errors or skips.
- Lint: **zero errors, 96 warnings**, without a new baseline.
- Debug application and instrumentation APKs assembled successfully.
- Native host: **14 bridge tests passed**, including actual isolated two-node
  tsnet/WhoIs requests with spoofed body fields and the existing 128 MiB transfer.
- Patched Taildrop adapter: **6 tests passed** in a fresh uncached run.
- Real AAR includes all four ABIs with ELF LOAD alignment at least 16 KiB and
  31 dependency license sets. AAR SHA-256:
  `ef0d5291175a4fdb59dd62d5ff6c61762c003e6fb0fde1b7355668e2ca1e19bc`.
- Existing pump regression: **11 passed**; mocked cooling service: **32 passed**.
- Scoped and final `git diff --check` passed.

An isolated, freshly wiped API 36 x86_64 AVD, `vox_update_checker_api36`, was
started on **emulator-5584**. Both installs and the instrumentation command used
that exact serial; the connected TiVo target was not operated.

```powershell
adb -s emulator-5584 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5584 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5584 shell am instrument -w -r dev.voxvargr.automation.test/androidx.test.runner.AndroidJUnitRunner
```

**All 63 instrumentation tests passed**, including:

- Nine new direct-pairing cases with real Android encrypted SQLite and two
  injected coordinators: either initiator, explicit approval, preserving an old
  pair on a wrong target, opposite-role/local-identity prerequisites, stale and
  declined actions, credential/peer/installation binding, lost initial response,
  expiry/role/identity invalidation, and responsive getters during a blocked
  response followed by a role change.
- Four new real-framework notification cases: category/ID independence from
  ongoing activity, private activity plus immutable exact-request intents,
  dismissal staying dismissed while new requests can alert, expiry and cleanup.
- The existing storage/migration, forwarding, native JNI smoke, shared ongoing
  notification, call-transcript storage and update-checker regressions.

The new main-screen role/pairing controls were also opened on that emulator and
the Sender layout visually inspected at 320 by 640. Local logs and screenshots
are ignored under `build/`. The test emulator was shut down after checking.

## Remaining acceptance

No physical phone was installed, reset, unenrolled or paired, and no production
tailnet or worker configuration was changed. The injected Android protocol tests
and separate real host transport tests do not establish a physical phone-to-phone
approval round trip. Install a compatible update on both intended phones, then
check approval, automatic completion, rejection, notification permissions,
forwarded test delivery, Wi-Fi/cellular changes, screen-off/Doze and OEM service
handling. Actual ARM/16 KiB execution remains distinct from alignment checks.

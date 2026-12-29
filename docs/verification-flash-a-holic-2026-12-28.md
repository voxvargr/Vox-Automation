# Flash-a-holic verification — 0.10.0-alpha1 / code 39

Implementation began December 28, 2026 and final checks completed December 29.
This record covers the built alpha, not complete Swift Backup replacement or
physical rooted-device/ROM acceptance. The [coverage guide](flash-a-holic.md)
and [accepted clarifications](requirements/FLASH_A_HOLIC_SCOPE_2026-12-29.md)
describe the actual scope.

## Saved artifact

- `F:\Vox-Automation\VoxAutomation-0.10.0-alpha1-debug.apk`
- Package `dev.voxvargr.automation`; version `0.10.0-alpha1`, code `39`.
- Android 12/API 31 minimum; compile/target API 36.
- Size: **96,401,090 bytes**.
- SHA-256: `bce685992ca08691b2fcbf8eb61710a5ea2bf314006c44f947a1a90aeec4d541`.
- APK v2 signature verified. Certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
  This matches the actual saved local 0.9.11 APK. It does not establish what key
  is installed on either personal phone; an older original-key installation
  requires the matching original key for an in-place update.
- All ZIP CRCs, four native ABIs and 16 KiB ZIP alignment checked. Saved and
  build-output APK hashes match. APK/build/private backup output remains ignored.

## Fresh checks

| Check | Result | Local evidence |
| --- | --- | --- |
| JVM suite | 300 passed, zero failures/errors; includes 30 Flash archive/policy/module/tar checks | `app/build/test-results/testDebugUnitTest/` |
| App and instrumentation APK assembly | Passed | `build/flash-final-validation.log` |
| Android lint | Zero errors, 240 warnings | `app/build/reports/lint-results-debug.xml` |
| Android 16 / API 36 core suite | 20 passed | `build/flash-core-api36-final.txt` |
| Android 12 / API 31 core suite | 20 passed | `build/flash-core-api31-final.txt` |
| Existing ongoing-notification suite, API 36 | 20 passed | `build/flash-notification-recheck.txt` |
| Isolated full API 31 AVD factory reset | Prepare and recover stages each passed | `build/flash-factory31-prepare.txt`, `build/flash-factory31-recover.txt` |
| Offline Python recovery suite | 8 passed | `tests/test_flash_recovery.py` |
| Existing idle-pump regression | 11 passed | `tests/test_idle_pump_repair.py` |
| Existing cooling-service host checks | 32 mocked checks passed | `tests/test_cooling_service_host.py` |

The 20-test core suite is seven FlashAndroidTest, five FlashRootFixtureTest, one
FlashUiTest and seven existing FileTransferStorageTest checks. The root fixtures
ran on both task-owned AVDs with `flash_rootfixture=true`, rather than being skipped.
They use a thread-confined shell-root seam and a tiny task-owned fixture package;
this does not test the production Magisk/KernelSU/APatch permission path.

Coverage includes:

- Portable settings restore only the selected values; actual PM package/signer
  capture, installed label/actual provider-owner discovery, read-only provider
  confinement, locally wrapped schedule passwords and interrupted journal blocking.
- Whole private capture retains unfamiliar top-level model files while avoiding
  duplicate granular folders. Real SQLite WAL data survives selective same-build
  restore and passes SQLite integrity verification; destination UID and SELinux
  handling are checked. A changed ROM fingerprint blocks raw automatic restore.
- Real base/split APK reinstall through Package Manager sessions, followed by
  installed version/signer/split checks.
- Injected failure after a private-directory swap blocks further restore work and
  recovers the validated before-image. Old import selections cannot authorize a
  different archive or its module exports.
- An exact cached original module ZIP is saved without framework identification.
  A changed installed version is not substituted; missing original installer is
  recorded as a failure even when installed files are preserved separately.
- Final main-screen placement, all eleven subsections and expansion persistence.
- Existing encrypted transfer receipts, ambiguous interruption retry copies,
  failed storage admission, exact incoming-file notices and sibling ownership.
  These are storage/state tests, not a live interrupted network-transfer test.

No global lint baseline was introduced. QUERY_ALL_PACKAGES has a narrowly
justified manifest annotation for root backup inventory. A deprecated Android API
warning remains; build/lint success does not mean a warning-free repository.

## Recovery and exact-release evidence

An Android-produced `.vfa` was independently authenticated, verified and extracted
on Windows with `tools/flash-recovery.py`. Wrong password, truncated data and
modified ciphertext were rejected. Eight maintained Python tests cover the
portable format using the isolated optional FOSS `cryptography==51.0.1` dependency.

The API 31 recovery fixture saved portable settings and an old Keystore-bound
marker, copied the archive outside the app, then shut down and relaunched only
the verified task-owned AVD with **`-wipe-data`**. The app was absent after reset.
After fresh APK installation, the password alone restored the portable setting;
the old Keystore marker was absent. This is an actual isolated emulator factory
reset, not just app-data clear. It proves that portable settings do not require
the old device key, not full rooted physical-phone migration. An earlier API 36
fixture additionally passed recovery around app-data clear.

The actual Java module downloader fetched the unchanged original ACC
`v2023.10.16` / version code `202310160` from its declared public GitHub metadata.
The 206,783-byte ZIP had SHA-256
`fe071f77a6300f1c14aee1ffc8e22452e448635a7a40e6d97480f3b44fb8c795`.
An expected version-code mismatch was rejected without installing or substituting
another version. Evidence: `build/flash-live-module-check.txt`. Exact metadata,
ZIP path/size/CRC validation and available publisher digests supplement recorded
SHA-256; they do not certify universal kernel/root-manager compatibility.

Two defects discovered during testing were corrected before final core runs:
APK split restoration now uses `pm install-create` / `install-write` /
`install-commit` instead of the unsupported shell `install-multiple` command;
uncertain root operations retain a blocking journal and require reboot before
recovery. The existing notification fixture also needed a narrow test-only fix:
Android 16 creates its own autogroup summary on the ongoing channel. The fixture
now ignores OS group-summary notices while retaining all actual Vox child-notice
assertions. The separate 20-test notification recheck passed; production ongoing
notification behavior was not changed for this correction.

## Reproduction on isolated emulators

Use JDK 21 and the included wrapper, SDK 36 and NDK 28.2.13676358:

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
.\.tools\flash-recovery-venv\Scripts\python.exe tests/test_flash_recovery.py
python tests/test_idle_pump_repair.py
python tests/test_cooling_service_host.py
```

For the Android core suite, create a separate AOSP API 31 or 36 task AVD, build the
tiny base/split fixtures with `tools/build-flash-test-fixture.ps1`, install only on
that explicitly selected emulator, then run:

```powershell
# TASK_AVD_SERIAL must identify the isolated emulator, never a personal phone.
adb -s TASK_AVD_SERIAL shell am instrument -w -r -e flash_rootfixture true -e class dev.voxvargr.automation.FlashAndroidTest,dev.voxvargr.automation.FlashRootFixtureTest,dev.voxvargr.automation.FlashUiTest,dev.voxvargr.automation.FileTransferStorageTest dev.voxvargr.automation.test/androidx.test.runner.AndroidJUnitRunner
adb -s TASK_AVD_SERIAL shell am instrument -w -r -e class dev.voxvargr.automation.OngoingNotificationTest dev.voxvargr.automation.test/androidx.test.runner.AndroidJUnitRunner
```

The destructive reset fixture belongs only on an explicitly disposable task AVD.
Its prepare stage creates the archive that must be copied out before wiping;
recover requires that archive on the newly installed application.

## Remaining acceptance and feature limits

- Real su authorization, same-ROM physical restore, actual cross-ROM migration,
  factory reset on hardware, module boot compatibility, reboot/Doze scheduling
  and live interrupted peer-transfer acceptance remain unverified.
- The existing transfer subsystem still has a 2 GiB file/staging ceiling. Large
  archives require local/provider export; chunked remote backup is absent.
- Taildrop acceptance does not prove a destination checksum. Export/reopen and
  selected-copy SHA-256 comparison are implemented; authenticated peer receipts,
  direct remote browsing and automatic preferred-peer background sends are absent.
  Local copies are never automatically deleted; retention is advisory/manual.
- There is no incremental/deduplicated backup or pre-module-update interception.
  Exact originals are exportable for manual root-manager installation.
- Provider, Wi-Fi/Bluetooth, root policy, LSPosed, unknown whole-app snapshots and
  cross-ROM system data are preserved as raw/manual recovery components, not
  blind portable replay. Live system/provider snapshots cannot guarantee database
  consistency. Boot partitions and non-exportable key-bound state are excluded.
- Functional AI/transcription/call-screening/forwarding/module-boot tests remain
  manual actions in the verification report. File restore never claims they ran.

## Preservation and environment

The starting checkout was `7544e7e2f55f3ae25a088fce7693f18fa818ff01`, source
0.9.13/code 38, with 256 dirty/untracked entries. Scoped before-images under
`build/backups/flash-a-holic-20261228-173658/` were verified before edits;
unrelated concurrent work was retained. Generated artifacts/logs/dependencies and
private backup material stay ignored. No commit, push or release publication.

Dedicated AVDs were `VoxFlashApi36_20261228` / `emulator-5590` under
`build/flash-avd/` and `VoxFlashApi31_20261229` / `emulator-5584` under
`build/flash-avd31/`. They were the only attached devices used. No personal phone
was installed, reset, rooted or enrolled. The pinned source-built native AAR was
reused unchanged: Tailscale v1.104.7, Go 1.27.4, four ABIs, SHA-256
`9fccccca18217bb4addb92f894546894d7afec759fdd5a6f1b9cf3fe0c6f1de7`.
No other ecosystem source, native pins, production desktop helpers,
Hermes/Goose/AutoDev/LM Studio settings or inference reservation was changed.

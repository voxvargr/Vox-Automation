# Vox Automation 0.9.6 embedded Tailscale update

November 16, 2026. Version 0.9.6/code 31, package
`dev.voxvargr.automation`; Android 12/API 31 minimum and compile/target SDK 36.

The source-built native AAR, Android APK, host checks and isolated-emulator
in-place update checks below passed. No physical phone was installed or changed.

## Scope

- Update embedded Tailscale from 1.104.2 to 1.104.7 and its stock Go build
  toolchain from 1.27.3 to 1.27.4.
- Retain the real source-built gomobile bridge, all four native ABIs, dependency
  notices, 16 KiB ELF alignment and the version-pinned Taildrop adapter.
- Prepare the complete authenticated upstream tree when its module version,
  checksum or original go.mod provenance changes. A failed staging copy leaves
  the previous tree intact; failed activation restores it. Both native entry
  points use this helper, avoiding mixed old/new source after a version bump.
- Verify each AAR library's actual Go build information before writing metadata:
  Go 1.27.4, Tailscale v1.104.7 and the compiled-out log-upload tag are required.
  Running the new verifier against the old AAR failed at its Go 1.27.3 payload
  as expected; the old artifact could not be relabeled as the new build.
- Remove the unpinned `gobind@latest` side effect of `gomobile init`. The build
  creates the required working directory directly and verifies both binding
  tools' compiled module/compiler versions against go.mod before using them.
  The new guard rejected the previously overwritten latest gobind as expected.
  The initial packaging attempt was intentionally stopped to correct this
  pre-existing build issue; it is not a final artifact or test failure.
- Preserve node identity/state, private storage, pairing, notification forwarding,
  file transfers, call transcription and AI Chat contracts.
- The existing Tailscale release checker stays advisory-only. No self-updater,
  external Tailscale APK, standalone daemon or automatic installation is added.

Upstream release references: [Tailscale changelog](https://tailscale.com/changelog),
[Tailscale 1.104.7 source](https://github.com/tailscale/tailscale/tree/v1.104.7),
[Go release history](https://go.dev/doc/devel/release).

## Fresh checks

- Source preparation regressions: 12 cases, 10 passed and two skipped because
  this Windows account cannot create privileged symlinks. Real Windows junction
  refusal (including the older-Python fallback), staging-copy failure, activation
  rollback, obsolete-file removal and provenance reuse/change checks passed.
- Existing idle-pump regressions: 11 passed; cooling-service host checks:
  32 passed with Android collaborators mocked.
- Independent review compared official 1.104.2/1.104.7 source: the four patched
  Taildrop files are byte-identical and the unchanged adapter applies to 1.104.7.
  Vox does not use the changed optional SSH APIs or new opt-in IPN suspend flag.
  Stock Go 1.27.4 includes the relevant TLS ClientHello correction, so the
  existing stock-toolchain/no-tailscale_go policy is retained.
- Independent state-retention review found unchanged upstream persisted store
  keys, prefs/profiles, production persist/key types and tsnet startup/auth
  recovery code. Vox retains its node directory, Keystore alias, database schema
  and completed migration marker. No 0.9.6-specific reset or re-enrollment path
  was added. Same-package/same-signer in-place updates remain the delivery contract.
- Native bridge and patched-upstream Taildrop host tests passed. The first fresh
  run completed in 14.390 seconds and 0.307 seconds respectively; the final
  rebuild reused these successful results after the build-tool-only correction.
  This includes actual two-node isolated test-coordinator/DERP transport for
  notifications, Taildrop, call requests, AI Chat and authenticated peer binding.
- `go mod verify`: all modules verified. Independent review found exactly nine
  transitive dependency version changes matching upstream, no new/removed module
  paths, and 18 replaced checksum lines matching upstream's go.sum.
- Native AAR source build passed for arm64-v8a, armeabi-v7a, x86 and x86_64.
  Both binding tools verified as the pinned x/mobile revision built with Go
  1.27.4. All four AAR libraries verified actual Go 1.27.4/Tailscale v1.104.7
  build information, compiled-out log uploads and at least 16 KiB ELF alignment.
  Notices contain 31 dependency/runtime license sets.
- Clean Android debug/instrumentation APK build, all 242 JVM tests (zero skips),
  and lint passed. Lint has zero errors and 221 warnings, unchanged in count from
  the 0.9.5 record. Final build: 82 tasks executed, 12 minutes.
- Isolated API 36 emulator-5600: 37 passed, zero failures/skips. API 31
  emulator-5602: 36 passed, zero failures, one expected assumption skip for the
  advisory permission-Binder fixture that is explicitly pinned to API 36.
  Both runners report `OK (37 tests)`. Suites cover real native JNI startup,
  release advisory, file storage, durable connection receipts and direct pairing.
- Both emulators were first installed with the actual local 0.9.5/code 30 APK;
  its real-native baseline smoke passed on each. An `install -r` update to the
  final 0.9.6/code 31 APK retained synthetic no_backup-file and shared-preferences
  sentinel hashes byte-for-byte. This proves synthetic private-data retention,
  not a live enrolled phone's login validity. Native smoke verified version
  1.104.7, receive-Off, an HTTPS interactive authorization page without enrollment,
  and orderly close/restart against retained test state.
- Both emulator images use 4 KiB pages. Both task-owned emulator processes were
  shut down and the device list was empty afterward. No real-tailnet enrollment,
  phone reset/install, desktop-helper/Hermes/AutoDev/LM Studio configuration,
  commit/push or release publication occurred.
- Final APK signature, signing-certificate continuity with the actual local
  0.9.5 APK, 16 KiB ZIP alignment, package/version/API levels and delivery-copy
  hash passed. Current certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
- The final APK's four native libraries independently report Go 1.27.4,
  Tailscale v1.104.7 and ts_omit_logtail. AAR bytes match AGP's merged inputs;
  APK bytes match its stripped outputs. The first direct AAR/APK byte comparison
  was corrected to account for AGP's normal debug-symbol stripping. Bundled
  version metadata/AAR hash and updated notices also match the final build.
- Independent source reviews found no actionable issues. Scoped changes were
  checked against task-local pre-edit snapshots; unrelated dirty work was
  preserved. `git diff --check` passed (normal checkout line-ending notices).

## Artifact

`F:\Vox-Automation\VoxAutomation-0.9.6-debug.apk`: **94,761,701 bytes**.
SHA-256: `8ed1af1a6108b560ede0373c9877887ca2e434f489d6c16ca69a00846ee68721`.
The delivery copy matches `app/build/outputs/apk/debug/app-debug.apk`.
Native AAR SHA-256:
`c5508099bd6ef7ad2da230fa1391f4dcba2fd725eb4606718309993f91971bc3`.

Final Windows reproduction (the process-local parallelism limit keeps four
simultaneous architecture builds within available memory):

```powershell
. .\.tools\local-build-env.ps1
$env:GOFLAGS = '-p=2'
.\gradlew.bat :app:clean :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug --max-workers=2
python tests/test_prepare_upstream.py
python tests/test_idle_pump_repair.py
python tests/test_cooling_service_host.py
```

Task logs/artifact metadata are ignored under `build/tailscale-0.9.6-*`.
The emulator summary and per-API instrumentation logs record all results. The
summary parser was corrected to include Android's assumption-skip status (-4);
the API 31 final count is 36 passed plus one expected skip, without a test rerun.
The initial intentionally interrupted build is retained separately as
`build/tailscale-0.9.6-gradle-initial.log`. Windows was built and executed;
the Linux bootstrap received syntax/source review, not a Linux build.

## Remaining acceptance limits

Host and isolated-emulator checks do not establish physical-phone installation,
stock-client interoperability, actual OEM background survival, network switching,
unattended Doze behavior or overnight battery use. Physical-device acceptance and
any delivery, installation or publication must be recorded separately if performed.

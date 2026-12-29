# Vox Automation 0.9.0 verification

Implementation and checks began November 6, 2026. Version 0.9.0/code 25 retains
package `dev.voxvargr.automation`, Android 12 minimum, SDK 36 and the existing
signing configuration. The original dirty checkout was retained; a pre-change
tracked diff/status snapshot is under ignored `.tools/ai-chat-baseline-20261106/`.
Final comparison preserved all 26 unrelated pre-existing tracked diff sections
byte-for-byte. No user work was cleaned, reverted, committed or moved.

## Current evidence boundary

The AutoDev inference reservation was occupied when implementation started.
No real model request, load/unload, LM Studio reconfiguration, Hermes mutation,
production helper installation or physical-phone installation has been performed.
Tests use isolated fake model/HTTP services and temporary coordination markers.

## Fresh build and automated checks

- **241 JVM tests passed**, including nine new chat protocol cases.
- **52 PC-helper tests passed** against fake identities, model/HTTP/research
  services and temporary reservations. These include durable admission/ownership,
  restart and uncertain-cancel recovery, occupied foreign marker with zero model
  calls, queued-turn history, fresh image/document followups and source references.
  Real Windows parser tests enforce the 512 MiB job memory limit and verify
  timeouts, cancellation, bounded output and fail-closed limit setup.
- Pinned Go full bridge and patched Taildrop suites passed; the focused Chat
  suite separately passed. Tests include a real isolated tsnet coordinator/peers,
  route/identity/FD/hash/fragmentation/cancellation behavior, not a production tailnet.
- **11 idle-pump regressions and 32 mocked cooling service checks passed**.
- Debug APK and instrumentation APK built. Android lint passed with **zero
  errors and 220 warnings** (prior 0.8.2 report: 200 warnings); no baseline or
  new lint error suppression was added. `git diff --check` passed.
- Helper `pip check`, CLI help and Python compilation passed. A pinned pypdf 6
  deprecation warning concerns its effective legacy decompression limit; pypdf 7
  is excluded. This warning is not an inference or document-quality result.

Reproduction: dot-source `.tools/local-build-env.ps1`, run `native/build.ps1`
to run native tests/build/verify the real four-ABI AAR, then:

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug -x :app:buildEmbeddedTransport --max-workers=2
```

The exclusion avoids rebuilding the just-tested source-built AAR a second time.
Normal builds retain the native prerequisite. No stub/prebuilt replacement was used.

## Isolated Android evidence

A new API 31 x86_64 AVD under ignored `.tools/ai-chat-avd` was used with software
graphics and 1.5 GiB RAM. Its console port 5590 is outside adb's automatic scan
range; targeted `adb connect 127.0.0.1:5591` recovered discovery after the guest
booted. Only serial `127.0.0.1:5591` was installed or operated; no phone was used.

- **Nine chat instrumentation tests passed**: encrypted staging/tamper/truncate,
  content-only external URIs, private camera/provider scope, exact metadata and
  streamed image upload, durable identical retry, saved history, unavailable-model
  catalogue recovery and background detach without Stop.
- **47 existing instrumentation regressions passed** across ForwardConnection,
  OngoingNotification, DirectPairing, FileTransferStorage and CallTranscriptStorage.
- The chat screen was launched and visually inspected. The actual system Camera
  app's emulated sensor completed capture -> review -> Done -> Vox thumbnail/
  `Photo ready`, and the temporary plaintext camera directory was empty afterward.
  This proves this emulator/provider roundtrip, not a physical camera/OEM path.
- The fresh guest had an unrelated boot-time System UI ANR and Bluetooth startup
  crashes before these UI checks. After dismissing the stale system dialog, the
  final chat screen and camera roundtrip were visible and responsive. No global
  host/phone setting was changed to suppress those guest problems.

## Artifact

- `VoxAutomation-0.9.0-debug.apk`: **92,829,207 bytes**.
- SHA-256: `d505741fe906d17f32f80a61d9fb80ae65ed41303ea105548ea155d7e9865800`.
- Same workstation signer as 0.8.2:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
- APK signature and `zipalign -c -P 16 4` checks passed. All four native ABI ELF
  LOAD alignments are at least 16 KiB. AAR SHA-256:
  `179f853836231b7fffa25d23bcf46302bd436e13aa7b397c9cea5b87d88dd859`.
- No physical phone install, production enrollment/helper startup, shared model
  request/settings change, commit, push or release publication was performed.

## Pending acceptance

- Real text and vision JIT, quality, memory usage, context and cancellation on
  the selected PC runtime, after its reservation is released.
- Physical Android camera/provider behavior, Wi-Fi/cellular changes, background
  detach/resume, another Android VPN and production Tailscale pairing.
- Search-provider availability and real researched-answer quality; fixture
  success is not proof of reliable external search or correct identification.
- Long-term disk retention, Android process death under OEM policy and shared
  runtime contention from applications that do not honor the reservation.

## Subsequent authorized desktop activation

On November 6 the user explicitly requested Windows sign-in autostart, setup for
both phones, and separate named connection exports. The production helper is
now configured privately under `F:\VoxChatData`, binding only
`100.89.212.32:8767`. Both current same-owner, untagged Vox StableIDs were
allowlisted; no node enrollment, phone data reset, app installation or file
transfer was performed. The exports are `Pixel fold.voxchat.json` and
`RM11P.voxchat.json`. These contain credentials and remain outside Git.

The task **Vox AI Chat Helper** is enabled, hidden and running as the current
Interactive/Limited user. Readback confirmed a 30-second logon delay, IgnoreNew,
unlimited runtime, battery allowances, StartWhenAvailable and three one-minute
restart attempts. It started the actual helper successfully, with a tailnet-only
listener and no visible window. This is an on-demand scheduled-start test, not
a completed fresh Windows sign-in or reboot test.

Live activation caught and fixed two PS5.1 differences absent from initial
mocks: native `-c` double-quote handling, and `Set-Acl` requesting a privilege in
the Limited process. The regression now uses actual canonical Windows PS5.1,
the real helper environment with an isolated config, and a real private log ACL/
rollover check. A scheduled diagnostic also proved the AppData config was not
visible from the task despite the same account SID; moving the runtime to a
fixed-disk private directory resolved that boundary without elevation.

Live negative HTTP probes returned 401 without a credential and 403 for the
correct credential from the non-allowlisted desktop peer. The user imported the
Pixel export and reported **Connected to the selected PC**. That establishes a
physical Pixel-to-helper authenticated connection/catalogue check, not a model
answer or physical camera/vision result. Existing AutoDev/Hermes/LM Studio files
and policies were not modified. No test prompt was sent by the agent.

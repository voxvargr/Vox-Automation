# +plus AI adapter verification — 2026-12-29

Build: **0.10.0-alpha2 / code 40**, package `dev.voxvargr.automation`.
User authorized publication to the connected private GitHub repository and will
perform physical phone testing. No personal phone was connected or changed.

## Local build and artifact

JDK 21, Gradle wrapper, SDK/build-tools 36, existing source-built native AAR.
Command: `gradlew.bat :app:testDebugUnitTest :app:assembleDebug
:app:assembleDebugAndroidTest :app:lintDebug`.

- Build successful; **318 JVM tests passed**, no failures; lint passed.
- New tests cover protocol bounds, unsupported input, exact model provenance,
  output truncation, bounded queue, cancelled queued work, idle lease release,
  uncertain release, and blocking replacement until accepted work safely releases.
- Seven HTTP/TLS tests exercise the real loopback server with a synthetic backend:
  authentication, routes, models, strict trust, hostname/header validation and SSE.
- APK: `VoxAutomation-0.10.0-alpha2-debug.apk`, **103,976,205 bytes**.
- SHA-256: `676f45fde2a242db460970fab893c2feda3c9cf13220732a0a4e97de53598cb6`.
- APK signature verified; signer remains
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
- ZIP CRC check and 16 KiB alignment check passed. Four existing native ABIs remain:
  arm64-v8a, armeabi-v7a, x86 and x86_64. Native/Tailscale code is unchanged.

## Android and stock Budgie evidence

Isolated AOSP API 36 and Google APIs API 36 AVDs each passed the original five
adapter instrumentation tests: TLS/public-only module export, independent key
revocation, actual 30-second idle release timing, transcript job/component
retirement without data deletion, and the new main-screen section. A sixth test
adds installer outcome checks through a simulated root runner, including generic
unverified success, conflicting certificate and uncertain timeout rejection.
These runner tests are not actual Magisk/KernelSU/APatch installation evidence.

The final APK/test APK additionally passed **40 API 36 instrumentation tests**:
all six adapter tests plus DesktopConnectionTest, OngoingNotificationTest,
FileTransferStorageTest and FlashUiTest. The final generated certificate boot
script was applied separately on the isolated emulator; it completed its current
APEX/zygote namespace mounts with SELinux still Enforcing. Neither check changes
the remaining physical root-manager/firmware acceptance requirement.

Official, unmodified Budgie **v2.3.0/code 58** APK was installed on the isolated
Google APIs emulator with ARM translation:

- Release: [Budgie v2.3.0](https://github.com/AIviary/Budgie/releases/tag/v2.3.0).
- Asset SHA-256 verified against the official release digest:
  `edae7773b85ef22b9e7dfd74fed1aed16f6ac5150243f5d4c88ca353a21ecb0e`.
- Signer: `990e9272b152ef35864ad6dc4532c8f6fa9f52518835309eac999ffc7563a01c`.
- Vox's generated CA was explicitly mounted into the emulator trust namespace
  with SELinux **Enforcing**. Stock Budgie's cleanup model picker successfully
  made an authenticated HTTPS `GET /v1/models` against the actual Vox server.
  Test counters: one model lookup, zero synthetic generations.
- Budgie was never patched or rebuilt. Its bundled style preview is static and
  was not counted as inference. The bridge HTTP tests use an explicitly synthetic
  backend and do not prove a real +PLUS AI model response.

Attempting full dictation through Budgie's ARM-only ONNX native recognizer under
x86 ARM translation crashed that emulator app in `libonnxruntime.so`. This is
not physical-device evidence and is not classified as a Vox model generation
failure. An optional test-only ASR fixture exists, but no successful full stock
dictation/cleanup result is claimed. A separate gRPC emulator audio experiment
was abandoned after the emulator connection crashed. No host microphone was
recorded, and no physical phone trust store was modified.

## Retirement, resource behavior and limitations

The Windows transcript task remains **Disabled**. Saved data remains intact;
separate desktop AI Chat and its watchdog remain independent. Android components
are disabled in the manifest and old work entry points reject new transcript jobs.

The 30-second instrumentation check verifies Vox's lease release, not global
provider unload when another app retains a lease. No idle battery percentage or
long-term Doze measurement is claimed. No boot start, wake lock, retry alarm,
background HTTP polling or new VPN is introduced. Requests are processed one at
a time with a four-request waiting queue, with no provider-global cancellation.

The original +PLUS AI provider and AIDL contract were audited. A working verified
model cache was unavailable on the emulators; the public signed catalog was
expired, and its checks were not bypassed. Real inference is therefore a physical
acceptance gate, not a completed test. The APK remains a prerelease, also retaining
the existing Flash-a-holic preview's documented incomplete coverage.

## Phone acceptance requested from Vox

1. Update Vox in place; confirm existing automation, Tailscale and chat settings.
2. In +plus AI, grant provider access, select an installed model, then install
   HTTPS trust with root. Review the root manager's module result and reboot.
3. Enable the adapter and run its real selected-model test.
4. Set stock Budgie's offline speech recognition and custom cleanup URL/model/key
   as documented. Dictate into another app and confirm cleaned text is inserted.
5. Verify queue-empty lease release at 30 seconds, subsequent model reload, and
   shared Phone+ use without interruption. Check busy/error behavior as well.
6. Stop/re-enable the adapter, revoke a client key, and verify refusal of that key.
   Disable/remove the trust module and reboot to test deliberate trust revocation.

Physical firmware namespace behavior, root-manager installation, GPU compatibility,
background lifetime/Doze, real model quality and full dictation remain unverified.

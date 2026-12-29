# Vox Automation 0.8.0 automatic call transcripts

Date: 2026-11-03. Package `dev.voxvargr.automation`, code 22, Android 12/API 31
minimum, compile/target API 36. This records new checks separately from the
historical manual-pipeline and physical-phone evidence.

## Behavior

- Default-Off automatic mode observes protected global PHONE_STATE changes,
  waits at least five seconds after OFFHOOK -> confirmed aggregate IDLE, and
  uses ordinary persisted network jobs. Ringing/active calls pause automatic
  transfers. Duplicate IDLE does not reset the due time or create another job.
- Three recorder-settling opportunities discover stable files. Pending uploads,
  results, and ACKs continue in finite slices with 30-second to 15-minute backoff.
  Boot catches up; unlock/app resume reconcile durable opportunities. No new
  foreground service or user-initiated job is started by the background trigger.
- Existing exact-parent/source/hash validation and authenticated desktop protocol
  remain. Results are retrieved before adding uploads. Interrupted `returning_json`
  resumes retrieval; delayed cancellation cannot cancel a newer run; delayed ACKs
  revalidate source and both sidecars; new queued rows retain desktop peer binding.
- Independent default-Off ready/failure notices are generic and private. Both
  sidecars must verify for success; terminal worker failure or conflict can
  notify. Retryable offline/transport states remain pending. Outcomes are consumed
  durably before posting, so duplicates are suppressed but a crash can lose a
  notice. Historical completed/failed rows are initialized without a notice flood.
- Optional under-five-second filtering measures the staged recording, allows
  exactly 5,000 ms, caches unchanged short/unknown sources, and does not stop
  retrieval of already accepted work. Unknown duration remains withheld only
  while the filter is On. Manual checks share the filter.

## Recording properties and duration fallback

Two existing desktop source recordings were inspected for container/codec
properties only, using ffprobe with tags and names excluded. No audio playback,
decoding, transcript inspection, or copying of private source bytes into tests
occurred. Both are Ogg/Opus mono, with 48 kHz codec timing. Their average rates
were 44,780 and 51,961 bits/sec: extrapolated five-second sizes differ at 27,988
and 32,476 bytes. This is not a reliable universal size threshold.

The fallback uses original bounded Java container parsing after Android metadata
and audio-track duration fail. It verifies Ogg CRCs, serial, page sequence,
continuation, Opus headers, packet timing, pre-skip, granule progression, and EOS.
Chained/multiplexed, unsupported, inconsistent, or incomplete streams stay unknown.
It also recognizes the narrowly checked Android packet-start timing plus empty
EOS layout present in both inspected BCR recordings. The reader returned
136,777 and 428,977 ms, within 3 ms of ffprobe's duration reporting.

Synthetic four-second silence and tone fixtures are 1,680 and 25,579 bytes yet
both measure 4,000 ms, directly demonstrating why a fixed KB rule can misclassify
compressed recordings. Only synthetic assets are checked into the test tree.

Primary references: [Opus VBR](https://www.rfc-editor.org/rfc/rfc7587.html#section-3.1.2),
[Ogg/Opus timing](https://www.rfc-editor.org/rfc/rfc7845.html),
[AOSP Ogg writer](https://android.googlesource.com/platform/frameworks/av/+/refs/heads/main/media/libstagefright/OggWriter.cpp),
[AOSP Ogg extractor](https://android.googlesource.com/platform/frameworks/av/+/refs/heads/main/media/extractors/ogg/OggExtractor.cpp),
and [BCR EOS workaround](https://github.com/chenxiaolong/BCR/pull/922).

## New automated verification

The repository's scoped JDK 21/SDK 36/NDK 28.2 environment and real existing
source-built native prerequisite were used. Native/protocol/desktop worker
source was unchanged; no separate Go host suite or worker deployment was needed.

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
python tests/test_idle_pump_repair.py
python tests/test_cooling_service_host.py
```

The final build passed 225 JVM tests, lint with zero errors
and 200 warnings, and app/test APK assembly. Existing host regressions passed:
11 pump tests and 32 mocked cooling-service checks. Warnings include deliberate
durable SharedPreferences commits and pre-existing SDK/style warnings; no lint
baseline was added.

- Isolated API 36 `emulator-5584`: entire instrumentation suite `OK (110 tests)`
  in 42.956 seconds, including real packaged JNI smoke and the existing shared
  notification, forwarding, pairing, storage, brightness, and Pixel policy suites.
- Isolated API 31 `emulator-5586`: focused automatic, duration, and encrypted
  transcript storage suites `OK (11 tests)` in 0.801 seconds.
- Seven new automatic framework tests cover default Off, readiness rejection,
  persisted ordinary network jobs, call-end delay and duplicate IDLE, durable
  outcome suppression, historical migration, and independent real Android
  completion/failure posting with generic private content.
- Three duration framework groups read synthetic WAV at the exact 5-second
  boundary and actual Opus fixtures staged with the production `.audio` suffix,
  and reject corrupt/empty/missing input. The independent Ogg parser is also
  invoked directly on Android.
- Twelve pure JVM Ogg groups cover actual synthetic fixtures, pre-skip/trimming,
  cropped offsets, Android muxer timing, CRC/serial/sequence/continuation errors,
  missing EOS, chaining, impossible granules, malformed headers, and byte bounds.
- Host-driven emulated GSM call/answer/end events reached the actual unexported
  manifest receiver on API 31: ringing paused, OFFHOOK latched, and IDLE queued
  work with a sampled monotonic deadline at least five seconds later. No real
  call or desktop admission occurred. The API 36 GSM fixture did not retain a
  stable live-call state on repeat checks; its complete physical-style GSM timing
  sequence is not claimed. API 36 scheduling/transition evidence is the separate
  in-process framework suite.
- Call settling also persists an elapsedRealtime deadline bound to Android's
  boot count. The scheduler uses that minimum within the same boot, so a wall
  clock correction cannot shorten the five-second delay. New JVM coverage checks
  forward/backward wall corrections and reboot invalidation; both Android suites
  assert the durable monotonic deadline. Retry backoff remains unchanged.

## Final artifact

- `F:\Vox-Automation\VoxAutomation-0.8.0-debug.apk`, 93,584,844 bytes.
- Canonical output `app/build/outputs/apk/debug/app-debug.apk` has identical bytes.
- SHA-256: `e50d17657a757b15bc7dd4f294b7de5f5df280c6c71e00bb428b48a1307ac2a4`.
- Package/version verified with aapt2: `dev.voxvargr.automation`, 0.8.0/code 22,
  min/target SDK 31/36.
- APK signature and 16 KiB ZIP alignment passed. Debug signing certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
- `git diff --check` passed, with existing Windows line-ending notices only.
  Existing unrelated dirty work was preserved; no commit, push, or publication.

Ignored logs include `build/call-auto-clock-gradle.log`,
`build/call-auto-api36-final-tests.log`, `build/call-auto-api31-final-tests.log`,
and `build/call-auto-final-signature.log`. Both test emulators were shut down.

## Remaining physical acceptance

No physical phone was installed, reset, enrolled, or edited. No real transcript
was deleted. Existing production worker/task/queue/backup state was unchanged.

Host/container/framework evidence does not establish unattended BCR finalization,
real-tailnet upload/result/failure return, notification presentation, multi-SIM/OEM
transitions, reboot/force-stop/Doze behavior, long-call background quota, or power
use on a physical phone. Those remain device acceptance checks. Android's job
latency is a minimum delay, not a guaranteed five-second start or result deadline.
There is no continuous folder watcher, and non-telephony VoIP state is not covered.

The current worker downmixes to 16 kHz mono. The user's Ogg/Opus 48 kbps,
16,000 Hz, Combined (Mono) recorder settings remain appropriate for this pipeline.
Separate uplink/downlink stereo would require device validation and a separately
implemented worker channel workflow before it could improve speaker separation.

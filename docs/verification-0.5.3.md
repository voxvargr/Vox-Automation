# Vox Automation 0.5.3 verification

Validated locally on October 29, 2026. This record separates source/host/emulator
evidence, the observed production worker state, and the physical checks still
required. It does not claim automatic post-call operation or Proton cloud sync.

## Delivered Android build

- Package: `dev.voxvargr.automation`; version `0.5.3`, code `15`.
- Artifact: `F:\PhoneTranscripts\VoxAutomation-0.5.3-debug.apk`.
- Size: `90,046,782` bytes.
- SHA-256: `33bd5b5b2a92462058e44cf964f535fd50704d7e4235246dcd8fce21ef5b8fbd`.
- Debug signing certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
  This matches the 0.5.2 artifact delivered from this workstation, so it is an
  in-place update for those installations. It is not the historical private
  release certificate described in the migration record.
- `aapt2` reports package/version/code and target SDK 36 as expected.
- `apksigner verify --verbose --print-certs` passed.
- `zipalign -c -P 16 -v 4` passed.

No physical phone was installed, reset, unenrolled, or otherwise changed while
building this artifact.

## Retry and terminal-failure behavior

- The desktop increments a durable attempt count when it claims verified audio.
  Local FFmpeg, Whisper, required diarization, summary, and result-generation
  failures are retried automatically up to three total attempts.
- The third processing failure becomes terminal `processing_failed`; the worker
  advances to the next queued recording. Retryable states report
  `terminal:false`; terminal states report `terminal:true`, `attempts`, and
  `max_attempts:3`.
- Missing/corrupt stored source or result bytes are terminal integrity failures
  immediately; repeating unchanged corrupt bytes is not treated as useful work.
  Audio read/hash exceptions cannot stop the sole processor, and live result
  corruption terminalizes without waiting for a restart.
- A terminal job with no result changes pending result-backup status to
  `not_available`, preventing indefinite once-per-minute result backup attempts.
  A separately pending original-audio backup still retries.
- Android accepts terminal status only with the expected schema, exact job/source/
  audio/name identity, explicit `terminal:true`, exact maximum of three, and a
  bounded integer attempt count. It rechecks the current recording's full hash
  and exact opaque parent before publishing a failure.
- The failure sidecar is `<stem>.transcript.failed.json`. Creation uses the same
  durable create-start journal, exact-parent ownership, collision refusal,
  bounded write, and read-back SHA-256 verification as successful result return.
  Unowned, moved, stale, or edited markers fail closed. A valid transcript
  sidecar takes precedence.
- The manual result includes a cumulative failed count; terminal failures no
  longer remain pending.

## Automated Android checks

Commands used the repository's JDK 21/SDK 36/NDK 28.2 environment and real
source-built embedded transport prerequisite:

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat --no-daemon :app:testDebugUnitTest
.\gradlew.bat --no-daemon :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
```

- JVM: **118 tests passed**, zero failures/errors/skips.
- The first combined run had one pre-existing host child-process shutdown timing
  assertion fail in `BrightnessProcessRunnerTest`; its focused rerun and the
  subsequent complete 118-test run passed. It was not hidden or baselined.
- New pure protocol coverage verifies explicit terminal signaling, immediate
  integrity terminal status, three-attempt exhaustion, strict retry metadata,
  bound identities, and privacy-safe error-code sanitization.
- Lint: **zero errors, 95 warnings**; no new lint baseline was introduced.
- Debug APK and debug instrumentation APK assembled successfully.

An isolated, freshly wiped API 36 x86_64 AVD named
`vox_update_checker_api36` was started only on serial `emulator-5584`.
The separate TiVo ADB target was not installed to or operated. All **50** Android
instrumentation tests passed. The emulator was then shut down. These tests do not
exercise a real nested phone SAF provider/tailnet terminal-failure round trip.

## Desktop worker tests and deployment

The final source suite passed **22/22** tests and Python `compileall`. Coverage
includes fail twice then succeed, third failure terminal, restart during the
third attempt, explicit terminal status, immediate source/result integrity
failure, continuing to later jobs after an audio I/O exception, live result
corruption, capped legacy rows, no-result backup terminalization, and per-phone
StableID isolation.

The final package was installed into
`F:\VoxCallData\python` with `pip --no-deps --force-reinstall`. The registered
normal-user task **Vox Call Transcript Worker** was stopped and restarted once.
After restart:

- Task Scheduler state: `Running`.
- Private listener: `100.89.212.32:8766`, owned by the configured `pythonw` task.
- `doctor`: FFmpeg, ffprobe, whisper.cpp/model, local backup, LM Studio CLI,
  diarization, and phone allowlist all ready.
- The one interrupted active job recovered durably and used its next attempt;
  no completed or queued job was discarded.
- A later read-only snapshot showed 128 total jobs: **30 complete**, **1 active**,
  **97 queued**, **0 errors**, all **128 original audio backups staged locally**,
  and 30 result backups staged locally. The worker had already completed another
  job after deployment, so it was advancing rather than stuck.

The configured backup directory is a local Proton Drive sync folder. These checks
prove local hash-verified staging only, not Proton account or cloud completion.

## Observed RedMagic production round trip

The user reported the physical RedMagic 0.5.2 scan as 151 scanned entries, 128
eligible audio files, 23 other/sidecar entries, 128 missing transcripts, 7
returned during that button run, and 111 pending. Read-only desktop SQLite checks
accounted for all 128 jobs:

- Ten had already been phone-saved before that run.
- Seven more were returned during that run.
- 111 remained non-final, so `10 + 7 + 111 = 128`.
- The desktop later showed 17 total phone ACKs, confirming that those verified
  sidecars were saved/read back by the originating RedMagic before ACK.

This is real RedMagic `.oga` admission and return evidence. It is not evidence for
Pixel return, transcript accuracy, diarization quality, failure-marker UX, or
automatic call-end scheduling.

## Vox Call Library companion

The separate companion repository built version `1.15.3-debug`, code `1015003`,
package `dev.voxvargr.bcrgui`:

- Artifact: `F:\PhoneTranscripts\VoxCallLibrary-1.15.3-debug.apk`.
- Size: `11,327,880` bytes.
- SHA-256: `dce403dd63db42a00ab87b021783f28ec5c71796af83f41a1d8a9d4e83903552`.
- Signature verification and APK alignment passed; signing certificate matches
  the workstation debug identity above.
- Production Angular build, ESLint, complete spec TypeScript compilation,
  Capacitor sync/version check, and Android `assembleDebug` passed.
- Executing Jasmine remains blocked because this inherited repository does not
  declare/install the Karma runtime (`Cannot find module 'karma'`). Dependencies
  were not silently changed to hide that gap.

The list now shows a small document icon beside duration for exact-stem TXT or
structured transcript presence, and a small red close-circle for an exact-stem
failure marker. Transcript presence wins if both exist. Failure markers are
explicitly excluded from audio and BCR metadata classification. Focused specs
cover the state matrix and refresh removal, but those specs were compile-checked,
not Karma-executed. The companion APK was not installed on a physical phone.

## Remaining gates

- Install 0.5.3 on the intended phones and confirm existing settings, folder
  grants, embedded identities, and the manual check remain intact.
- Produce a controlled three-attempt processing failure and verify the nested SAF
  marker, failed count, and red X on a physical phone without exposing private
  call content.
- Verify Pixel upload/return and that each phone receives only its own results.
- Inspect real two-person, overlapping, noisy, Bluetooth, and long-call accuracy;
  tune the FOSS ASR/diarization choices using consented recordings.
- Confirm Proton client/cloud completion independently.
- Automatic call-end detection, delayed scans, reboot/Doze reconciliation, and
  unattended processing remain unimplemented.

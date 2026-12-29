# Vox Automation 0.5.0 verification

Implementation and verification work began locally on October 29, 2026. This
record separates source/host/loopback evidence from emulator, physical-phone,
production-tailnet, model-quality, and cloud-sync acceptance.

## Delivered source scope

- Package remains `dev.voxvargr.automation`; version is `0.5.0`, code `12`.
- The prior automation, adaptive-brightness, shared-notification, Taildrop,
  forwarding, settings migration, and Tailscale update-checker source remains in
  the same app.
- Android adds a persisted-SAF Call transcripts panel, encrypted connection/queue
  state, manual missing-sidecar discovery, stable private staging, Android 14+
  user-initiated transfer work, Android 8-13 finite data-sync foreground work,
  result validation/publication, explicit interrupted-create recovery, and ACK.
- Native adds a bounded synchronous streamed request API on private tailnet port
  8766. It pins and verifies the selected StableID before sending the credential
  or audio, disables redirects/proxies, adopts/closes file descriptors on every
  path, hashes streams, and supports cancellation.
- `desktop-worker/` adds the local authenticated listener, SQLite queue, verified
  staging/backup, sequential pipeline, recovery/retry tools, and optional
  normal-user Task Scheduler installer.
- The separately packaged companion source reads and validates returned sidecars
  while retaining recording playback and timestamp seeking.

## Final local verification

- The pinned native Go suite passed. It exercises the streamed call client,
  including upload/download, peer identity, redirects, cancellation, hash
  mismatch, and descriptor closure. The source-built four-ABI AAR passed its
  license/package verifier and every ELF LOAD segment reported at least 16 KiB
  alignment. `native/build/voxnet.aar` is 64,419,927 bytes with SHA-256
  `1ab9d1dd8212177d6f61a1e12deadf3829082e25189622dc0b6b14b85f5a3c6d`.
- All 110 Android JVM tests passed. Debug lint completed with 0 errors and 94
  warnings. Debug app and instrumentation APK assembly passed. The two existing
  host regressions passed 11 idle-pump tests and 32 mocked cooling-service checks.
- A dedicated Android 16/API-36 x86_64 emulator installed both debug APKs and
  passed all 50 instrumentation tests, including the new encrypted call-worker
  credential/journal round trip. This is emulator evidence, not phone evidence.
- All 16 desktop-worker tests passed, including authentication, admission,
  identity, idempotency, ACK, restart/corruption handling, backup retry/conflict,
  listener failure, safe configuration, deterministic job identity, processing,
  LM Studio autostart, multiple allowed peers, and job-owner routing. A second
  allowlisted peer could not query, download, or ACK the first peer's job.
- All 5 sherpa-onnx helper tests passed. A public one-speaker JFK WAV completed an
  authenticated loopback upload, FFmpeg probe/conversion, real whisper.cpp
  transcription, real sherpa-onnx intervals, real loopback LM Studio summary,
  verified downloads, ACK, and hash-matched local Proton-folder staging. The
  final result contained `Speaker 1`, no diarization warning, and model mode
  `external_local`. No personal recording was processed.
  The 190,098,681-byte `ggml-small.en-q5_1.bin` used for ASR has SHA-256
  `bfdff4894dcb76bbf647d56263ea2a96645423f1669176f4844a1bf8e478ad30`;
  the 2,497,280,448-byte Qwen3-4B-Instruct Q4_K_M summary model has SHA-256
  `8cdb57cbb880d313736a9bc4e3d3d2485f145b5e19cf33783746e753e82641fc`.
- Vox debug APK ZIP/16-KiB alignment and APK signature verification passed.
  `F:\PhoneTranscripts\VoxAutomation-0.5.0-debug.apk` is 90,354,858 bytes with
  SHA-256 `7a0a94397980ccee4bc53a2b04b85e61890f9ed39e43ef3ae9c23c5ff945a4e1`.
  It reports package `dev.voxvargr.automation`, version `0.5.0`/code 12.
- The companion passed Angular production build, lint, spec TypeScript compile,
  Android debug assembly, ZIP/16-KiB alignment, and signature verification.
  `F:\PhoneTranscripts\VoxCallLibrary-1.15.2-debug.apk` is 11,737,628 bytes with
  SHA-256 `12c92fdc30de13c3b5f0a1d18182db4d168eaac42c15ada097dcc69acdf8b8a3`.
  It reports package `dev.voxvargr.bcrgui`, version `1.15.2-debug`. Full Karma
  browser execution was unavailable and is not claimed.
- Both delivered APKs use the local Android debug certificate SHA-256
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
  They cannot update an installed build signed with a different key. Do not
  uninstall a personal-phone app without first preserving its required settings
  and private state.

## Explicitly absent acceptance

- No Vox or companion APK was installed on a personal phone for this milestone.
- No actual BCR recording was sent from the phone or returned through a production
  tailnet. The desktop live-interface/identity check does not replace that flow.
- Automatic call-end triggering and unattended background reconciliation are not
  implemented. The Android path is the visible **Check recordings** action only.
- The Windows scheduled task was not registered. The worker was run directly for
  local acceptance.
- The public fixture has one speaker. It cannot validate multi-speaker clustering,
  overlap, channel behavior, long/noisy/Bluetooth calls, names/numbers, transcript
  completeness, or summary factuality on real calls.
- Copy hashes prove local Proton-folder staging only. Proton client sign-in,
  upload state, and the web/cloud copy were not verified.
- No physical Android ARM/16 KiB execution, BCR storage-provider behavior,
  screen-off/Doze/reboot recovery, phone VPN coexistence, or cellular path was
  exercised.

Read [the setup and safety guide](call-transcripts.md) and the
[full remaining acceptance plan](requirements/CALL_TRANSCRIPTION_DESKTOP_PLAN.txt)
before physical testing. A lower-level passing check must not be reported as one
of the absent gates above.

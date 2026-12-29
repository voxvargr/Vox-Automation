# Vox Automation 0.5.1 recursive recording scan verification

Date: 2026-10-29 (America/Chicago)

## Scope

Version 0.5.1/code 13 fixes the manual call-transcript scan for BCR layouts that
store `.ogg`/Opus recordings below the selected `Recordings/calls` tree rather
than as direct children of its root. It also makes each lower main-screen area
independently collapsible while leaving the everyday automation toggles visible.
The desktop job protocol is unchanged.

The Android coordinator now:

- traverses nested SAF directories on its worker thread, with a complete-snapshot
  limit of 5,000 total child entries, a 32-level depth limit, and duplicate/cycle
  document-ID rejection;
- reports files, folders, and eligible audio seen in the final status without
  exposing their names or contents;
- scopes exact-stem sidecar detection and duplicate-audio conflicts to each
  direct parent folder;
- stores the provider-defined parent document ID with each encrypted queue row;
- verifies the stored tree, parent, source metadata, and source hash before
  publishing, then creates both sidecars in that exact parent;
- checks interrupted-create recovery and owned sidecar URIs in the same parent,
  refuses recovery when that parent was not reached by the complete scan, and
  serializes recovery against active transcript work; and
- migrates a 0.5.0 row without a parent only when its exact source is still a
  direct child of the historical selected-tree root. A moved/nested match is not
  silently rebound as legacy root ownership.

Folder selection and schedule validation query only the selected root document;
recursive traversal occurs in the finite transcript worker. The periodically
refreshed folder label is cached rather than querying the provider on the UI
thread.

## Host checks

- `gradlew.bat testDebugUnitTest --no-daemon`: passed, 116 tests, 0 failures,
  0 errors, 0 skipped.
- `gradlew.bat lintDebug assembleDebug --no-daemon`: passed. Lint reported
  0 errors and 95 warnings; debug assembly completed.
- `git diff --check`: passed; existing line-ending conversion warnings are not
  whitespace errors.

The local build output `app/build/outputs/apk/debug/app-debug.apk` was 90,372,373
bytes with SHA-256
`0177134a75e688b150fa33cb48e96fe5f3bfb1ca01c03a959db041d5277c8c17`.
`aapt2 dump badging` reported `dev.voxvargr.automation`, version 0.5.1/code 13,
min SDK 23 and target SDK 36.
The same bytes were copied to
`F:\PhoneTranscripts\VoxAutomation-0.5.1-debug.apk`. Its Android debug signing
certificate SHA-256 is
`5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`,
the same certificate as the delivered 0.5.0 debug APK, so Android can treat it
as an in-place update when the installed build uses that artifact.

Focused pure JVM coverage verifies opaque bounded parent IDs, delimiter-safe
parent/name keys, same-stem conflicts within one parent, identical stems in
different parents, parent-scoped sidecars, and explicit `.ogg`/`.opus` support.

## Isolated Android checks

- Both final debug APKs were installed only on the dedicated API 36
  `emulator-5584` test device.
- The full Android instrumentation package passed: 50 tests in 32.391 seconds.
- A cold main-screen launch was visually inspected at 320x640. The everyday
  toggles remained visible; Adaptive brightness, RedMagic, Tailscale connection
  and file sending, Call transcripts, Permissions and maintenance, and Places
  appeared as separate collapsed cards.
- Call transcripts expanded correctly, and an activity force-stop/cold restart
  preserved its expanded state. The UI hierarchy exposed the section controls
  as buttons with expanded/collapsed content descriptions.

## Desktop readiness recheck

- `python -m unittest discover -s tests -v` passed all 16 desktop-worker
  HTTP/storage/routing tests.
- The production worker `doctor` command reported FFmpeg, ffprobe, whisper.cpp,
  the Whisper model, backup directory, LM Studio CLI, diarization helper, and
  peer allowlist ready.
- The worker remained listening only on its configured Tailscale address
  `100.89.212.32:8766` for production traffic. Its allowlist contained both the
  Pixel Fold and Red Magic StableIDs.
- A hidden, limited normal-user Task Scheduler entry named **Vox Call Transcript
  Worker** was registered for user logon with the production `pythonw.exe` and
  config. It remains Ready and was not launched over the already-running manual
  listener; successful startup after the next actual logon is not yet claimed.

## Not established

- No APK was installed on either personal phone; emulator installation is not
  physical-device acceptance.
- No physical SAF provider, nested BCR folder, production tailnet upload, desktop
  processing, sidecar return, or companion refresh was exercised by these host
  checks.
- No claim is made yet that a particular BCR build's nested layout or provider
  behavior passes the physical-device gate.

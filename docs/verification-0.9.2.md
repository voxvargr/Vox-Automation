# Vox Automation 0.9.2 verification

November 6, 2026. Android 0.9.2/code 27; helper 0.1.2. Same package, API 31
minimum and workstation signer. No native source or dependency changed.

## Implemented behavior

- General, Research, Code and Photo Q&A instructions can be edited on the phone.
  Per-type overrides live in existing encrypted no-backup schema-1 state. An
  absent override follows the PC; explicit empty uses fixed core instructions.
  Saving and resetting one type preserve other types and conversation drafts.
- PC defaults reload from a private four-key file at discovery/new admission.
  The FOSS local Tk editor merges one type, detects stale/conflicting edits and
  writes through a private fsynced temporary file with atomic replacement.
  The desktop shortcut is `C:\Users\Vox\Desktop\Vox AI Chat Instructions.lnk`.
  Defaults on this PC are `F:\VoxChatData\data\chat-prompts.json`.
- Accepted runs snapshot their effective prompt independently of the original
  body/hash. Duplicate retry, queue waits and restarts preserve that prompt.
  Legacy rows migrate without rewriting their original body/hash. Fixed
  authority/evidence/clock rules remain; style instructions count toward both
  model and research budgets and do not become search queries or vision prompts.
- The static Vox AI Chat widget opens the existing chat using an explicit,
  immutable activity token. It has no periodic work, background node acquisition,
  send, model request or chat-creation action. Launcher sizing varies; this API31
  Quickstep instance placed it as 2x2 despite the provider's 2x1 target metadata.

## Fresh verification

- **242 JVM checks passed**, zero failures/errors.
- **108 helper checks passed**, including 27 new prompt/snapshot/edit-conflict
  cases and two real withdrawn Tk control tests for selected-type save and stale
  editor rejection. Existing pypdf deprecation warning remains.
- **18 instrumentation checks passed** on the owned API31 x86_64 emulator
  `emulator-5580`: prompt migration/storage/reset/Forget, unchanged request retry
  after a prompt edit, three widget registration/intent/rendering checks, and
  existing chat storage/subscription regressions. The final APK was installed
  only on this owned emulator and the focused suite rerun on it.
- Real emulator UI: edited and saved General instructions; the override remained
  after reopening. Launcher pin confirmation -> Add to home screen -> actual
  placed widget tap opened Vox AI Chat. This is emulator evidence, not either
  phone's launcher/physical acceptance. A first-use AOSP keyboard contact request
  was denied in the isolated guest before completing this flow.
- Gradle debug/test APK build and lint passed: **zero errors, 222 warnings**.
  APK manifest readback confirmed version/code/minimum API. Signature and
  `zipalign -c -P 16 4` passed. Native source-built AAR is the unchanged verified
  0.9.0/0.9.1 artifact; no native tests or cross-ABI rebuild were repeated.
- Helper dependency check, compilation, CLI smoke and desktop launcher parse
  passed. Only this helper's dedicated editable Python package was upgraded.

Reproduce Android with the documented JDK21/local environment and
`:app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
-x :app:buildEmbeddedTransport --max-workers=2`, using the verified AAR.
Helper: `.venv\Scripts\python.exe -m pytest -q`.

## Artifact and activation

`F:\Vox-Automation\VoxAutomation-0.9.2-debug.apk`: **93,996,749 bytes**.
SHA-256: `eabf4fae8ee0aa430bdaa5107b78a7634561d1e1cb58c19978d85d2c3a0c7a10`.
Signer: `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
It can update the same-key 0.9.x installation while preserving its local state;
the existing Pixel/RM11P connection exports remain valid.

The production helper was activated under an exclusively owned maintenance
reservation after verifying zero running/stopping jobs. Windows stopping the
scheduled launcher left its child running; only the exact listening helper
process, with verified canonical command/config arguments, was terminated while
idle. No second database writer was launched. New helper PID17800 listened on
the configured tailnet address, with negative HTTP probes401/403. Startup created
the private defaults file; the shared marker was released by exact ownership.

The final real prompt-style acceptance attempt could not generate because the
configured LM Studio local server was unreachable (`lmstudio_unavailable`). It
failed without an uncertain model outcome and released its own reservation.
No LM Studio process or server was started/reconfigured. The earlier 0.9.1 real
weather/LM acceptance remains historical evidence; it does not prove today's
new prompt override was followed by the real model. The emulator/backend tests
prove construction/storage/routing and the Tk controls, not that missing result.

No physical phone installation/reset/enrollment, Hermes/AutoDev modification,
foreign-marker deletion, commit, push or release publication was performed.
Fresh Windows sign-in, real-model prompt behavior, physical widget placement and
physical phone UX remain separate acceptance checks.

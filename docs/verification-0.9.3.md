# Vox Automation 0.9.3 verification

November 6, 2026. Android 0.9.3/code 28; package, API 31 minimum, workstation
signer, helper and native source are retained.

## Changes

- The settings and chat preview share a scrollable upper area. The composer is
  pinned below it, with the union of system-bar, cutout and IME insets applied
  once. Explicit adjustResize supplies the keyboard insets on Android 12 onward.
- Tapping message text opens a full-screen conversation within the same Activity.
  It uses the existing composer, draft, options, manager listener and connection
  lease. Toolbar/system Back returns to settings; system Back closes the keyboard
  first. API 33+ uses the platform Back dispatcher; API 31/32 uses Back key events.
- Short keyboard windows show one input line and hide attachment controls/status.
  Very short landscape windows also hide the toolbar until the keyboard closes.
  The controls return without changing a setting or interrupting a PC run.
- Blue structured-source rows are hidden for history and the current run. Stored
  source records and plain answer text, including inline citations, are retained.
- Streaming keeps the reading position when browsing earlier messages and follows
  output when already near the bottom. Mode and scroll offsets survive recreation;
  private text remains in the encrypted store rather than the instance-state Bundle.

## Fresh checks

- 242 JVM tests passed. Debug and instrumentation APK builds passed.
- Lint passed: zero errors, 222 warnings, unchanged warning count from 0.9.2.
- All 23 focused chat/layout/storage/subscription/widget instrumentation tests
  passed on each isolated API 31/API 36 emulator (`emulator-5580`/`emulator-5582`). Five new layout tests
  include actual message taps, toolbar/system Back, real portrait/landscape IME
  geometry, privacy, draft/lease preservation and streaming/recreation offsets.
- The IME checks require a keyboard inset greater than 80 dp and verify the
  entire input/Send controls and the last typed line stay above it. Real keyboard
  screenshots were inspected; the first landscape candidate clipped Send and was
  corrected before the final API 31 rerun.
- API 36's initial nav-only IME visibility was rejected by the strict fixture.
  AOSP's cached hardware-keyboard setting lagged behind the settings provider,
  and rotation could precede the editor's IME binding. The final fixture waits
  for both and performs a real touchscreen tap. The final run passed all 23;
  actual portrait and landscape keyboards were visually inspected on both APIs.
- 11 idle-pump regressions and 32 mocked cooling-service checks passed.
- Signature, 16 KiB ZIP alignment, packaged version/API readback and copy hash
  checks passed. Native AAR SHA-256 remains
  `179f853836231b7fffa25d23bcf46302bd436e13aa7b397c9cea5b87d88dd859`.
  Native source/tests were not rebuilt/rerun for this Android UI change.
- All 32 unrelated pre-existing tracked diff sections were preserved byte-for-byte
  against the ignored `.tools/ai-chat-0.9.3-baseline/tracked.patch` snapshot.

Build reproduction: dot-source `.tools/local-build-env.ps1`, then run
`:app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
-x :app:buildEmbeddedTransport --max-workers=2` with the hash-verified source-built
AAR. Instrumentation ran only on the two owned emulators with an isolated encrypted
fixture store, offline transport, synthetic chat and temporary keyboard settings.
Final logs: `.tools/ai-chat-0.9.3-api31-final-fixture.log` and
`.tools/ai-chat-0.9.3-emulator-5582-final-agent.log`.

## Artifact and physical boundary

`F:\Vox-Automation\VoxAutomation-0.9.3-debug.apk`: 94,005,665 bytes.
SHA-256: `a78c7509ee3390b3a51bdd153df9d29da3d8180c6e787c85f46ef49005e5a895`.
Signer: `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
This is the same workstation identity as the preceding 0.9.x APKs.

No physical-phone installation/reset, chat-content inspection, model request,
helper/Hermes/AutoDev/LM Studio change, commit, push or release publication was
performed. Physical OEM keyboard, gesture and foldable behavior still require
the user's acceptance after installing the APK. Taildrop delivery is recorded
separately from installation or physical UI acceptance.

## Requested Taildrop delivery

The final hash-verified APK was sent to the exact embedded Vox node identities,
cross-checked against the helper's allowlisted phone StableIDs and live Tailscale
peer metadata. Standalone Android Tailscale nodes were not used.

- Pixel `vox-auto-pixel-11-pro-fold`: Taildrop accepted the APK on November 6,
  2026, at 15:51:29 host time; CLI exit 0 and `sent` receipt. Evidence:
  `.tools/ai-chat-0.9.3-send-pixel.log`.
- RedMagic `vox-auto-nx809j`: reported offline; the bounded real transfer attempt
  failed with `502 Bad Gateway`, CLI exit 1. Evidence:
  `.tools/ai-chat-0.9.3-send-redmagic.log`. No completed delivery is claimed. The
  user was asked to bring this Vox connection online with Receive files enabled.

No failed/uncertain transfer was blindly retried. Successful Taildrop acceptance
is separate from installation, opening the APK, or physical keyboard acceptance.

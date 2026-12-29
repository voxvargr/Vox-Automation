# Vox Automation 0.5.2 BCR `.oga` compatibility verification

Date: 2026-10-29 (America/Chicago)

## Physical observation and cause

After installing 0.5.1, both configured phones recursively found files and
folders but reported zero eligible audio. This is physical evidence that the
recursive SAF traversal worked; it is not evidence that upload or return worked.

Official BCR Ogg/Opus recordings use the `.oga` suffix. Android 0.5.1 accepted
`.ogg` and `.opus` but omitted `.oga`, so those files were counted as ordinary
files before stability or upload. The desktop worker had the same omission and
would have rejected a `.oga` upload as unsupported.
A physical BCR settings screenshot also shows output directory
`primary:Recordings/Calls` and a filename template with no `/`. For that
configuration, the selected folder and recursion were not the rejection cause;
BCR appends the format suffix outside the filename template.

## Corrections

Version 0.5.2/code 14:

- accepts `.oga` on Android and in the desktop worker while retaining `.ogg` and
  `.opus`;
- keeps final-suffix validation, so names such as `call.oga.partial` remain
  rejected;
- keeps same-stem collision and sidecar behavior scoped to the exact parent;
- classifies supported audio as eligible, size unavailable, empty, or over the
  512 MiB limit and reports those counts separately from other/sidecar files;
- when SAF reports a null, unknown, or zero size for a recognized audio name,
  probes `ParcelFileDescriptor.getStatSize()` and then
  `AssetFileDescriptor.getLength()` on the background scan thread; and
- still refuses unknown, empty, oversized, unstable, or unbounded input.

The companion uses MIME-based `audio/ogg` discovery and generic extension
replacement, so no BCR GUI change was required for `.oga`.

## Verification

- Android JVM suite: 117 tests, 0 failures, 0 errors, 0 skipped.
- Android lint: 0 errors, 95 warnings.
- Debug app and instrumentation APK assembly: passed.
- Dedicated API 36 `emulator-5584`: 50 instrumentation tests passed in
  32.405 seconds; installed package reported 0.5.2/code 14.
- Desktop-worker suite: 17 tests passed, including `.oga` admission and
  disguised-suffix rejection.
- Independent static review: PASS; no source blocker remained.
- `git diff --check`: passed apart from existing Windows line-ending notices.

The final debug APK is:

- path: `F:\PhoneTranscripts\VoxAutomation-0.5.2-debug.apk`
- size: 90,046,776 bytes
- SHA-256: `a8ccd925dd0096dec3aba901907f82516809411d453a4a55e8e76fa577e727ee`
- package: `dev.voxvargr.automation`
- version: 0.5.2/code 14
- min/target SDK: 23/36
- signing-certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`

The certificate matches the delivered 0.5.1 debug APK, so an installation based
on that artifact can update in place without clearing app-private settings.

## Production worker state

Before restart, the production queue was empty. The updated worker package was
installed into `F:\VoxCallData\python`, then the existing manual listener was
stopped and **Vox Call Transcript Worker** was started through its normal-user
scheduled task. The task is Running, the private listener is active on
`100.89.212.32:8766`, `.oga` is present in the installed validator, and the
post-restart doctor check reports all configured dependencies ready.

## Not established

- 0.5.2 has not yet been installed on the Pixel Fold or Red Magic.
- No physical `.oga` upload, Whisper/LM Studio processing, exact-parent sidecar
  return, companion refresh, or Proton synchronization completed yet.
- The descriptor-size fallback has pure classification and compile coverage,
  but no custom emulator DocumentsProvider fixture that returns null
  `COLUMN_SIZE`. It remains fail-closed if neither descriptor reports a length.

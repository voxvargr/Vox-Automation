# Vox Automation: instructions for the next coding agent

Read `VOX_AUTOMATION_CODEX_HANDOFF.txt` first, then `README.md`,
`docs/building.md`, `native/README.md`, and `docs/verification-0.3.0.md`.
The handoff is the project migration record, not evidence that a new APK was built.

## Current baseline

- Android Java app: `dev.voxvargr.automation`, version 0.3.0/code 5.
- Embedded Go/Tailscale transport; Android VPN slot remains free.
- Preserve existing automation, root hardware features, settings migrations, and
  the package ID while editing networking or unrelated features.
- Sender/Receiver roles are configurable, never inferred from a phone model.
- Carrier SMS forwarding is retired. Do not bring back SMS permissions or fallback.
- Adaptive brightness is pending. Its complete contract is preserved under
  `docs/requirements/`; the optional original starter archive is linked there
  but was not recovered. Its prompt is not a completed integration.

## Work style and validation

- User prefers concise reports, FOSS, direct implementation, and double-checking.
- Inspect `git status` and current files before editing. Preserve concurrent work.
- Use JDK 21, included Gradle wrapper, SDK 36, NDK 28.2.13676358. Native pins and
  reproduction commands are in `native/README.md`; do not replace the real native
  bridge with a stub or unrelated prebuilt AAR.
- For Android changes run the applicable JVM tests/build/lint; for native changes
  run native host tests and AAR verification. Existing host cooling regression
  scripts are `tests/test_idle_pump_repair.py` and
  `tests/test_cooling_service_host.py`.
- Use an isolated emulator for destructive migration/storage instrumentation.
  Physical phone installation, identity reset, uninstall, real-tailnet enrollment,
  or publishing a release are separate actions requiring the user's task context.
- Distinguish new checks from historical verification; never claim physical phone
  behavior based only on mocked service or emulator tests.

## Data and signing

- Keep keystores, credentials, private settings, notification/file data, and
  embedded node state out of Git. See handoff for exact storage and export limits.
- A build-machine migration does not itself require changing any phone data.
- A different signing key cannot update the installed old-key app in place. The
  user accepts new-machine keys; describe the consequence before changing an
  existing installation. An original private key backup exists separately.
- Do not commit downloaded toolchains, Gradle/Go caches, generated AAR/APK files,
  or build output. Keep existing research/reference material intact.
- No GitHub Actions build is configured; local builds are the current workflow.

## Adaptive brightness next work

If asked to implement it, read `docs/requirements/` first. Recover and inspect the
optional starter archive if available; its download link is in that index.
Retain Android native auto-brightness and native learning. User-facing weights are
Dimmer / Neutral / Brighter, not exact percentage brightness promises. Root actions
must finish; do not introduce a persistent brightness helper, polling loop, or
LSPosed requirement. Probe actual firmware/foldable capabilities before applying
or restoring any brightness configuration.

# Vox Automation: instructions for the next coding agent

Read `VOX_AUTOMATION_CODEX_HANDOFF.txt` first, then `README.md`,
`docs/building.md`, `native/README.md`, and `docs/verification-0.3.0.md`.
The handoff is the project migration record, not evidence that a new APK was built.

## Current baseline

- **+plus AI** replaced Call transcripts in 0.10.0-alpha2. Read
  `docs/plus-ai-adapter.md` and `docs/verification-plus-ai-alpha4.md`.
  The adapter uses authenticated HTTP only on 127.0.0.1:8768. Keep the alpha4
  cleanup limited to retired adapter records. Do not reset other Vox settings,
  the shared vault, installed models, Android trust or root modules. Preserve
  original +PLUS AI signer checks, bounded single-job generation and 30-second
  empty-queue lease release. Never invoke the provider's global cancel API.
  Unknown provider outcomes retain ownership. Restarting cannot overlap an old
  Vox operation. Real-model and physical phone testing remain separate.
  Old transcript jobs/components are retired without deleting saved data. The
  Windows transcript worker remains disabled; preserve separate desktop AI Chat,
  ordinary file transfers and notification forwarding.
- Android Java app source/build: `dev.voxvargr.automation`, version 0.10.0-alpha6/code 44.
  Source version is not evidence that either phone has been updated.
- Phone+ recovery and automatic call grants are independent opt-ins. Read
  `docs/phoneplus-recovery.md` before changing checks or installer handling.
  Keep owner, role, signer, APK and helper pins, one attempt per boot and manual
  root-stack decisions. Keep original installers separate from snapshots.
- Flash-a-holic is the bottom main-screen section, a functional backup/recovery
  preview with explicit incomplete coverage. Read `docs/flash-a-holic.md`,
  `docs/flash-backup-format-v1.md` and `docs/verification-flash-a-holic-2026-12-28.md`
  before changing it. Preserve authentication-before-restore, exact signer/version
  and build checks, recovery journal/before-images, and own Vox/Tailscale identity
  exclusions. Module snapshots are never installer ZIPs. Taildrop acceptance is
  not remote checksum verification; no automatic local deletion. Never claim full
  Swift Backup replacement or physical root/ROM acceptance from the preview tests.
  User clarification: preserve unknown ordinary files through whole-directory
  capture; bespoke app understanding is not required for backup. Non-restorable
  Keystore-bound state is excluded. Prioritize the exact original installable
  module ZIP independently of identifying Magisk/APatch/KernelSU; never call a
  recovery tar an installer. See `docs/requirements/FLASH_A_HOLIC_SCOPE_2026-12-29.md`.
- Places has a separate default-Off vibrate master and per-place selection for
  Home, Work and Quiet. Preserve shared durable sound ownership across overlaps,
  restore after the last exit/disable/removal, leave media untouched, and retain
  unresolved sound recovery. Read `docs/verification-0.9.9.md` before changes.
- The Places map supports smooth pinch zoom, drag, tap recenter and +/-. Preserve
  focal anchoring, pointer handoff and the geofence radius in meters. Read
  `docs/verification-0.9.10.md` before changing map gestures or tile projection.
- Embedded transport pins Tailscale v1.106.7 and Go 1.27.4. Preserve the
  version-pinned Taildrop adapter and source-built AAR. Read
  `docs/verification-taildrop-alpha5.md` and `docs/taildrop.md` for current
  checks, temporary RACK recovery scope and physical test limits.
- Approved launcher artwork is separate from notification small icons. Use
  `ic_stat_vox_transfer` for file and call-transcript transfer/result notices;
  `ic_stat_vox` for every other Vox notification. The shared status card switches
  according to explicit transfer ownership, including API31-33 transcripts.
  Never use opaque launcher artwork as a notification or Quick Settings symbol.
  Preserve the former `drawable/ic_launcher` ID as an alias to the approved
  launcher; it must never retain the old shield for notification app-badge paths.
  Use `NotificationIcons.apply()` for the documented card small-icon preference;
  older firmware can enforce a launcher badge instead. See
  `docs/verification-0.9.4.md`, `docs/verification-0.9.5.md` and `design/icon-review-v2/`.
- User requires Android 12/API 31 minimum; do not add compatibility work below 12.
- Pixel light controls are optional/default-Off, root or Shizuku, with original
  Java hardware effects and physical-profile acceptance. Read `docs/pixel-lights.md`,
  `docs/pixel-light-research.md` and `docs/verification-0.6.0.md` before changes.
  Host/emulator verification does not prove physical ring expiry or power behavior.
- Ambient is a separate default-Off native loop (90% starting level, hourly idle
  fade to 25%, reset on unlocked use); normal alerts start at 90% and fade by
  10 percentage points per 10 seconds to 25%. Read `docs/verification-0.7.1.md`.
  Normal alerts stay finite and can queue ambient as fallback. Read `docs/verification-0.7.0.md`
  for the live Pixel checks and remaining overnight/power/firmware gates. Clear
  active and pending effects on stop; never forget uncertain native output.
- Notification pairing uses role selection, any-visible-peer picker, and explicit
  approval on the selected Vox device; the requester completes automatically.
  Read `docs/embedded-forwarding.md` and `docs/verification-0.5.4.md` before
  changing pairing. Preserve authenticated StableID/installation/request binding,
  expiry, stale-action rejection, and independent forwarding/source-app switches.
  `Send test notification` verifies an exact durable receipt and separately
  reports Android posting. `Check receiver readiness` inspects local state only.
  See `docs/verification-0.5.5.md` for physical paired-phone test evidence.
- Ongoing services and outgoing transfer jobs share one notification ID/channel.
  `BATTERY_OPTIMIZATION_AUDIT.md` records plain-status deduplication, required
  foreground/job refreshes, notification-unblock recovery, and measurement limits.
  Read `docs/ongoing-notification.md` and `docs/verification-0.4.4.md` before
  changing ownership or cleanup; FGS and UIDT jobs have different removal rules.
- Embedded Go/Tailscale transport; Android VPN slot remains free.
- Tailscale dependency upgrades are normal in-place Vox APK updates using the
  existing package/signing identity. Preserve settings, encrypted node identity,
  enrollment, pairing and queued work; never require uninstall/data clearing or
  re-enrollment merely to upgrade the bundled transport.
- Preserve existing automation, root hardware features, settings migrations, and
  the package ID while editing networking or unrelated features.
- Sender/Receiver roles are configurable, never inferred from a phone model.
- Carrier SMS forwarding is retired. Do not bring back SMS permissions or fallback.
- Everyday automation toggles remain visible at the top of the main screen. The
  lower adaptive-brightness, RedMagic, Tailscale/files, call-transcript,
  permissions/maintenance, and places sections are independently collapsible;
  preserve their remembered state and accessible header controls.
- Adaptive brightness is integrated as a top-level main-screen section.
  Read `docs/adaptive-brightness.md`, `docs/brightness-compatibility.md`, and
  `docs/verification-0.4.0.md`, `docs/verification-0.4.1.md`, and
  `docs/verification-0.4.2.md`, and `docs/verification-0.4.3.md`.
  Physical apply/restore has been checked on the documented Pixel and RedMagic
  builds; other device/build, long-term learning, and reboot behavior remain separate gates.
  The original starter is preserved under `extras/adaptive-brightness-starter/`.

## Local AI Chat

Version 0.9.11 adds optional bounded LM Studio diagnostics to chat runs and
transcript status/failure sidecars, plus downloaded sizes in chat model pickers.
Read `docs/verification-0.9.11.md`. Preserve exact model IDs independently of
display labels, fixed content-free error messages, peer/tree-scoped encrypted
transcript report caching, and the difference between definitive HTTP rejection
and uncertain stream/timeout outcomes. Runtime log warnings never authorize
releasing an inference reservation. No automatic model switch is performed.

Version 0.9.8 unifies chat and transcript desktop selection in a top-level
Tailscale panel with login. Read `docs/desktop-connection.md` and
`docs/verification-0.9.8.md`. The explicit shared selection uses token-free
private-tailnet authentication, retaining actual-socket WhoIs and StableID
ownership. Preserve legacy connections, per-desktop chat retries/history and
each queued recording's original worker. Never route saved work to a new PC.

Version 0.9.0 adds the optional native Java chat screen and a separate
`desktop-chat/` Python helper, using fixed private TCP 8767 and `/voxchat/v1`.
Read `docs/ai-chat.md`, `desktop-chat/README.md`, `docs/verification-0.9.0.md`
and `docs/verification-0.9.1.md` before changes. Preserve actual-peer WhoIs checks, credential/session/upload/run
ownership, exact durable submission retries and the screen-owned connection lease.
Leaving the screen detaches the subscription, never stopping the accepted PC run.
Images/documents stay local; optional research sends derived text queries and
reads validated public URLs. Model text never chooses network or PC authority.
Keep parsing in the resource-limited subprocess and preserve encrypted Android
staging, camera URI scope and private no-backup state. Inference must hold the
cooperative marker at `F:\HermesDevUpgrade\coordination\lmstudio-inference.lock`
on this PC; an occupied/ambiguous marker is never removed. Interrupted inference
can retain a helper-owned marker for explicit recovery. Do not alter Hermes,
AutoDev or LM Studio settings to make chat work. Keep readable fetched evidence
separate from search titles, and use dated location-qualified weather forecasts.
Saved terminal results cannot regress to a live-subscription warning. Consult
the verification records for the exact real-model and physical-phone checks.
Version 0.9.2 adds per-type editable role/style instructions and a static chat
widget. Read `docs/verification-0.9.2.md`. Keep fixed authority/evidence/clock rules,
encrypted per-phone overrides, exact raw request retries and durable per-run
resolved prompts. Desktop defaults reload at admission; edits never change an
accepted run. The widget only opens chat and has no periodic work or inference.
Version 0.9.3 adds a same-Activity full-screen conversation mode, scrollable
settings/preview and an IME-inset composer. Read `docs/verification-0.9.3.md`.
Back returns to settings without changing the manager listener or accepted run.
Blue source rows are hidden in the UI; preserve the structured source records.
Version 0.9.7 adds one D&D category backed by the separate local knowledge service;
read `docs/dnd-knowledge.md`, `docs/verification-dnd-chat-2026-11-16.md` and
the current readiness record `docs/verification-dnd-chat-2026-11-17.md`.
Hermes and Vox share source classifications, printed-page mappings and saved web
research while retaining separate conversations; Vox still generates through LM
Studio. Explicit prompt-selected primary editions remain mutable conversation
defaults; each accepted run retains its resolved edition and evidence separately
from the immutable raw request/hash. Keep comparisons separately labeled. Book
citations require title, edition and PRINTED BOOK PAGE; a PDF index is only an
internal locator and must never substitute for an unknown printed page.
Per-field model tags may apply automatically only at a reported valid confidence
of at least 70% with no conflict. Lower, missing/invalid or conflicting proposals
require explicit review. Never invent or rescale confidence, and preserve user
choices/defaults. `/tag PROPOSAL_ID confirm` or a replacement value, `/classify`
and `/page` are literal current-user commands only; model/source text cannot
invoke corrections. Missing evidence never authorizes web access. Preserve the
shared source-history/conclusion records and durable exact-payload save retries;
pure local book answers must not become recursive generated library sources.

## Tailscale advisory update checker

The deferred 2026-10-28 requirement was explicitly requested for implementation
on 2026-10-29. See `docs/tailscale-update-checker.md` for the daily inexact
non-wakeup alarm, opportunistic app-resume check, durable notification suppression,
and official stable metadata source. Keep errors/up-to-date results quiet and
preserve the advisory-only behavior; no component or APK is automatically installed.
Build/host/emulator checks and physical-device acceptance remain distinct.

## Call-transcript pipeline

Version 0.8.0 adds default-Off automatic call-end transcription: protected
PHONE_STATE observations, at least five seconds after OFFHOOK -> aggregate IDLE,
finite regular persisted JobScheduler slices, bounded recorder-settling scans,
and automatic pending result retrieval with backoff. Do not start UIDT jobs or
foreground services from the background trigger. Optional duration filtering
uses staged audio (exactly 5 seconds allowed; unknown withheld), and independent
completion/terminal-failure notices use durable suppression. Preserve run
cancellation generations, interrupted returning_json recovery, original worker
peer binding, and revalidation before a delayed ACK. Read
docs/verification-0.8.0.md. Physical unattended/Doze acceptance is a separate gate.

Version 0.5.3 retains the first manual BCR call-transcript milestone, bounded
recursive SAF discovery with exact-parent sidecar ownership, and accepts BCR's
actual `.oga` Ogg/Opus filenames on both Android and the desktop worker. The
desktop makes at most three durable processing attempts; terminal failures are
returned as owned `<stem>.transcript.failed.json` markers, while valid transcript
sidecars take precedence. Read
`docs/call-transcripts.md`, `desktop-worker/README.md`, the implementation-status
header in `docs/requirements/CALL_TRANSCRIPTION_DESKTOP_PLAN.txt`, and
`docs/verification-0.5.0.md` through `docs/verification-0.5.3.md` before changing its
protocol, storage, or job ownership. `Check recordings` remains a user-initiated scan;
automatic call-end work is described above. Keep the selected SAF tree bound to each queued
source, preserve exact-stem `.txt` and `.transcript.json` sidecars, and never
overwrite BCR's same-stem `.json` metadata. RedMagic upload and verified result
ACK have physical evidence; Pixel return, terminal-failure/red-X behavior,
multi-speaker call quality, and Proton cloud synchronization remain separate
acceptance gates. Vox Call Library 1.15.3 shows a small transcript icon or red
terminal-failure icon from exact-stem sidecar presence; this list indicator is
not a substitute for the structured transcript's bounded identity/hash validation.
Multiple phones may be allowlisted at once, but each desktop job and every
status/download/ACK stays bound to its WhoIs-authenticated uploading StableID;
do not add an active-device selector or route from request/model text.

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

## Adaptive brightness constraints

Read the complete contract in `docs/requirements/` before changing this feature.
Retain Android native auto-brightness and native learning. User-facing weights are
Dimmer / Neutral / Brighter, not exact percentage brightness promises. Root actions
must finish; do not introduce a persistent brightness helper, polling loop, or
LSPosed requirement. Probe actual firmware/foldable capabilities before applying
or restoring any brightness configuration.

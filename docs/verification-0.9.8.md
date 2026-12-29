# Vox Automation 0.9.8 shared desktop verification

December 1, 2026 (America/Chicago). Source version 0.9.8/code 33,
`dev.voxvargr.automation`, Android 12/API 31 minimum, compile/target SDK 36.

The APK was built and saved. Further emulator testing was stopped at the user's
request. The completed checks and the remaining Android 16 layout-test limitation
are recorded separately below. No physical phone was installed.

## Saved artifact

- `F:\Vox-Automation\VoxAutomation-0.9.8-debug.apk`
- Identical second copy: `F:\PhoneTranscripts\VoxAutomation-0.9.8-debug.apk`
- **94,783,081 bytes**, SHA-256:
  `13234e787b6fe76b4eb71fda46241f366319fd11f4179c9799e14ba5c0e47204`.
- Both copies match the verified build output. This same APK serves both phones.
- APK signature verified; signer matches the actual local 0.9.7 APK:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
- Package/version/API levels verified with aapt. Complete ZIP CRC, 16 KiB ZIP
  alignment and ELF LOAD alignment for all four packaged native libraries passed.
- Bundled native metadata matches `native/build/versions.json`; source-built AAR
  SHA-256: `9fccccca18217bb4addb92f894546894d7afec759fdd5a6f1b9cf3fe0c6f1de7`.

## Completed Android checks

- Integrated Gradle build succeeded: debug/instrumentation APK assembly,
  **245 JVM tests passed**, zero failures/errors/skips, and fresh lint with
  **zero errors, 223 warnings**. Log: `build/desktop-0.9.8-gradle.log`.
- Isolated API 31 `emulator-5620`: **all 43 selected instrumentation tests passed**.
- Isolated API 36 `emulator-5622`: **38 passed, five layout tests failed** in the
  initial run. All five failures were in `AiChatLayoutTest`; the new desktop
  selection, storage, ownership and transcript tests passed. Actual window dumps
  then showed an Android **System UI isn't responding** dialog owning input focus.
  It blocked message taps and IME served-view setup. The dialog was dismissed and
  launcher focus confirmed before a focused rerun was started. The user then asked
  to stop further testing; no result is claimed for that in-flight rerun.
- Both emulators accepted an actual same-key 0.9.7/code 32 to 0.9.8/code 33 update.
  Synthetic no-backup and preferences sentinel hashes remained unchanged on both.
  This does not establish retention of a real enrolled phone's live state.
- API 31's main screen was visually inspected: the desktop login and picker appear
  directly after the everyday controls/Aneko pet, before the collapsible sections.
- Both task-owned emulators were closed at the user's request. The pre-existing
  emulators were not modified or closed. No source/APK change followed these runs.
- Logs: `build/desktop-0.9.8-api31-instrumentation.log`,
  `build/desktop-0.9.8-api36-instrumentation.log`, and
  `build/desktop-0.9.8-api36-layout-retry.log` (uncollected rerun).

## Change and ownership

- Main-screen **Tailscale desktop** panel after the everyday toggles, with
  **Tailscale sign in / status** and **Choose Tailscale desktop**.
- One encrypted desktop StableID configures chat (8767) and transcripts (8766).
  Explicit selection uses `authMode: "tailnet"` and sends no Authorization header.
  Existing imported connections remain available until a shared selection.
- Native actual-socket WhoIs is checked before sending headers/content. Private
  membership requires a current netmap peer, the current tailnet DNS suffix and
  matching actual identity. Shared, external and jailed identities are rejected;
  tagged members of the same private tailnet are allowed.
- Desktop mode verifies actual source WhoIs, current netmap membership, source IP
  and the configured local desktop binding. Missing/malformed evidence is refused.
  Legacy valid credentials retain their original allowlist policy. Invalid or
  duplicate Authorization headers cannot fall back to token-free authentication.
- Every chat session/upload/run/Stop and call status/download/ACK remains bound
  to the authenticated sending phone's StableID. Two phones can select one PC;
  no global active-phone selector or last-sender routing is used.
- Chat state and exact saved submissions are kept separately per desktop.
  Switching cancels the old phone subscription without sending PC Stop or
  rerouting saved requests. Transcript rows retain their original worker, including
  pending ACKs; foreign-desktop rows wait unchanged until that PC is selected.
- First explicit setup can adopt only local, unbound chat drafts/prompts/encrypted
  attachment references. Unknown-owner remote work is never assigned to a new PC.

## Desktop checks

- Chat helper 0.1.4: **326 passed, 2 optional integration modules skipped**.
  `dnd_knowledge.service` and `dnd_knowledge.vision` are absent in the chat test
  environment. An existing pypdf deprecation warning remains. These skips do not
  establish real knowledge-service or real-vision acceptance.
- Transcript worker 0.1.1: **29 passed**.
- Token-free two-phone tests cover separate chats/uploads/runs/results, rejection
  of foreign Stop/SSE/attachment access, and call status/TXT/JSON/ACK isolation.
  Foreign lookups return 404; conflicting source admission returns 409. The same
  original phone can acknowledge through its preserved legacy connection.
- Windows PowerShell 5.1 autostart regression passed without registering a new
  real task. Result receipt: `.tools/desktop-test-results-2026-12-01.txt`.
- Independent review identified and corrected stale netmap acceptance and malformed
  string-valued IP lists. Regressions cover absent/false `InNetworkMap`, substring
  address confusion, foreign/shared identities and invalid-authentication fallback.

## Native and regression checks

- Full pinned native bridge suite passed with Go 1.27.4 and `ts_omit_logtail`.
  The integrated rebuild separately passed the bridge and patched Taildrop tests.
- Live isolated tsnet fixtures exercised token-free health, chat upload and call
  download without an Authorization header. Identity mismatch and shared/foreign
  peers are refused. These isolated fixtures are distinct from production phones.
- Existing idle-pump suite: **11 passed**. Mocked cooling service: **32 passed**.
- Tailscale v1.104.7, Go 1.27.4, NDK 28.2.13676358 and all four ABIs are retained.

## Current PC activation

The existing queues were idle before activation: three terminal chat runs, no
unsaved chat conclusions, and 271 complete/two failed transcript jobs. No private
call/chat contents were inspected. The worker package was updated in its existing
private Python environment; its nine installed Python files match source.

Both existing private configs were explicitly switched to `tailnet`. Hash checks
confirmed every other field, including legacy credentials, allowlists, model/tool
settings and data paths, remained unchanged. The existing **Vox AI Chat Helper**
and **Vox Call Transcript Worker** scheduled tasks were started and initially
owned their private 100.x listeners on 8767/8766. An unrelated pre-existing 172.x
listener was untouched.

On each activated service, an invalid credential returned 401; a token-free local
desktop request returned 403 because this desktop is not a phone peer in its own
netmap. Final read-only checks against actual Tailscale WhoIs/status accepted both
configured phone identities in both services. This proves current membership
recognition; it is not a phone-to-PC HTTP or model round trip.

At the last finish-phase read-only check, the call worker was still Running with
its private 8766 listener. The chat helper task was Ready with no 8767 listener.
Further checking was stopped at the user's request; the chat helper was not
restarted. Chat requires that helper to be started before use. The earlier
post-configuration hash comparison passed; no fresh final hash comparison is
claimed.

No physical phone installation, enrollment/reset, Hermes/AutoDev/LM Studio setting
change, commit/push or release publication was performed. Phone connectivity,
actual model results and unattended background acceptance remain separate checks.

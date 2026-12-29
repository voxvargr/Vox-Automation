# Vox 0.9.13 mail chat verification — December 12, 2026

This supersedes the native draft, whose artifact details were inaccurate.
The operator checked the final source, APK and receipts independently.

## Behavior and limits

- General supports `/mail search adventure science`, plain text after
  `/mail search_messages`, and both reported find-email phrases. These are
  bounded read translations. JSON/exact IDs remain supported; unknown write
  intent is refused. Mail commands do not invoke model inference or web search.
- Changes retain a durable 15-minute preview, same-phone/same-chat token,
  atomic claim, fresh full snapshot comparison and no replay of uncertainty.
  Snapshot reads and external execution are sequential, not one atomic Proton
  transaction. Existing account and Sieve validation remain authoritative.
- After valid phone confirmation, one short-lived client may execute only that
  exact write tool, once. Normal installed off/read-only policy blocks it.
  Only that tool receives the process-level act permission; shared settings
  remain ask and direct Hermes retains desktop confirmation.
- With its matching full-permission switch enabled, the extension is not
  forced to show another PC popup. The user reports enabling those switches.
  Actual account mutations and confirmation UI were not exercised. If the
  extension still asks, its result must remain pending rather than “saved.”
- Save and apply-to-existing-mail require separate previews/confirmations;
  combined applyToExisting:true is refused. No sending, message deletion,
  terminal, arbitrary MCP or global permission-changing tools are exposed.
- Android adds an accessible General-only Mail help dialog. Opening it does
  not send/change drafts. Existing General/D&D, weather, model, authentication,
  stream/cancel, attachment, widget and transport code is preserved.

## Actual verification

- Final backend: **445 passed, 2 dependency-gated skips**, one existing pypdf
  deprecation warning. Mutations were fixtures only. Final focused run:
  55 passed, 1 opt-in policy skip; installed policy was separately exercised.
- Android: **270 JVM tests passed**; assembleDebug/lintDebug passed;
  **226 lint warnings, no errors/fatal issues**.
- Live installed Proton filter list/full snapshots and requested read-only
  search passed. Scoped client/schema discovery passed; shared policy unchanged.
  No real message/filter mutation was used as a test.
- Final APK package/version, existing signer/signature, ZIP CRC, 16KiB alignment
  and actual mail-help strings in DEX passed. Native libraries and embedded
  transport metadata match the earlier0.9.12 APK.
- Only Vox AI Chat Helper was reloaded after zero pending jobs, an idle/ready
  coordinator and a SQLite admission fence without row changes. New owned
  listener PID14576 started2026-12-13T00:58:41Z (December12 locally).
  Invalid credentials still get401. Both private configs match pre-task hashes.
- Native GPT-OSS delegated to Qwen; Qwen loaded vox-android-build and
  vox-api-contracts. Escaping/match failures required reviewed guarded operator
  patches. This was supervised completion, not unattended reliability.

## Final APK

`F:\Vox-Automation\artifacts\mail-chat-20261212\VoxAutomation-0.9.13-mail-chat-final-debug.apk`

- Version0.9.13/code38; package dev.voxvargr.automation; **96,014,266 bytes**.
- SHA256: `f58bdd913a7b82bb115297f193da80b1361c2cac80e580c448bfd3c0dd30b1cb`.
- Signer: `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.

The earlier internal APK without “final” predates the finished UI and is not
the delivery. No install, push or publication occurred. Phone acceptance and
a real user-authorized saved/deleted filter remain separate verification gates.

## Files and rollback

Changed: desktop-chat/vox_chat/{proton_mail.py,engine.py}, new
desktop-chat/tests/test_proton_phone_confirmation.py,
app/src/main/java/dev/voxvargr/automation/AiChatActivity.java,
app/build.gradle.kts, docs/proton-mail-chat.md and this new record.
config.py and both private configs were unchanged in this task.

Verified backups/Git baseline/native drafts are in
`F:\HermesRebuild\inference\private\vox-mail-apk-20261212`.
Evidence is in Hermes Rebuild validation/vox-mail-apk-*.json/xml.
To roll back source, drain/stop only Vox AI Chat Helper, check for later edits,
restore changed existing files from baseline, archive only task-owned new files,
and restart that task. Preserve chat history and proton-actions.sqlite; never
clear an uncertain action to force retry. Shared permissions need no rollback.
Phone downgrade/install is not automated: preserve signing/data and Android
version-code requirements rather than uninstalling or clearing data.

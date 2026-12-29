# AI chat redesign: implementation and acceptance

General and D&D are the only visible categories. General remembers its chosen PC model;
D&D uses gpt-oss-20b-64k and retains the existing centralized knowledge/prompt/citation path.
The default is the managed GPT-OSS 64K alias. Only metadata travels through the existing
authenticated Tailscale helper endpoints; no Android loopback inference connection was added.

Old category settings are lazily displayed/saved as General. Historical runs, messages,
attachments, custom instruction keys and immutable pending retry bodies remain intact.
Retired custom instruction keys are retained for recovery, rather than merged into General.
The PC exposes only General/D&D presets while keeping legacy admission/prompt definitions
for exact old-request retries. Session category metadata is derived without rewriting the DB.

The helper reads native model metadata and managed aliases, then filters only its public
catalogue. Internal catalogues retain legacy IDs; public choices omit embeddings, internal
roles/auxiliary IDs and duplicate context aliases. GPT-OSS 64K is preferred over its base,
96K and 128K aliases. Existing metadata sizes, vision support and context budgets are retained.

Verified December 12, 2026:

- Native GPT-OSS parent delegated to Qwen/8097. The worker needed continuation,
  targeted review corrections and an assertion-guarded reviewed patch; it did not
  complete the redesign reliably without supervision. All four requested Vox skills loaded.
- Gradle `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug` succeeded.
  Actual XML reports contain 270 JVM cases, zero failures/errors. Lint has zero
  errors/fatal findings and 226 warnings; unrelated warnings were not repaired.
- Selected backend regressions initially had 210 passes and one obsolete five-category
  expectation. After correcting that public-contract assertion, the focused backend
  run had 30 passes. Across these runs, 214 distinct cases passed with no unresolved
  failures. These use fixture HTTP/model/knowledge services, not physical devices.
- Separate live metadata-only checks against the existing coordinator passed:
  GPT-OSS 64K is present with a 65,536-token budget; internal/embedding/duplicate
  aliases are absent from public choices. No inference or model load was requested.
- APK package `dev.voxvargr.automation`, version `0.9.11`, code `36`, 96,012,674 bytes.
  Build output: `app/build/outputs/apk/debug/app-debug.apk`.
  Preserved delivery: `artifacts/ai-chat-redesign-20261212/VoxAutomation-0.9.11-debug.apk`.
  SHA-256: `9f3889624cf1a308ecbe4dbecd347f3c495e2368ddb4109dff6656521b2dc9dc`.
  APK signature, ZIP CRC and 16 KiB zip alignment passed. The certificate matches
  the existing workstation signer `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
- The baseline's 249 dirty/untracked status entries were retained, including its
  pre-existing deletion. No reset, clean, stash, install, push or publication occurred.
  This is targeted preservation evidence, not a byte-by-byte audit of unrelated work.

The running helper was not updated or restarted. Deploy the matching Vox helper
changes while retaining the existing coordinator adapter before using the new
managed-alias defaults/catalog. Source/build completion does not prove live helper
deployment, emulator behavior or physical-phone acceptance. The D&D database,
central knowledge prompt/retrieval/citation implementation and inference infrastructure
were not changed.

Recovery copies are restricted under
`F:\HermesRebuild\inference\private\vox-chat-redesign-20261211`.
Restore only affected files after checking for later edits; never reset the checkout.
`recovered-preimages` contains the initial Activity/Protocol text (LF-normalized),
`verified-source-backups` contains the earlier Manager/LM/server/protocol-test sources,
the original system-prompt test and ai-chat documentation, and `reviewed-apply-backup`
contains exact pre-application bytes including Store. The reviewed manifest identifies
new files (`model_catalog.py`, `test_chat_redesign.py`, this verification document);
remove only those additions if rolling back. Keep old generated APKs and user work.

Independent receipts: `F:\HermesRebuild\validation\vox-redesign-verified.json`,
`vox-redesign-backend-focused.xml`, and `vox-redesign-live-catalog.json`.

Affected application files:

- `app/src/main/java/dev/voxvargr/automation/AiChatActivity.java`
- `app/src/main/java/dev/voxvargr/automation/AiChatManager.java`
- `app/src/main/java/dev/voxvargr/automation/AiChatProtocol.java`
- `app/src/test/java/dev/voxvargr/automation/AiChatProtocolTest.java`
- `desktop-chat/vox_chat/lm.py`, `server.py`, `store.py`, new `model_catalog.py`
- `desktop-chat/tests/test_system_prompts.py`, new `test_chat_redesign.py`
- `docs/ai-chat.md` and this verification record

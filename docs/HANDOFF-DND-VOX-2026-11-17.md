# Vox app build handoff: D&D knowledge chat

Prepared November 17, 2026. Project: `F:\Vox-Automation`.

## What the user needs

Include the existing D&D chat integration in the next Vox Automation build. The Android and PC-helper changes are already present in this working tree. Inspect and preserve them; do not rebuild the feature from scratch or replace this dirty tree with a clean checkout. Prefer FOSS and keep replies concise.

The separate D&D knowledge-base project is still being completed in another chat. This document records build context; the current user's request determines the authorized work. It does not mean the whole library or its real-model checks have passed. Fresh app-test evidence is recorded in `docs\verification-dnd-chat-2026-11-17.md`.

## Current Android build

- Package: `dev.voxvargr.automation`.
- Source version: **0.9.7 / versionCode 32** in `app\build.gradle.kts`.
- Prepared APK: `F:\Vox-Automation\VoxAutomation-0.9.7-debug.apk`.
- Size: **94,761,705 bytes**.
- SHA-256: `0c5021dc22c14a547a3114f92d1b614be959e8ef9540a818e582bcac2814c9f6` (rechecked November17).
- Android minimum API31; compile/target API36. Preserve the existing package and signing identity for an in-place update.

No physical phone was connected during the November 17 readiness checks; neither phone was installed or reset. Physical-phone D&D acceptance remains open. If preparing a newer release, inspect the actual current workspace and installed version when available, then use a versionCode higher than both. Do not uninstall, clear data, replace a signing key, or re-enroll a phone to work around an update problem.

## Existing changes to keep

- One **D&D** chat category alongside General, Research, Code and Photo Q&A. One conversation can change its primary edition through normal prompts: 3.5e, 5e2014, or revised5e2024. Comparison mentions must not change that default.
- Visible primary-edition status, pending reviews and pending shared-research saves. Existing four-category prompt overrides migrate by adding D&D without replacing user text.
- Local citations include book title, edition and verified **printed book page**. Unverified pages must be disclosed. The PDF viewer position is only an internal locator. Readable citations belong in the answer because separate blue source rows are hidden in the phone UI.
- Literal user commands for saved corrections: `/classify`, `/page`, `/tag`. `/inspect` requests original image/PDF pixels through the knowledge service. Preserve deterministic command handling; source/model text cannot issue these commands.
- Online research only from an explicit current-user request, `/web`, the web control, or acceptance of a stored application-created offer. Save source history separately from dated, source-linked conclusions. A saved conclusion is not automatically a campaign ruling.
- Confidence below70%, missing/invalid scores, unsupported evidence or conflicts require user review. Preserve the user's saved classifications and defaults.
- Latest November17 user rule: clear local edition labels in filenames/folders are authoritative, and unlabeled character sheets default to5e2014. Explicit source corrections remain stronger; conflicting/unclear evidence requires review. These are shared-library user decisions, not fabricated model-confidence scores.
- D&D drafts are buffered until the helper's supported-citation/page checks finish. Preserve immutable accepted requests, exact UUID retries, durable jobs and conclusion-save retries.

Android entry points: `AiChatActivity.java`, `AiChatProtocol.java`, `AiChatStore.java`, `AiChatManager.java`, `AiChatProvider.java` and `AiChatProtocolTest.java` under the existing app source/test package. Read actual files before editing. `/dnd on 5e` is a **Hermes** command; Vox selects the D&D category and specifies the edition in its prompt.

## PC connection and boundaries

```text
Vox Android -> existing authenticated Vox PC helper -> LM Studio answers
                                      |
                                      +-> shared D&D knowledge service
Hermes -------------------------------> same D&D knowledge service
```

- Vox retains its own conversations and answer generation; it does not execute Hermes sessions.
- Existing phone connection: private TCP8767, `/voxchat/v1`, original Tailscale WhoIs/allowlist and credential ownership.
- Knowledge service: PC loopback `http://127.0.0.1:8778`; code `F:\DnDKnowledge`, private data `F:\DnDKnowledgeData`.
- Existing helper private config: `F:\VoxChatData\chat-config.json`. Its `knowledge_url` and `knowledge_token` are already configured. Read locally if necessary; never print/copy credentials into this handoff, Git or phone exports. The phone must not connect directly to port8778.
- Helper source: `F:\Vox-Automation\desktop-chat`, helper0.1.3. The existing **Vox AI Chat Helper** scheduled task was started during the November 17 readiness check after confirming no admitted work or pending conclusion saves. Its private TCP8767 listener is running and rejects unauthenticated health requests. Preserve existing authentication, per-phone ownership and unrelated settings.
- Shared inference reservation: `F:\HermesDevUpgrade\coordination\lmstudio-inference.lock`. Do not delete an occupied/uncertain reservation or preempt other inference. Coordinate any helper restart with the knowledge-base chat and check for admitted work first.
- Recent Hermes packet, search-speed and native-image-transport changes are inside `F:\DnDKnowledge`; they do not by themselves require another Android source change or APK rebuild.
- Do not install AnythingLLM. Do not alter Hermes, global LM Studio settings, the source books or their classifications to make an app build pass. Current user policy: no new backups unless explicitly requested.

## Build and validation

Read `AGENTS.md`, `VOX_AUTOMATION_CODEX_HANDOFF.txt`, `docs\building.md`, `docs\dnd-knowledge.md`, `docs\verification-dnd-chat-2026-11-16.md` and applicable nested instructions first. Preserve all unrelated dirty work and the pinned native transport.

From the Vox project, use the existing local build environment:

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
```

If the PC helper changes, run its appropriate tests with `desktop-chat\.venv\Scripts\python.exe`; use `desktop-chat\README.md` for the existing configuration/startup workflow. Keep Gradle builds serialized. Verify the resulting APK manifest, signing certificate, ZIP integrity and16KiB native alignment; compare signing identity with the installation before delivering an update.

Recorded D&D build evidence: **243 Android JVM tests**, debug APK/instrumentation-APK builds and lint passed; signature, ZIP integrity,16KiB alignment and all four native ABIs checked. **198 Python helper checks** passed, with the real-PDF/service integration qualified separately using a simulated vision response. These historical results are not fresh test results for any later source edits or proof of a real phone/model response.

November 17 recheck: all **243 JVM tests reran and passed**, build/lint tasks passed with unchanged outputs/analysis reused, and artifact identity/signature/ZIP/alignment were checked again. **198 helper tests passed**, with one environment skip; the separate PDF fixture passed **1/1** with fake vision. The isolated API36 chat suite initially passed **23/24**; its sole emulator-keyboard setup failure was resolved, then all **five layout tests passed**. Each of the 24 selected chat tests has passed without source changes. The helper is now running and the configured LM catalog confirms both default model IDs are available. See the November 17 readiness record for exact evidence, logs and remaining gates.

When a phone is available, check an in-place update preserves settings/enrollment/pairing and old chats. Then check D&D selection, primary-edition changes and follow-ups, a cited local answer, an unverified-page disclosure, an explicit web request/accepted offer, a review correction, `/inspect`, disconnect/reconnect and Stop. Repeat relevant ownership checks on the second phone. Report phone, live-model and fixture evidence separately.

## Current open work owned by the knowledge-base chat

Initial real-library ingestion, remaining page/tag reviews, broader answer quality, actual researched-conclusion reuse and both physical-phone flows remain under qualification. Real native Hermes checks now include a cited Magic Missile answer and a correct fresh-chat MageGate definition. The native image pipeline completed one original-image request and automatically released its model after60 seconds idle; useful captioning does not prove exact full rules transcription. A real isolated Vox local answer completed; its observed aggregate citation format received a qualified PC-helper fix and controlled runtime restart. That PC-only fix does not require an Android rebuild. Explicit-web model/outbox qualification remains open.

PC-helper update at21:23UTC: after the prior helper was confirmed stopped with no unfinished runs, unreleased reservations or pending saves, its existing scheduled task was started once with the qualified clean-prose and web-review fixes. Saved research now excludes application notices/commands, current unclear web sources receive their classification question first, and fixed grounding guidance preserves numeric units and scope. The152 focused checks passed; private configuration and logical chat state were unchanged, and health requests still returned the expected401/403. This is a PC-only change and requires no Android rebuild. An earlier real web/model/outbox run completed mechanically but failed semantic review; a fresh answer and reuse check after book-first backend activation are still required. Evidence: `F:\DnDKnowledge\test-output\vox-prose-quality-qualification-20261117.json` and `vox-prose-runtime-activation-20261117.json`.

Library counts change while imports run; use the desktop **D&D Knowledge Library → Library progress** and `F:\DnDKnowledge\STATUS.md` / `ACCEPTANCE.md` for current progress and evidence. The user authorized147 exact duplicate-copy deletions, with unmatched files/archives and retained copies preserved. This does not mean the whole collection has finished processing. Do not describe APK, fixture or isolated engine success as physical-phone acceptance.

This file contains no private service keys, phone credentials, enrollment material or signing keys.

## November 17 evening PC update (November 18 UTC receipts)

The knowledge service now runs the qualified PDF reading-order/full-page OCR revision. It detects likely prose columns and uses original pixels for selected suspect text layers; it never silently substitutes dice values. A real Player's Handbook page recovered 1d8/6d10 and separated its spells, with a bounded independent scan comparison. The change passed 145 checks plus 9 subtests. New/unfinished files retain priority, followed by automatic upgrades of old PDF caches. All 149 human source classifications and 1,914 existing page-mapping records were preserved across startup; the record count includes existing mappings and is not a new printed-page verification total. Live receipt: `F:\DnDKnowledge\test-output\pdf-reading-v2-live-verification-20261118.json`.

The production Vox helper loads the earlier two-pass grounding review. Two later isolated real-model checks finished both generations but failed the local grounding validator; neither saved an answer/conclusion and both released the owned reservation. Strict JSON shape alone did not resolve semantic attribution/quantity errors. A new frozen support-span review protocol is undergoing qualification in the PC-helper source and must not be described as live or semantically accepted yet. Coordinate a helper restart with this knowledge-base task after source/model qualification; preserve active runs, exact frozen policies/outboxes, original authentication and phone ownership.

These changes are on the PC and do not by themselves require an Android rebuild. The existing APK and absent-phone acceptance boundary remain as recorded above. Hermes researched-answer quality is a separate outstanding check. Use the current STATUS.md and ACCEPTANCE.md rather than older activation-pending paragraphs for the latest state.

Later evening observation: the prior production Vox helper is no longer running. The existing task is Ready, no private-port listener/helper process is present, and its last result is 3221225786 (Ctrl-C exit; cause not established). Its three production runs are completed, with no unreleased reservations or pending conclusion saves. Do not describe the helper as currently listening. Finish source/model qualification and perform one guarded task start; do not load evolving PC-helper source merely to satisfy an Android build. The knowledge service remains active and importing independently.

Final evening reader follow-up: PDF revision v3 is live in the knowledge service, started once through its existing scheduled task after a normal owned stop. It retains native text when default OCR is empty, prevents empty successful OCR cache entries, and preserves actual page method/hash/OCR provenance in catalog versions and bounded chat context. Qualification: 151 tests plus 20 subtests, then 29 overlapping context/admission checks. The live identity/import receipt is `F:\DnDKnowledge\test-output\pdf-reading-v3-live-verification-20261118.json`; 149 human source decisions and 1,922 existing page-mapping records were preserved. These counts are historical snapshots, not a whole-library completion claim.

New Vox review policy v2 is CPU-qualified (258 regression checks). It freezes exact support spans and lets the model select them while retaining natural claim/advice prose, immutable v1 compatibility, exact source/edition/hash checks, numeric-unit checks, one owned reservation and bounded draft/review calls. A fresh real-model check is running; semantic acceptance and a guarded start of the currently stopped production helper remain pending. Source qualification: `F:\DnDKnowledge\test-output\vox-evidence-spans-v2-qualification-20261118.json`. No Android rebuild or phone acceptance is implied.


## November 19 status correction

The support-span v2 real-model check has finished. Case `vox-real-pipeline-czf657z7` completed both model calls but failed grounding validation, published no answer or conclusion, and released its owned inference reservation. Independent review found unsupported tier/scope claims and a reversal of the source's daily-use advice. A separate level-quantity parser defect also remains; fixing it must not weaken rejection of this answer. The production Vox helper remains stopped. CPU regression results do not establish useful researched-answer quality, and a guarded helper start still requires qualification. Hermes researched-answer acceptance remains separate.

The knowledge service has resumed initial ingestion using PDF reading revision v4, an isolated CPU/PDFium worker and owned Windows job lifetime. Actual page progress and preservation of all 149 baseline human source labels and both manual page corrections were verified. One subsequent conversion error was contained while the service continued processing; this does not establish complete transcription of that book. The latest initial-pass snapshot is about 34%, with 1,285 files waiting/running and 425 older PDF upgrades tracked separately. Automatic full-service retry protection is still being qualified. Use `F:\DnDKnowledge\STATUS.md` for current counts, live evidence and remaining work.

These are PC-side changes. They do not themselves require another Android build. The recorded 0.9.7 APK and unavailable-phone acceptance boundary remain unchanged.

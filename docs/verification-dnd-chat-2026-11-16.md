# D&D chat verification — November 16, 2026

Implementation is source/build verified. The live Vox helper was not restarted,
its private configuration was not changed, and no phone was installed or reset.
The knowledge-service owner coordinates activation separately.

## Changes

- Helper 0.1.3 and one `dnd` preset, with protected atomic migration of legacy
  four-type preferences. Existing prompt values and request bodies/hashes remain.
- Narrow authenticated loopback knowledge adapter; shared classifications,
  printed-page corrections and research, separate Vox conversations/inference.
- Mutable per-conversation primary edition, immutable per-run evidence/edition,
  separately labeled comparison evidence, bounded byte budgets and readable
  printed-book citations on the phone.
- Explicit current-user `/web`/web-control/search requests or a one-shot accepted application search offer. Offer/grant/focused query state is separate from immutable raw request bodies/hashes; quoted/code examples, model prose and hypothetical instructions grant no authority. Unclear sources
  show identifying context and exact `/classify` instructions. Literal user
  `/classify` and `/page` commands save corrections without model generation;
  source/model text cannot invoke them.
- Frozen source markers render exact trusted readable citations; unsupported markers or explicit unverified page claims withhold the D&D draft before display/persistence or shared conclusion saving, without a model retry.
- Durable outbox saves web-researched conclusions, retries exact payloads after
  restart and does not turn pure local book answers into generated library sources.
- Android D&D selection, cached primary status, pending save/review notices and
  existing authentication, ownership, encrypted state, retries and subscriptions.

## Passed checks

- **198 Python helper checks**, including the actual standalone catalog/service
  and authenticated HTTP adapter with synthetic F: data, fake model and fake web
  provider. The final focused guard/offer/D&D run passed 87 cases. Together with
  cross-project integration, these cover mutable/default editions, per-phone namespace isolation, missing-edition
  questions, source/page correction commands, immutable old evidence, no implicit
  web, distinct source/conclusion records, exact outbox retry after restart,
  prompt migration and endpoint/redirect restrictions.
  An additional focused HTTP integration run verified a pending 50% topics proposal
  corrected by `/tag` into persistent user-origin CSV topic tags without a model call.
  Correction jobs run before inference admission and take priority over GPU-blocked
  ordinary questions. Real foreign-marker regressions prove `/classify`, `/page`
  and `/tag` complete without LM catalog/generation calls or owned reservations,
  preserving the foreign bytes. Ordinary answers retain their inference gate.
  Interrupted metadata mutations report an unconfirmed outcome rather than an
  assertion that cancellation undid a saved correction.
  The separate PDF-vision integration test skips in the helper environment,
  keeping the PDF rasterizer isolated in the knowledge environment. That test
  **passed separately** using real PDF pixels, the actual authenticated service,
  and a fake vision model: internal position 9 cited printed book page 203; the
  service owned its `dnd-vision` reservation and Vox made no second model call.
  A foreign checkpoint produced a terminal 423 refusal without marker changes
  or automatic polling. Stop/timeout cases retain service custody and an
  unconfirmed outcome, with exact UUID retries never resubmitting inference.
- Trusted-offer regressions cover focused original query instead of bare “yes”, exact replay, single use, decline/new topic/edition change, metadata preservation, quoted replies and delayed old completions. Citation regressions cover invented internal page 9 versus printed 203, unknown markers, frozen old citations after an A-3 correction, no provisional Vox draft leakage, no invalid-draft conclusion save, and ordinary mechanics numbers.
- Staged Hermes: **22 plugin cases plus one actual native-host case** qualified in the existing PM-selected dependency environment. The complete pre-cache-filter run passed 22 cases; the final filter bytes then passed its new cache-reuse case, durable-save regression and native host fixture. No dependencies were installed into Hermes. Its final reply guard is bounded; provisional streaming remains visible and actual GUI offer visibility is not verified.
- **243 Android JVM tests**, zero failures/errors.
- Debug APK and Android instrumentation APK built. New `AiChatDndTest` compiles
  and tests one conversation changing primary editions while retaining its session
  and private preferences, but was **not executed** on a device.
- Android lint: **zero errors, 221 warnings**.
- Normal Gradle graph rebuilt the pinned native transport and passed cached Go
  bridge/Taildrop host suites. Four native ABIs had ELF LOAD alignment at least
  16,384 bytes; native AAR verification passed. The final 0.9.7 version build
  reused this verified native AAR without rebuilding it.
- APK v2 signature verified; existing workstation certificate SHA-256 remains
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
  APK `zipalign -c -P 16 -v 4` passed.
- Helper dependency check and Python compilation passed. Existing pypdf legacy
  decompression-setting deprecation is the sole Python warning.
- Live authenticated knowledge-service context at `127.0.0.1:8778` returned
  primary `5e-2014`, zero sources and `web_requested=false`. This checked the
  actual credential/API contract against the empty production catalog; no
  synthetic books were seeded into it.
- Sixteen existing source/test/configuration-description files were backed up
  before edits and SHA-256 rechecked under
  `F:\DnDKnowledge\recovery\vox-baseline\manifest.json`.
  The helper state preceding the correction-admission repair is separately
  preserved under `F:\DnDKnowledge\recovery\vox-metadata-loop-baseline`.
  The helper state before `/inspect` wiring is preserved under
  `F:\DnDKnowledge\recovery\vox-inspect-baseline`.

Reproduction from the helper directory:

```powershell
$env:PYTHONPATH = 'F:\DnDKnowledge\src'
.\.venv\Scripts\python.exe -m pytest -q --basetemp F:\DnDKnowledge\test-output\offer-citation-final-vox
```

The PDF visual integration uses the knowledge environment with both source roots:

```powershell
$env:PYTHONPATH = 'F:\Vox-Automation\desktop-chat;F:\DnDKnowledge\src'
F:\DnDKnowledge\.venv\Scripts\python.exe -m pytest -q F:\Vox-Automation\desktop-chat\tests\test_dnd_visual_integration.py --basetemp F:\DnDKnowledge\test-output\offer-citation-final-visual
```

The optional cross-project integration test skips when `dnd_knowledge` is not on
the Python import path. Its catalog, web provider and LM are isolated fixtures;
it does not access the real collection or an inference runtime.

Reproduction from the Vox project:

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
```

## Artifacts and acceptance limits

The ready D&D debug build is **0.9.7/code 32**, package
`dev.voxvargr.automation`. The actual APK manifest was checked. It has not been
installed on either phone. Before the version/instructions edit, both already
dirty files were copied and SHA-256 verified under
`F:\DnDKnowledge\recovery\vox-release-0.9.7-baseline\manifest.json`.

- `app/build/outputs/apk/debug/app-debug.apk` and the hash-verified ready copy
  `F:\Vox-Automation\VoxAutomation-0.9.7-debug.apk`: 94,761,705 bytes; SHA-256
  `0c5021dc22c14a547a3114f92d1b614be959e8ef9540a818e582bcac2814c9f6`.
- `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`: SHA-256
  `deee0594ec4a27ec3ee4e3e738dc8fbbb0f5161fe516275260c5efd9f9712073`.

Final signature, 16 KiB alignment and complete ZIP integrity checks passed. All
four native ABIs remain present. The Gradle JVM, debug, instrumentation-build
and lint tasks passed for 0.9.7; unchanged JVM results were reused appropriately.

No connected Android devices or configured AVDs were available. Physical-phone
chat, current model quality, full-library retrieval/OCR quality and live helper
activation remain separate acceptance gates. Source/build/mock results do not
establish those outcomes. The shared service's real-source pilot and ingestion
are owned by the standalone knowledge-service project.

Final consent/citation source and doc baselines are hash-verified under
`F:\DnDKnowledge\recovery\user-web-consent-baseline`,
`citation-guard-baseline` and `offer-citation-docs-baseline`. Fresh read-only ADB
status still reports zero connected and zero unavailable devices; the ready APK
hash above remains unchanged. No Android source changed during these repairs.

# Vox Automation 0.9.11 verification

December 6, 2026 (America/Chicago). Android version 0.9.11/code 36,
chat helper 0.1.5, transcript worker 0.1.2. Same package, API 31 minimum,
compile/target SDK 36 and workstation signer. No native source/dependency change.

## Behavior

AI Chat and call-transcript status can include an optional bounded `diagnostic`:
`schema:1`, `source:lmstudio`, `code`, `message`, `model`, `severity`, and
`runtime_state` (`unconfirmed`, `rejected`, `completed`). Optional evidence/stage
metadata stays on the PC. Android validates and stores only the display fields.

Recognized model-loading, memory-fitting, insufficient-memory, missing-model,
context, architecture, timeout and connection failures use fixed explanations.
No raw HTTP body, model output, prompt, token, path or stack trace becomes an
error message. Chat warnings can appear during inference and remain with a
completed answer. A final bounded log drain also catches fast completions;
watcher cancellation drains its outstanding filesystem read before another read.
Stronger request evidence cannot be replaced by weaker correlated log evidence.

Only newly appended current-day LM Studio server-log bytes are considered, at
most two files and 256 KiB. Exact requested model names or a trusted catalog
entry-point path bind observations. Another POST or model load invalidates an
unscoped warning binding. Stale/unrelated/malformed/unreadable evidence is ignored.
Log evidence never proves runtime idleness and never authorizes releasing a chat
inference reservation. Definitive HTTP request rejection retains the existing
safe lease-release behavior; incomplete streams/timeouts retain uncertainty.

Model discovery includes validated `size_bytes` from the native LM Studio catalog
or local model index. Both chat model pickers and selected labels show download
sizes in GiB/MiB, with unknown-size fallback. These values can include vision
projector files and do not estimate VRAM/RAM usage. Decorated labels never become
request model IDs. No model is switched, downloaded, loaded or reconfigured by
catalog discovery.

Transcript diagnostics persist in job status and identity-validated failure
sidecars. A separate encrypted latest-report cache is scoped to the selected
worker peer and SAF tree. Successful recognized warnings also remain in structured
results. Three-attempt processing, peer/result ownership, exact source hashes,
queued work and existing summary-model configuration remain. Transcript model
selection is still a PC worker setting; no new transcript model picker was added.

## Fresh validation

- Chat helper: **383 passed, two skipped**, using isolated stores, fake identities
  and synthetic local HTTP/model/log fixtures. Existing pypdf deprecation warning
  remains. Tests include definite-rejection lease release, uncertain SSE/timeouts,
  late model-load reports, live and fast-completion warnings, evidence priority,
  model-size validation, additive migration, unchanged raw request hashes and
  phone ownership. No real model inference was sent by the agent.
- Transcript worker: **41/41 passed**. Real synthetic loopback HTTP errors,
  bounded/malformed responses, scoped warnings, successful warning publication,
  persistence, old-queue migration and retry/ownership checks passed. Its mirrored
  diagnostic parser matches the chat parser byte-for-byte.
- Android: **267 JVM tests passed**, zero failures/errors/skips. Debug APK and test
  APK built. Lint: **zero errors, 223 warnings**.
- Dedicated new API 31 x86_64 emulator: **17/17 instrumentation checks passed**,
  covering chat layout/model-label selection, saved terminal/subscription results,
  encrypted storage and durable peer/tree-scoped transcript diagnostics. The
  test emulator was shut down afterward. No physical phone was installed/reset.
- **11 idle-pump regressions and 32 mocked cooling-service checks passed**.
- Existing real source-built AAR freshly verified: all four ABI ELF alignments
  at least 16 KiB; pinned Tailscale v1.104.7 / Go 1.27.4. AAR SHA-256
  `9fccccca18217bb4addb92f894546894d7afec759fdd5a6f1b9cf3fe0c6f1de7`.
- APK certificate, manifest/version, 16 KiB ZIP alignment and copy hashes passed.
  `git diff --check` passed with existing CRLF notices. Concurrent unrelated dirty
  work was preserved; no commit, push or release publication was performed.

Android reproduction:

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug -x :app:buildEmbeddedTransport --max-workers=2
```

The exclusion reuses the freshly verified unchanged source-built AAR.

## APK and activation

- `F:\Vox-Automation\VoxAutomation-0.9.11-debug.apk`
- Identical copy: `F:\PhoneTranscripts\VoxAutomation-0.9.11-debug.apk`
- **94,815,877 bytes**, SHA-256:
  `fe210305962cb8ad28ba2cbb7dd89ec8f96c46231698404d295d4abbce902fa0`.
- Signer SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.

Both production queues were idle before activation: chat had three complete and
one previously interrupted run; transcripts had 387 complete and three failed
jobs. Consistent SQLite backups were saved under each existing private runtime's
`backups/lm-diagnostics-20261206-201253/` directory. Only the two verified task-owned
helpers were stopped. Chat metadata was updated in its dedicated editable
environment; worker 0.1.2 was installed only in its dedicated production venv.
Build isolation supplied temporary packaging tools after a no-isolation attempt
found no setuptools backend; runtime dependencies were not upgraded.

Both scheduled tasks were restarted and verified listening on their existing
private ports 8767/8766 with new task-owned PIDs. Negative desktop-origin HTTP
probes returned expected 403 responses. These are local responsiveness/auth
checks, not phone acceptance. Both private configuration hashes were unchanged.
Raw chat request bodies/hashes/statuses and transcript ownership/hash/state/attempt
rows matched the pre-update backups. Direct metadata-only discovery returned
16 models, all 16 with sizes. No real prompt or recording was submitted.

The earlier interrupted Inkling run's exact reservation remains untouched. Its
saved result was not rewritten or replayed. It still requires explicit own-marker
recovery after independent runtime-idle confirmation; this update does not turn
a log failure or unloaded catalog into permission to clear a reservation.

Real phone installation, current physical tailnet/UI behavior, real model quality,
and a real future LM Studio failure/warning roundtrip remain separate acceptance
checks. LM Studio/Hermes/AutoDev settings and phone identities were not changed.

# Call transcripts retirement and +plus AI replacement

Implementation update: 0.10.0-alpha2/code 40 replaces the section and retires old
phone jobs/components while preserving data. The user subsequently selected the
reusable localhost HTTPS adapter rather than a Budgie fork, authorized a root
certificate installation button, and authorized APK publication for phone testing.
The feasibility discussion below records the earlier decision point; current
behavior and limitations are in [adapter setup](../plus-ai-adapter.md) and
[verification](../verification-plus-ai-2026-12-29.md).

User request, 2026-12-29: retire/disable the Windows transcript pipeline now,
and record a reminder for the next Vox Android edit/build to remove its old
transcript section and replace it with **+plus AI**. This is a project reminder,
not a time-based task or an instruction to build an APK in this maintenance turn.

## Completed Windows retirement

- `Vox Call Transcript Worker` scheduled task disabled; its worker processes and
  expected private-tailnet TCP 8766 listener stopped. Nothing was processing:
  read-only queue aggregate was 468 complete and 11 failed jobs.
- The shared watchdog now monitors **AI Chat only**. The transcript helper entry
  was removed from its private configuration. No worker config read, health probe,
  restart attempt or transcript failure notice is scheduled by that watchdog.
- The separate `Vox AI Chat Helper` remains running; the existing hourly/logon
  watchdog remains enabled for chat. A fresh real watchdog cycle returned zero
  and reported chat healthy. Existing resource-manager AI controls use admission
  pause/resume, not automatic task re-enabling; they were inspected, not changed.
- Saved recordings, transcripts, queue, model files, worker configuration and
  backups were retained. Disabled task registration is retained for deliberate
  rollback, with no active worker timers. No LM Studio model/unload operation or
  shared inference-marker change was performed.
- Hash-verified before-images and exported task XML are private under
  `F:\VoxCallData\retirement-20261229-173740\`. Do not copy them into Git.
- Validation: 40 Python watchdog tests passed; Windows PowerShell 5.1 script
  checks passed, including refusal to query/start the retired helper and continued
  chat-only ownership/health checks. No APK built or personal phone changed.

An unrelated listener remained on another virtual interface at TCP 8766. It was
not the worker's private binding and did not return its authenticated health
protocol; it was left untouched rather than terminating an unverified process.

## Original Android requirements (implemented in alpha2)

1. Remove **Call transcripts** from the main screen and cancel its old phone-side
   scan/upload/result-poll/retry scheduling during upgrade. Preserve already saved
   recordings, transcript sidecars, settings/recovery evidence and shared services.
   Old phone builds are unchanged by this Windows retirement and may still retry
   until their existing automatic-transcription switch is turned off or upgraded.
2. Add **+plus AI** in its place, consistent with existing collapsible sections.
   Include installed package/version, permission request, verified available
   models, readiness and an explicit local generation test. The optional provider
   must not change Vox's Android 12 minimum or silently redirect existing PC work.
3. Use the actual packages from the supplied Phone+ handoff:
   `app.plusos.ai`, `app.plusos.phone`, `app.plusos.phone.transcriber`.
   Keep Phone+ responsible for recording/transcription/screening; Vox provides
   setup, backup and verification. Do not introduce a second recorder or cloud
   fallback. Never claim universal rooted-phone support from one Pixel result.
4. Keep desktop AI Chat and its connection/pairing ownership separate from the
   retired transcript transport. Preserve ordinary Taildrop and notification
   forwarding. Retain saved data while deleting obsolete pipeline code.
5. Follow the current APK publication preference when an actual build is planned:
   ask whether to publish to the connected repository with a release update;
   building alone is not publishing consent. Keep the current signing identity.

## Budgie feasibility, source reviewed 2026-12-29

The user's screenshot shows **Custom (OpenAI-compatible)**. Current Budgie source
supports that path, but validates custom addresses as HTTPS and makes HTTP
chat-completions calls. +PLUS AI supplies an Android Binder/AIDL service, not an
OpenAI HTTP endpoint. A plain `http://127.0.0.1` setting is therefore not a working
integration with the reviewed stock builds.

Initially proposed integration: add a native **+PLUS AI (on device)** cleanup provider to
Budgie. Request `app.plusos.ai.permission.USE_AI`, discover available installed
models, load through the provider, pass the cleanup system instruction and the
recognized text, and consume the result with correct busy/cancellation handling.
Preserve Budgie's prompt, insertion and raw-text failure behavior. This requires
a source change/build of Budgie, or upstream adoption; none was done in this turn.

Budgie's existing local speech recognition can remain unchanged. The resulting
flow would be local Budgie recognition -> +PLUS AI text cleanup -> insertion in
the original field. Root and Windows are unnecessary for this app-to-app path.
No cloud fallback should run for the local provider. Loading must respect phone
memory, model context and +PLUS AI's single-generation limit, including Phone+
summaries using the same service.

Final user decision: implement the reusable OpenAI-compatible loopback bridge in
Vox, retaining stock Budgie. HTTPS trust is handled by an explicitly installed
per-install public CA root module. The listener starts only on user action and
does not start after boot; it remains available when enabled without retaining
Vox's model lease past the 30-second empty-queue deadline.

References:

- [Budgie provider/address validation](https://github.com/AIviary/Budgie/blob/main/app/src/main/kotlin/io/github/oorgalorg/budgie/CloudProvider.kt)
- [Budgie cleanup request and result handling](https://github.com/AIviary/Budgie/blob/main/app/src/main/kotlin/io/github/oorgalorg/budgie/PostProcessor.kt)
- [+PLUS AI service interface](https://github.com/plus-for-grapheneos/plus/blob/main/ai/src/main/aidl/app/plusos/ai/IAiService.aidl)
- [+PLUS AI service implementation](https://github.com/plus-for-grapheneos/plus/blob/main/ai/src/main/kotlin/app/plusos/ai/AiService.kt)

The supplied Phone+ handoff is supporting material, not blanket authorization to
run its scripts, install modules, change defaults or publish private download links.

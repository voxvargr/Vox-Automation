# Call transcripts

Vox Automation 0.8.0 adds optional automatic call-end transcription to the
existing verified BCR transcript pipeline. It recursively scans a selected Android document tree, sends eligible recordings
through Vox's existing embedded Tailscale node, and saves verified result
sidecars beside the originals. Automatic mode and its optional result notices
and short-recording filter all start Off.

## Automatic use (0.8.0)

After selecting the folder and choosing the shared Tailscale desktop, enable
**Auto transcribe after calls** and grant Android's Phone permission. No phone
number, call log, SMS permission, root, or new desktop component is needed.
Enabling also checks existing eligible recordings without transcripts.

An observed OFFHOOK-to-IDLE transition queues work no earlier than five seconds
after the phone call ends. Duplicate state broadcasts do not create another
queue; aggregate device state prevents one SIM's idle event from ending another
active call. Ringing pauses automatic transfers; missed/unanswered ringing alone
does not invent a completed call. This uses Android telephony state, so third-party
VoIP calls without those transitions are not covered.

Ordinary persisted, network-constrained JobScheduler work performs finite
two-minute slices, reuses deterministic upload reconciliation, and retrieves
accepted results before adding more uploads. It releases the embedded node
between slices rather than keeping a foreground transfer alive while the desktop
works. Three settling scans allow BCR time to publish its final file; pending
desktop work, interrupted transfers, and offline errors continue automatically
with backoff from 30 seconds to 15 minutes. Boot/unlock/app resume reconcile
durable pending work. Android quota, Doze, network, OEM restrictions, and a forced
stop can delay it; five seconds is a minimum delay, not a delivery deadline.
After force-stop, reopen Vox. The selected folder grant and desktop connection
must remain usable, and the desktop must be running and reachable.

**Ignore recordings shorter than 5 seconds** measures the staged audio itself.
Exactly five seconds is accepted. Unknown duration is withheld while the filter
is enabled and reported separately; disabling the filter allows it to be checked
again. This applies to manual checks too. Already accepted desktop jobs still
return even if the filter is enabled later. Unchanged skipped sources are cached
to avoid repeated staging.

Duration lookup tries Android metadata, the audio track's declared duration, and
an original bounded Ogg/Opus timing reader. The independent reader checks page
checksums, one stream identity, page ordering, packet timing, pre-skip, and a
complete end marker. Unsupported or inconsistent streams stay unknown. There
is no universal KB cutoff: Opus varies its bitrate with the signal, so a long
quiet recording can be smaller than a short spoken recording. Timing follows
[Ogg/Opus RFC 7845](https://www.rfc-editor.org/rfc/rfc7845.html);
[RFC 7587](https://www.rfc-editor.org/rfc/rfc7587.html#section-3.1.2) explains the
variable bitrate behavior.

**Notify when a transcript is ready** and **Notify on failure or a recording
conflict** are independent options. Completion follows readback verification of
both sidecars; failure means a terminal desktop failure or a local publication
conflict. Temporary transport/offline errors remain pending without repeated
failure notices. Notices omit call names and content, have their own **Call
transcript results** Android channel, and need Android notification permission.
Durable suppression consumes an outcome before posting, so a process interruption
at that boundary can lose a notice rather than post a duplicate. The panel and
sidecars remain the result record.

Turning automatic mode Off cancels its scheduled/running phone work without
removing recordings or accepted desktop jobs. **Check recordings** remains
available for manual checks. Removing the desktop connection disables automatic
mode. Queued sources retain their desktop peer binding; changing the connection
does not silently reroute them. See [current verification](verification-0.8.0.md).

## Components and data flow

1. Vox receives persisted read/write access to the `Recordings/calls` folder
   through Android's folder picker. The path is not hardcoded.
2. **Check recordings** recursively finds supported, stable audio whose stem has
   no `.txt` companion in the same parent folder. Existing companions and BCR's
   `.json` metadata are preserved. A complete scan is bounded to 5,000 total
   child entries and 32 nested folder levels; ambiguous/cyclic provider results
   abort rather than producing a partial queue.
   BCR's Ogg/Opus output uses `.oga`; Vox accepts `.oga`, `.ogg`, and `.opus`,
   plus the previously documented bounded formats. If SAF omits a usable size,
   Vox probes descriptor metadata off the UI thread but still refuses unbounded,
   empty, or over-512-MiB input.
3. Vox stages and hashes a private copy, derives a deterministic job identity,
   and streams it to the configured desktop through private tailnet port 8766.
4. The worker verifies the request, commits it to SQLite/private storage, stages
   the original in the configured local backup folder, and processes one job at
   a time with FFmpeg and whisper.cpp.
5. Optional sherpa-onnx diarization supplies anonymous speaker intervals. Without
   verified intervals, the worker says `Unknown speaker`; it does not invent
   people or force two speakers.
6. A loopback-only LM Studio request summarizes the transcript. The summary model
   never rewrites the verbatim ASR segments. Model loading is JIT with a bounded
   TTL when optional server autostart is enabled.
7. Vox downloads and verifies the TXT and JSON hashes, rehashes the current
   source, verifies its saved parent-folder identity, writes and reads back both
   sidecars in that exact parent, then acknowledges the worker.
8. A terminal worker failure is also identity-bound. Vox rehashes the unchanged
   source and creates/readback-verifies `<stem>.transcript.failed.json` in that
   exact parent without overwriting an existing document. It reports the job as
   failed instead of pending; a valid transcript sidecar remains authoritative.

The desktop processes one verified source at a time. A failure inside its local
media, ASR, required diarization, summary, or result-generation pipeline receives
at most three durable attempts across restarts. The third failure is terminal and
reported only as the sanitized `processing_failed` code before the queue moves on;
safe status also reports `attempts`, `max_attempts`, and a `terminal` boolean that
is true only for final failed jobs. Upload/admission rejection and source/result
integrity failures are not repeatedly processed: they remain
immediate rejection or terminal failure because retrying unchanged corrupt bytes
cannot repair them and could conceal an integrity fault.
For a terminal job that never produced a result, result-backup status becomes
`not_available` rather than retrying forever. Any pending original-audio backup
continues independently, and an explicit repaired-job requeue restores result
backup to `pending`.

An operator may repair and explicitly requeue an integrity failure while its
durable attempt count remains below three. Once Vox has observed any terminal
desktop state, however, it saves an owned `<stem>.transcript.failed.json` beside
the recording and stops polling that job. Repair and requeue the desktop job
first; only then remove that phone failure marker and tap **Check recordings** to
resume. Removing the marker before desktop recovery only causes the same terminal
status to be recorded again. Processing failures that exhausted all three
attempts are deliberately non-retryable.

For `example.m4a`, the result names are `example.txt` and
`example.transcript.json`. The TXT begins with `example.m4a`, followed by
**Detailed call summary** and **Full transcript** sections. The structured JSON
contains timestamps, anonymous speaker labels, source/model provenance, and
quality warnings. It deliberately does not use `example.json`, which belongs to
BCR metadata.

## Desktop setup

Install the worker into a dedicated private Python environment and follow
[`desktop-worker/README.md`](../desktop-worker/README.md). Production setup needs:

- the desktop's actual 100.x Tailscale address and StableID;
- private-tailnet authentication, or the legacy per-phone StableID allowlist;
- local FFmpeg/ffprobe, whisper.cpp, and a Whisper model;
- a loopback LM Studio server/model, or its explicitly enabled loopback
  autostart option;
- an optional validated sherpa-onnx diarization command; and
- a dedicated worker data directory plus optional Proton Drive local folder.

Initialize production configuration with an explicit desktop identity,
`tailnet` authentication mode, and backup directory. Run `doctor` and start
`serve`. In Vox 0.9.8, **Choose Tailscale desktop** near the top of the main
screen configures both transcripts and AI Chat without an import file or token.
See [shared desktop setup](desktop-connection.md). Legacy bearer/allowlist
configuration and private connection exports remain supported for older clients.

The listener refuses a production start unless its configured 100.x address and
desktop StableID match the live local Tailscale node. Each request must also pass
Tailscale WhoIs and live private-tailnet membership checks in `tailnet` mode.
Legacy credential connections retain their bearer-token/allowlist checks.
Do not expose port 8766 with Funnel,
router forwarding, or a public/LAN bind. LM Studio remains on loopback.

For multiple phones, choose the same desktop on each phone. No desktop model,
backup, listener, or active-device setting is switched between calls. The worker records the authenticated uploading peer
on each job; only that same StableID may poll, download, or acknowledge its
result. Other phones receive `404`, and each job keeps its own backup subfolder.
Each phone still needs its one-time folder and desktop selections.

`install-user-task.ps1` can register a hidden, normal-user Task Scheduler entry
using an explicitly selected `pythonw.exe`. It refuses to replace a same-named
task unless explicitly requested. On the current workstation, **Vox Call
Transcript Worker** is registered for user logon with
`F:\VoxCallData\python\Scripts\pythonw.exe` and the private production config.
After the 0.5.2 `.oga` compatibility update, the empty manual worker was stopped
and this scheduled task was started successfully. It is now the production
listener; an actual sign-out/sign-in trigger remains a separate persistence check.
The 0.5.3 worker was then installed with a controlled task restart while the
durable queue was active. It is Running on `100.89.212.32:8766`; the interrupted
active call was safely requeued as its next bounded attempt. See the 0.5.3
verification record for the observed queue state and limits.

## Phone setup and manual use

The app requires Android 12 or newer. In Vox:

1. Use Tailscale login near the top of the main screen if needed, then tap
   **Choose Tailscale desktop** and select the PC running both updated helpers.
2. Expand **Call transcripts** and tap **Choose Recordings/calls folder**.
   Select the folder itself.
3. Start the desktop worker in `tailnet` mode and tap **Check recordings**.

The button scans every eligible missing-sidecar recording in the selected tree
and its subfolders, not only the newest.
The final status distinguishes supported audio filenames from unavailable-size,
empty, oversized, and other/sidecar files, so another zero result identifies the
rejection class without exposing call filenames.
It also reports the cumulative terminal-failure count. Failed jobs have a sibling
failure marker and do not remain in the pending count.
It briefly rechecks file stability, stages bounded private copies, uploads work,
and polls for results for a limited time. If processing remains pending, automatic
mode continues retrieval when enabled; otherwise tap the button later.
Deterministic job lookup avoids duplicating accepted audio.

Folder selection and the source's opaque parent-document identity are stored with
every source row. Changing the selected tree or moving a source does not route an
older pending result into a different folder. If a recording changes,
Vox treats it as a new source version and will not reuse stale output ownership.
One failed or conflicting row does not prevent later rows from being checked.

**Recover interrupted sidecar return** is narrow recovery for a saved
create-start marker when no same-name document actually exists. It never deletes
or overwrites a sidecar. Review the folder before using it after a provider or
process interruption.

## Storage and privacy boundaries

- Audio, queue data, credentials, results, and embedded-node state are private
  runtime data and are excluded from Git.
- The worker retains originals and completed results for review. Phone ACK does
  not delete them automatically.
- A source conflict, hash mismatch, wrong desktop identity, revoked SAF grant,
  malformed result, or existing sidecar stops automatic publication.
- The Proton stage uses a per-call/job folder and verifies copied hashes. It does
  not mirror phone deletions or silently overwrite another source version.
- `backup staged locally` means only that files reached the selected local Proton
  Drive folder. Confirm the Proton client/account and web copy separately; result
  return never waits for cloud synchronization.
- The summary and transcript can contain highly sensitive call information.
  Treat sidecars and worker backups with the same privacy as the audio.

## Companion library

The companion fork is separately packaged as `dev.voxvargr.bcrgui` with the label
**Vox Call Library**, so it can be tested beside the existing BCR GUI. It ignores
TXT/transcript JSON sidecars in the recording list, validates a structured
sidecar against the selected recording's filename and streamed SHA-256, and uses
a bounded TXT fallback only when structured JSON is absent. A present but invalid
or hash-mismatched JSON sidecar fails closed. Summary and escaped plain text remain
browsable while playback and timestamp seeking are available.
Version 1.15.3 shows a small document icon beside duration when an exact-stem TXT
or structured transcript exists, and a red X when only the exact-stem terminal
failure marker exists. This fast list indicator uses filename presence; it does
not parse/hash the failure marker during list rendering.
Its old on-device inference service is disabled for this desktop workflow.

Installing, signing, or replacing either GUI on a physical phone was not part of
the source implementation. The companion is GPLv3; preserve its source/license
obligations when distributing it.

## Not implemented or not yet proven

- The 0.8.0 automatic implementation has separate host/emulator verification;
  physical post-call timing, unattended return, reboot, Doze, dual-SIM/OEM behavior,
  and long-term power use still need acceptance on each phone. There is no
  continuous folder watcher.
- RedMagic physically uploaded all 128 eligible `.oga` recordings observed in
  its first 0.5.2 run; the worker database later showed 17 phone-acknowledged
  returns and continued processing the remaining queue. Pixel upload/return,
  failure-marker return, and physical Call Library icon behavior remain unproven.
- The public desktop fixture contains one speaker. It proves neither diarization
  separation nor accuracy on two-person, overlapping, noisy, Bluetooth, long,
  or private calls.
- CPU whisper.cpp and a small English model are a working prototype, not a claim
  of best possible transcription accuracy. Compare models using consented calls.
- JVM, native host, loopback fixture, emulator, and companion build results are
  separate evidence from physical phone, Doze, VPN coexistence, and storage-
  provider behavior.
- A local Proton copy is not verified cloud backup.

The original automatic-flow design and full acceptance matrix remain in
[`docs/requirements/CALL_TRANSCRIPTION_DESKTOP_PLAN.txt`](requirements/CALL_TRANSCRIPTION_DESKTOP_PLAN.txt).

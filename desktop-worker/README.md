# Vox call worker

Local Python 3.11+ worker for Vox Automation call transcripts. It uses the standard
library for HTTP, SQLite, auth, queuing and backup staging. Speech recognition uses
a local whisper.cpp binary and model; audio conversion uses local FFmpeg. Text
summaries use an OpenAI-compatible **loopback** LM Studio server. No audio or text
is sent to a cloud service by this worker.

## Setup

From this directory, install with `python -m pip install -e .` (or set
`PYTHONPATH` to this directory). Initialize a test-only loopback instance:

```powershell
python -m vox_call_worker --config "$HOME\.vox-call-worker\worker-config.json" init --loopback-test
```

For a real tailnet listener, obtain the desktop **StableID** and actual 100.x
address from `tailscale status --json`. New production configurations use
`auth_mode: "tailnet"`; the phone needs no connection file or token:

```powershell
python -m vox_call_worker --config "$HOME\.vox-call-worker\worker-config.json" init --listen 100.x.y.z --desktop-peer-id DESKTOP_STABLE_ID --auth-mode tailnet --backup-dir "F:\Proton Drive\My files\Call Backups"
```

Sign in to Tailscale in Vox, then use the main screen's **Choose Tailscale
desktop** for both call transcripts and chat. Both helpers must be running on
the selected desktop, on their existing separate ports. A wrong/offline device
fails to connect. Every token-free request verifies actual-socket WhoIs plus the
current local netmap, matching StableID, direct membership, MagicDNS tailnet
suffix and source address. Shared/external nodes and incomplete evidence fail
closed; tagged private members are allowed.

Tailscale WhoIs binds each accepted job to the phone StableID that uploaded it.
Status, result downloads and ACK return `404` to every other phone, even when it
knows the job ID. Each phone's source UUID keeps its recordings as separate jobs.
There is no active-phone selector: both phones may use the same desktop at once.

To migrate an existing worker, stop it while idle, run `configure --auth-mode
tailnet` using its existing `--config`, then restart. This preserves all private
credentials, allowlists, queue and tool settings. Existing valid legacy bearer
requests still require the original allowlisted, untagged WhoIs identity;
invalid/duplicate bearer headers never fall back to token-free authorization.
Configurations without `auth_mode` retain strict bearer behavior. For a new
legacy setup use `init --auth-mode bearer --allow-phone-peer-id PHONE_STABLE_ID`
with each phone listed. The existing `configure --allow-phone-peer-id` and
`--remove-phone-peer-id` options maintain that legacy allowlist; bearer mode
requires at least one allowed phone.

`init` refuses to overwrite an existing private configuration. Set the local tools
using `configure`, for example:

```powershell
python -m vox_call_worker --config C:\private\worker-config.json configure `
  --ffmpeg-exe C:\tools\ffmpeg.exe --ffprobe-exe C:\tools\ffprobe.exe `
  --whisper-exe C:\tools\whisper-cli.exe --whisper-model C:\models\ggml-small.en.bin `
  --summary-model qwen3-4b-instruct-2507 --backup-dir "F:\Proton Drive\My files\Call Backups" `
  --lmstudio-cli "$HOME\.lmstudio\bin\lms.exe" --autostart-lmstudio-server --no-whisper-gpu `
  --diarization-python "F:\VoxCallData\diarization\venv\Scripts\python.exe" `
  --diarization-script ".\diarization\sherpa_helper.py" `
  --diarization-model-dir "F:\VoxCallData\diarization" --no-require-diarization
```

Keep any retained legacy token/export private. Token-free mode needs no phone
allowlist; its access policy is membership of this private tailnet. Loopback
mode is only for local tests and retains bearer authentication.
The listener uses port 8766. Do not expose it through Funnel, port forwarding,
or a public interface.
The optional LM Studio autostart setting is explicit: it starts only a loopback
server on the port already present in `lmstudio_url`. Models are still loaded JIT
by the request and receive the configured 300-second TTL; global LM Studio auto-
eviction settings and manually loaded models are not changed.

`doctor` reports missing local tools. `serve` processes queued jobs sequentially.
A processing failure is retried automatically up to three total attempts; the
durable attempt count survives restarts, and the third failure becomes terminal
with the generic `processing_failed` code so the next queued job can run. Job
status includes `attempts` and `max_attempts`. Recognized LM Studio failures and
warnings also include an optional durable `diagnostic` with a fixed readable
message, model key, severity and runtime state. For a summary-model memory or
load error, choose another `--summary-model` in the PC worker configuration;
the worker never switches models or adjusts GPU/context settings automatically.
Existing accepted work and the three-attempt limit remain unchanged.
It also includes `terminal`, which is true only for the final `failed` state;
queued, active, retryable, and complete jobs report false.
This retry applies only after a verified stored source enters the sequential
FFmpeg/Whisper/diarization/summary pipeline. Upload/admission failures are rejected
before queuing, and source/result integrity failures remain immediately terminal;
repeating unchanged corrupt bytes cannot repair them and must not hide corruption.
When a job becomes terminal before producing a result, its result-backup status is
`not_available` rather than permanently `pending`. A still-pending original-audio
backup continues retrying independently. Explicitly requeuing a repaired integrity
job restores its result-backup status to `pending`.
`status` prints job status without transcript content. `retry JOB_ID` requeues a
failed job whose original bytes still verify only while it remains below the
three-attempt processing limit. `import AUDIO --source-id ID` admits
a local recording; in loopback test mode it uses the local peer identity. Use
`export-connection DESTINATION.json` only for a legacy bearer configuration to
create the private Android import `{kind,schema,peer_id,port,token}`. Tailnet mode
uses the shared picker and does not export a connection file.

An integrity failure below the attempt cap can be recovered deliberately: repair
the worker's exact stored source when required, then run `retry JOB_ID`; a result
integrity failure can be requeued to regenerate its outputs once the source still
verifies. If Vox already observed the terminal state, it writes an owned
`<stem>.transcript.failed.json` beside the recording and stops polling that job.
Only after the desktop job is repaired and successfully requeued, remove that
failure marker on the phone and tap **Check recordings** to resume. Do not remove
the marker first. A processing job that exhausted all three attempts remains
non-retryable.

An optional normal-user, hidden Task Scheduler launcher is
`install-user-task.ps1 -Config <absolute config path> -PythonExe <absolute pythonw.exe>`. It uses the explicitly selected interpreter and
restarts after process failure. The task does not run elevated. Check the actual
installed Python module and tools before enabling it. It refuses to overwrite a
same-named task unless `-ReplaceExisting` is explicitly supplied.

## Protocol and storage

All routes begin `/voxcall/v1`. Authenticated `GET /health` returns the worker
kind and schema. `POST /jobs` has raw audio bytes with exact Content-Length and
base64url UTF-8 JSON in `X-Vox-Metadata`; schema 1 includes a SHA-256 job ID
computed from `source_id + "\n" + audio_sha256`, original name, 64-hex audio hash,
byte size and `language:"en"`. Maximum input is 512 MiB. `GET /jobs/<id>` reports
state and result hashes/sizes. `GET /jobs/<id>/text` and `/json` return verified
files (16 MiB each). `POST /jobs/<id>/ack` requires both saved result hashes.

Optional `diagnostic` uses `{schema:1,source:"lmstudio",code,message,model,
severity,runtime_state}`. Messages are allowlisted templates, at most 400
characters; model keys are bounded to 200. Original HTTP bodies, log lines,
filesystem paths and transcript text are never copied into diagnostics.
Only newly appended, bounded LM Studio server-log evidence scoped to the exact
requested model can add warnings. Missing/unreadable logs do not fail a job.
Runtime log warnings cannot prove that generation stopped. HTTP rejection and
uncertain timeout/connection loss remain distinct. Successful summary warnings
are retained in the structured transcript's optional `runtime_diagnostics` list.

SQLite rows commit only after exact byte-count/hash verification and an atomic
source move. Duplicate uploads with the same identity return the original job;
conflicting metadata or source peer is rejected. An accepted original is copied
to the configured local backup directory immediately; results are copied after
completion. Backup status distinguishes local staging from unknown cloud sync.
Interrupted processing is requeued at startup; complete results are rehashed and
corrupt ones become failed. Private audio and results remain in the data directory
until manually reviewed and removed; no automatic deletion is implied by ACK.
Pending local backup copies retry once per minute while the worker remains running.
Production startup also proves the configured 100.x listener and desktop StableID
match the live local Tailscale node before accepting a socket.

Whisper.cpp is invoked with `-oj` JSON output. An optional local diarization
command receives `{audio}` and `{output}` path substitutions and must write
`{"segments":[{"start_ms":0,"end_ms":1000,"speaker":"Speaker 1"}]}`.
An ungated FOSS sherpa-onnx wrapper can supply this command after local validation.
Without verified speaker intervals, labels remain `Unknown` and a warning is
included. The worker never infers real people from labels. Summary input is
chunked across the entire recording and errors fail the job visibly; the
transcript is never rewritten by the text model.

The safe `configure` flags above construct the helper command from three verified
local paths. The default is optional diarization: a helper failure preserves the
full transcript with `Unknown speaker` plus a warning. Use `--require-diarization`
only if a missing speaker result should fail the entire job.

## Tests

Run `python -m unittest discover -s tests -v` from this directory. These are local
HTTP/storage tests, not real Tailscale, model quality, Proton cloud sync, or phone
acceptance. The worker does not install an APK or touch phone identity.

After configuring a separate loopback-only instance, `scripts/fixture_acceptance.py`
performs a complete authenticated upload, real processing, verified download, and
ACK for an explicitly selected public fixture. It refuses a production listener and
does not print the token or transcript.

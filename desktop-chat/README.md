# Vox Chat helper

GPL-3.0-or-later Python 3.11+ helper for Vox Automation's built-in AI chat.
The phone uses its existing embedded Tailscale node; the PC runs local LM Studio.
This helper is independent of Hermes and the existing call-transcript worker.
It does not start LM Studio, install services, alter models/settings, or expose a public listener.

The PC owns durable jobs, so closing the phone or losing its connection does not
stop an admitted request. Original uploads, conversation history, sources,
partial output and final job states stay in the helper's private SQLite/files.
This is private local plaintext storage protected by the account's filesystem ACL,
not an encrypted-at-rest vault or a cloud backup.

## Install and configure

Use a separate virtual environment; do not change Hermes's Python environment.
`requirements.lock` records the exact dependency set verified on Windows/Python 3.14.
All direct runtime dependencies are pinned in `pyproject.toml` too.

```powershell
cd F:\Vox-Automation\desktop-chat
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.lock
.\.venv\Scripts\python.exe -m pip install --no-deps -e .
```

Create a new private directory for this helper. Obtain the PC's Tailscale IPv4
address and actual StableID from `tailscale status --json`. New production
configurations use `auth_mode: "tailnet"`: sign in to Tailscale in Vox and use
the main screen's **Choose Tailscale desktop** for both chat and call transcripts.
No phone connection file or token is needed.

```powershell
.\.venv\Scripts\python.exe -m vox_chat --config "$env:LOCALAPPDATA\VoxChat\chat-config.json" init `
  --listen 100.x.y.z --desktop-peer-id PC_STABLE_ID --auth-mode tailnet
.\.venv\Scripts\python.exe -m vox_chat --config "$env:LOCALAPPDATA\VoxChat\chat-config.json" serve
```

Every token-free request still verifies the actual socket with Tailscale WhoIs
and the current local netmap. The source must be a direct member of the desktop's
private tailnet, with matching StableID, MagicDNS tailnet suffix and address;
shared/external nodes and incomplete identity evidence are rejected. Tagged
members are allowed. Chat sessions, attachments and runs remain owned by the
uploading phone's StableID, so two phones cannot read or stop each other's work.
`init` refuses to overwrite an existing configuration. The default port is
**8767**, separate from the call worker's **8766**; both helpers must run on the
chosen desktop. A wrong/unavailable device reports a connection failure.
Serving requires a live Tailscale address/identity match. Bind only to the
configured tailnet IP; do not use Funnel, public port forwarding or a LAN wildcard.

To migrate an existing helper while preserving its private data, stop it while
idle, run `configure-auth --auth-mode tailnet` using its existing `--config`, then
restart it. Existing token and allowlist values are retained for older phones:
a valid legacy bearer still requires its original allowlisted, untagged WhoIs
StableID. An invalid, duplicate or malformed bearer never falls back to token-free
access. Configurations without `auth_mode` retain strict bearer behavior.
For a new legacy setup explicitly use `init --auth-mode bearer` with repeated
`--allow-phone-peer-id` values and `export-connection`; keep exports private.
Tailnet mode does not export a connection file.

The generated private configuration has these fields:

```json
{
  "schema": 1,
  "local_only": false,
  "listen": "100.x.y.z",
  "port": 8767,
  "desktop_peer_id": "PC_STABLE_ID",
  "auth_mode": "tailnet",
  "allowed_peer_ids": [],
  "data_dir": "C:/Users/YOU/AppData/Local/VoxChat/data",
  "lmstudio_url": "http://127.0.0.1:1234/v1",
  "coordination_lock": "F:/HermesDevUpgrade/coordination/lmstudio-inference.lock",
  "tailscale_exe": "C:/Program Files/Tailscale/tailscale.exe",
  "busy_retry_seconds": 30
}
```

Optional `lmstudio_api_key` authenticates to an already configured local server.
`model_index_path` defaults to the account's LM Studio model index. Optional
`jit_context_tokens` defaults to **16384**, a conservative configured budget for
an unloaded model, not evidence of the actual runtime context. Keep all keys
private. Runtime LM URLs must use an explicit loopback IP and `/v1`.

For isolated tests only, `init --loopback-test` creates a loopback listener with
local identity; production connection export is deliberately unavailable there.

## Automatic Windows sign-in startup

The optional installer registers **Vox AI Chat Helper** for the current account,
with normal Limited privileges, hidden PowerShell, a 30-second sign-in delay,
no execution-time limit and duplicate-instance suppression. It waits up to ten
minutes for Tailscale readiness; Task Scheduler additionally retries a failed
start three times at one-minute intervals. It never starts LM Studio or clears
an inference reservation.

On the current PC the private runtime is **`F:\VoxChatData`**, outside Git and
outside the AppData view that differed between the Codex session and the real
scheduled process. A scheduled diagnostic under the same user SID could not see
the original AppData config; the fixed-disk path was verified through an actual
Limited scheduled launch. Existing phone exports stay valid because the
credential, desktop identity and port were retained.

```powershell
& 'F:\Vox-Automation\desktop-chat\install-user-task.ps1' `
  -Config 'F:\VoxChatData\chat-config.json'
Start-ScheduledTask -TaskName 'Vox AI Chat Helper'
Get-ScheduledTask -TaskName 'Vox AI Chat Helper'
```

The installer refuses an existing task unless `-ReplaceExisting` is supplied.
The action pins this checkout's virtual-environment Python and uses the
`start-helper.ps1` wrapper. Its private `startup-status.log` contains only
allowlisted status/exit codes, is restricted to the account and capped at 32 KiB.
Use the visible Python `serve` command for detailed local diagnosis.

Permanent phone connection copies on this PC are
`F:\VoxChatData\connections\Pixel fold.voxchat.json` and
`F:\VoxChatData\connections\RM11P.voxchat.json`. Both use the same PC credential;
WhoIs-authenticated StableIDs independently own each phone's conversations,
attachments and results. Do not publish these files. No phone file transfer or
installation is performed by the startup installer.

Startup scripts are checked with:

```powershell
& "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" `
  -NoProfile -ExecutionPolicy Bypass -File .\tests\test_autostart_scripts.ps1
```

This verifies parsing, mocked registration/retries, actual PS5.1 native argument
handling with the helper environment, and actual private bounded startup logging.
An on-demand scheduled start is distinct from a completed Windows reboot/sign-in
acceptance test.

## Edit chat-type instructions locally

Helper 0.1.3 supports separate General, Research, Code, Photo Q&A and D&D defaults.
On the current PC use the **Vox AI Chat Instructions** desktop shortcut. The
editor uses Python's FOSS Tk UI, loads the private helper configuration, and
requires neither LM Studio nor a phone connection just to edit preferences.
Choose a type and **Save this type**. Restore built-in fills the editor; save
afterward to apply it. Unsaved edits in other types remain in the editor.

The portable launcher is `edit-prompts.ps1 -Config PATH_TO_CONFIG`. Defaults are
stored at `data_dir/chat-prompts.json` (optional `chat_prompts_path` override),
strict flat JSON with five string keys: `general`, `research`, `code`, `photo`,
`dnd`. Existing four-type files migrate atomically by adding only the D&D default;
saved instructions for the other types are preserved.
Each string is limited to 2,000 Unicode characters / 8,000 UTF-8 bytes. The helper
reloads them for preset discovery and each new admission, without a restart.
The file is initialized once, kept private, and never silently replaced when
invalid. GUI saves merge one type using a guarded, atomic private replacement.

A phone override replaces only the editable type text. Absent means follow the
desktop; explicit empty means core-only. The fixed authority, evidence and clock
instructions remain. Every admitted run stores its resolved prompt separately
from its immutable raw request/hash, so retries and queued/restarted work keep
the original instructions. Prompt text stays out of external research queries.

## Shared inference and interrupted jobs

Helper 0.1.5 adds optional, durable LM Studio reports to run snapshots. Recognized
memory, model-loading, missing-model, context, runtime compatibility and connection
errors use short fixed messages with the selected model ID. Raw response bodies,
prompts, filesystem paths and log lines are never sent to the phone as errors.
Warnings can appear while loading and remain with a completed answer. Direct HTTP
rejections are distinguished from uncertain streams/timeouts; log evidence never
authorizes releasing an inference reservation. Existing saved runs are preserved
and are not retroactively diagnosed or replayed.

Each inference observes only newly appended current-day LM Studio server logs,
at most two files and 256 KiB, for that exact selected model. Unscoped backend
warnings require an exact trusted catalog model-path match. A different request
or model load invalidates that binding. Missing/unreadable logs are harmless;
HTTP error classification still works. The default log directory is the standard
`~/.lmstudio/server-logs`; a helper-only `lmstudio_log_dir` override supports a
different local LM Studio data directory. No LM Studio logging setting is changed.

**Every inference sequence must own the cooperative reservation.** When
`F:/HermesDevUpgrade/coordination` exists, initialization chooses its existing
`lmstudio-inference.lock` path, even when that marker is temporarily absent.
Otherwise a helper-local marker is chosen; set `--coordination-lock PATH` to an
agreed shared location when other software also uses the GPU.

An occupied/unreadable marker means `resource_busy`; the helper performs no model
calls and retries at most once per 30 seconds by default. It never removes a
foreign owner. Metadata-only model discovery is separate from inference.
The reservation covers local vision, optional research and the final answer.
Successful terminal inference releases only the exact marker this helper created.
No per-request TTL, automatic eviction or LM Studio global load policy is changed.

Helper 0.1.1 requires readable fetched page content before assigning sources;
search titles are not evidence. Supplied links are read before search, compressed
responses have separate input/output limits, and page excerpts are selected to
fit the active request budget. Blocked or scripted sites can still be unavailable.
US city/state requests for today, tonight or tomorrow use Open-Meteo geocoding
and dated NWS forecast periods. Unknown places, unsupported dates, stale data and
absent periods fail visibly. Recent location context is reused only within a
continuous weather conversation; full history is not sent to the geocoder.

**A closed OpenAI stream does not prove the external GPU job stopped.** Stop during
an uncertain inference produces `interrupted` / `cancellation_unconfirmed` and
retains the helper-owned reservation. Lost/malformed/incomplete streams follow
the same conservative rule. Stop while queued/busy can be proven `cancelled`.
Restart marks formerly running jobs interrupted and never automatically resubmits
them; accepted queued jobs remain pending. An OS-held helper mutex prevents a
second writer and automatically releases after a process crash.

To inspect without model calls:

```powershell
.\.venv\Scripts\python.exe -m vox_chat --config "$env:LOCALAPPDATA\VoxChat\chat-config.json" inspect-reservation
```

For an uncertain **own** reservation, first stop this helper and independently
verify in LM Studio that its model work has ended. Then explicitly attest that
the runtime is idle:

```powershell
.\.venv\Scripts\python.exe -m vox_chat --config "$env:LOCALAPPDATA\VoxChat\chat-config.json" recover-own-reservation --confirm-runtime-idle
```

Recovery requires the helper mutex to be free, the creator PID to be absent,
the exact saved reservation record/configuration to match and an unchanged
marker. Live/reused/ambiguous PIDs and foreign reservations are refused. This
command does not ask LM Studio to stop work or prove the operator's observation.

## Media, research and context

Default phone choices are `gpt-oss-20b` for answers and `qwen3.8-27b` for local
vision. The helper discovers actual downloaded/model capabilities via metadata;
it does not assume that any model can interpret images. Vision precedes answer
generation sequentially.
the catalog also includes validated `size_bytes` from LM Studio or its local
model index. Android shows these as download sizes, including projector files
when LM Studio includes them. They do not estimate VRAM, RAM or context usage.
Missing or invalid sizes are shown as unknown; decorated labels never become IDs.
JPEG/PNG/WebP originals stay local; normalized JPEGs
have orientation applied, EXIF removed and a maximum side of 2048 pixels.
The original SHA256, vision model, description and limitations are retained for
followups. When a followup has no new attachments, the helper deterministically
reuses the most recent completed attachment set owned by that phone/session.
Images are re-inspected with the new question; document excerpts are added again.
The model cannot choose attachment IDs or paths, and the admitted request/hash
remains unchanged. Supplying new attachments selects the new set.

Uploads are at most **25 MiB each**, **four per run**, **50 MiB combined**. Accepted
types include images, UTF-8 text/code/logs, PDF and DOCX. Octet-stream uploads are
accepted only with a safe text/code suffix and valid nonbinary UTF-8 contents.
Unsupported binary formats, encrypted PDFs and unreadable scanned documents are
rejected visibly. PDF text extraction covers at most 30 of 200 pages; extracted
document text is bounded to 24000 characters and any omission is explicitly
labeled. PDF excerpts retain filename/page markers; text/code retain `[L1]`
line references, and DOCX text retains `[P1]` paragraph references. These refer to
local extraction, not a promise to preserve visual layout. Upload parsing runs
in a subprocess with 512 MiB memory, 20 CPU seconds,
30 seconds wall time and 128 KiB output limits; inability to apply limits fails
closed. There are two upload slots, a 1 GiB stored/staged quota per phone and
256 MiB of reserved free disk space.

Web access is an explicit per-run choice. With it enabled, DDGS searches and
trafilatura page extraction run on the PC: at most two queries, six sources and
three pages, with bounded excerpts and public-only DNS/redirect checks. No image
bytes are sent to search or a cloud LLM. Search text/descriptions and page requests
do leave the PC. Search failures are visible; no invented substitute results are
returned. With web disabled, supplied links are not fetched. Source IDs and URLs
are supplied separately by the helper; raw model-generated links are not verified
citations. Documents/pages are treated as untrusted text, never executable tools.

Question length is 16000 characters. Context uses a conservative UTF-8-byte budget
with reserved output/image overhead, metadata from loaded instances when available
and the configured JIT budget otherwise. Older whole conversation turns may be
omitted from a model request with an explicit context notice; durable history is
retained. Oversized current documents/questions fail `context_too_large` instead
of silently trimming the current question. This does not prove the exact tokenizer
count or the context ultimately selected by an unloaded runtime. Actual JIT/vision
context acceptance remains a live-runtime gate. Answer text is capped at 65536
characters; progress snapshots persist at most every 250 ms plus the final state.

## Protocol and verification

Every `/voxchat/v1` route verifies the real socket's
WhoIs-authenticated StableID using the configured tailnet or bearer policy.
Forwarded peer headers and model text cannot
choose an owner. Sessions, uploads, histories, runs, events and stop are scoped to
that authenticated phone. IDs are lowercase canonical RFC UUIDs (versions 1–8).

Routes: `GET /health`, `/models`, `/presets`, `/sessions`; `POST /sessions`,
`POST /uploads` (raw body plus base64url JSON `X-Vox-Metadata`);
`GET /sessions/{id}`; `POST /runs`; `GET /runs/{id}` and `/events?after=seq`;
`POST /runs/{id}/stop` with `{}`. Normal JSON replies are capped at 1 MiB and run
bodies at 512 KiB. Run UUID plus canonical body hash provides durable idempotency;
changed-body reuse returns 409. Complete snapshots are SSE events with a 10-second
heartbeat; an old cursor recovers the current snapshot, with no turn resubmission.
Large history replies explicitly report `history_truncated` while preserving all
rows in SQLite. `resource_busy` is pending, not terminal.

```powershell
.\.venv\Scripts\python.exe -m pytest -q
```

The suite uses temporary databases/reservations, fake identities, fake research,
and an isolated fake LM HTTP server. It covers cancellation uncertainty, crash
recovery, ownership, duplicate admission, streaming, context and media limits.
It does not call the PC's LM Studio, load models, modify Hermes or acquire the
real shared reservation. Physical Android/tailnet, real JIT/vision/search quality,
power behavior and stop acknowledgement require a separately available runtime.

## D&D library chat

The **D&D** category uses the separate loopback knowledge service for shared source
classifications, verified printed-book pages and saved research. Vox keeps its own
conversations and generates ordinary answers through LM Studio. The phone still
connects only to the existing private helper on port 8767. See
[D&D setup, commands and limits](../docs/dnd-knowledge.md) and the
[current app test-readiness record](../docs/verification-dnd-chat-2026-11-17.md).

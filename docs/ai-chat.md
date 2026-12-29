# Local AI Chat

AI Chat is an optional screen in Vox Automation; 0.9.7 adds D&D and 0.9.8 shares
the main-screen Tailscale desktop selection with call transcripts.
It connects to a separate
PC helper through the app's existing embedded Tailscale node. Android 12 or newer
is required. The standalone Tailscale Android app, root and the Android VPN slot
are not needed for this feature. The PC still needs its normal Tailscale client.

## Setup

1. Follow [the helper setup](../desktop-chat/README.md) on the PC and enable its
   `tailnet` authentication mode. Keep LM Studio on loopback. The helper listens
   only on the PC's selected Tailscale address, TCP 8767.
2. Near the top of Vox's main screen, sign in to Tailscale if needed and tap
   **Choose Tailscale desktop**. This one choice also configures call transcripts;
   no connection file or token is needed. See [shared desktop setup](desktop-connection.md).
3. Expand **AI Chat**, then tap **Open AI Chat**. Refresh the connection, select
   the model and create/select a conversation.
4. Choose General or D&D. General remembers your selected user-facing local
   model; its default is GPT-OSS 20B 64K. D&D uses that fixed model and hides the
   model selectors. Neither category enables web search automatically. The
   composer shows the web setting. For D&D, state the primary edition and use
   [the D&D guide](dnd-knowledge.md) for citations, review commands and explicit
   research requests. These are Vox chat presets, independent of Hermes profiles.
5. Type a question, attach a gallery photo/document or capture a photo. Review
   the attachments before Send. Other apps can share to **Vox — Ask AI**; the
   separate **Vox — Send via Taildrop** action retains ordinary file sending.

After the conversation starts, tap its text to open the full-screen thread.
Read, select/copy replies, attach files and keep chatting there. **Back** or the
system Back gesture returns to the settings screen; with the keyboard open,
system Back closes it first. Opening/closing the thread keeps the same draft,
selected options, connection subscription and PC run. The upper settings and
chat preview scroll while the composer stays above the keyboard. Short windows
use a single visible input line and hide attachment buttons while typing;
dismissing the keyboard restores them. The toolbar also hides in very short
landscape keyboard windows and returns when you dismiss the keyboard.

The phone retrieves model choices through the existing PC helper. The updated
catalog merges native metadata with managed aliases, hides embeddings/internal
models and collapses duplicate context aliases. The main default is
`gpt-oss-20b-64k`; the existing vision default remains `qwen3.8-27b`.
Downloaded availability is distinct from a successfully loaded or tested model.
On the managed Hermes Rebuild installation, preserve the existing coordinator
adapter when deploying these helper changes. Do not replace that runtime with
an unadapted helper or alter LM Studio settings. Model switching and image work
can take longer than a warm text response. The APK requires the matching helper
catalog update for managed 64K alias discovery; building an APK does not deploy it.

Version 0.9.11 shows download sizes beside main and vision model choices. These
come from LM Studio's model metadata or local model index and are not VRAM/RAM
estimates. Missing sizes are shown as unknown. Model selection still sends the
exact underlying model ID.

Recognized LM Studio errors and warnings appear in the conversation with the
affected model and a short explanation: memory fitting, failed loading, missing
models, context limits and unsupported runtimes, for example. Useful warnings
remain visible with completed answers. Reports contain fixed safe explanations,
not raw logs or private prompts. A definitive request rejection lets a new Send
use another model. Uncertain stream/timeouts still retain the reservation until
the PC runtime is independently confirmed idle and explicitly recovered; a log
message alone cannot establish that. See [0.9.11 verification](verification-0.9.11.md).

The authorized Windows sign-in task **Vox AI Chat Helper** now uses the private
configuration `F:\VoxChatData\chat-config.json`, runs hidden under the normal Vox
account and delays 30 seconds after sign-in. Both current Vox phones are
allowlisted. Their permanent connection exports are under
`F:\VoxChatData\connections\` as `Pixel fold.voxchat.json` and `RM11P.voxchat.json`.
See the helper README for task verification and replacement. A model need not be
loaded for the helper to run or for the phone to retrieve saved chats.

## Chat instructions and home-screen widget

The 0.9.12 weather repair accepts requests such as “Search the web for December
12th 2026 weather in Adams TN and tell me the forecast for the day.” Full English
month/day/year dates and the existing today/tomorrow/tonight requests are supported;
invalid/conflicting dates and unavailable forecast periods produce explicit errors.
See [weather repair verification](verification-weather-repair-2026-12-12.md).
Old failed entries remain in history; refresh and send a new request after updating.

Open **Connection and model settings**, select General or D&D, then tap
**Edit chat instructions**. Clear **Use instructions from PC** to
write a custom role, tone or answer style for that type on this phone. Save it
to apply it to the next Send. Select the PC option again to follow its default.
Each phone retains its own overrides in encrypted no-backup storage. An explicit
empty custom prompt uses only Vox's fixed instructions. The limit is 2,000
Unicode characters; longer instructions can also exceed a small model's context.

On this PC, open the desktop shortcut **Vox AI Chat Instructions**. Choose a type,
edit its text, then **Save this type**. Both phones follow those defaults when
their PC option is selected. No helper restart is needed. The local FOSS Tk
editor preserves other types and detects a stale conflicting edit. The underlying
private file is `F:\VoxChatData\data\chat-prompts.json`.

Instructions control the assistant's role and writing preferences. Web access
still uses its checkbox, and the fixed source/date and PC-authority rules remain.
Each accepted run retains its resolved instructions even if the phone or PC
defaults are later changed. Prompt text is not sent to the search provider and
does not change the fixed local image-extraction prompt.

Tap **Add chat widget** in the same settings panel and confirm placement in the
launcher. Alternatively, long-press the home screen, open Widgets, then choose
**Vox Automation → Vox AI Chat**. Tapping it opens your chat. It has no timer,
background polling or model call of its own. Launchers choose the actual cell
size; its compact/wide layouts support horizontal resizing.

## Files, research and history

The first version accepts up to four attachments per message, 25 MiB per file
and 50 MiB combined. Selected bytes are copied with streaming limits; Android
credentials, drafts and attachments use app-private encrypted no-backup storage.
Camera output has a temporary narrowly granted URI; reviewed photo derivatives
are normalized and re-encoded without location metadata. A revoked provider URI
or interrupted copy does not become an accepted upload.

The PC validates uploaded bytes, hashes and ownership before admitting a run.
Images are interpreted locally. Text PDFs, DOCX, text/code/log files and CSV are
extracted on the PC. Scanned/encrypted PDFs and unsupported files are reported
clearly. The active model receives bounded history and selected document
excerpts, not an unlimited context window. Extraction warnings and source
references must be considered when asking about a large document.

Web research uses derived text queries and selected public webpages. Original
photo and document bytes are not uploaded to a search provider. Search queries
and page requests do leave the PC. Research is a bounded search/read/answer
pipeline; webpage text and image observations cannot authorize PC actions.
The helper retains structured source links, but the phone hides their separate
blue rows. Answer text, including inline source references, stays intact. Search
failures remain visible rather than being described as verified research. Local inference does
not establish that a product identification or model answer is correct.

Version 0.9.1 reads supplied links before depending on a search service, accepts
bounded compressed pages and tables, and requires actual page text before
assigning source IDs. Search titles and marketing snippets alone are not
research evidence. Blocked, scripted or unavailable pages can still prevent a
lookup; a completed search does not guarantee that the requested fact was found.

For supported US city/state weather requests, the helper resolves the place with
Open-Meteo and reads structured National Weather Service forecast periods.
The evidence includes the location's timezone, requested date, issue/retrieval
times, temperature units, precipitation probability and wind when available.
A forecast high is not a current observed temperature. Ambiguous locations,
missing periods or stale forecasts are reported rather than guessed. Recent
place context may resolve an explicit followup such as "What about tomorrow?";
the full conversation is not sent to the geocoder.

The helper stores conversations, attachment ownership and final run results in
its private data directory. That PC storage relies on the user's OS permissions
and disk protection; it is not Android Keystore encryption or cloud backup.
Treat its database, uploaded files and connection exports as private data.
When a followup contains no new attachments, the helper reuses the latest
completed attachment set from this phone/conversation and re-examines images
with the new question. PDF page, text/code line and DOCX paragraph markers remain
with the extracted excerpts. Oversized evidence can require a narrower question
or smaller source file; a stored document is not proof it all fit the active model.

## Background behavior and recovery

After the PC accepts a run, it owns execution. Leaving the chat or switching off
the screen cancels the phone's live subscription and releases only chat's node
lease. Other Vox features retain their own leases. Reopen AI Chat to retrieve
the authoritative run snapshot and result. There is no new perpetual Android
service, wake lock or background result polling. An unfinished upload remains
a draft and must complete before the PC starts the question.
Version 0.9.1 preserves the completed result/status when its event stream closes,
and rejects warnings from an older subscription or screen generation.

Each Send has a durable UUID and exact saved request. A lost response is retried
with that identity rather than creating another question. The PC refuses the
same identity with different content. Runs interrupted by a helper restart are
reported as interrupted; they are not silently resubmitted to the model.
**Stop** requests server cancellation. A closed network connection alone does
not prove that LM Studio has stopped generating, so uncertain cancellation is
reported as interrupted with `cancellation_unconfirmed`, retaining the helper's
own inference reservation. The helper README documents explicit recovery after
the runtime is confirmed idle. It never clears another task's reservation.

## Coexistence with AutoDev

On this PC AutoDev reserves inference through
`F:\HermesDevUpgrade\coordination\lmstudio-inference.lock`. The helper must acquire
that marker exclusively before any vision, query-planning or answer generation.
An existing or ambiguous marker is never removed. Waiting jobs show resource
contention and retry without making an inference request. Only the helper's own
marker can be released when its inference work ends.

Vox does not change Hermes profiles, launchers, packages, AutoDev leases or LM
Studio settings. Its own mobile queue cannot coordinate unrelated applications
that ignore the shared reservation, so resource failures still remain possible.

## Protocol and verification

The dedicated `/voxchat/v1` protocol covers health/model/preset discovery,
phone-owned conversations, verified raw uploads, durable run admission/status,
full-snapshot SSE subscriptions and explicit Stop. Every production route needs
the actual socket peer's WhoIs StableID and verified private-tailnet membership
in `tailnet` mode. Legacy credential/allowlist connections remain supported for
existing clients.
The Android native bridge verifies the actual selected PC before sending any
credential/content, accepts only this fixed port and route set, and follows no
HTTP redirects. It does not expose a general HTTP proxy to model output.

See [0.9.0 verification](verification-0.9.0.md) and
[0.9.1 verification](verification-0.9.1.md) for the checks actually run.
The prompt/widget checks are in [0.9.2 verification](verification-0.9.2.md).
The thread/keyboard checks are in [0.9.3 verification](verification-0.9.3.md).
The D&D checks and current test setup are in
[the November 17 readiness record](verification-dnd-chat-2026-11-17.md).
Fake-model, host and emulator results do not establish physical camera/background
behavior. Real model acceptance must hold the shared inference reservation.

# Goose migration — December 16, 2026

Goose remains stock. Configuration and global skills live outside its installation;
the new text adapter is part of Vox's existing desktop helper. LM Studio remains
the inference server on loopback port 1236.

## Configuration and skills

Global Goose hints now state the user's rule: if a change appears to require
editing Goose itself, report and pin the blocker and continue other work.
Delegation and Windows GUI are disabled by default; Todo is enabled. The context
override is 65536 with compaction at 80%. Four existing skills were corrected for
Windows commands, actual Goose skill discovery and unaudited supporting scripts.
The new `dnd-local-knowledge` skill covers the existing library and printed-page
requirements. Supporting community scripts have not received a complete audit.

Goose's D&D Knowledge extension uses the existing stdio MCP at
`F:/DnDKnowledge/.venv/Scripts/python.exe -m dnd_knowledge --config F:/DnDKnowledgeData/config.json mcp`.
Its existing `HERMES_DND_WORKSHOP=1` option enables bounded lookup and related local
tools. This is an existing compatibility option; it does not start Hermes.

Start a fresh Goose session to load the updated extensions and hints.

## Vox backend

`text_backend: goose` selects `vox_chat.goose_backend.GooseClient`. The adapter
uses the installed CLI's `run --no-profile --no-session --output-format stream-json`
interface, with no extensions or network listener. Phone authentication, stable
peer ownership, durable exact submission retries and the existing HTTP protocol
remain in Vox. The existing conversation is supplied per request. User message
text goes to stdin, and internal thinking is excluded from phone replies.

Model IDs are explicitly mapped through `goose_model_aliases`; the staged
configuration maps `gpt-oss-20b-64k` to native `gpt-oss-20b`. The saved phone request
is unchanged. Images and strict JSON-schema generation continue through native
LM Studio because the CLI does not expose those message contracts. No silent
model substitution is performed.

CLI cancellation terminates the subprocess, but cannot prove that LM Studio has
stopped its request. Interrupted streams and uncertain cancellations therefore
retain Vox's inference reservation for explicit recovery. This limitation is
external integration work; it does not justify changing Goose core.

`knowledge_search_mode: standard` opts into the existing bounded D&D lookup.
The old unbounded/default MCP path timed out in this investigation. When a full
question returns no sources, the configured Vox client retries once with a verbatim
capitalized subject such as Wild Shape, preserving the original question, resolved
edition, session, evidence budget and web permission. A result from a different
edition is rejected. Edition and printed-page validation remain unchanged.
Unverified pages remain unverified.

## Activation and rollback

The prepared private configuration is
`F:/VoxChatData/chat-config.goose.pending.json`. No phone update is required for
this backend change. `desktop-chat/activate-goose.ps1` validates configuration,
tailnet identity and an idle helper by default. Its explicit `-Activate` option
stops the existing helper task, applies the configuration with restricted ACLs,
retains `chat-config.before-goose.json`, and starts the same task. Activation
requires user approval under the workspace/API skills. Never clear a reservation
or cancel accepted jobs to make activation pass.

To roll back while idle, stop only Vox AI Chat Helper, restore the private
`chat-config.before-goose.json` over `chat-config.json`, and start the same task.
Keep credentials and databases private. No chat history migration is required.

## Call transcripts

The current worker remains independent of the Hermes agent. Its existing shared
inference coordinator on port 1235 is still a runtime dependency. The production
worker and its queues were preserved. A proposed direct-port-1236 configuration
was staged at `F:/VoxCallData/production/worker-config.direct.pending.json` but is
not activated: direct inference needs equivalent coordination before deployment.

One summary request was rejected; a subsequent bounded request and a complete
synthetic audio pipeline succeeded. This does not establish uninterrupted
reliability, phone transfer behavior, real-call accuracy or multiple-speaker quality.
Eleven historical terminal failures were left unchanged; they must not be blindly
requeued after exhausting their three processing attempts.

## Verification

- Chat suite before the last model-alias/search-mode additions: 481 passed,
  three skipped, one existing pypdf deprecation warning.
- Adapter/protocol/auth tests after the model-alias change: 53 passed.
- Call worker: `python -m unittest discover -s tests -q`: 41 passed.
- Actual local helper -> stock Goose -> LM Studio: authenticated chat completed,
  unauthenticated access was rejected, duplicate submission was accepted, and
  the successful run released its own inference lease.
- Goose loaded the actual Windows coding/debugging skills and created hardware
  data independently matched against CIM.
- Real synthetic audio passed FFmpeg, Whisper, external local diarization and
  summary generation, producing TXT and structured JSON sidecars with no warnings.
- Existing D&D MCP initialization/tool discovery and bounded lookup succeeded.
  Returned page-unverified evidence was explicitly retained as unverified.

Detailed local fixtures and output are under
`H:/GooseVerification/2026-12-16`. Physical phone chat, transfer/cancellation and
automatic call-end behavior remain separate acceptance checks. No APK was changed,
built or installed for this desktop-only integration.

## Final checks and remaining limits

The final chat suite passed 485 tests with three skips and the existing pypdf
warning. D&D lookup through the configured Vox client retrieved PHB printed pages
65–67 for a natural Wild Shape question after its one bounded subject retry.
A named Goose MCP test successfully called `dnd__dnd_lookup` and refused to infer
a concentration ruling from a passage that did not state it. Another Goose tool
run hit LM Studio's intermittent HTTP 500 `peg-native` output-format error. That
runtime reliability problem remains unresolved; no Goose core change is proposed.

The user's manually saved model settings show 17/24 layer offload and six CPU
threads. The loaded instance reports 65536 context, batch size 1024, Flash
Attention, GPU KV cache and one prediction. The native REST model listing does
not expose every requested control, so keep-in-memory and unified KV cache were
not independently verified here. No further LM Studio setting changes were made
after the user completed them manually.

Activation status: pending user approval. The live Vox chat configuration and both
production service tasks have not been changed by this migration.

## D&D answer-quality pin

The final full helper/Goose test completed and retrieved three PHB passages, but
its prose added unsupported interpretations without inline supporting markers.
The existing permissive local-answer path would have displayed that prose with
an evidence list. The Goose backend now requires valid inline source markers
whenever sources exist and withholds uncited prose instead. The actual captured
draft fails that strict check; the regression test confirms it is withheld and
no conclusion is saved. This gate checks reference syntax, not entailment.

D&D retrieval and MCP transport are working; reliable grounded answer quality is
not accepted yet. Continue source coverage/retrieval and answer-grounding work
before claiming this is complete. No Goose core edit is needed or proposed.

Final regression after the strict Goose D&D citation gate: **486 passed, three
skipped**, with the existing pypdf deprecation warning. Production activation
remains pending user approval.

## Superseding activation and quality update

The user approved activation. Vox chat is now active on Goose, with local D&D
span review enabled. The final helper task and listener were verified. See
`goose-chat-recipes-and-quality-2026-12-16.md` for the current prompts, recipes,
quality checks, resolved prompt-length startup issue and GUI skill validation.
Earlier pending-approval statements above are historical.

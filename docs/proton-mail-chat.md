# Proton Mail in Vox General chat

The desktop helper can use the same installed Proton MCP, Bridge and signed-in
Chromium extension as Hermes Rebuild. Android keeps its existing authenticated
private Tailscale connection to the selected PC; no phone IMAP credentials,
new Android permissions or endpoint are needed. Version 0.9.13 adds a General-only
Mail help control; the backend commands also work with the existing chat APK.
This is explicit command access with bounded email reasoning and preview tools,
not unrestricted model authority. Type `/mail help` in **General** for commands.

## Saved email analysis and desktop handoff (December13)

```text
/mail review Review up to500 inbox headers and current filters; suggest sorting improvements. Read-only.
/mail ask Continue discussing the saved recommendations.
/mail status
/mail desktop-reviews
/mail import REVIEW_ID
/mail plan Prepare ONE requested filter change for my review.
```

Review/ask/plan use the SAME local Mnemonic email service on8098 as Hermes,
with its actual64K dedicated Qwen model and48K guarded working window. They
retain a separate history per verified phone and chat in private
mail-context.sqlite. Completed reads are committed individually so an interrupted
later read does not discard them. Context survives helper restart. No web or
ordinary General model request receives the private mail history. Each phone/
chat has its own stable Mnemonic namespace; histories are not silently merged.

The current desktop review remains saved in Hermes's conversation and Mnemonic.
Let it finish. For follow-up in that same desktop chat, request the specific
change. To use it on the phone, call `/mail desktop-reviews`, then explicitly
`/mail import REVIEW_ID` for the completed read-only review you choose.
The import saves its summary and grants bounded access only to that review's
historical Proton read results. It does not grant mutation authority or current
state. Running/partial turns, write-tool turns and other profiles are excluded.
Source hashes are checked; changed/unavailable historical evidence is refused.

`/mail plan` may prepare ONE preview after freshly reading the filter list and
each existing target's full rule. The preview also checks that those exact read
versions still match the fresh snapshot. Historical findings cannot substitute
for that. The model cannot confirm anything: its tools are read-only or local
preview preparation. A single explicit JSON proposal from a local model can be
converted to a preview request under those SAME gates, only in user-requested
plan mode. JSON inside a read-only answer never grants that permission.
Confirmation tokens are returned to the phone and never fed back to the model.

Create/edit and confirm first, verify the saved rule, then request and confirm
a separate `/mail plan Apply FILTER_NAME to existing messages` (or the explicit
apply_filter command below). Retroactive application can queue for hours;
submission is not proof of completion. All existing backend/extension checks,
exactly-once claims and per-action phone confirmation remain unchanged.

Simple literal read commands are saved as bounded historical excerpts for later
`/mail ask`; the full visible result remains in the chat transcript. Analysis
tool history is retained up to a24MiB per-chat storage bound without silently
discarding old findings. Review and imported analysis are model output, not
verified current filter state. Review recommendations before approving changes.

This is a PC helper update; the existing0.9.13 APK can use these commands. No
Android permission, signing, installation or model selection change is required.

Start with `/mail inbox`, `/mail folders` or `/mail filters`. For selected content:

```text
/mail search_messages {"text":"newsletter","limit":10}
/mail search adventure science
/mail search_messages adventure science
/mail please find the email about membership with adventure science center
/mail help find the email about membership with adventure science
/mail get_message {"messageId":"EXACT_MESSAGE_ID"}
/mail get_filters {"ids":["EXACT_FILTER_ID"]}
```

Use exact IDs from fresh tool output. These examples are placeholders, not real
account IDs. Simple literal reads bypass inference; review/ask/plan use only the
dedicated Mnemonic email model. Mail turns stay visible in the owned chat and
private email context, but are excluded from ordinary General model/web history.
Results use the existing PC private plaintext chat store and Android encrypted
transcript cache. Do not copy them into public reports.

Filter creation and editing use `propose_filter` with a complete Sieve script;
editing includes `replaces` with the existing exact ID. Consult Hermes Rebuild's
`skills/proton-mail/references/sieve-examples.md` for validated templates. Preserve
the Proton spam guard, existing unrelated rules and actual folder display names.
The PC backend and extension retain their Sieve validation and action permissions.

```text
/mail propose_filter {"name":"RULE_NAME","sieve":"COMPLETE_SCRIPT"}
/mail propose_filter {"name":"RULE_NAME","sieve":"COMPLETE_SCRIPT","replaces":"EXACT_ID"}
/mail delete_filter {"id":"EXACT_ID"}
/mail set_filter_status {"id":"EXACT_ID","enabled":false}
/mail reorder_filters {"moves":[{"id":"EXACT_ID","position":1}]}
/mail apply_filter {"id":"EXACT_ID"}
```

Every change produces a local preview, including the current full rules. It does
not call a mutating Proton tool. Send `/mail confirm TOKEN` in the same owned chat
within 15 minutes to submit exactly that preview, or `/mail cancel TOKEN`.
Confirmation freshly reads the filter list and all full scripts, checks that
order/names/status/scripts still match the preview, and submits at most once.
Missing, incomplete or changed state blocks the change. Pending action state is
durable in `proton-actions.sqlite` under the existing private helper data root.
Timeout, cancellation or restart after claiming an action cannot replay it.

After valid phone confirmation and matching fresh state, a separate short-lived
MCP process may act without a second PC prompt for ONLY that exact tool, once.
Its normal effective policy must first allow the tool; existing off or read-only
policy blocks it. Shared settings remain `ask` and direct Hermes requests still
ask on the PC. No broader inherited act grant is carried into the scoped process.
The user reports enabling the headless extension's full permissions; when its
matching switch permits acting, this route sends no forced popup request.
The app cannot click/approve confirmation UI. If the extension still asks, the
result must report that pending approval truthfully. Actual filter mutations
have not been exercised on the real account as a test.

A returned/queued proposal does not prove a saved change; inspect `/mail filters`
and `get_filters` after confirmation. Applying to existing mail requires its own
`/mail apply_filter` preview and confirmation. Combined `applyToExisting:true`
proposals are refused with guidance to save first, verify, then apply separately;
this prevents one approved tool starting a second action internally. Application
can take hours. Do not repeat an uncertain application. Sending, message deletion,
arbitrary terminal/MCP tools, attachments and global permission changes remain
outside this command interface. Unsupported mutation wording is never guessed.

Configuration is default-off. `proton_mail` has exactly `enabled` (boolean) and
`allowed_peer_ids` (explicit StableID list). This deployment enables only the two
pre-existing approved phone identities. Other private-tailnet chat members do
not inherit mail access. Every preview and outcome is bound to both phone and
chat. The actual socket WhoIs/netmap checks and all existing chat ownership
checks still run first.

After explicit user approval on December 12, Proton backend policy is `ask`
for proposing, reordering, applying, deleting and enabling/disabling filters.
Only the two previously disabled levels were changed, through the installed
settings API; all other settings and browser permissions were preserved. Live
discovery now exposes all five tools. The installed tool implementations pass
`confirm:true` to the browser extension at this level. No real mailbox/filter
mutation or browser confirmation was used as a test.

This is confirmation for AI-initiated changes through this integration, not a
new safeguard for manual edits made directly in Proton's own settings. The later
user-authorized scoped Vox route uses the phone confirmation for exactly one
action when the extension permits; it does not relax direct Hermes policy.

Verification on December 12: live Bridge inbox headers, live browser list/full
filter reads, live new Vox adapter inbox/filter reads and stable fresh snapshots
passed. Hermes email profile actually called list_filters, get_filters with the
full exact ID, and list_messages(limit=1). No mutating tool was called. Fixture
HTTP tests cover authentication/ownership, confirmations, expiry, stale state,
permission refusal, timeout/restart without replay and GPU-blocked mail priority.
Broad backend run: 432 passed, 2 dependency-gated skips; after the final priority
change, 126 focused cases passed. No Android code changed. Physical phone
commands and actual authorized rule mutations are separate acceptance gates.

Rollback: while the helper is idle, stop only `Vox AI Chat Helper`, restore the
verified `engine.py.before`, `config.py.before` and `chat-config.json.before`
from `F:\HermesRebuild\inference\private\vox-proton-20261212` to their paths
listed in backups.json, after checking for later edits. Remove only the new
proton_mail.py module if no later code uses it, then restart that task. Keep
proton-actions.sqlite and chat history as private outcome evidence; deleting a
record is never a way to retry an uncertain action. This rollback does not
change Proton permissions, credentials, browser state or mail/filter data.
To separately roll back the two approved permission changes, compare the current
Proton settings with the saved version in the `filter-permissions-approved`
subdirectory. Restore only the previous delete_filter/set_filter_status levels
(or remove those two overrides if absent before), preserving any later settings.

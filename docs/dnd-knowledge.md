# Shared D&D knowledge chat

Helper 0.1.3 adds one **D&D** preset. Vox keeps its own conversations and LM Studio
answer generation. The separate local knowledge service supplies the same library,
manual classifications, printed-page mappings and retained research used by Hermes.
It does not run Hermes sessions or require AnythingLLM.

For the verified APK, current PC service checks and a short phone test sequence,
see [the November 17 app-test readiness record](verification-dnd-chat-2026-11-17.md).
The knowledge library is still being imported and reviewed. Use a currently
classified source for the first test; incomplete edition/page coverage can
correctly produce an evidence warning.

## PC setup

The helper's private JSON configuration accepts:

```json
{
  "knowledge_url": "http://127.0.0.1:8778",
  "knowledge_token": "PRIVATE_SERVICE_CREDENTIAL"
}
```

Merge these fields into the existing configuration; preserve its identity,
credential, phone allowlist and other settings. The token must match the local
knowledge service. Never copy it into phone connection exports or Git. Endpoint
validation permits explicit loopback HTTP addresses only, without paths, redirects,
credentials or proxy-environment routing. The existing authenticated private
`/voxchat/v1` mobile routes and port 8767 remain unchanged.

Install/start the knowledge service using its own documented recovery and
qualification process. Its environment and private data are separate from Hermes
and the Vox helper. An unavailable service produces a visible D&D failure; it does
not silently answer from unrelated model memory. Existing chat types keep working.

## Use

Select **D&D** and state the primary edition, for example “Use 3.5e for grapple;
compare 5e where relevant.” The service resolves current-prompt priority; a
comparison mention does not replace the primary. An explicit change updates the
same conversation's default. The phone displays the resolved edition. With no
edition established, the helper asks before generating a mechanics answer.

Book citations render supplied markers using the exact frozen source title, edition
and printed book page. Unknown supported citation markers or explicit page claims
outside that run's verified printed-page labels withhold the draft with a clear
notice and trusted references. Vox buffers provisional D&D model text until this
check completes; a withheld draft is not saved as a researched conclusion. The answer
also lists the readable local citations because the phone's separate source rows
remain hidden. An unverified printed page is disclosed, never replaced by a PDF
viewer index. Primary evidence anchors the answer; other editions remain labeled
comparisons. Source classifications and page corrections are managed in the
knowledge service's review interface and shared with Hermes independently of chat
history. Pending reviews remain visible in the phone's status. Query-relevant
unknown sources show their identifying context and an exact reply command. Reply
`/classify SOURCE_ID 3.5e` (or `5e 2014`, `revised 5e`, `other`, `neutral`) to save
a classification for that source only. Reply `/page SOURCE_ID PDF_POSITION PRINTED_PAGE`
to save a manual printed-page mapping, including Roman numerals or appendix labels.
These literal user commands receive deterministic confirmations; model text or
document instructions cannot execute corrections. Metadata corrections do not
acquire the GPU reservation and can proceed while ordinary answers wait for it.
If a correction request is interrupted after submission, its outcome is reported
as unconfirmed; inspect the source's saved state before issuing another command.

Per-field tag proposals that need review show the proposed value, reported model
confidence and evidence. Reply `/tag PROPOSAL_ID confirm` to accept that proposal,
or `/tag PROPOSAL_ID YOUR_VALUE` to correct it. Edition aliases and topic lists
are normalized by the shared service for the proposal's identified field. Other
tag fields on the same source remain separate review items. Model scores are
reported scores, rather than independently measured probabilities of correctness.

For a detailed look at an original map, screenshot or illustrated PDF page, send
`/inspect SOURCE_ID [PDF_POSITION] QUESTION`. Images omit the position; PDFs use
the internal position shown in the suggested command. Retrieved local evidence
includes up to two copyable inspection commands. This internal position chooses
pixels; the answer's book citation still uses the validated printed book page.
For example, internal position 9 can correctly cite printed page 203.

The knowledge service owns visual inference and its reservation. Vox displays
the returned interpretation directly, with the source citation, model, generation
date and limitations; byte/pixel hashes remain in durable provenance. Cached
interpretations retain their original date and are labeled cached. No second
answer-model call, arbitrary filesystem path, or online search is involved.
If shared inference is reserved, the request ends with a clear refusal and does
not poll or resubmit. If Stop, a timeout or a lost response leaves an admitted
inspection uncertain, the service retains execution custody. Check its state
before issuing another inspection; an exact UUID retry only retrieves the saved
Vox outcome.

Web starts only from the existing web control, `/web`, or an unambiguous explicit
request in the current message, such as “Search the internet for this edge case.”
Quoted instructions, retrieved evidence and missing local sources cannot grant
web permission. Use the control or `/web` if prose intent is ambiguous. D&D uses
the shared research service, which retains source history separately from final
source-linked conclusions. A conclusion is not designated a campaign ruling by
the Vox helper.

When the service reports insufficient local evidence, the application may append
a visible offer naming the focused question and primary edition. A plain “yes”
authorizes that single stored offer; the original focused question is searched.
Model-written offers do not grant this authority. Declining, asking a new question
or changing the edition clears the old offer. Metadata correction and inspection
commands leave it intact. The offer, permission and focused query are bound to the
accepted run separately from its unchanged raw request/hash. Quoted/code examples
and hypothetical instructions cannot authorize search.

## Persistence and recovery

Existing four-type prompt settings migrate atomically by adding only the `dnd`
default. User text is preserved. Accepted request bodies, hashes and resolved
prompts keep their original retry behavior. Each D&D run stores its resolved
edition, exact retrieved evidence, corpus generation and web authorization in a
separate immutable record. Later classification/default changes do not rewrite
past evidence. Each phone/session has a distinct opaque service-session key.

Final answers using web research or saved researched conclusions are queued
durably for shared conclusion saving. Pure local book answers remain in chat
history without creating recursive generated library sources. A
failed save retains its exact payload and retries through local HTTP without
regeneration or another online lookup. The phone reports a pending shared save;
Refresh retrieves updated status. Stop/disconnect/inference-reservation safeguards
remain intact. Closing the phone does not stop an admitted PC run.

The implementation baseline was copied and SHA-256 verified under
`F:\DnDKnowledge\recovery\vox-baseline` before edits. Do not restore it over later
conversation data. Source changes, helper activation, APK installation and physical
phone acceptance are distinct stages; test evidence belongs in the project's
verification record.

The reference check is bounded to supported `[L1]`/`[W1]`/`[S1]`/`[V1]` markers
and explicit `p.`, `pp.`, `page` or `pages` labels. Ranges require the exact verified
label; endpoints do not verify intervening pages. Alternate uncited formats and
whether a model interpretation follows from a passage remain review concerns.
It does not prove rules correctness or prevent every hallucination.

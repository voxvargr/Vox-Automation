# Goose GUI test and Vox repairs — 2026-12-17

The actual GUI editing test is **incomplete**. The PC was released, the test
Goose process exited, and no test Windows-MCP wrapper process remained. The
dedicated Notepad++ instance remained responsive with title `new 1 - Notepad++`.
The expected saved artifact does not exist. Do not report this as a passing test.

## Actual GUI evidence

Evidence directory: `H:/GooseVerification/2026-12-17/gui-b41536de/`.
The task required stock Goose to launch a separate blank Notepad++ instance,
type a unique three-line Unicode sample, and save it through the GUI.

- Goose called the real Windows-MCP tools and launched/switched to Notepad++.
- Launch did not always activate the editor. Waiting for the active window before
  switching timed out; an explicit switch succeeded.
- The model used the snapshot's existing cursor location as an input target.
  This activated File Explorer. Type failed read-back (`locales`); no successful
  editor input or save was verified.
- The final run ended with LM Studio HTTP 500: model output did not match the
  expected `peg-native` format. This is runtime evidence, not proof of a Goose
  core defect.
- An earlier run ended with exit 0 and a completion event but no answer or tools.
  Its output budget was consumed by reasoning. Completion is not task success.

The isolated editor profile disables its own update checks. The test-owned
updater process was dismissed by cleanup; Goose did not complete that cleanup.
No update was installed. The unrelated restored `config.yaml` document was not
used as the test buffer.

The shared GUI skill and recipe now explicitly distinguish cursor position from
an observed input target, require focus verification after clicks, forbid
invented observations, and report these actual limitations. These instruction
changes have not passed another live GUI test.

## External experiment and pinned work

`H:/GooseIntegrations/windows-gui/serve.py` is a version-pinned external
Windows-MCP indicator startup experiment. It warms immutable rendering assets
before acquiring control and allows a bounded indicator acknowledgement wait.
It retains takeover and watchdog protections, but did not establish a passing
editing workflow. It is **not deployed** in the normal recipe, which retains
stock Windows-MCP 0.9.1 with balanced control policy.

Pinned for later work:

1. Reliable accessibility targeting for the editor with the current text-only
   model. Instructions alone did not enforce correct targeting in this test.
2. Intermittent LM Studio `peg-native` generation errors. Do not silently change
   the user's manually selected model settings.
3. A possible Goose CLI reporting enhancement for a completed stream with no
   final answer. Changing Goose's own reporting would require core work; it is
   pinned and was not attempted. Vox handles this condition externally.

Goose source and binaries were not modified. No evidence establishes that a
Goose core edit is required to solve the GUI workflow itself.

## Vox desktop fixes and verification

The screenshot's natural-language weather failure originated in the desktop
weather parser. It now accepts a matching weekday before an absolute date and
the bounded overview/summary suffix. Conflicting weekdays and multiple dates
remain rejected. Five regressions cover the reported query and invalid variants.
The weather fix was deployed. Existing failed history is retained; submit a new
request. Android's garbled punctuation is a separate source-text issue and has
not been rebuilt or phone-installed here.

The Goose text adapter now reserves at least 8192 output tokens by default for
reasoning plus answer. Optional `goose_min_output_tokens` is validated in the
range 4096–16384. Native structured/image requests retain their supplied budgets.
A clean completed empty response is a `goose_empty_response` failure without an
uncertain reservation. Missing completion, nonzero exit, cancellation and
malformed streams retain the existing uncertainty behavior.

Full desktop helper regression: `495 passed, 3 skipped`, existing pypdf
deprecation warning. Command: `.venv/Scripts/python.exe -m pytest -q`.
The idle helper was restarted through `activate-goose.ps1`; port 8767 was
verified listening. Private configuration rollback:
`F:/VoxChatData/chat-config.before-goose-output-budget-20261217.json`.
Physical phone acceptance remains separate from these host checks.

## D&D status and review access

The first ingestion pass reached all 1941 supported current files: 705 ready,
772 partial, 462 pending review and 2 skipped. The separate repair queue showed
334 complete, zero remaining and zero failed. This does not mean the entire
OCR, tagging and printed-page quality pipeline finished.

The status snapshot showed 6426 visual jobs pending, 218 failed and 12 blocked;
217 of those failures had reached attempt 3. Printed-page extraction had 77
terminal failures and 574 conflicts. Tagging had 1251 jobs needing review.
These queues overlap and their counts must not be summed as file totals.
Counts can change as the idle worker runs; the snapshot is in
`H:/GooseVerification/2026-12-17/dnd-ingestion-status.json`.

Routine eligible work can run unattended after the idle gate. Terminal runtime
and size-bound failures require repair or an explicit reviewed retry; ambiguous
tags and page conflicts require decisions. No bulk acceptance or queue requeue
was performed in this investigation.

Restored shortcut: `C:/Users/Vox/Desktop/D&D Knowledge Library.lnk`.
It uses `F:/DnDKnowledge/scripts/Open-DnDLibrary.ps1` to obtain a single-use
connection ticket. Ticket exchange and rejection of ticket reuse were checked
without displaying credentials. The user does not need to copy the permanent
token. Review decisions can be made in the library page or discussed in chat
before applying them.

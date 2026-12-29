# Goose chat types, prompts and answer quality

Vox chat is activated on the stock Goose backend with native LM Studio at port
1236. The existing scheduled task is running and the private port 8767 listener
was verified after the final restart. Phone-only peer authentication remains
unchanged. A desktop self-request is rejected by that policy; physical phone
acceptance is still required. No APK update is needed for these desktop changes.

## Starting a chat

Open **Recipes** in Goose's sidebar and choose the play button beside a recipe:

| Recipe | Intended use |
| --- | --- |
| Vox General | General assistance, Windows work, verification and concise reporting |
| Vox D&D | Edition-specific rules evidence and clearly labeled creative work |
| Vox Windows GUI | Focused desktop interaction with GUI tools enabled |

A recipe starts a chat with its instructions and tool selection. Each chat has
its own conversation. Start another D&D chat for another campaign and rename it
for that campaign. In D&D, establish 3.5e, 5e (2014), or revised 5e (2024); the
recipe offers those as starter buttons. Existing chats retain their original
instructions; use a fresh recipe chat for the new setup.

Skills are reusable task guidance. They support a conversation but do not replace
the recipe's role, tool selection or separate history. The local D&D and Windows
GUI skills remain discoverable through `goose skills list`.

The installed recipes are under
`C:/Users/Vox/AppData/Roaming/Block/goose/config/recipes/`:
`vox-general.json`, `vox-dnd.json`, and `vox-windows-gui.json`. All validate with
the installed CLI. General and D&D were observed in the desktop Recipe Library,
and a D&D recipe chat was opened. The GUI recipe is also discovered by the CLI.

## Prompt migration

The inspected Hermes sources were `F:/HermesRebuild/home/SOUL.md` and
`F:/HermesRebuild/home/profiles/dnd/SOUL.md`. Their useful instructions were
adapted into `desktop-chat/personas/general.md` and `dnd.md`. Hermes identity,
unsupported tool names, and desktop save/export claims were omitted. The old
installation was left intact.

Goose receives these as native recipe instructions, together with global hints.
Vox uses the same compact persona sources in its existing private prompt-default
file. New runs reload desktop defaults; an explicitly saved phone override still
takes precedence. The fixed authority/evidence rules cannot be overridden by
these editable preferences.

Vox's existing API limits editable prompts to 2000 characters. General is 1961
characters and D&D is 1918. The first longer D&D installation caused a startup
failure; it was replaced by the validated compact version, the helper was
restarted, and the listener was verified. A regression test now checks both
persona files against the actual prompt validator. Activation also validates
the live prompts before stopping the helper and waits for its listener afterward.

## D&D quality changes

- The prompt requires complete source passages, headings, levels, conditions and
  exceptions, and forbids filling missing evidence with remembered rules or
  unsupported consensus claims.
- Existing bounded lookup and one verbatim subject retry preserve edition,
  session, evidence budget and web authorization.
- `dnd_grounding_review: true` enables the existing frozen-span review for local
  book answers as well as researched answers. It selects exact source spans and
  renders the final citations from the trusted source records. Ordinary local
  answers are not automatically saved back into the library.
- The review output budget is frozen per resolved run at 8192 tokens. The first
  4096-token real review truncated its JSON. With 8192, JSON completed.
- Numeric-unit comparison recognizes the narrowly observed OCR form `18th leveI`
  as `18th level`. Original spans, source text, hashes and saved quotes remain
  unchanged; a different claimed level is still rejected.
- Structured-request audit hashes use the resolved native model ID while the
  saved phone request retains its original selected alias.

The real Beast Spells draft/review passed the final source-span, numeric-unit and
inline citation checks, citing PHB printed page 67 with the 18th-level restriction
and spell-component limits. Evidence is retained at
`H:/GooseVerification/2026-12-16/persona-review-verified.json`.

These checks improve traceability and prevent specific observed failures. They
are not a general proof of semantic entailment. Source coverage and OCR remain
partial, and LM Studio's intermittent `peg-native` parsing failure remains open.
Unknown printed pages must remain unverified. Goose core was not changed.

## GUI skill improvements

Windows-MCP is pinned to 0.9.1, with telemetry disabled and balanced control
policy. The dedicated recipe exposes only ControlStatus, App, Snapshot,
Screenshot, Click, Type, Scroll, Move, Shortcut and WaitFor. GUI remains disabled
in ordinary default configuration. Shell, registry, filesystem and process tools
are not exposed through this GUI recipe.

The skill now specifies actual App modes, fresh element labels, coordinate
conversion, text-only model limits, bounded captures, input read-back, human
takeover and `ControlStatus(release=true)` on exit. It explicitly forbids closing
or modifying unrelated restored editor tabs for a test.

The actual MCP initialized, reported the expected ten tools, and released
control to state ready with no busy UI worker. Goose loaded the skill and handled
the text-only screenshot and control-release scenarios. Its first restored-tab
answer suggested closing a tab; the skill was tightened, and the retest correctly
kept that document untouched and created a separate blank target. These were
instruction-understanding tests, not an end-to-end GUI editing qualification.

## Preservation and rollback

All changes are configuration, skills, recipes or Vox helper code. Goose binaries
and core, Hermes installation, phone identities, call worker, history and queued
work remain preserved. Private runtime rollback configurations and the original
prompt defaults are retained under `F:/VoxChatData`; never publish them.

To roll back, wait until the helper is idle, stop only its scheduled task and its
verified child, restore the intended private configuration/prompt defaults, then
start the same task and verify its listener. Do not clear inference reservations
or uninstall the phone app to make a rollback work.

Final helper regression: **489 passed, three skipped**, with the existing pypdf
deprecation warning. Focused prompt/adapter tests passed, all three recipes
validated, and the final GUI restored-tab retest preserved the unrelated file.

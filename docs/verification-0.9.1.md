# Vox Automation 0.9.1 verification

November 6, 2026. Android version 0.9.1/code 26, helper 0.1.1. Package, Android
12 minimum and workstation signer are retained. No native source changed.

## Reported failure and changes

The user's physical Pixel screenshot showed a completed, web-enabled question
about today's White House, Tennessee forecast. Its six source links did not
provide usable forecast facts to the model. The helper treated search results
as successful research despite blocked/scripted pages and marketing excerpts.
The assistant incorrectly referred to those excerpts as supplied by the user.

Research now requires readable fetched page text, supports bounded gzip/deflate
responses and tables, reads supplied URLs before relying on search, and tries
up to six candidates for three successful pages. Source IDs refer only to
retained fetched evidence. The engine includes a trusted request clock and
distinguishes app retrieval from user attachments. Evidence is bounded against
the selected model's context, counting system instructions, local evidence,
UTF-8 bytes, source headers and omission notices; the model budget is not raised.

Supported US daily-weather questions use exact city/state geocoding and numerical
National Weather Service periods, with local timezone, valid date/time, issue
and retrieval times, units and forecast-versus-observation labels. Ambiguous
places, unsupported dates and stale/missing periods fail visibly. Followups
inherit a place only through a continuous weather conversation. Science and
financial questions retain general research routing. No model selects a URL,
device identity or PC action. Full history is not sent to the geocoder.

The independent Android warning used a reliable pipe whose writer was detached
for native ownership. Android's reliable error check can treat that detach as
an error at EOF. The bridge now uses an ordinary pipe with native response-envelope
errors. Callbacks are bound to the exact subscription/run/session/screen
generation; a durably saved terminal result cannot regress to a disconnected
warning. Genuine unfinished-stream errors remain visible. Known lookup failures
have plain-language recovery messages.

## Fresh automated checks

- 241 JVM tests passed, zero failures/errors.
- 79 helper tests passed, including the explicit local issue-time conversion.
- 13 chat instrumentation checks passed on the owned API 31 x86_64 emulator
  `emulator-5580`, including four actual pipe/EOF/error-envelope regressions.
  No physical phone was installed or reset.
- Debug and instrumentation APK builds passed. Lint: zero errors, 220 warnings.
- Helper dependency check, compilation and CLI smoke check passed. Editable
  package metadata was updated only in the dedicated helper environment.
- APK signature and `zipalign -c -P 16 4` checks passed. Native AAR reused from
  the same source-built 0.9.0 artifact, freshly hash-checked as
  `179f853836231b7fffa25d23bcf46302bd436e13aa7b397c9cea5b87d88dd859`.
  Native tests were not rerun for this Java/Python-only change.

Build reproduction: dot-source `.tools/local-build-env.ps1`, then run the
0.9.0 documented Gradle build/test/lint command with the verified AAR prerequisite
excluded. Helper reproduction: `.venv\Scripts\python.exe -m pytest -q`.

## Artifact

`F:\Vox-Automation\VoxAutomation-0.9.1-debug.apk`, 93,968,156 bytes.
SHA-256: `f5726ab9935a08411d8177f96421a884966a44a7b63a7829ced1a9e7cd6630c9`.
Signer SHA-256:
`5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.

The version/code/minimum SDK were read back from the packaged manifest. This
artifact is suitable for updating the same-key 0.9.0 app in place; connection
exports remain valid. No physical-phone update was performed by the agent.

## Live checks and remaining boundary

The public structured-retrieval receipt under ignored
`.tools/weather-verification/20261106T133648Z-white-house-tn.json` resolved the
exact place and retrieved real NWS numerical forecast data, not fixture data.

An isolated real-engine store under `.tools/ai-chat-0.9.1-live-*` exercised the
actual configured LM Studio `gpt-oss-20b` endpoint and public research, using the
normal exclusive shared inference reservation. The exact screenshot question
and "What about tomorrow?" both completed with numerical NWS forecasts and
source IDs. This does not use a production-auth exception or inspect unrelated
phone chats. An initial reply converted UTC to CST incorrectly; the evidence
was then changed to supply the computed local issue time explicitly. The final
two-turn rerun under `.tools/ai-chat-0.9.1-live-20261106-074100/` completed with
correct November 6/7 forecast dates and the 00:31 CST local issue time. This
establishes this finite text/research acceptance, not vision or every answer.

The production helper was updated while idle under an exclusive maintenance
reservation. Stopping its scheduled launcher initially left the child alive;
the update refused to launch a second writer. Once that original process had
exited, the task was started successfully and negative HTTP probes returned
401 without credentials and 403 for the non-allowlisted desktop identity.
The maintenance marker was released only after exact ownership verification.
The task remains configured for Windows sign-in; a fresh sign-in was not tested.

Physical phone acceptance of the updated APK, vision JIT/quality, background/OEM
behavior, fresh Windows logon, and general research reliability remain separate
checks. A model can still misstate evidence; this finite acceptance run is not a
guarantee of every future answer. No Hermes/AutoDev files or LM Studio settings
were changed, and no foreign inference marker was removed.

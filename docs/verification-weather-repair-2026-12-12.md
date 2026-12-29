# Vox weather/model repair — December 12, 2026

Delivered Android package `dev.voxvargr.automation`, version **0.9.12 / code 37**,
with the existing workstation signer. No APK was installed, committed, pushed or published.

The full repair prompt is `F:\HermesRebuild\controls\VOX_WEATHER_REPAIR_PROMPT.md`.
Hermes GPT-OSS delegated to Qwen/8097. The worker required reviewed guarded patches
after repeated regex escape errors; this was supervised completion, not unattended acceptance.
An initial tool-restricted dispatch made no edits and was replaced by a tools-verified session.

## Changes

- `desktop-chat/vox_chat/weather.py`: remove a recognized trailing weather-request
  clause before the existing city/state validation. Preserve comma/full-state names,
  state qualification and history isolation. Parse full English calendar dates with
  a year and optional ordinal suffix; select the requested local forecast date.
  Invalid/conflicting or recognized unsupported formats fail explicitly, and an
  unavailable forecast period never becomes today's answer.
- `desktop-chat/tests/test_weather_phone_regressions.py`: exact reported requests,
  trailing clauses, full state names, timezone boundaries, invalid/unavailable dates,
  unsupported formats and unknown-location history regressions.
- `app/src/main/java/dev/voxvargr/automation/AiChatActivity.java`: canonicalize the
  General model ID before displaying/saving it, and update date-error guidance.
  Accepted retry bodies, persisted conversations and user-selected physical models remain intact.
- `app/build.gradle.kts`: version 0.9.12/code37. Package, dependencies, native code
  and signing configuration are unchanged.

Existing merged native/managed catalog code was retained. The running Vox helper
was actually reloaded to pick it up; no old staging tree was copied over current source.

## Actual verification

- Final backend selection: **63 passed**, zero failures/errors. Receipt:
  `F:\HermesRebuild\validation\vox-weather-backend.xml`.
- Final Gradle `:app:testDebugUnitTest :app:assembleDebug :app:lintDebug` succeeded:
  **270 JVM tests**, zero failures/errors. Lint passed; warnings remain documented
  in the generated lint report. No unrelated warnings were repaired.
- Live public-provider checks passed for both exact phone prompts dated December
  12 and a December 13 request, each with two source records and the requested date.
- Isolated localhost authenticated HTTP tests used actual coordinator-managed
  local inference and live weather retrieval. The uncensored GPT-OSS attempt
  completed in 130.7 seconds; standard GPT-OSS 64K completed in 15.7 seconds.
  Each returned nonempty text and two sources, without the reported errors.
  The final unsupported-format guard subsequently passed the expanded regression
  selection; it does not change those successful full-calendar-date branches.
- Live production helper was reloaded with a brief SQLite admission fence and no
  row changes, only after zero pending jobs and an idle/ready coordinator. The
  final owned listener started **2026-12-12T17:58:27Z**. Private config hash, auth,
  existing task startup and request-proxy route were preserved. Only this chat
  helper was restarted; no inference/profile/service configuration changed.
- The production liveness probe received its expected invalid-credential 401.
  This verifies the auth guard, not real phone authentication. No emulator or
  physical-device acceptance is claimed.
- Final artifact signature, ZIP CRC and 16 KiB alignment passed. Native library
  entries and embedded transport metadata match the earlier artifact.

## Final APK

Use this exact file; an earlier internal 0.9.12 candidate is also retained:

`artifacts/ai-chat-repair-20261212/VoxAutomation-0.9.12-weather-fix-debug.apk`

- **96,012,762 bytes**
- SHA-256: `812f143f9bbcfd4e4ea34a93101d33b689c52560cb55679984bcb8417e9fc46e`
- Signer SHA-256: `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`

After an in-place phone update, refresh the model catalog and send a new request.
Historical failed runs remain in conversation history by design.

## Preservation and rollback

All 250 starting Git status entries were retained, including pre-existing work/deletions.
The worker's accidental reserved-name `NUL` stderr file was backed up and removed;
no user file was cleaned, reset or stashed. No knowledge database was copied/reindexed.

Recovery files and verified source hashes are restricted under
`F:\HermesRebuild\inference\private\vox-weather-repair-20261212`.
Restore only the affected existing files (weather.py, AiChatActivity.java,
app/build.gradle.kts and docs/ai-chat.md) from `baseline/`, after checking for later edits. Remove only
the added weather regression test and this record if rolling back the whole task.
Keep earlier APKs and all unrelated source. If restoring backend source, drain
accepted work and reload only the existing Vox chat task. Its credentials,
configuration, user history and coordinator adapter require no rollback.

Receipts: `F:\HermesRebuild\validation\vox-weather-artifact.json`,
`vox-weather-reload.json`, `vox-weather-service-after.json`,
`vox-weather-live-web.json`, and `vox-weather-live-pipeline.json`.

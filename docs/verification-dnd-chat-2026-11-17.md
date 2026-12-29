# D&D app-test readiness — November 17, 2026

The existing **0.9.7 / code 32** APK is prepared for scoped app testing. No Android
source or version change was needed. The PC helper is running. Full-library
qualification, real-model answers and physical-phone acceptance remain open.
This record updates, rather than replaces, the historical
[November 16 verification](verification-dnd-chat-2026-11-16.md).

## Verified artifact

- Package: `dev.voxvargr.automation`; minimum API **31**, compile/target API **36**.
- Ready copy: `F:\Vox-Automation\VoxAutomation-0.9.7-debug.apk`.
- Build output: `app/build/outputs/apk/debug/app-debug.apk`.
- Both copies: **94,761,705 bytes**, SHA-256
  `0c5021dc22c14a547a3114f92d1b614be959e8ef9540a818e582bcac2814c9f6`.
- APK v2 signature verifies. Certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
- Complete ZIP CRC checks passed for both copies; their hashes match.
- `zipalign -c -P 16 4` passed. All four native libraries have ELF LOAD alignment
  of at least 16,384 bytes: `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`.
- Embedded metadata retains Tailscale **v1.104.7**, Go **1.27.4**, NDK
  **28.2.13676358**, and source-built AAR hash
  `0632f8ce7ea326cc8829a0fd76e531a71896f0bcfa339aa4d11cfdf91f6bc772`.

The certificate matches the documented current-workstation 0.9.5/0.9.6 builds.
No physical phone was connected, so its installed version/certificate could not
be compared. Verify those before an in-place update; preserve the existing
package, signing identity, settings, enrollment, pairing and chats.

## Fresh Android build checks

From `F:\Vox-Automation`:

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat :app:testDebugUnitTest --rerun :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug --rerun --console=plain
```

- Build succeeded; **243 JVM tests reran and passed**, zero failures/errors/skips.
- Debug APK and instrumentation APK assembly passed, reusing unchanged outputs.
- `lintDebug` passed. Its unchanged analysis/report were reused: **zero errors,
  221 warnings** in the existing November 16 report. This was not a fresh lint
  analysis or native rebuild.
- Log: `build/dnd-readiness-2026-11-17-gradle.log`.

## Android emulator checks

A new isolated API 36 x86_64 AVD, **VoxDndReadiness36**, was created under the
ignored `build/dnd-readiness-avd` directory and operated only as
**emulator-5584**. Both current APKs installed after Android finished its first
cold boot. No physical phone, enrollment, production helper connection or real
inference was used by these tests.

The selected suite covers 24 tests in `AiChatDndTest`, `AiChatLayoutTest`,
`AiChatManagerTest`, `AiChatStorageTest`, `AiChatSubscriptionTest` and
`AiChatWidgetTest`:

- Initial run: **23/24 passed**. The sole failure was the landscape-layout
  fixture waiting for the AOSP keyboard's cached hardware-keyboard visibility
  setting, before reaching the app geometry assertions.
- After enabling that setting on the isolated emulator before the test run,
  **all five layout tests passed** on rerun. Each of the 24 selected tests has
  therefore passed, without Android source or test changes.
- Coverage includes one D&D conversation changing primary editions while
  preserving session/private overrides, actual Android encrypted storage,
  ownership/retries, subscriptions, widget behavior, full-screen navigation and
  portrait/landscape keyboard geometry. Server/model responses are fixtures.
- Logs: `build/dnd-readiness-2026-11-17-instrumentation.log` and
  `build/dnd-readiness-2026-11-17-layout-retry.log`.

The owned emulator was shut down; ADB again reported no connected devices.
It used 4 KiB pages. The APK's 16 KiB alignment checks do not establish runtime
execution on a 16 KiB Android system.

## Fresh helper checks

- **198 Python helper tests passed**, one visual test skipped in the helper
  environment; zero failures on the correctly located fixture run.
- The separate real-PDF/authenticated-service visual integration passed **1/1**
  in the knowledge Python environment using real rasterized PDF pixels and a
  **fake vision response**. It did not call a real model or production library.
- `pip check` reported no broken requirements. The existing pypdf legacy ZLIB
  setting deprecation was the sole test warning.
- The initial default C: temporary directory failed the cross-project fixture's
  F:-drive assertion. Rerunning with an isolated F: temporary directory passed;
  no implementation change was needed.

Reproduction uses a new temporary fixture directory under this project's ignored
`build` directory; it must be on F: for the cross-project integration:

```powershell
Set-Location F:\Vox-Automation\desktop-chat
$env:PYTHONPATH = 'F:\DnDKnowledge\src'
$voxFixtureTemp = 'F:\Vox-Automation\build\helper-check-' + [guid]::NewGuid().ToString('N')
.\.venv\Scripts\python.exe -m pytest -q --basetemp $voxFixtureTemp
.\.venv\Scripts\python.exe -m pip check

$env:PYTHONPATH = 'F:\Vox-Automation\desktop-chat;F:\DnDKnowledge\src'
$voxVisualTemp = 'F:\Vox-Automation\build\visual-check-' + [guid]::NewGuid().ToString('N')
F:\DnDKnowledge\.venv\Scripts\python.exe -m pytest -q tests\test_dnd_visual_integration.py --basetemp $voxVisualTemp
```

## PC helper and knowledge service

The existing private helper configuration validated, with two phone allowlist
entries, configured knowledge URL/credential, the existing Tailscale binding,
and the shared inference-marker path. No credential values were exported.

The helper was not running when checked. After checking that all stored runs were terminal and
there were no pending shared-conclusion saves, the existing **Vox AI Chat Helper**
scheduled task was started. It is running and owns the private TCP **8767**
listener. An unauthenticated `/voxchat/v1/health` request received the expected
**401 authorization_required**. This verifies listener/authentication behavior;
it does not substitute for a real phone's WhoIs-authenticated connection.
The running process was started after the current helper source edits.

A read-only request to the configured LM Studio model catalog returned **HTTP
200**. Android's default IDs, `gpt-oss-20b` and `qwen3.8-27b`, were available and
reported loaded; the latter advertised vision capability. A phone can retain a
different saved choice. Catalog availability does not validate generated answers;
no model was loaded or invoked by this check.

At **10:17 AM America/Chicago**, authenticated read-only
`GET /v1/status?summary=1` on the loopback knowledge service succeeded:

- **156 sources / 4,960 searchable chunks**: 11 ready, 13 partial, 132 awaiting
  edition review.
- **4,166 printed-page reviews** and **33 tag proposals** pending.
- The full import manifest still listed **1,916 pending sources and 14 retained
  extraction failures**. A parser fix is documented by the owning project, but
  this audit did not prove successful retry of those failures.
- Import and one visual job were active. No real inference, inspection, restart,
  classification change or knowledge-project edit was initiated by this check.

These are dated observations, not fixed acceptance thresholds. The changing
source of truth is `F:\DnDKnowledge\STATUS.md` and `ACCEPTANCE.md`.
Do not preempt the knowledge project's active inference or remove its marker.

## First phone test

1. When the phone is available, compare its installed version and certificate,
   then install the matching-key APK as an update. Check that existing settings,
   embedded enrollment, pairing and old chats remain.
2. Open **AI Chat → Connection and model settings → Refresh**. Use the phone's
   existing private connection. Confirm the PC models/presets load and select
   **D&D**. Keep web Off for the first local test. Wait for the shared inference
   reservation to become available before expecting a generated answer.
3. Start with this prompt against a currently ready 5e 2014 guide:

   > Use 5e 2014. Using only the local Curse of Strahd Player's Guide, summarize
   > the guidance for creating a character and cite the title, edition, and
   > verified printed book pages.

   The catalog has ready `CurseofStrahdPG_print` and `CurseofStrahdPG` sources
   with 19 and 15 verified printed-page mappings respectively. This prompt is
   suggested, not a prevalidated model answer. Check the answer against the
   actual source; missing evidence or an unverified page must be disclosed.
4. In the same conversation, explicitly change the primary edition to 3.5e,
   then revised 5e 2024. Check the visible edition and follow-up persistence.
   A comparison mention should leave the primary unchanged. Sparse library
   coverage can correctly produce insufficient-evidence replies.
5. Test a deliberate current-message `/web` request or accept a displayed,
   application-created search offer. Check dated source-linked evidence and
   pending shared-save status. Local evidence gaps alone must not trigger web.
6. Use a suggested `/inspect` command only when shared inference is available.
   A busy refusal is expected during other inference. An unconfirmed admitted
   inspection needs service-state review before another submission.
7. Review actual pending source/tag/page items. Apply `/classify`, `/tag` or
   `/page` only for a correction you intend to save to the shared library.
8. Leave/reopen chat during a run, refresh after disconnect/reconnect, and test
   **Stop**. Reopening must retrieve the accepted run without duplicating it;
   uncertain cancellation must remain visible. Repeat relevant ownership and
   chat-preservation checks on the second phone.

Physical-phone behavior, real model quality, complete import/review coverage,
real visual performance and full researched-conclusion reuse still require
their separate acceptance checks.

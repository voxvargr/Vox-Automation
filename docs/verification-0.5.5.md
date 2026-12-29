# Vox Automation 0.5.5 verification

Validated October 29, 2026, with fresh host/emulator checks and the user's two
physical phones. This corrects misleading notification test feedback while
retaining the existing role, device approval and event protocols.

## Artifact and update

- Package: `dev.voxvargr.automation`, version `0.5.5`, code `17`.
- APK: `F:\Vox-Automation\VoxAutomation-0.5.5-debug.apk`.
- Size: `90,415,569` bytes.
- SHA-256: `947e3e21aea105226188231adb7c64d74637b273d0dbcd4cefcd09cb91c0aa75`.
- Debug certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
- `apksigner verify --verbose --print-certs` and 16 KiB ZIP alignment passed.
- Both physical installed APKs were verified as version/code `0.5.5/17`, with
  the exact hash above after compatible `adb install -r` updates. No uninstall,
  app-data clearing, identity reset or new pairing was performed.

## Reproduced cause

Before changing either phone, both installed 0.5.4 APKs were pulled and matched
the delivered 0.5.4 hash exactly. RedMagic was Sender, Pixel was Receiver, both
were connected with forwarding On, and Pixel displayed its approved Sender.

Running the original Sender button reproduced “Request saved. Follow the
pairing status on both phones.” The Pixel's notification history nevertheless
recorded that exact new synthetic test as `posted`. Thus the observed pair and
delivery already worked; the result formatter used unrelated pairing text.
Separately, the Receiver's visible **Connection test** always called a
Sender-only method and returned `notification_pair_not_ready` for a valid pair.

## Corrected behavior

- Sender: **Send test notification** requires HTTP 200, the exact event ID and
  a real boolean `durable:true`. It reports the Receiver's saved acknowledgement
  separately from Android posting. One bounded receipt-status request can report
  `posted`, `blocked` and the posting-block reason. A lost status response cannot
  undo the original durable acknowledgement and does not resend the event.
- Receiver: **Check receiver readiness** reports local pairing, forwarding and
  Android permission/channel prerequisites. It explicitly says that this is a
  local check and actual delivery must be tested from Sender. It makes no peer
  request and does not change the role, switches or rules.
- Unknown posting metadata remains unconfirmed. Posting does not claim that a
  person saw or heard the alert. Unknown reply/error contents are not shown by
  the dedicated test formatter.
- A synthetic event enters storage directly as `sending`, preventing the normal
  worker from sending it concurrently. Final commits recheck the active pair,
  role and enabled switch; cancellation/revocation is not overwritten.
- Receipt lookup requires the same authenticated peer and current pair ID.
  Missing pairing, forwarding Off, malformed/mismatched ACKs, blocked posting,
  unavailable receipts and full local queues receive distinct explanations.

## Fresh automated checks

Used the existing scoped JDK 21/SDK 36/NDK 28.2 environment and real source-built
native AAR prerequisite:

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug --console=plain
```

- JVM: **127 passed**, no failures/errors/skips. Nine new formatter tests cover
  successful saves without pairing wording, posted/blocked/pending/unknown
  boundaries, invalid 2xx responses, receiver scope and readable safe errors.
- Lint: **zero errors, 96 warnings**; no new baseline.
- Debug application and instrumentation APKs assembled successfully.
- All **75 instrumentation tests passed** on the isolated, freshly wiped API 36
  x86_64 AVD `vox_update_checker_api36`, exact serial `emulator-5584`.
- Twelve new connection-test cases use two approved encrypted coordinators for
  exact durable ACKs, local-only receiver readiness, unavailable posting service,
  disabled/missing pairs, malformed/nondurable/wrong-event/coerced ACKs, lost
  receipt queries, unknown posting state, in-flight revocation, duplicate-worker
  prevention and replaced-pair receipt isolation.
- Existing pairing, storage, notification ownership, native JNI smoke,
  call-transcript storage and update-checker suites also passed.
- Final `git diff --check` passed.

An initial 74-case run passed before the final unknown-posting-state case was
added; the complete final 75-case suite then passed. Only the exact emulator
serial received the test APK and instrumentation. No instrumentation fixtures
ran on either phone. Native source and the AAR were unchanged/up to date; native
host and cooling regressions were not rerun for this Java test-feedback change.

## Physical phone verification

Device identity, build, installed package and signature compatibility were
checked before updating. The user's RedMagic debugging port changed during the
session; work resumed only after the user supplied its new endpoint and the
same physical serial was reverified.

| Physical device | Observed build | Role | Result after 0.5.5 update |
| --- | --- | --- | --- |
| RedMagic NX809J | Android 16, build `20260408.075725` | Sender | Existing pair retained; new synthetic test returned saved plus Android-posted confirmation from Pixel |
| Pixel 11 Pro Fold | Android 17, build `CD1A.261005.003` | Receiver | Existing pair retained; local readiness correctly reported paired and posting allowed |

On both phones, forwarding remained On, roles and selected peer StableIDs were
unchanged, and RedMagic's four selected source apps plus enabled schedule were
retained. No settings were imported, no notification permission was granted via
ADB, and no real user message was generated for testing.

The final RedMagic dialog reported that Pixel saved the test and Android posted
it. Pixel's live status advanced its last-saved time to that same test. Both
result dialogs were visually inspected on the physical screens. These are
actual phone-to-phone test-delivery results, distinct from injected coordinator
and emulator checks. Local diagnostic XML/screenshots and test logs are ignored
under `build/`; temporary copies on shared phone storage were cleaned up.

## Remaining limits

This verifies the existing approved pair while both phones were awake and
connected. It does not establish overnight Doze, OEM process survival, reboot,
cellular/Wi-Fi transitions, every source app's redacted notification content,
or that an alert was seen/heard. No new approval/re-pair cycle, native dependency
update, call-transcript workflow or production worker change was performed.

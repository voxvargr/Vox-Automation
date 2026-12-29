# Vox Automation battery audit

Date: 2026-11-04. Package: `dev.voxvargr.automation`. Source baseline:
0.8.1/code 23; optimized build: 0.8.2/code 24. This audit inspects the current
working tree, including its pre-existing uncommitted and untracked features.
No personal phone was connected during initial ADB inventory. No physical
installation, system power changes, tailnet enrollment, or release publication
was performed. The changes use existing Android APIs and dependencies.

## A. Confirmed findings

### Supplied physical baseline and its limits

The attached `1-BBS-Report-2026-11-04_050634.txt` was inspected directly, including
its text and embedded data. It covers November 3 at 21:37:35 through November 4
at 05:06:31: 26,935.725 seconds. Battery fell 96% to 82%, approximately 690 mAh.
Deep Doze was 95.0%; screen-on time was 8 minutes 30 seconds. Swift Backup sent
23.1 GB during the user's manually initiated unplugged backup. That workload
confounds the whole-device drain. Swift Backup was not modified.

| Vox metric | Historical BBS measurement |
| --- | --- |
| Estimated power | 0.607478 mAh, displayed as 0.6 mAh |
| `NotificationManagerService:post:dev.voxvargr.automation` | 157,081 ms; 1,801 acquisitions |
| Derived average posting cadence | 4.0118/minute; 14.956 seconds between acquisitions on average |
| Derived mean posting-lock duration | 87.22 ms/acquisition |
| `ACTION_HEALTH_CHECK` | 19 wakeups |
| `PIXEL_AMBIENT_DEADLINE` | 6 wakeups |
| `ACTION_BOOT_REPAIR` | 1 wakeup |
| Network bytes | 587,866 bytes, displayed as 574.1 KB |
| Wi-Fi activity | 9 reported events; mobile 0 |
| Main process CPU | 80,020 ms total; displayed user 1m 1s/system 18s; Starts 0 |
| Geofence system wakelock | 816 ms; 19 acquisitions |

An additional same-UID CPU row named `Wakelock` reports 25,377 ms; the report does
not identify its component. No same-UID entries appear in the jobs section.
The BBS header's version 1.0.0 is BBS's version. It does not establish Vox's
installed version or APK hash, so checkout/install equivalence is unverified.

The 1,801 count is Android's package-attributed posting-wakelock count. It is not
proof of 1,801 distinct visible cards or app-acquired partial wakelocks. The report
has no notification ID, tag, origin, timestamp series, or content-change record.
It cannot establish the exact historical caller or energy saved by this patch.

### Why unchanged status could be posted repeatedly

`native/voxbridge/bridge.go` watches the Tailscale IPN bus and emits a status
callback for each bus event. `ForwardRuntime.nativeEvent()` routes these status
callbacks through `ForwardConnectionService.update()` to
`OngoingNotification.update()`, even when the visible string remains
`Private connection: Connected`. There is no Vox fixed 15-second status timer.
The bridge does not request `NotifyWatchEngineUpdates`, which would enable
upstream engine-status polling. Upstream netmon's 15-second wall-clock checker is
explicitly disabled on Android. Conditional upstream connection housekeeping is
distinct from application notification updates and was not modified.

`PixelLightRuntime.status()` similarly submits status after policy/battery events,
even when native playback correctly deduplicates the unchanged effect.

Before this patch, `OngoingNotification.update()` replaced its owner entry and
scheduled a publication without comparing content. The existing 500-ms coalescing
limited bursts, but callbacks farther apart still rebuilt channels, PendingIntents,
and notifications and called `NotificationManager.notify()`. The shared ID is
always **7043**, channel **`vox_ongoing_activity`**; changing IDs are not responsible.
The unchanged-post behavior is confirmed in source and an original-source Android
fixture. Its contribution to all 1,801 historical acquisitions remains unmeasured.

There is no own-notification forwarding loop: `Forwarding.capture()` excludes this
package before durable capture, and Pixel capture also excludes this package.

### Services, posts, and ownership

| Component | Actual execution/notification path |
| --- | --- |
| `OngoingNotification` | Shared status for cooling, RedMagic lights, Pixel lights, VPN/DNS, private networking, finite location refresh, manual transcripts, and outgoing transfers. Each FGS still calls `startForeground()`. UIDT jobs use `setNotification()` with DETACH policy. |
| `ForwardNotifications` | Stable ID 41 plus source-installation/instance tag. Durable receipt/rendering state suppresses already-posted ordinary events; genuine events post immediately. |
| `PairingNotifications` | ID 7045; selected request deduplication; explicit approval, expiry, identity binding retained. |
| `FileTransfers` | Receipt-tagged ID 1 for received files. Outgoing progress uses the shared card; native/DB progress throttled to 500 ms. |
| `CallTranscriptOptions` | Tagged ID 7405; independent completion/failure switches and durable outcome consumption. |
| `DashcamReminder` | One notice after an eligible reminder deadline; durable shown-state prevents repeat notices. |
| `TailscaleUpdateChecker` | Advisory release notice only for a newer release, with durable release suppression. Errors/current versions stay quiet. |
| `RedMagicNotificationListener` | Existing listener reused for capture/lighting/blocking, with posted/removed callbacks. No new listener or service added. |

FGS owners are service-instance keys. Job owners use service instance plus stable
job ID, with exact `JobParameters` run identity for worker updates/completion.
Last-owner cleanup retains four finite, generation-guarded retries because UIDT
detach is asynchronous. Ordinary deduplication cannot skip a new foreground
promotion or the refresh after a queued job-notification message.

An additional confirmed identity defect was found: pairing and the update advisory
both used untagged ID **7045**, despite having different channels. Android identifies
notifications by package/tag/ID, so they could replace each other; routine pairing
cleanup could also cancel the advisory. The advisory now uses unused ID **7046**.
Pairing and the unrelated alarm PendingIntent retain their existing ID 7045.

### Health checks, alarms, and scheduled work

`AutomationEngine.scheduleHealthChecks()` uses a **15-minute inexact repeating
`ELAPSED_REALTIME_WAKEUP`** alarm. It is neither exact nor allow-while-idle.
`AutomationReceiver` calls `AutomationEngine.handleBroadcast()`; its health branch
calls `ensureRuntime()`, followed by enabled Dashcam enforcement. Runtime maintenance:

- Re-registers saved-place proximity alerts, schedules night boundaries and the
  watchdog, and reconciles Dashcam reminders.
- Requests enabled cooling, RedMagic lighting, Pixel lighting, and VPN/DNS services.
- Starts a finite Work-presence refresh only for enabled Sender forwarding with
  a Work-location rule, clearing uncertain presence first.
- Does not directly send network probes, reconcile the embedded node, or run the
  root self-survival setup on every health check. Enabled Dashcam enforcement and
  subsequent hardware/VPN service work can execute root commands.

The watchdog is retained. Removing service restarts or proximity registration
without equivalent recovery evidence would risk existing automation. Its 19
reported wakeups over 7.5 hours do not demonstrate an exact 15-minute execution
schedule under Doze.

| Other scheduler | Actual behavior and assessment |
| --- | --- |
| Pixel ambient deadline | `PixelLightRuntime.adjustedAmbient()` combines next policy boundary with elapsed-time hourly dimming; one explicit PendingIntent/request 7069. Identical deadlines are skipped. `RTC_WAKEUP`, exact allow-idle when authorized, inexact allow-idle fallback. Canceled on stop/failure. |
| Ambient fade | Starts at 90%, falls 10 percentage points per idle hour to 25%, stops scheduling hourly fades at the floor; unlocked use resets age. Six overnight alarms are consistent with this design, not proof of six particular transitions. |
| Pixel finite alerts | Bounded native effects/leases, unchanged playback deduplication, sparse expiry/evaluation deadlines; no app wakelock or per-frame renderer. |
| Night profiles | 19:30/07:00 `RTC_WAKEUP` with inexact allow-idle scheduling; currently armed even when quiet profiles are disabled. |
| Boot repair | Enabled one-shot 45-second alarm and six-hour inexact maintenance. Existing app-scoped root survival/repair configuration remains unchanged and was not executed by this audit. |
| Dashcam reminder | Single ten-minute inexact allow-idle deadline; no recurring notification ticker. |
| Tailscale advisory | Daily inexact **non-wakeup** `ELAPSED_REALTIME` alarm plus app-resume opportunity; durable attempt claim before bounded HTTP. |
| Automatic transcripts | Ordinary persisted network-constrained JobScheduler jobs, finite 120-second slices, cancellation tokens, recorder-settling bounds, 30-second to 15-minute pending backoff. No background-triggered UIDT/FGS. |
| Manual transcripts/Taildrop | Explicit user operations use existing FGS/UIDT ownership, bounded waits, cancellation and timeouts. |

Ambient is a continuous native hardware loop; its brightness and policy boundaries
need to run during sleep to change output. Removing its sparse wakeups would change
the feature. No alarm type, watchdog interval, power exemption, or system Doze
setting was changed.

### CPU, root, listeners, sensors, and recurring I/O

| Area | Confirmed behavior |
| --- | --- |
| Embedded node | One userspace tsnet node, independent feature-demand leases, no Android VPN slot. No idle retry scheduled without pending delivery/pairing. Offline pending work/startup back off from 30 seconds to 15 minutes. |
| Reconnection | ConnectivityManager callbacks trigger outbox reconsideration and native interface/route publication. Separate callbacks have distinct responsibilities. No fixed connectivity polling loop. |
| Pairing | Requester status polling every 3 seconds only during a finite 10-minute session. Approval/authenticated routing unchanged. |
| Active transfer | Worker observes completion at 1-second intervals; no-progress timeout 180 seconds, hard limit 6 hours. Unchanged progress may still request a shared-card update. |
| Storage | Encrypted SQLite/journals protect receipt, ACK, cancellation, source identity, hash, sidecar ownership, and crash recovery. Broad write batching would weaken those boundaries. |
| VPN/DNS | Connectivity callbacks, 500-ms coalescing and an 8-second restore delay on VPN loss. Health-driven service starts also reconcile current state. Previously inactive checks reissued identical root writes and log writes. |
| Location | Android LocationManager proximity alerts, not GeofencingClient/Google Play services. Finite 4-minute refresh; recent Wi-Fi and fresh cached fixes precede GPS, then 15s/25m updates. No explicit location wakelock. |
| Cooling | RedMagic-master gated plain thermal-file reads: 2s warm, 5s normal, 15s cool, 60s charging. Worker/root pump checks verify actual hardware, rate-limited to at least 5s. Minute icon guard/five-minute view refresh. Non-wakeup Handlers. |
| RedMagic lights | Intentional root vendor color change every 1.9s for random breathing; pauses in Deep Doze except finite alerts/calls. Timed partial wakelock for 2.6s alert plus 2s grace or bounded incoming-call acquisition; explicit release paths. |
| Pixel sensors | Demand-driven proximity/gravity listeners; camera/mic AppOps callbacks and initial snapshot. Optional default-Off Gemini detection owns a UID-filtered blocking logcat process with finite stale-state deadlines, stopped on cleanup. |
| Pixel privilege | Root/libsu or Shizuku helper; Binder hardware submissions, no per-frame `su`. One bounded helper reconnect after Binder loss, not an indefinite recovery loop. |
| Other root operations | `RootShell` has bounded output, finite caller timeouts, process destruction on timeout/interruption. Adaptive brightness remains an explicit finite apply/probe/restore path. |
| UI refresh | Main activity's 2-second and share UI's 1.2-second refreshes are lifecycle-bound to visible/resumed UI; they are not an overnight status ticker. |

No WorkManager, Kotlin coroutine loop, Timer, or fixed-rate executor was found in
the Android app. Existing services and dependency pins were retained. Android Auto
integration is the existing Dashcam controller/widget/state preservation. The
checkout implements forwarding rules/history, schedules, Taildrop/share, transcripts,
root controls, lighting, and brightness; no separate notification-digest engine or
general accessibility service was found. SMS remains retired.

## B. Suspected behavior requiring physical testing

- The relative share of repeated Tailscale status callbacks versus Pixel battery/
  policy callbacks in the 1,801 acquisitions. The report alone cannot distinguish
  these, legitimate updates, service promotion, or platform accounting.
- Same-count health/geofence events may result partly from health re-registration;
  source correlation is not causation or measured energy attribution.
- Network callback bursts may queue duplicate scans/drains; changing callback
  ownership requires Wi-Fi/cellular/offline recovery tests first.
- Ambient's physical hourly brightness, firmware expiry, helper recovery, and
  overnight power remain separate acceptance gates.
- Installed Pixel Vox version and enabled settings were not independently read.
  Kernel/module interactions and real notification latency were not measured.

## C. Implemented optimizations

1. **Plain ongoing status deduplication.** `OngoingNotification.java` and new
   `OngoingStatusPolicy.java` compare successfully submitted ordered owner text.
   Identical owner callbacks avoid rebuilding/posting; a coalesced change back to
   already-posted content is also skipped. The existing 500-ms status window is
   unchanged. Failed submissions remain retryable. State is synchronized under
   the existing aggregate lock and reset when no owners remain.
2. **Lifecycle correctness retained.** Every foreground attachment still calls
   `startForeground()`. Every UIDT association still calls `setNotification()`;
   the asynchronous following refresh invalidates cached content. Transfers
   deliberately bypass text deduplication because equal text can hide a changed
   Cancel PendingIntent or progress. No received notification/rule path is delayed.
3. **Notification-settings recovery.** Existing `AutomationReceiver` handles
   own-channel/app unblock events and invalidates/reposts live status. Unrelated
   channel changes and blocking events do no work. Manifest declares those two
   platform events; no receiver timer or extra service is introduced.
4. **Fresh DNS read before root mutation.** `VpnPrivateDnsController.java` reads
   `Settings.Global.private_dns_mode` on each actual enforcement attempt. When it
   already equals the target, root mutation and repeated success-history writes
   are skipped while managed ownership is reconciled. Unknown/denied reads retain
   the existing root path; failed writes remain failures. No setting is cached.
   The pre-existing managed-active-VPN short circuit is unchanged.
5. **Opt-in diagnostics.** New `BatteryDiagnostics.java` and metadata-only hooks
   cover all application notification post sites, relevant cancels, health and
   ambient receiver entry. Logs include elapsed/wall timestamp, ID, stable tag
   fingerprint, component, operation, reason and known/unknown change status.
   No message text, contact, source URI, credentials, content cache, runtime file writes,
   timer, wakelock, or network request. Disabled unless `VoxBattery` DEBUG logging
   is enabled. Logcat itself has overhead; use short diagnostic runs.
6. **Independent advisory identity.** `TailscaleUpdateChecker.java` uses ID 7046
   so advisories and pairing approvals coexist. A real framework regression checks
   both posting orders and pairing cleanup. No legacy ID 7045 is canceled during
   upgrade because it may be a valid approval. Durable release suppression remains;
   a historically consumed release is not re-alerted merely because the ID changed.

Other touched files are `ForwardNotifications.java`, `PairingNotifications.java`,
`FileTransfers.java`, `CallTranscriptOptions.java`, `DashcamReminder.java`,
`TailscaleUpdateChecker.java`, and `PixelLightDeadlineReceiver.java` for diagnostics;
`AndroidManifest.xml`/`AutomationReceiver.java` for settings events;
`app/build.gradle.kts`, `README.md`, `AGENTS.md`, `docs/ongoing-notification.md`
and the handoff for version/documentation;
and the focused test files listed below. Native code, transport protocol, alert
rules, root authorization, Android minimum, and toolchain pins are unchanged.

## D. Before/after comparison

### Controlled evidence

An isolated API 37 x86_64 emulator (`emulator-5590`) runs the same hardware-free
foreground fixture against the original and optimized `OngoingNotification`
implementation. Twelve unchanged callbacks are spaced 650ms apart, outside the
existing coalescing window. The test samples real StatusBarNotification post
timestamps after each callback; the initial mandatory foreground notification is
excluded. This is a notification-path A/B experiment, not an overnight battery
benchmark. Other current source is held constant for this comparison.

| Notification-path fixture | Unchanged callbacks | Android updates, excluding initial FGS | Workload time |
| --- | --- | --- | --- |
| Original implementation | 12 | 12 | 7,862 ms |
| Optimized implementation, final build | 12 | 0 | 7,894 ms |

This eliminates 100% of redundant updates in this specific fixture. Callback
spacing, fixture waits and emulator load dominate workload time; this is not an
app speed or energy benchmark. Important changed status and FGS/UIDT ownership
passed separate regression cases.

The JVM workload also evaluates 1,801 identical status opportunities. Its expected
result is one initial submission; this is a deterministic policy test, not a
prediction that all 1,801 BBS acquisitions will disappear. Actual mAh, CPU time,
wakelock duration, radio events and request-count savings are unmeasured.

### Reproducible diagnostic collection

Use an explicitly identified device serial. Preserve the same enabled features,
network/watch conditions, screen time and battery-saver/exemption settings. Avoid
a large backup or other exceptional workload in comparable overnight captures.
Record `dumpsys package dev.voxvargr.automation` version/code and installed APK
hash separately before attributing results to this build. Store raw output locally
outside Git; dumps can contain personal/device information.

```powershell
$adb = 'F:\AndroidSdk\platform-tools\adb.exe'
$serial = 'REPLACE_WITH_IDENTIFIED_TEST_SERIAL'
& $adb -s $serial shell setprop log.tag.VoxBattery DEBUG
& $adb -s $serial shell dumpsys package dev.voxvargr.automation > build/battery-audit/package-before.txt
& $adb -s $serial shell dumpsys alarm > build/battery-audit/alarms-before.txt
& $adb -s $serial shell dumpsys jobscheduler > build/battery-audit/jobs-before.txt
& $adb -s $serial shell dumpsys batterystats > build/battery-audit/battery-before.txt
& $adb -s $serial shell dumpsys activity services dev.voxvargr.automation > build/battery-audit/services-before.txt
& $adb -s $serial logcat -v epoch -s VoxBattery:D '*:S' > build/battery-audit/posts-live.txt
# Stop logcat with Ctrl+C; disable diagnostic verbosity when finished.
& $adb -s $serial shell setprop log.tag.VoxBattery INFO
```

Repeat snapshots after the observation and take a BBS delta over the same interval.
Do not reset phone battery statistics or force global Doze. Compare `notify`,
`startForeground`, `setNotification`, `update_request`, and `skip` separately,
grouping by component/ID/tag fingerprint. `changed=unknown` is intentional when
there is no safe semantic comparison or a lifecycle refresh must be forced.
An API submission is distinct from Android displaying a notice. Logcat is a bounded
buffer; stream it during short diagnostics rather than promising overnight retention.

## E. Remaining opportunities

| Rank | Opportunity | Expected impact | Risk / difficulty |
| --- | --- | --- | --- |
| 1 | Attribute remaining post callbacks with opt-in diagnostics and physical A/B captures | Highest information value; actual energy impact unknown | Low risk; comparable nights needed |
| 2 | Deduplicate exact transfer progress including Cancel PendingIntent identity | Moderate during stalled/long active transfers; little deep-idle value | Medium; action/owner/run tests required |
| 3 | Avoid unchanged proximity remove/add operations using recoverable registration state | Possibly lowers callbacks and location work | Medium/high; permission/provider/reboot/process-death correctness |
| 4 | Suppress night alarms while all relevant profiles are disabled | Low, up to two irrelevant daily opportunities | Medium; immediate re-enable/import/clock/reboot scheduling |
| 5 | Coalesce redundant network-snapshot/outbox opportunities within one node generation | Potential burst CPU/JNI reduction | Medium; retain immediate delivery and recovery |
| 6 | Skip proven already-disabled Android Auto mutations during Dashcam enforcement | Low, only when enabled | Medium; live package-state and restoration tests |
| 7 | Register only proximity for Pixel pocket-only demand | Low/unknown sensor impact | Medium; separate sensor lifecycle tests |
| 8 | Cooling/icon or RedMagic breathing hardware-equivalent changes | Device/feature-dependent | High physical acceptance burden; known pump-repair regressions |

Watchdog removal, ambient wakeup removal, broad durable-write batching, and
Tailscale keepalive manipulation are not justified by this evidence. Full active
CPU/GPU performance and the existing message/rule deadlines are retained.

## F. Test results and acceptance boundaries

Before edits, **225 JVM tests** freshly passed with `:app:testDebugUnitTest --rerun`.
The original notification Android benchmark passed, as recorded above.

New focused checks:

- Seven JVM policy cases: repeated workload, latest-state coalescing, ordered
  owner multiplicity, failed submission retry, lifecycle invalidation, conservative
  transfer handling, and defensive snapshots.
- Ongoing Android framework cases: identical status suppression, changed status,
  coalescing, unknown-publication retry, mandatory FGS promotion, synthetic-intent
  settings-unblock refresh/filtering and the same A/B workload. These settings tests
  use real framework notification timestamps but do not toggle platform settings
  or prove physical system-broadcast dispatch. Existing multi-owner, UIDT detach,
  stale-run and last-owner cleanup cases remain.
- Six VPN/DNS cases inject live reads/root outcomes and use isolated preferences:
  healthy no-op, ownership establish/clear, external drift, unknown/denied read,
  and root denial followed by retry. They execute no real DNS/root commands.

Changed test files are
`app/src/test/java/dev/voxvargr/automation/OngoingStatusPolicyTest.java` and
`app/src/androidTest/java/dev/voxvargr/automation/`'s `OngoingNotificationTest.java`,
`VpnPrivateDnsControllerTest.java`, and `TailscaleUpdateCheckerTest.java`.

The first optimized full run completed **OK (124 tests)** on isolated API 37,
before the additional advisory-identity correction. Final validation and artifact
identity are recorded below. The real native build prerequisite remains active;
no stub AAR is substituted. Native source/AAR inputs were unchanged, so native host
network tests were not rerun for these Java changes.

| Final check | Fresh result |
| --- | --- |
| Debug app + instrumentation APK build | Passed with JDK 21.0.10, wrapper/SDK 36, real native prerequisite up to date |
| JVM suite | 232 passed; zero failures/errors/skips |
| Lint Debug | Zero errors, 200 warnings; no new baseline/suppression |
| Full API 37 suite, `emulator-5590` | 123 passed, 2 expected assumption skips, zero failures; runner `OK (125 tests)` |
| API 31 focused status/DNS/pairing/advisory suites, `emulator-5592` | 28 passed, 8 expected assumption skips, zero failures; runner `OK (36 tests)` |
| Idle-pump host regression | 11 passed |
| Cooling mocked service checks | 32 passed |
| Opt-in diagnostics smoke, API 31 | Passed; 25 unchanged callbacks logged as skips, real changed status logged as notify; disabled again afterward |
| Signature verification | Passed; workstation debug certificate SHA-256 `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db` |
| APK ZIP alignment | `zipalign -c -P 16 4` passed |
| Patch/whitespace checks | `git diff --check` and task-specific reverse-patch check passed |

API 37 fingerprint:
`Android/sdk_phone64_x86_64/emu64x:17/CE2A.260420.051.A3/16571990:userdebug/test-keys`.
Its two skips are the older-Android Pixel guard case and a notification-permission
fixture pinned to a specific API 36 build. API 31 fingerprint:
`Android/sdk_phone64_x86_64/emulator64_x86_64:12/SE1A.220826.006.A1/10064458:userdebug/test-keys`.
Its eight skips are seven API 34+ UIDT cases and that pinned API 36 permission case.
Both are newly isolated AVDs with 4 KiB pages; ZIP alignment does not establish
execution on a physical 16 KiB device. A first attempt to use the foldable hardware
profile was rejected by the API 37 image; the actual fixture AVD uses Pixel 6
hardware metadata. These tests do not claim physical Fold behavior.

Final APK: **`VoxAutomation-0.8.2-debug.apk`** in the repository root, also
`app/build/outputs/apk/debug/app-debug.apk`. Both copies are **93,608,036 bytes**,
SHA-256 **`2b60787f02a5279300957d7dd17ed3e79ef932eaa5fdd5bb2fa951085cad1d1a`**.
Metadata confirms package unchanged, version 0.8.2/code 24, minimum API 31,
target/compile API 36. No physical phone installation or APK publication occurred.
The certificate is this workstation's existing debug identity; compatibility with
an independently installed phone must be checked before an authorized update.

Reproduction commands, after dot-sourcing `.tools/local-build-env.ps1`:

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
python tests/test_idle_pump_repair.py
python tests/test_cooling_service_host.py
# Install app + androidTest APKs only to your explicitly identified disposable emulator.
# Full suite on emulator-5590:
adb -s emulator-5590 shell am instrument -w -r dev.voxvargr.automation.test/androidx.test.runner.AndroidJUnitRunner
# The notification fixture alone on optimized code:
adb -s emulator-5590 shell am instrument -w -e class 'dev.voxvargr.automation.OngoingNotificationTest#unchangedStatusPostingBenchmark' dev.voxvargr.automation.test/androidx.test.runner.AndroidJUnitRunner
```

The original comparison was built by temporarily using the exact backed-up
`OngoingNotification.java`, then restoring optimized source in `finally`, and
running that same test with `-e batteryBaseline true`. Comparison APKs are local
experiment artifacts. Raw logs are in ignored `build/battery-audit/`: baseline
`notification-benchmark.txt`, final `api37-final-raw.txt`, `api31-final-raw.txt`,
`final-benchmark-logcat.txt`, `final-gradle.log`, host logs and signature/alignment
logs. There is no physical after-change battery capture, CPU/root-process/network
frequency comparison, natural Doze/reboot check, or latency benchmark.

| Required behavior | Evidence boundary / physical follow-up |
| --- | --- |
| Incoming forwarding/rule evaluation | Existing rule and protocol/storage tests retained. Physical two-phone arrival/latency, source/sender/text filters and removals still require paired devices. |
| Important status / FGS correctness | Real framework fixture tests exercise single/shared card, changed state, starts/stops and UIDT ownership. Physical shade/OEM behavior remains separate. |
| Screen-off / light and deep Doze / maintenance | Source retains current scheduling, leases and no new wake locks. Test naturally overnight; do not infer it from a visible emulator fixture. |
| Service recovery / process death / reboot | Source retains watchdog, sticky connection, persisted jobs and boot/unlock recovery. Confirm enabled settings, pairing and hardware output after real reboot/process recovery. |
| Network reconnection | Callback and backoff paths unchanged; physical Wi-Fi loss/return and Wi-Fi/cellular switching with queued/immediate alerts remain necessary. |
| Scheduled automation | Scheduler behavior retained; verify next night/place/reminder events on the target build. |
| Root permission / helper restart | DNS injected failure/retry tests; real KernelSU Next and Pixel helper/lighting behavior need the device. |
| Battery Saver / thermal / full performance | Existing guards unchanged; no governor, frequency, thermal, GPU or global Doze settings modified. Physical measurements remain absent. |

Existing exemption/setup requirements remain. Where reliable background reception
or root survival requires the app's existing user-authorized battery exemption,
keep it documented/configured; this patch neither grants nor revokes it.

## G. Rollback

The repository was already dirty. **Do not use `git reset --hard`, `git clean`, or
checkout all files from HEAD**: that would discard pre-existing feature work.
Before editing, source was saved in the ignored
`build/battery-audit/baseline/app-src.zip`; overwritten files also have exact
copies in `build/battery-audit/baseline/changed-files/`, preserving relative paths.
Baseline Git status, parent hash, JVM XML and comparison APKs are in the same
ignored directory. Private BBS data remains in ignored attachment storage.

For a targeted rollback, review `build/battery-audit/changes.patch`, then run
`git apply --reverse --check build/battery-audit/changes.patch` before reversing
that exact patch. It includes only this task's edits and new files, and its reverse
check was verified against the final working tree. Alternatively restore
individual exact baseline copies after comparing for later/concurrent edits.
Rebuild and verify signature/alignment before any authorized compatible update.
Do not replace current code with the notification-only baseline comparison APK:
it is an experiment artifact, not a release rollback. No phone data or private
node state needs deletion for these changes. No commit or push was performed.

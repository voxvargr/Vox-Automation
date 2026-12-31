# Vox Automation

## Phone+ recovery (0.10.0-alpha6)

Open **+plus AI → Phone+ health and recovery**. Check now, keep a verified
copy of the original installer in Flash-a-holic, or enable post-unlock
monitoring. Automatic permission repair is a separate opt-in for the exact
0.2.0 systemless installation. See [setup and checks](docs/phoneplus-recovery.md).

## Taildrop transfer tests (0.10.0-alpha5)

Embedded Tailscale 1.106.7. Outgoing files show speed, route, Vox TCP
retransmissions and separate preparation and upload times. Optional RACK
testing starts off for each new share. See [Taildrop](docs/taildrop.md)
and [verification](docs/verification-taildrop-alpha5.md).

Purpose-built Android replacement for the user's remaining MacroDroid automations.

## +plus AI local adapter (0.10.0-alpha4)

[Budgie 2.5.0-beta.1](https://github.com/AIviary/Budgie/releases/tag/v2.5.0-beta.1)
and later can use **+plus AI** through authenticated HTTP on the same phone.
No root, certificate or reboot is needed. The adapter starts only on request.

**Upgrading from alpha2 or alpha3 resets the Vox +plus AI adapter once.**
Select an installed model again and create a new API key. Use **Show Budgie
setup** to copy `http://127.0.0.1:8768/v1` and set Budgie's Custom server
key. Keep speech recognition offline. Use cleanup only while Vox is listening.
Other Vox settings and downloaded models stay intact.

This integration requires Android 14+ and an installed +PLUS AI model.
Other Vox features retain Android 12 support. See the [setup and old trust
removal guide](docs/plus-ai-adapter.md) and [upgrade verification](docs/verification-plus-ai-alpha4.md).
Old transcript jobs remain disabled. Desktop AI Chat stays separate.
The alpha4 APK was `VoxAutomation-0.10.0-alpha4-debug.apk`.

## Flash-a-holic preview (0.10.0-alpha1)

The bottom of the main screen now opens encrypted root backup and selective
recovery: split APKs, individual app-data components, portable Vox settings,
exact original module ZIP discovery, whole unknown private directories,
root/module/provider recovery snapshots, storage directories,
daily local jobs, history and multiple embedded Tailscale destinations.
Imports verify authentication and every payload checksum before restoration.
Cross-ROM raw data, key-bound identity and system-policy replay remain restricted;
this preview is not yet comprehensive Swift Backup replacement acceptance.
See [coverage and remaining work](docs/flash-a-holic.md),
[portable format / desktop recovery](docs/flash-backup-format-v1.md), and
[fresh verification](docs/verification-flash-a-holic-2026-12-28.md).
The locally built APK is `VoxAutomation-0.10.0-alpha1-debug.apk`; the verification
record identifies its hash, tests and remaining physical-device/remote-copy gates.

## LM Studio reports and model sizes (0.9.11)

AI Chat and call transcripts show short recognized LM Studio errors and warnings,
with the affected model and useful recovery guidance. Chat model pickers also
show downloaded sizes. Sizes are not estimates of GPU memory. Confirmed request
rejections and uncertain runtime outcomes remain distinct; warnings never clear
an inference reservation. See [verification](docs/verification-0.9.11.md).

## Places map gestures (0.9.10)

The location picker supports smooth pinch-to-zoom in both directions, anchored
between your fingers. Drag, tap to position the pin, and the +/− controls remain
available. Zooming does not change the geofence radius in meters.
See [map verification](docs/verification-0.9.10.md).

## Vibrate at saved places (0.9.9)

Expand **Places**, add a Home, Work or Quiet location, and choose **Vibrate here**
for the places you want. Enable **Vibrate at selected places** to silence call
ringtones, notifications and system sounds on arrival while keeping media and
alarm settings unchanged. The saved sound mode returns after leaving the
last selected place. The master switch starts Off; existing Home/Work places
stay unselected, while new Quiet places start selected. This works independently
of the existing Home/night/work profiles. See [setup and verification](docs/verification-0.9.9.md).

## Shared Tailscale desktop (0.9.8)

Use **Choose Tailscale desktop** near the top of the main screen for both AI Chat
and call transcripts. Tailscale login is alongside it. With the updated PC helpers
in private-tailnet mode, neither feature needs a connection file or token.
Existing chats and queued recordings retain their original desktop ownership.
See [setup and switching desktops](docs/desktop-connection.md).

The [Windows helper watchdog](desktop-watchdog/README.md) now checks AI Chat only;
the transcript worker was retired on 2026-12-29. The older release sections below
describe historical transcript behavior, not the current Android pipeline.

## D&D knowledge chat (0.9.7)

AI Chat now includes one **D&D** category using the shared local book/research
service. Choose 3.5e, 5e (2014), or revised 5e (2024) in your message; an explicit
edition change updates the same conversation. Book references use verified
printed pages, and web research needs your permission for that request.
See [D&D use and commands](docs/dnd-knowledge.md) and
[the current app-test readiness record](docs/verification-dnd-chat-2026-11-17.md).
The library is still being imported and reviewed; a ready APK does not establish
whole-library coverage or physical-phone/model acceptance.

## Embedded Tailscale update (0.9.6)

The embedded transport moves from Tailscale 1.104.2 to 1.104.7, built with
Go 1.27.4 and Vox's existing Taildrop adapter. Updating the component still uses
a separately built Vox APK; the existing release checker remains advisory-only.
See [update verification and acceptance limits](docs/verification-0.9.6.md).

## App and notification icons (0.9.5)

The launcher uses the approved gold orbital globe. Vox notifications use a
transparent monochrome globe; file and call-transcript transfers/results add
small up/down arrows at the lower right. The shared ongoing card shows the
transfer variant while transfer work owns it, then returns to the plain icon.
See [icon verification](docs/verification-0.9.4.md) and
[the artwork preview](design/icon-review-v2/icon-preview.png).
Version0.9.5 removes the old green shield from the former app-icon resource so
notification app badges also resolve to the approved artwork. Notification cards
request the matching monochrome symbol where Android allows that preference.
See [lock-screen badge verification](docs/verification-0.9.5.md).

## Local AI Chat (0.9.3)

An optional dedicated chat screen uses Vox's existing embedded Tailscale connection
to a separate PC helper and loopback LM Studio. It supports local model/preset
selection, camera/gallery photos, documents, optional web research with sources,
and retrieving a PC run after leaving the phone. The helper respects the shared
AutoDev inference reservation and never starts or reconfigures LM Studio.
Version 0.9.1 fixes title-only web results, adds dated US city/state forecasts,
and preserves completed replies when their live subscription closes.
Version 0.9.2 adds editable instructions for General, Research, Code and Photo
Q&A, a local desktop editor for shared defaults, and a home-screen chat widget.
Version 0.9.3 keeps typing above the keyboard and opens a full-screen conversation
when you tap the chat preview. Back returns to the settings screen. Blue source
link rows are hidden; the saved source records and answer text are retained.
See [AI Chat setup and limits](docs/ai-chat.md) and
[the PC helper](desktop-chat/README.md). Real-model and physical-phone acceptance
are separate from mock-server, host and emulator checks.

## Battery audit and status updates (0.8.2)

Unchanged ongoing status no longer reposts the shared notification. Foreground
promotion, transfer actions, incoming alerts, health recovery, and Pixel ambient
deadlines retain their behavior. Existing VPN/DNS reconciliation skips root writes
when a fresh setting read already matches. See [the battery audit](BATTERY_OPTIMIZATION_AUDIT.md)
for source findings, reproducible diagnostics, tests, and physical measurement limits.

## Received-file notification (0.8.1)

Tap a saved Taildrop file's notification to open Android's **Open with** app
picker for that file, in either the private inbox or your selected folder.
See the [Taildrop guide](docs/taildrop.md) and
[verification](docs/verification-0.8.1.md).

## Pixel light controls and ambient mode (0.7.1)

The app now requires **Android 12 or newer**. A separate optional Pixel lighting
section adds original rear-ring effects, app/person/text rules, calls, battery/DND
and optional usage/Gemini indicators through root or Shizuku. Optional ambient
lighting runs between events with its own appearance and screen settings. Light
defaults start at 90%; finite alerts fade to 25%, and ambient drops 10 percentage
points per idle hour to 25%, resetting on unlocked use. Alerts
take priority and then return to ambient. Pixel hardware
lighting requires Android 17, discovered firmware animation support, and recorded
physical acceptance; it starts Off. See [setup and limits](docs/pixel-lights.md)
and [latest verification](docs/verification-0.7.1.md).

## Notification test feedback (0.5.5)

Sender now offers **Send test notification** and reports the Receiver's durable
receipt separately from Android posting. Receiver offers **Check receiver
readiness**, which checks local pairing, forwarding and notification permissions.
This corrects a sender-only test being shown on Receiver and a successful test
being described as unfinished pairing. See [verification](docs/verification-0.5.5.md).

## Device pairing (0.5.4)

Choose **Sender** on one device and **Receiver** on the other, tap
**Choose Tailscale device and pair**, and approve the Vox notification on the
selected device. Pairing completes automatically. The picker shows all visible
tailnet devices; the target must run Vox with the opposite role. See the
[pairing setup and limits](docs/embedded-forwarding.md).

## Automatic call transcripts (0.8.0)

Vox recursively scans a user-selected `Recordings/calls` document tree for audio
without matching transcript sidecars, streams it through the embedded Tailscale
node to a paired Windows worker, and retrieves verified `name.txt` plus
`name.transcript.json` results. Optional **Auto transcribe after calls** waits at
least five seconds after a phone call ends, uploads stable recordings, and
retrieves desktop results in finite Android background jobs. It starts Off and
requires Phone permission plus the existing folder/desktop setup. Independent
options notify on verified completion or terminal failure/conflict and ignore
recordings shorter than five seconds. Android may defer jobs. Manual **Check
recordings** is still available. See [0.8.0 verification](docs/verification-0.8.0.md).
Version 0.5.2 recognizes BCR's actual `.oga` suffix for Ogg/Opus on both sides
of the transfer. Scan results separately report recognized audio names, unknown
or empty sizes, oversized audio, and other/sidecar files.

Version 0.5.3 gives local processing at most three durable attempts. A third
processing failure, or an immediate integrity failure that cannot be repaired by
repeating unchanged bytes, becomes terminal so the worker advances to later
calls. Vox verifies and writes `<stem>.transcript.failed.json` beside that exact
source; Vox Call Library 1.15.3 shows a small red X for it and a small document
icon when a TXT or structured transcript is available. A valid transcript icon
wins if both markers are present.

The local worker uses FFmpeg, whisper.cpp, optional sherpa-onnx speaker
diarization, and a loopback LM Studio summary model. It maintains a durable queue
and can stage the original and results in the local Proton Drive sync folder.
That local copy is not proof the Proton client uploaded it. See the
[setup, safety boundaries, and remaining gates](docs/call-transcripts.md),
[desktop worker guide](desktop-worker/README.md), and
[0.5.0 milestone verification](docs/verification-0.5.0.md), and
[0.5.1 recursive-scan verification](docs/verification-0.5.1.md), and
[0.5.2 BCR `.oga` compatibility verification](docs/verification-0.5.2.md), and
[0.5.3 retry/failure-marker verification](docs/verification-0.5.3.md).
One worker can allowlist multiple Vox phones simultaneously; each job remains
bound to its authenticated uploading StableID, so only that sender can retrieve
and acknowledge its result. No active-phone setting is switched between calls.

The frequently used automation toggles stay visible at the top of the main
screen. Adaptive brightness, RedMagic controls, Tailscale connection/file
sending, call transcripts, permissions/maintenance, and places are separate
collapsible sections whose open/closed state is remembered on each phone.

## Tailscale update advisory (0.4.5)

Vox checks official stable Tailscale releases roughly once per day using a
non-wakeup alarm and app-resume opportunities. A newer release produces one
**Component updates** notice; up-to-date/error results stay quiet. It compares
against the bundled native component and installs nothing. See the
[checker behavior and limits](docs/tailscale-update-checker.md).

## Shared ongoing notification (0.4.4)

Automation services, the private connection, and outgoing Taildrop transfers now
share one silent **Vox Automation** status card. Expand it to see active features.
**Ongoing notification settings** opens Android's controls for this one category;
turn off **Ongoing activity** there to hide the card while keeping incoming alerts.
See [notification behavior and limits](docs/ongoing-notification.md) and
[0.4.4 verification](docs/verification-0.4.4.md).

## Move this development project to another machine

Read [the complete Codex handoff](VOX_AUTOMATION_CODEX_HANDOFF.txt) and
[agent instructions](AGENTS.md). The repository includes the app/native source,
build and test tooling, device research, historical verification evidence in
[`docs/archive/`](docs/archive/README.md), and saved project requirements in
[`docs/requirements/`](docs/requirements/README.md).

Adaptive brightness controls are integrated as a collapsible main-screen section. Read the
[feature guide](docs/adaptive-brightness.md) and
[compatibility limits](docs/brightness-compatibility.md) before using native curve
changes. The original starter source is preserved under
`extras/adaptive-brightness-starter/`. Generated binaries
and toolchains,
private keys and phone-specific runtime data are rebuilt or reconfigured locally;
the handoff explains the settings export/import and signing consequences.

## Embedded forwarding and Taildrop (0.3.0)

One APK now supports notification Sender/Receiver roles, independently controlled
Taildrop receiving, and explicit file sending from Android Share or the in-app picker.
An embedded userspace Tailscale node carries these features without taking Android's
VPN slot or requiring the standalone Tailscale app. Existing SMS forwarding is retired.

Start with the [notification setup and migration guide](docs/embedded-forwarding.md)
and [Taildrop guide](docs/taildrop.md). Both background switches start Off after upgrade.
That historical build supported Android 8+ networking and Android 6+ legacy features;
the current app requires Android 12 or newer.
See [0.3.0 verification](docs/verification-0.3.0.md) for the signed artifact, test results,
and remaining phone/production-tailnet checks.

## Previous unified phone build (0.2.2)

One app contains the OnePlus Work Phone controls, the RedMagic idle-pump repair,
cooling-icon recovery, battery-reminder suppression, and settings sharing/import.
Install the same APK as an update on both phones to retain each phone's settings.

The source is maintained on GitHub's `main` branch. See [build instructions](docs/building.md)
for building on another machine with the original signing identity, and the
[October 7 comparison](docs/unified-build-20261007.md) for the supplied APK/settings audit.
Private settings and the signing key are kept outside the source repository.

## Verified Source Recovery (2026-10-01)

Recovery commit `463a89e` reproduces the contents of the working `0.2.0` / version-code `2` APK
exported on October 1. The reference APK SHA-256 is
`2c193a621d2b51e453abcf020e83033017ea080b9dd25bbbbcbe78c1230a5ca2`.
A clean rebuild produced identical contents for all 28 APK entries, including all
four DEX files, the manifest, and resources. The whole-APK hash differs; both APKs
verify with the same signing certificate. All 20 unit tests passed, and lint
completed with zero errors and 58 warnings. No phone installation was performed
during this recovery.

The source for sharing/importing settings, Work Phone controls, and battery-reminder
suppression was already present locally but had not been committed. These files
must travel together; the older `0.1.0` main branch lacks these features. The
September 30 `fix/redmagic-idle-pump-recovery` branch also starts from that older
base. Version `0.2.1` / version-code `3` integrates its pump repair into the
recovered source while retaining sharing/import, Work Phone controls,
battery-reminder suppression, and cooling-icon recovery.

The pump repair checks actual hardware state even when the saved cooling level
has not changed. While unplugged and idle, with cooling and the idle pump enabled,
it restores a stopped or slow pump to the existing minimum speed of 30. It
preserves higher speeds and hands charging control to the phone. Screen, unlock,
idle, and power transitions also trigger checks. See [idle pump recovery](docs/idle-pump-repair.md)
for the behavior, regression checks, and limits during hardware suspend.

Validation command: `gradlew.bat clean :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`.
Private settings exports and local recovery archives are not part of the source.

## Current Scope

- RedMagic cooling control while unplugged.
- Targeted suppression of RedMagic's locked, repeating app battery-drain reminders.
- Home/night/work volume and screen timeout profiles.
- Truck Bluetooth media volume profile.
- Boot repair for selected accessibility services, animation scales, optional Aneko pet service, and Lawnchair home selection.
- Multiple saved Home, Work and Quiet places, configured from the current location
  or map, with optional vibrate on arrival and sound restoration on departure.
- Always-visible everyday automation toggles plus separate collapsible adaptive
  brightness, RedMagic, Tailscale/files, call transcript, permissions, and places sections.
- Private, paired notification forwarding from explicitly selected apps.
- Independent standard Taildrop receiving and manual single/multiple-file sending.
- Manual BCR recording discovery, paired desktop processing, and exact-stem
  transcript sidecar return on supported Android 12 or newer phones.
- A portable app-and-settings share flow for moving saved places and configuration to another phone.

## Setup

1. Install `app/build/outputs/apk/debug/app-debug.apk`.
2. Open Vox Automation.
3. Grant Android permissions from the app.
4. Grant root only for the hardware/system automation features you enable. Notification forwarding and Taildrop do not need root.
5. Add one or more Home and Work places from the app while standing at those places.
6. Use `Check root` to verify the app sees `uid=0(root)`.
7. Enable `Aneko pet` only if you want the on-screen pet started during boot repair.

## Notification forwarding and files

See the [setup guide](docs/embedded-forwarding.md) for a Red Magic Sender and Pixel Fold
Receiver example, pairing, source-app rules, schedules, migration, and diagnostics. Roles
are generic and are never inferred from phone model. The [Taildrop guide](docs/taildrop.md)
covers ordinary Tailscale recipients, independent receiving, Android Share, and storage
recovery. Notification pairing is not required for Taildrop.

## Move to Another Phone

`Share app + settings` shares two attachments together:

1. the untouched, installable APK currently running on the source phone;
2. a versioned Vox settings file containing portable configuration and all saved places.

Install the APK on the receiving phone, open Vox Automation, then use `Import settings` to select the
settings attachment. Device-role master switches remain off after import so RedMagic hardware actions
or Work Phone forwarding cannot start accidentally. Permissions, root approval, notification access,
battery exemption, widgets, logs, and temporary runtime state do not migrate and must be set up on the
receiving phone.

The settings cannot be embedded into the already signed APK at runtime: changing a signed APK would
invalidate its Android signature. Keeping the APK and settings as separate shared attachments preserves
installability while still providing one export action.

## Cooling Behavior

Charging is ignored by this app because the phone's own charging-cooling setting owns that state.

While unplugged, the app polls lightweight sysfs temperature files. Normal cooling
writes happen when the requested level changes; idle-pump checks also read actual
hardware state on the existing polling schedule and after relevant transitions.

- below 32 C: fan off; pump speed 30 if the idle-pump option is enabled, otherwise off
- 32-34 C: fan level 1, pump speed 30
- 34-36 C: fan level 2, pump speed 60
- 36-38 C: fan level 3, pump speed 70
- 38-40 C: fan level 4, pump speed 80
- 40 C and above: fan level 5, pump speed 90

The curve includes hysteresis so the fan does not bounce between levels at threshold edges.

Polling cadence is adaptive:

- 15 seconds when cool
- 5 seconds normally
- 2 seconds when warm
- 60 seconds while charging

## Macro Import Notes

The MacroDroid `.macro` exports were plain JSON. Exact shell commands, Bluetooth device names/MACs, settings keys, times, and volume percentages were read from the exported files. MacroDroid geofence IDs did not include usable latitude/longitude/radius, so those are configured in-app.

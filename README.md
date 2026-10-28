# Vox Automation

Purpose-built Android replacement for the user's remaining MacroDroid automations.

## Move this development project to another machine

Read [the complete Codex handoff](VOX_AUTOMATION_CODEX_HANDOFF.txt) and
[agent instructions](AGENTS.md). The repository includes the app/native source,
build and test tooling, device research, historical verification evidence in
[`docs/archive/`](docs/archive/README.md), and saved project requirements in
[`docs/requirements/`](docs/requirements/README.md).

Adaptive brightness remains pending; its complete brief and original optional
starter download link are preserved in the requirements index. Generated binaries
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
Networking requires Android 8+; unrelated features retain Android 6+ support.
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
- Multiple saved Home and Work places, configured in-app from the phone's current location.
- Separate collapsible RedMagic and Work Phone device-role sections.
- Private, paired notification forwarding from explicitly selected apps.
- Independent standard Taildrop receiving and manual single/multiple-file sending.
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

# Vox Automation

Purpose-built Android replacement for the user's remaining MacroDroid automations.

## Unified Phone Build (0.2.2)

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
- Optional Work Phone SMS alerts for missed calls, incoming carrier SMS, best-effort Google
  Messages RCS, selected apps, and low battery.
- A portable app-and-settings share flow for moving saved places and configuration to another phone.

## Setup

1. Install `app/build/outputs/apk/debug/app-debug.apk`.
2. Open Vox Automation.
3. Grant Android permissions from the app.
4. Grant root to package `dev.voxvargr.automation` in KernelSU/Magisk/APatch.
5. Add one or more Home and Work places from the app while standing at those places.
6. Use `Check root` to verify the app sees `uid=0(root)`.
7. Enable `Aneko pet` only if you want the on-screen pet started during boot repair.

## Work Phone Alerts

Work Phone mode is off by default. When enabled, each alert source remains independent:

- missed calls are recognized from the dialer's missed-call notification;
- carrier SMS messages can be relayed directly;
- incoming Google Messages RCS can be included on a best-effort basis, but only while Google
  Messages is installed, enabled, and set as the phone's default texting app;
- app notifications are sent only for apps explicitly selected in the app picker;
- battery updates are sent below the chosen threshold while away from saved Work places.

The optional `Do not forward` rule combines its selected days, time range, and location. For
example, Weekdays + 08:00-17:00 + Work suppresses alerts only during those hours while the phone
is at a saved Work place. Overnight ranges are supported. The existing `Home / night / work quiet
profiles` switch remains separate and can still quiet the phone at Home during the normal night
schedule.

Forwarded items are SMS alerts, not carrier-level call diversion. Sending requires SMS permission,
a carrier plan, and a usable default SMS SIM; multipart messages can incur multiple-message charges.
Notification and missed-call alerts also require notification access. RCS inclusion uses Google
Messages notification previews because Android does not expose incoming RCS through the carrier-SMS
receiver. It can miss a message or omit its text when Google Messages does not post a usable preview,
and the forwarded copy is sent as carrier SMS rather than RCS. Receive-SMS permission is also required
so carrier SMS can be distinguished and kept under its separate source toggle. Google Messages has its own dedicated
toggle and does not need to be selected in the general notification-app picker.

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

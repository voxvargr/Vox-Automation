# Vox Automation

Purpose-built Android replacement for the user's remaining MacroDroid automations.

## Current Scope

- RedMagic cooling control while unplugged.
- Home/night/work volume and screen timeout profiles.
- Truck Bluetooth media volume profile.
- Boot repair for selected accessibility services, animation scales, optional Aneko pet service, and Lawnchair home selection.
- Multiple saved Home and Work places, configured in-app from the phone's current location.

## Setup

1. Install `app/build/outputs/apk/debug/app-debug.apk`.
2. Open Vox Automation.
3. Grant Android permissions from the app.
4. Grant root to package `dev.voxvargr.automation` in KernelSU/Magisk/APatch.
5. Add one or more Home and Work places from the app while standing at those places.
6. Use `Check root` to verify the app sees `uid=0(root)`.
7. Enable `Aneko pet` only if you want the on-screen pet started during boot repair.

## Cooling Behavior

Charging is ignored by this app because the phone's own charging-cooling setting owns that state.

While unplugged, the app polls lightweight sysfs temperature files and only runs `su` when the cooling level changes:

- below 32 C: off
- 32-34 C: fan level 1
- 34-36 C: fan level 2
- 36-38 C: fan level 3 plus pump/liquid cooling
- 38-40 C: fan level 4 plus pump/liquid cooling
- 40 C and above: fan level 5 plus pump/liquid cooling

The curve includes hysteresis so the fan does not bounce between levels at threshold edges.

Polling cadence is adaptive:

- 15 seconds when cool
- 5 seconds normally
- 2 seconds when warm
- 60 seconds while charging

## Macro Import Notes

The MacroDroid `.macro` exports were plain JSON. Exact shell commands, Bluetooth device names/MACs, settings keys, times, and volume percentages were read from the exported files. MacroDroid geofence IDs did not include usable latitude/longitude/radius, so those are configured in-app.

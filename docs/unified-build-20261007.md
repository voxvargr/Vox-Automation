# Unified build audit: October 7, 2026

## Inputs and unified build

The supplied app-and-settings exports identify the same app package,
`dev.voxvargr.automation`, from two phones:

| Phone | APK filename | App version | Version code | Settings schema |
| --- | --- | --- | --- | --- |
| OnePlus 13 | `VoxAutomation-0.2.0-v2-20261007-115615-1791374175264-OP13.apk` | 0.2.0 | 2 | 2 |
| RedMagic 11 Pro | `VoxAutomation-0.2.1-v3-20261007-115432-1791374072885-RM11pro.apk` | 0.2.1 | 3 | 3 |

The corresponding settings filenames are:

- `VoxAutomation-0.2.0-v2-20261007-115615-1791374175264.voxsettings-OP13.json`
- `VoxAutomation-0.2.1-v3-20261007-115432-1791374072885.voxsettings-RM11pro.json`

The unified release is **0.2.2, version code 4**, using the recovered source with
the idle-pump repair already integrated. The settings audit and direct APK
comparison confirm that the maintained source contains the features from both
phones. The original application package and signing identity are preserved.

## Binary comparison

The supplied RedMagic APK matches the existing 0.2.1 local build byte-for-byte.
Direct disassembly of both supplied APKs found all 2,172 OnePlus classes retained
in RedMagic's 2,176 classes. The additions are `IdlePumpRepair`,
`RedMagicBatteryWarningBlocker`, and two compiler-generated lambda helpers.

The 10 changed common disassembly files are confined to cooling/pump and
battery-reminder integration. The Work Phone forwarding, policy, SMS batch
tracking, and their nested/generated classes are identical. MainActivity adds
the battery-reminder toggle and notification-access refresh; SettingsTransfer
advances schema 2 to 3 and adds compatibility for that preference. There is no
OnePlus-only forwarding implementation missing from the recovered source.

The clean 0.2.2 rebuild contains byte-identical copies of all four DEX files and
every resource from the supplied RedMagic APK. Only the versioned manifest and
three signature entries differ in the APK ZIP payload. Thus the new release
preserves the combined application code while increasing the version for updates.

| APK | SHA-256 |
| --- | --- |
| Supplied OnePlus 0.2.0 | `6a251bb61e47a77330d30dc271f67ad8a166ec906450ab2849233c5b9ce32ebc` |
| Supplied RedMagic 0.2.1 | `e3e45aea5642c68a2ecbc96955e4b96b366f59640224c205383b50284ca402e5` |
| Unified 0.2.2 | `b5404037fdd3298e7bf183defd9d3f10f50595718fd1177cf7ae6cb2df3ba6a8` |

All three APKs verify with certificate SHA-256
`30f2b9d78da9ceda52152550df4af164404f545d21bfca6a519825e5fbb1c739`.

## Settings findings

The only preference key added by the RedMagic schema-3 export is
`enabled_redmagic_block_battery_drain_reminders`. It is enabled there. Current
`SettingsTransfer` accepts schema 2 and supplies an enabled default for this key
when importing older settings.

Both exports contain matching cooling, idle-pump, cooling-icon, LED, and general
automation selections. Their three saved places are identical. The OnePlus
export contains the configured Work Phone destination, selected notification
apps, enabled app-notification forwarding, and a configured forwarding exclusion
rule. The RedMagic export retains unconfigured or default Work Phone values.
Both exports have the optional Google Messages RCS forwarding setting disabled.

Current source includes all exported preference keys, the Work Phone controls,
and the carrier-SMS, missed-call, selected-app notification, and optional RCS
handling paths. Settings alone do not establish whether either device role is
currently active: the exports omit device-role master switches, permission
grants, and runtime state.

## Updating the phones

Use the same signature-compatible APK as an in-place update on both phones to
retain each phone's settings. Updating the application does not require a
settings import. Verify signer compatibility before installing; uninstalling
would discard application data.

Do not import the two settings files consecutively to combine them. Import
replaces the portable preferences and saved places, clears forwarding runtime
state and derived location flags, and leaves both device-role master switches
off until enabled on that phone. Importing RedMagic's settings after OnePlus's
would replace its configured forwarding values with RedMagic's defaults.

If a combined backup is needed, retain the RedMagic-specific preferences and
take all `work_forward_*` preferences from the OnePlus export. Preserve the
existing RCS choice and the identical saved-place list. Keep that backup private
and separate from source control; it includes a forwarding destination, saved
locations, and Wi-Fi configuration.

## Verification boundary

Completed on October 7, 2026:

- Clean Android build with the privately backed-up original signing key.
- All 20 unit tests passed.
- All 11 pump-command tests passed, including 229 policy/input cases.
- All 32 mocked cooling-service checks passed.
- Lint completed with 0 errors and 58 existing warnings.
- APK signature and 16 KiB alignment verification passed.
- Byte-level APK comparisons described above passed.

No phone was connected, and no installation or live-device test was performed.
Build, signature, and host tests do not establish real idle-pump behavior,
carrier SMS delivery, notification forwarding, or reboot behavior on either phone.

Vox Automation 0.2.2 (version code 4) is the unified update for OnePlus 13 and
RedMagic 11 Pro. It includes Work Phone SMS and selected-app notification
forwarding, RedMagic idle-pump repair, cooling-icon recovery, battery-drain
reminder suppression, and app/settings sharing.

Both supplied phone APKs were compared directly. All OnePlus classes are retained
in the combined source, and the Work Phone implementation is identical in both.
The new APK's four DEX files and resources exactly match the combined RedMagic
0.2.1 build. The new version preserves its behavior and increases the update code.

Install `VoxAutomation-0.2.2.apk` as an update on either phone. Its package and
signing certificate match both supplied APKs, so each phone can retain its own
settings. No settings import is needed for an update. Do not import both exports
consecutively, because importing replaces settings.

The release tag identifies the complete source. `VoxAutomation-0.2.2-source.zip`
contains the buildable source, Gradle wrapper, tests, and documentation without
historical analysis artifacts. See `docs/building.md` for building on another
machine using the private signing-key backup. Phone settings and signing keys
are not included in GitHub attachments.

Validation: clean build; 20 unit tests; 11 pump-command tests (229 policy/input
cases); 32 mocked service checks; lint with 0 errors and 58 existing warnings;
APK signature and alignment verification. No phone was connected, so installation
and live pump/SMS behavior were not tested in this release.

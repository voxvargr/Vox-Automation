# Vox Automation 0.9.5 notification card icon repair

November 10, 2026. Version0.9.5/code30, package `dev.voxvargr.automation`, API31
minimum and compile/target36 retained. The supplied screenshots showed the new
transfer symbol in the status bar and the old green shield on a received-file
lock-screen card. No physical phone was connected or changed in this run; its
exact installed APK hash, Android build and OEM cache behavior were not verified.

## Confirmed source defect and repair

0.9.3 and0.9.4 both packaged the old green shield as `drawable/ic_launcher`,
resourceID `0x7f030002`. Their compiled shield XML was byte-identical (872bytes,
SHA256 `ee9c1debce2d06cbdd456dad9b86d29876d30f9ab3c6cc28fd58bdf68066db1c`).
0.9.4's manifest used the new adaptive mipmaps and its notification small icons
were correct, but a consumer retaining the former application-icon ID could
still load the old shield. The screenshots are consistent with that path or an
OEM app-icon cache; the precise physical mechanism is an inference.

- Removed the shield drawable and retained its old numeric/name reference as a
  `values/launcher_icon_aliases.xml` alias to the approved `mipmap/ic_launcher`.
  Packaged-resource readback confirmed the same old ID now points at the gold
  adaptive launcher; the old compiled shield XML is absent from the final APK.
- `NotificationIcons.apply()` centralizes all nine production notification icon
  assignments. Plain/transfer routing remains unchanged. On API37+ it also sets
  the documented `android.app.preferSmallIcon` card preference. Compile SDK36
  is retained by using the documented extra key rather than a newer SDK symbol.
- API36 and older are not asked for this restricted hint. Android16's service
  can remove it unless the caller has a privileged permission; no such permission
  is added or requested. Older firmware can use the approved gold app badge.
  Supported Android17 builds use the requested monochrome card symbol.
- No large icon, custom RemoteViews, channel/notification ID, file URI/grant,
  foreground/job ownership, cancellation, transport or private-state change.

Platform references: [public card preference](https://developer.android.com/reference/android/app/Notification#EXTRA_PREFER_SMALL_ICON),
[Android16 admission restriction](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-qpr2-release/services/core/java/com/android/server/notification/NotificationManagerService.java#9073),
[Android17 row-icon selection](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-release/packages/SystemUI/src/com/android/systemui/statusbar/notification/row/icon/NotificationIconStyleProvider.kt#60).

## Fresh checks

- Debug/instrumentation APKs, all242 JVM tests and lint passed. Lint reports zero
  errors/221 warnings (one fewer unused-resource warning after shield removal).
- Regression first run against the original0.9.4 APK failed exactly at the old
  icon's adaptive-artwork assertion. The same check passes against0.9.5 and
  verifies pixel equality with the approved launcher at96px and preserved ID.
- API36 isolated `emulator-5594`:52passed, one expected API37-only assumption
  skip, zero failures; runner `OK (53 tests)`. Includes legacy fallback, both
  rasterized monochrome symbols, builder extras/content preservation, full
  shared-status/UIDT lifecycle, file receipt/tap ownership, transcript outcomes,
  pairing and advisory notification checks.
- API37 isolated `emulator-5596`:14passed, zero failures/skips; icon and file
  storage suites. The exported public preference flag was read as enabled through
  the public AconfigPackage API. A real posted synthetic notification retained
  the preference, correct transfer small icon and null large icon.
- The actual AOSP Android17 card screenshot was visually inspected: its left
  symbol is the monochrome globe with up/down arrows, with no green shield.
  Screenshot: ignored `build/lock-icon-api37-card.png`. This is notification-shade
  evidence on that emulator, not physical lock-screen/OEM acceptance.
- The first screenshot fixture attempted an unavailable external directory.
  All icon/admission assertions had passed before that test-only file error.
  Writing the screenshot to app cache fixed the harness; the final14-case run
  passed. Initial failure log is retained separately.
- Final signing certificate remains
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`;
  signature and16KiB ZIP alignment passed. Native AAR hash remains
  `179f853836231b7fffa25d23bcf46302bd436e13aa7b397c9cea5b87d88dd859`.
  No native source change or new native host/network test run.
- A compact final target APK was regenerated from the same build to remove
  incremental ZIP dead space. Every one of its54 ZIP entries was SHA256-identical
  to the already-tested target payload; final compact APK was then installed and
  exercised on API37. Final signature/alignment were rechecked afterward.
- Unrelated dirty work was preserved against `.tools/icon-0.9.5-baseline/`.
  Independent source review and `git diff --check` passed. Both owned emulators
  were shut down after testing. No privileged flag, real-tailnet, phone, desktop
  helper, Hermes, AutoDev or LM Studio changes, commit/push or publication.

## Artifact and reproduction

`F:\Vox-Automation\VoxAutomation-0.9.5-debug.apk`:94,602,353bytes.
SHA256:`192c1b3a0e497129e9c015affde6d6c3b6cfb183a81bb2ff6f191dcb0f075696`.
The root delivery copy matches `app/build/outputs/apk/debug/app-debug.apk`.

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug -x :app:buildEmbeddedTransport --max-workers=2
```

Ignored logs: `build/lock-icon-final-gradle.log`,
`build/lock-icon-final-test-gradle.log`, `build/lock-icon-final-signature.txt`,
`build/lock-icon-api36-old-regression.txt`,
`build/lock-icon-api36-instrumentation.txt`,
`build/lock-icon-api37-instrumentation.txt` and
`build/lock-icon-api37-initial-screenshot-path-failure.txt`.

After a compatible update, dismiss the pre-update received-file card and receive
a fresh file to check the user's actual lock screen. Existing notifications or
an OEM's cached bitmap are not proven refreshed by the source/emulator checks.

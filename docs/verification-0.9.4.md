# Vox Automation 0.9.4 icon verification

November 10, 2026. Android 0.9.4/code 29; package `dev.voxvargr.automation`,
API31 minimum, target/compile36. The user approved the gold launcher and plain
monochrome globe, then requested a lower-right up/down arrow variant for file
and call-transcript send/receive notifications.

## Changes

- Adaptive launcher icons use the original approved PNG bytes, centered with
  proportional margins. Both normal and round manifest entries use mipmap
  resources. API33+ themed launcher icons use the plain monochrome globe.
- Dedicated transparent white `ic_stat_vox` fixes the previous full-square
  silhouette. The old launcher drawable's opaque background had been passed
  to notification `setSmallIcon()`.
- `ic_stat_vox_transfer` adds two small lower-right arrows on transparency.
  The final revision retains the complete globe with no badge background/cutout,
  and places the up arrow almost touching the lower-right circle edge.
  File progress/received notices, transcript transfer work and optional
  transcript completion/failure notices use it.
- Forwarding, pairing, component updates, dashcam reminders and ordinary ongoing
  status use the plain icon. The dashcam widget retains its separate artwork.
  The Pixel Quick Settings tile also uses the plain monochrome globe.
- Shared ongoing ID7043 switches to the transfer icon while any file/transcript
  transfer owner remains, then returns to plain. API31-33 manual transcription
  explicitly marks its service as transfer work; status wording cannot select
  the icon. The icon identity participates in unchanged-status deduplication.
- Channels, IDs, foreground promotion, UIDT association/detach, cancellation
  generations, progress/actions and cleanup retain their existing behavior.

## Artwork checks

`design/icon-review-v1/` preserves the approved review. The final transfer variant,
reproduction scripts, preview and host verification live in
`design/icon-review-v2/`. Launcher PNG and plain vector byte identity were checked.
Native/SVG transfer geometry, white foreground, transparent corners/interior and
padding were checked at24/48/512 pixels. Gold subject radius28.861dp fits inside
the adaptive safe circle radius33dp. Launcher masks and actual24px host previews
were visually inspected. These host checks are distinct from Android rendering.

## Fresh build and regression checks

JDK21, pinned Gradle wrapper, SDK36/build-tools36.0.0 and the existing source-built
real native AAR were used. The AAR hash matched the preceding0.9.3 verified build:
`179f853836231b7fffa25d23bcf46302bd436e13aa7b397c9cea5b87d88dd859`.
`python native/verify_aar.py` rechecked all four ABIs and ELF LOAD alignment>=16KiB.
Native source was unchanged; native host/network suites were not rerun.

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug -x :app:buildEmbeddedTransport --max-workers=2
python tests/test_idle_pump_repair.py
python tests/test_cooling_service_host.py
```

- Debug and instrumentation APK builds passed.
- All242 JVM tests passed; zero failures/errors.
- Lint passed with zero errors/222 warnings, the same warning count as0.9.3.
- All11 pump regressions and32 mocked cooling-service checks passed.
- APK signature and16KiB ZIP alignment passed. Signer remains
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
- Manifest version29/0.9.4, API31 minimum and target36 were read from the APK.

## Android framework checks

The first integrated icon build passed all50 focused instrumentation cases on
isolated Android16/API36 `emulator-5594` (50passed, zero failures/skips).
Android12/API31 `emulator-5592` ran the same50 cases:42passed,8expected skips,
zero failures. Seven skips require API34 UIDT jobs; one requires the API36
permission fixture. Both emulators had the actual debug/instrumentation APKs
installed with `-r`; no personal device was targeted.

- Android Canvas rendered both packaged vectors at24/48px, checking white
  foreground, transparent padding, open silhouettes and a distinct lower-right
  transfer badge. Manifest resources resolved to adaptive launcher drawables;
  API36 also verified the monochrome themed layer.
- Real shared-notification service tests covered explicit transcript transfer
  classification, later text updates retaining the badge, icon changes with
  unchanged status wording and reverting to plain after transfer removal.
- API36 real UIDT jobs retained mixed-owner notifications while switching icons.
- Existing storage/transcription/pairing/advisory tests asserted the icons on
  real posted receipt/result/approval/advisory notifications.
- The new gold app icon was also inspected in Android App info. SystemUI showed
  an emulator ANR during post-suite Settings navigation; Wait dismissed it.
  This was separate from the successful framework/notification checks.

The user then requested removal of the arrow badge cutout and a small placement
adjustment. The50-case routing suites above used the preceding badge geometry.
The final revision preserves all three original globe paths and puts the up-arrow
tip about0.21px from the circle in24px vector geometry, with1.2px strokes and
at least1.2px geometric outer padding. Host checks confirmed that all plain-globe
pixels remain present and outer raster edges remain transparent at24/48/512px.

The final APK was rebuilt and linted successfully. JVM tests remained up to date.
After updating only the owned API36 emulator, all7 targeted final instrumentation
checks passed: the four drawable/launcher tests, transcript badge persistence,
status-wording independence and mixed UIDT/service icon reversion. Zero failures
or skips. No routing code changed between the50-case suites and final7-case run.

## Final artifact

`F:\Vox-Automation\VoxAutomation-0.9.4-debug.apk`:94,603,019bytes.
SHA-256:`38843a1707e37baa96f5f166bab5baf5df74ba4399d91ca2eb89d1b5a1399cfb`.
The repository-root delivery copy matches the canonical build byte-for-byte.
Signature, unchanged workstation certificate and16KiB ZIP alignment were checked
again on the final APK. Version remains0.9.4/code29.

Existing unrelated dirty source was preserved against the pre-task hashes and
tracked patch under ignored `.tools/icon-0.9.4-baseline/`. Independent source
review found only intended icon/version/test changes in edited application files.
`git diff --check` passed. Both task-owned emulators were shut down after checks.

No physical phone was installed/reset, no tailnet identity/settings were changed,
and no desktop helper, Hermes, AutoDev or LM Studio settings were touched. No
commit, push or release publication was performed. Physical OEM status-bar and
launcher appearance remain a separate acceptance check.

Logs: ignored `build/icons-gradle.log`, `build/icons-final-gradle.log`,
`build/icons-final-signature.txt`, `build/icons-api31-instrumentation.txt`,
`build/icons-api36-instrumentation.txt` and `build/icons-api36-final-icons.txt`.

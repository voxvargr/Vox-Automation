# Build and update Vox Automation

The maintained source is the `main` branch of `voxvargr/Vox-Automation`.
Version tags identify the source used for each published APK. Use the same APK
on both phones; each phone keeps its own preferences and permissions.

Current build: **0.10.0-alpha2 / code 40**, debug APK
`VoxAutomation-0.10.0-alpha2-debug.apk`. It retains the current machine signing
identity below. See [adapter verification](verification-plus-ai-2026-12-29.md)
for test scope and remaining physical phone checks. Bouncy Castle 1.80 creates
per-install standard X.509 localhost certificates; no certificate private keys
are included in source or the exported root trust module.

## Requirements

- JDK 21 (Android Studio's bundled JBR works).
- Android 12/API 31 minimum for Vox 0.6.0 onward; compile/target SDK remains 36.
  The optional Pixel ring backend is reflectively gated to Android 17/API 37.
- Android SDK platform 36, build tools 36.0.0, and NDK 28.2.13676358.
- Pinned Go 1.27.4 and gomobile dependencies; the Windows native build script downloads
  and verifies its isolated Go toolchain under ignored `.tools/`.
- Network access for first-time Go/Gradle dependency downloads.
- Python 3 and a POSIX shell for the pump regression tests. Git for Windows
  supplies the shell on Windows.
- The included Gradle 9.4.1 wrapper and Android Gradle Plugin 9.2.0 are pinned;
  no separate Gradle installation is needed.
- Windows x86_64 is the validated host. Linux x86_64 requires Bash, curl, tar,
  sha256sum, and a JDK/Android SDK installation. The pinned native bootstrap does
  not support macOS or ARM hosts; use a supported host or adapt and validate it first.

Clone the repository, open it in Android Studio, and select the installed SDK.
Android Studio creates the machine-specific `local.properties`; do not commit it.
For command-line builds, set `ANDROID_HOME` to the SDK directory.

## Keep updates compatible

Current local 0.9.5 through 0.9.11 builds use the existing machine debug key with
certificate SHA-256
`5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
Keep that signing identity for in-place updates to those builds. A normal update
retains settings, encrypted Tailscale enrollment and device pairing; do not
uninstall, clear data or re-enroll merely to update the transport. Verify the
new APK against the previous APK before delivery.

The original-key instructions below apply to older installations signed with
the original certificate. That original key and the current machine key are
different; choose the key matching the app already installed on the phone.

Both original phone APKs use the same signing certificate. To update them while
preserving app data, use the original signing keystore and package
`dev.voxvargr.automation`, and increase `versionCode` for every release.

The private signing-key backup is stored beside the distributed APK in Proton
Drive under `My apps/Vox Automation Build Backup/vox-automation.keystore`.
Keep this file private. It is excluded from Git and source archives.
Set `VOX_SIGNING_STORE_FILE` to its local absolute path before building. The
original key uses the Android debug alias and passwords, which are the build
defaults. Optional overrides are `VOX_SIGNING_STORE_PASSWORD`,
`VOX_SIGNING_KEY_ALIAS`, and `VOX_SIGNING_KEY_PASSWORD`.

Without that variable, Android uses this machine's default debug keystore.
A new machine usually generates a different key and its APK cannot update the
existing app. Do not uninstall the installed app to work around a signing error;
rebuild using the original key.

Historical original-key certificate SHA-256:

```text
30f2b9d78da9ceda52152550df4af164404f545d21bfca6a519825e5fbb1c739
```

## Windows PowerShell

On this prepared PC, use the existing ignored environment script to select the
installed JDK 21, SDK 36 and pinned NDK without changing the signing identity:

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
```

The LM Studio diagnostic/model-size artifact is `VoxAutomation-0.9.11-debug.apk`;
see [0.9.11 verification](verification-0.9.11.md). The map gesture update artifact
is `VoxAutomation-0.9.10-debug.apk`; see
[0.9.10 verification](verification-0.9.10.md). The Places vibrate artifact is
`VoxAutomation-0.9.9-debug.apk`; see
[0.9.9 verification](verification-0.9.9.md). The previous shared desktop artifact
is `VoxAutomation-0.9.8-debug.apk`; see
[0.9.8 verification](verification-0.9.8.md) for its identity and test limits.
The earlier [D&D readiness record](verification-dnd-chat-2026-11-17.md) remains
the evidence for its separately scoped model/library checks. A device's installed certificate
must still be checked before an in-place update.

For an original-key installation, adjust the signing-key path to your Proton
Drive location. For the current local machine-key builds, omit the signing-store
override and retain this machine's existing debug keystore:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$env:VOX_SIGNING_STORE_FILE = 'C:\Proton Drive\My files\root\My apps\Vox Automation Build Backup\vox-automation.keystore'
.\gradlew.bat clean :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
python tests/test_idle_pump_repair.py
python tests/test_cooling_service_host.py
```

The Windows native script respects supplied `JAVA_HOME`, `ANDROID_HOME` (or
`ANDROID_SDK_ROOT` when `ANDROID_HOME` is unset), `ANDROID_NDK_HOME`, `TEMP`, and
`TMP`. Its defaults are Android Studio's JBR and `%LOCALAPPDATA%\Android\Sdk`.
The NDK override must still identify version 28.2.13676358. Pinned gomobile needs
SDK/NDK paths without spaces; existing Windows 8.3 paths are used automatically.
If a spaced SDK has no short path, install the SDK in a path without spaces and
set `ANDROID_HOME` accordingly. Do not copy `local.properties` from another PC.

If Java reports `Unable to establish loopback connection`, create a short local
temporary directory such as `C:\jtmp`, point `TEMP` and `TMP` to it, and retry.

## Linux x86_64

Set `JAVA_HOME`, `ANDROID_HOME`, and the private key path for that machine:

```sh
export JAVA_HOME='/absolute/path/to/jdk-21'
export ANDROID_HOME='/absolute/path/to/android-sdk'
export VOX_SIGNING_STORE_FILE='/absolute/private/path/vox-automation.keystore'
./gradlew clean :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
python3 tests/test_idle_pump_repair.py
python3 tests/test_cooling_service_host.py
```

The `preBuild` task builds the real embedded transport from pinned source before
compiling the app. It never substitutes a mock or silently uses an unrelated AAR.
See [native build and patch details](../native/README.md). The native API 26 AAR is
lazily loaded only on supported Android versions; the app's minimum is 31 (Android 12).
The universal APK includes armeabi-v7a, arm64-v8a, x86, and x86_64 libraries.

The installable output is `app/build/outputs/apk/debug/app-debug.apk`. Verify its
signature with the SDK's `apksigner verify --verbose --print-certs`, check the
certificate against the fingerprint above, and install it as an update. Updating
does not require importing settings. For a fresh installation, import only that
phone's settings export, grant its permissions, and enable the intended device role.

## Source updates

GitHub stores source only; it does not build the app. After editing, run the local
build and tests above, commit the source changes, and push `main`. Tag each
distributed version so the APK can be traced to its source. Other machines can
clone or pull `main`, supply the private signing-key backup, and build locally.
Distribute the verified APK through the existing Proton Drive location.

Settings exports contain private phone and location information. Keep them in
private backups, separate from GitHub source and release attachments. A host build
or passing test suite does not verify live SMS delivery or RedMagic hardware.

## Embedded transport checks

Run `powershell -NoProfile -ExecutionPolicy Bypass -File native/build.ps1 -TestOnly`
to bootstrap the pinned Go dependencies and execute host tests without requiring
the Android SDK/JDK or packaging the AAR. Raw `go test` in a fresh clone cannot
resolve the generated local Tailscale replacement until this bootstrap runs. Normal
builds also verify patched upstream Taildrop tests, dependency notices,
and 16 KB ELF alignment. Check the final APK with `zipalign -c -P 16 -v 4` and
`apksigner verify --verbose --print-certs`. Android instrumentation tests use an
isolated emulator; never run destructive migration fixtures against a user's phone.
A passing host test or 4 KB emulator does not prove execution on a 16 KB Android image,
stock-client interoperability, phone firmware background behavior, or overnight Doze.

The implementation's verification record distinguishes those checks from actual
hardware/tailnet testing. Do not upload native state, settings exports, source URIs,
notification contents, pairing credentials, or private staging to GitHub.

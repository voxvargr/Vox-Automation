# Build and update Vox Automation

The maintained source is the `main` branch of `voxvargr/Vox-Automation`.
Version tags identify the source used for each published APK. Use the same APK
on both phones; each phone keeps its own preferences and permissions.

## Requirements

- JDK 21 (Android Studio's bundled JBR works).
- Android SDK platform 36 and build tools 36.0.0.
- Python 3 and a POSIX shell for the pump regression tests. Git for Windows
  supplies the shell on Windows.
- The Gradle wrapper is included; no separate Gradle installation is needed.

Clone the repository, open it in Android Studio, and select the installed SDK.
Android Studio creates the machine-specific `local.properties`; do not commit it.
For command-line builds, set `ANDROID_HOME` to the SDK directory.

## Keep updates compatible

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

Expected certificate SHA-256:

```text
30f2b9d78da9ceda52152550df4af164404f545d21bfca6a519825e5fbb1c739
```

## Windows PowerShell

Adjust the signing-key path to your Proton Drive location:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$env:VOX_SIGNING_STORE_FILE = 'C:\Proton Drive\My files\root\My apps\Vox Automation Build Backup\vox-automation.keystore'
.\gradlew.bat clean :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
python tests/test_idle_pump_repair.py
python tests/test_cooling_service_host.py
```

If Java reports `Unable to establish loopback connection`, create a short local
temporary directory such as `C:\jtmp`, point `TEMP` and `TMP` to it, and retry.

## Linux or macOS

Set `JAVA_HOME`, `ANDROID_HOME`, and the private key path for that machine:

```sh
export VOX_SIGNING_STORE_FILE='/absolute/private/path/vox-automation.keystore'
./gradlew clean :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
python3 tests/test_idle_pump_repair.py
python3 tests/test_cooling_service_host.py
```

The installable output is `app/build/outputs/apk/debug/app-debug.apk`. Verify its
signature with the SDK's `apksigner verify --verbose --print-certs`, check the
certificate against the fingerprint above, and install it as an update. Updating
does not require importing settings. For a fresh installation, import only that
phone's settings export, grant its permissions, and enable the intended device role.

## GitHub verification and releases

Every push and pull request runs the build, unit tests, lint, and both pump
regression suites. GitHub uses a temporary development key for verification and
uploads test reports, not an APK for updating phones. The private key is not sent
to GitHub. Build the update APK locally with the original key, then publish that
verified APK on a release tagged to the matching source commit.

Settings exports contain private phone and location information. Keep them in
private backups, separate from GitHub source and release attachments. A host build
or passing test suite does not verify live SMS delivery or RedMagic hardware.

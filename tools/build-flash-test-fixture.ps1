param(
    [string]$AndroidSdk = $env:ANDROID_HOME,
    [string]$DebugKeystore = (Join-Path $env:USERPROFILE '.android\debug.keystore')
)
$ErrorActionPreference = 'Stop'
$fixtureRepo = Split-Path $PSScriptRoot -Parent
$fixtureOutput = Join-Path $fixtureRepo 'build\flash-data-fixture'
if (-not $AndroidSdk) { throw 'Set ANDROID_HOME or pass -AndroidSdk. No toolchain is downloaded.' }
if (-not (Test-Path -LiteralPath $DebugKeystore -PathType Leaf)) { throw 'Existing Android debug keystore required for this isolated test fixture.' }
$fixtureTools = Join-Path $AndroidSdk 'build-tools\36.0.0'
$fixturePlatform = Join-Path $AndroidSdk 'platforms\android-36\android.jar'
New-Item -ItemType Directory -Force -Path $fixtureOutput | Out-Null
$fixtureBase = '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.voxvargr.flashfixture" android:versionCode="7" android:versionName="1.0"><uses-sdk android:minSdkVersion="31" android:targetSdkVersion="36"/><application android:label="Flash data fixture" android:allowBackup="false" android:hasCode="false" /></manifest>'
$fixtureSplit = '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.voxvargr.flashfixture" split="config.en" android:versionCode="7" android:versionName="1.0"><uses-sdk android:minSdkVersion="31" android:targetSdkVersion="36"/><application android:hasCode="false" /></manifest>'
foreach ($fixturePart in @(@{Name='fixture'; Xml=$fixtureBase}, @{Name='split'; Xml=$fixtureSplit})) {
    $fixtureManifest = Join-Path $fixtureOutput ($fixturePart.Name + '-manifest.xml')
    $fixtureUnsigned = Join-Path $fixtureOutput ($fixturePart.Name + '-unsigned.apk')
    $fixtureSigned = Join-Path $fixtureOutput ($fixturePart.Name + '.apk')
    [IO.File]::WriteAllText($fixtureManifest, $fixturePart.Xml, [Text.UTF8Encoding]::new($false))
    & (Join-Path $fixtureTools 'aapt2.exe') link --manifest $fixtureManifest -I $fixturePlatform -o $fixtureUnsigned
    if ($LASTEXITCODE -ne 0) { throw 'Fixture resource linking failed.' }
    & (Join-Path $fixtureTools 'apksigner.bat') sign --ks $DebugKeystore --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android --out $fixtureSigned $fixtureUnsigned
    if ($LASTEXITCODE -ne 0) { throw 'Fixture signing failed.' }
    Write-Output $fixtureSigned
}
# No install, device selection, identity reset or phone operation is performed here.

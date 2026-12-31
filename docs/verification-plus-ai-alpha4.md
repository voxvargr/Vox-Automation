# +plus AI HTTP-only upgrade checks

Vox Automation 0.10.0-alpha4, code 42. See [setup and upgrade steps](plus-ai-adapter.md).

## Local build

- Clean debug build with JDK 21 and Android SDK 36. All 319 JVM tests,
  11 pump tests and 32 mocked cooling checks passed. Lint reported
  0 errors and 241 warnings.
- The APK is 95,095,071 bytes. SHA-256
  `cb2b15d420b5c4aca7d0668c9528646eacbeeb73109d6a3b43548e57d2151118`.
  The signer matches alpha3. ZIP integrity and 16 KiB ZIP and ELF alignment
  passed across all four ABIs. The app DEX files omit the retired TLS and
  trust classes, Bouncy Castle and the test audio proxy.

## Isolated Android 16 emulator

An in-place upgrade from alpha3 removed the adapter preferences, client
key hashes, TLS identity, password and cached trust exports on first startup.
The new adapter preferences contained only the cleanup marker. Other saved
automation preferences matched after accounting for routine log updates.
Flash and transcript preferences and the shared vault marker were unchanged.

The interrupted cleanup test preserved the new key, model, unrelated vault
record and unknown file through a retry. The HTTP listener accepted a valid
key and rejected a revoked key with HTTP 401 across 25 immediate restarts.
A second listener could not bind while the first was active. The test also
checked that no TLS identity reappeared.

All 40 selected tests passed across PlusAiAndroidTest, DesktopConnectionTest,
OngoingNotificationTest, FileTransferStorageTest and FlashUiTest. These include
the real 30-second idle release delay.

## Stock Budgie

The [official Budgie 2.5.0-beta.2 APK](https://github.com/AIviary/Budgie/releases/tag/v2.5.0-beta.2)
passed a separate keyboard test. A test-only speech proxy on port 8769
returned a synthetic transcript and forwarded one authenticated cleanup to
Vox on port 8768. Android Settings search received the exact synthetic reply.
Real speech recognition, +PLUS AI generation and physical phones remain untested.

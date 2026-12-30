# Budgie loopback HTTP verification

Vox Automation **0.10.0-alpha3**, code 41, `dev.voxvargr.automation`.
See the [setup guide](plus-ai-adapter.md) for the two connection modes.

## Local checks

The local JDK 21 build used SDK 36 and the existing source-built native bridge.

```powershell
. .\.tools\local-build-env.ps1
.\gradlew.bat :app:testDebugUnitTest --rerun :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
python tests/test_idle_pump_repair.py
python tests/test_cooling_service_host.py
```

- 327 JVM tests passed, including 27 adapter checks. The socket tests exercise
  HTTP and HTTPS, Bearer keys, wrong hosts, duplicate lengths, unsupported
  operations, model selection, text cleanup, buffered SSE and TLS rejection.
- Lint reported 0 errors and 243 warnings. All 11 pump tests and 32 mocked
  cooling checks passed.
- The debug APK is 104,000,357 bytes. SHA-256
  `7f7d009d86dd7740ef0f6ae15e3a22ac74f8ae28a1ab9367ba8464adb1a67f1e`.
  Signature, ZIP CRC checks and 16 KiB ZIP and ELF alignment passed for all four ABIs.
  The signing certificate matches alpha2. Minimum API 31 and target 36 remain.

## Android 16 emulator

All 41 selected instrumentation tests passed across `PlusAiAndroidTest`,
`DesktopConnectionTest`, `OngoingNotificationTest`, `FileTransferStorageTest`
and `FlashUiTest`. They include the 30-second empty-queue release deadline.
The two Budgie checks below ran separately.

An in-place alpha2 to alpha3 update on a fresh isolated API 36 Google APIs
emulator retained the synthetic model and backend preferences byte-for-byte.
The panel initially showed HTTPS. Switching to HTTP retained the model, saved
the mode, hid the trust controls and displayed the correct URL and model in
**Show Budgie setup**.

The real Android key store and HTTP listener accepted a synthetic chat request
and refused the same key after revocation with HTTP 401. The test client reads
the declared response length because rejecting an unauthorized POST can leave
unread request bytes and reset the socket after the response. The port rejected
a second listener while active and could be rebound after stop. HTTP created
no TLS directory. The optional HTTPS export matched the exact DER public CA.

## Stock Budgie

The [official beta.2 APK](https://github.com/AIviary/Budgie/releases/tag/v2.5.0-beta.2)
(code 64) matched the release SHA-256
`ddf8f1a898ba1eba167e2a8f1e29dd40bc64fe4fd93a8cb1706e6c5e57e00f96`
and the previously tested Budgie signing certificate. No root, certificate
installation, host microphone or modified Budgie APK was used.

1. With `stock_transport=HTTP` and `stock_lookup_only=true`, the model picker
   contacted Vox directly at `http://127.0.0.1:8768/v1`. It listed the model
   after one authenticated lookup and zero generations.
2. With `stock_audio_fixture=true`, an Android test-only proxy on loopback
   port 8769 supplied a synthetic transcript and forwarded the stock cleanup
   request to the Vox server on port 8768. Budgie's voice keyboard inserted
   the exact synthetic completion in the Android Settings search field.
   The fixture recorded one transcription and one generation. Port 8769 and
   the speech fixture are absent from the production app.

The [provider model catalog](https://plus-for-grapheneos.github.io/catalog/models.json)
still reported serial 7 and an expiry of December 22, 2026. No catalog or
provider checks were bypassed. Real offline recognition, real +PLUS AI inference,
physical phone behavior and user CA installation remain unverified. With a
working installed model, run **Test selected model locally**, then dictate
using Budgie's offline recognition and confirm the actual cleaned text.

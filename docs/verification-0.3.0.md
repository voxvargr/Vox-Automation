# Vox Automation 0.3.0 verification

Validated locally on October 21, 2026. This records observed results and separates
host/emulator evidence from phone and production-tailnet checks.

## Delivered build

- Package: `dev.voxvargr.automation`; version `0.3.0`, code `5`.
- Variant: **debug**, signed with the original private installation key.
- Built APK: `app/build/outputs/apk/debug/app-debug.apk`.
- Stable private copy: `C:\Proton Drive\My files\root\My apps\VoxAutomation.apk`.
- Both files: **113,904,915 bytes**, SHA-256
  `70d9551b82e7cc2f4276f047e50711caa584820e64e9569d3261145251fe484f`.
- Signing certificate SHA-256:
  `30f2b9d78da9ceda52152550df4af164404f545d21bfca6a519825e5fbb1c739`.
- `apksigner verify --verbose --print-certs`: passed; original certificate matches.
- Universal native ABIs: `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`.
- Final manifest: app minimum API **23**, target API **36**; native networking guarded
  to API **26+**. Legacy SMS receivers are disabled; no SMS send/receive permission
  or VPN-service permission is declared.
- Every final APK native ELF has LOAD alignment of at least **16,384 bytes**;
  final APK `zipalign -c -P 16 -v 4` passed.
- APK contains **135,558 bytes** of notices covering 31 native dependency/runtime
  license sets.

The signed APK was copied to a temporary file in the exact private delivery folder,
hash-checked, moved over the stable filename, and hash-checked again. This verifies
local Proton Drive copy integrity; it does not inspect the cloud synchronization queue.

## Build and automated results

The normal Gradle build ran its native source-build prerequisite, not a placeholder
or external standalone Tailscale app:

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
```

- **39 JVM unit tests passed**, including 20 existing tests, 13 forwarding-rule
  tests, and six transfer-policy/input tests.
- **16 Go/native tests passed**: ten bridge tests and six patched-upstream Taildrop
  tests. These include real feature registration, state failure handling,
  default-Off upload/resume gates, per-backend isolation, cancellation/finalization,
  partial truncation, receipt generations and interrupted completion recovery.
- The native host integration used two actual tsnet nodes with upstream's isolated
  test coordinator/DERP. It verified peer identity, a private HTTP acknowledgement,
  actual Taildrop Off/On/Off behavior, a streamed **128 MiB** file with matching
  length/SHA-256, HTTP delivery while the file transfer was paused, receive-Off
  cancellation without false completion, and resume retaining its receipt UUID.
  Its sampled Go-heap growth stayed below the test's 96 MiB bound. This is host
  networking evidence, not a latency/battery claim about phones.
- **11 idle-pump regression tests passed** and **32 mocked service checks passed**.
- Android lint: **zero errors, 58 warnings**. No new lint baseline or suppressed
  error list was introduced.
- `git diff --check` passed.

Pins: Tailscale `v1.104.2`, stock Go `1.27.3`, x/mobile `81131f6468ab`, NDK
`28.2.13676358`. The final source-built AAR SHA-256 is
`b7b8da575c55f3ba9d687c1ec55b1563ab521c11c1ad0254c2d3b2bacfed5fc2`.
Native source, patch inputs, build scripts, license collector and ELF verifier are
in `native/`; generated binaries/toolchains remain ignored.

## Android emulator results

A dedicated, newly created headless API 36 x86_64 Pixel Fold emulator was used,
separate from the user's existing AVD. Only serial `emulator-5580` was installed
or operated. No physical phone was connected or installed/reset.

**All 28 instrumentation tests passed**:

- 21 notification tests use real Android SQLite/Keystore for durable receipt,
  transaction failure/rollback, duplicate/lost acknowledgements, reverse ordering,
  tombstones, independent identical-text messages, blocked rendering, expiry,
  sender restart, disable races, migration, pairing approval/revocation,
  local-node identity change, capture baselines, and fresh-entry text filters.
  Their injected protocol transport tests application logic; it is distinct from
  the real tsnet host integration above.
- Six file tests cover encrypted admission records, Off/unusable-storage rejection,
  storage failure without an ACK, uncertain-send recovery, per-file partial success,
  and preserving corrupt/unreadable history rather than inventing success.
- The native smoke test loads the actual packaged JNI library, starts tsnet,
  exercises the native receive-Off control, observes a real HTTPS interactive
  Tailscale login URL, confirms that URL creation is **not enrollment**, and closes
  and restarts the node against retained state.

The first Android smoke exposed a native log-policy directory assumption despite
compiled-out diagnostic uploads. Explicit app-private runtime directories fixed it;
the complete final smoke/suite then passed. Raw native logging is silenced, while
sanitized connection/error callbacks remain available.

The emulator used **4 KiB** pages. ELF/ZIP alignment was mechanically verified for
16 KiB compatibility; execution on a 16 KiB Android system was not performed.
The main screen was also launched and visually inspected on the emulator.

## Checks still requiring devices or an authorized production tailnet

- Complete interactive enrollment and notification pairing of the actual Red Magic
  and Pixel Fold Vox nodes.
- Stock desktop/mobile Tailscale client discovery and both transfer directions,
  with the Vox phones' standalone Tailscale VPN absent or Off.
- Real Android sharing from gallery/file/cloud providers; provider-specific URI
  revocation, removable storage, full-disk and crash-during-export behavior.
- Actual phone Wi-Fi/cellular changes, IPv4/IPv6 networks, coexistence with another
  Android VPN, ordinary screen-off latency/battery, overnight Doze, reboot/unlock,
  and vendor process management.
- Android 6/7 legacy-feature runtime and physical ARM/16 KiB device execution.

No personal Tailscale credentials, real notification content, SMS messages, or user
files were used for the automated tests. The Windows `voxbridge.test.exe` process
was temporary test infrastructure; no permanent Windows Vox service is required.
The normal Windows Tailscale client is needed only when that PC is itself a Taildrop
sender/recipient.

Follow [notification setup](embedded-forwarding.md) and [Taildrop setup/manual checks](taildrop.md)
for the remaining device validation. Source changes are local repository changes;
this work added no GitHub build workflow.

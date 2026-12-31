# Vox Automation 0.10.0-alpha5 (43)

December 30, 2026. Local debug APK for Android 12 and newer.

- Updated the authenticated source pin from Tailscale 1.104.7 to
  [1.106.7](https://github.com/tailscale/tailscale/releases/tag/v1.106.7),
  the GitHub stable release. The package feed still returned 1.106.6.
  Go 1.27.4, existing package, signer and permission model retained.
- Send progress uses atomic byte accounting and an independent 750 ms
  sampler. A zero-byte delta cannot extend the no-progress timeout. The
  batch index contains only IDs and is rebuilt from private records at
  startup. The active screen reuses unchanged encrypted history entries.
  No transfer schema, enrollment or queue reset.
- The optional RACK trial is off for new shares. See [the procedure and
  scope](taildrop.md). Shared node retransmission counts are diagnostic
  evidence only. Neither the selected path nor a full progress bar proves
  recipient acceptance.

## Checks

- Local wrapper assembleDebug, assembleDebugAndroidTest, testDebugUnitTest
  and lintDebug passed using JDK 21, SDK 36 and NDK 28.2.13676358. 322 JVM
  tests passed. Lint reported 241 warnings and no errors.
- Native bridge and patched Taildrop tests passed, including a real
  isolated recovery-mode upload, standard-mode reentry, counter discovery,
  concurrent body reads, receipt and cancellation. Go module verification
  passed. Upstream preparation tests passed with two skips.
- Initial parallel compilation had stale imports while the trial was being
  added. A fresh build with the final module graph passed. Verified all four
  ABIs, 16 KiB alignment, compiled Tailscale and Go versions, disabled log
  uploads, recovery bindings, signing identity and packaged notice metadata.
- API 36 x86_64 isolated emulator upgraded from alpha4 to alpha5 in place.
  The private marker and first-install timestamp survived. 90 instrumentation
  tests passed. After moving trial text to resources, reinstalled the final
  APK in place, verified the marker and reran all 17 transfer storage,
  native transport and version checker tests successfully. An Android Share
  fixture with a readable content URI confirmed the RACK checkbox starts
  off, can be selected and resets on a fresh share.
- Synthetic host checks used disposable tsnet peers with an isolated
  coordinator. The 80 MiB file completed in 1.21 s with matching checksum
  using fast temporary storage. Under concurrent disk load some runs hit
  the 55 s harness limit. Delaying one in 125 large packets by 3 ms on a
  simulated 20 ms round trip reproduced sub-1 MB/s throughput. RACK results
  varied with load and actual drops still reduced throughput. These checks
  used a test-only packet scheduling overlay and the upstream recovery
  option. The shipping APK contains no packet simulation.

## Remaining acceptance

No production enrollment, physical phone installation or physical throughput
comparison. Test a fresh local file in both modes before attributing any
slowdown to packet reordering or loss.

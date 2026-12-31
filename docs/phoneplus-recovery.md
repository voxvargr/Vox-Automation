# Phone+ health and recovery

Vox Automation 0.10.0-alpha6, code 44. Open **+plus AI → Phone+ health
and recovery** or **Flash-a-holic → Root Modules → Phone+ health and
original installer**. The monitor and automatic repairs start off. They
stay on this installation. No extra Android permission is required.

## First check

1. Tap **Check now**. Approve root for Vox if intended. Review the two
   system apps, Android default roles, binding permission, microphone grants,
   module and current mount observations. +PLUS AI is an independent package
   check. No generation, polling or desktop transcription starts.
2. Use **Keep verified original ZIP** to cache the unchanged installer.
   **Export original ZIP** reopens the output and checks its SHA-256.
   Keep an off-phone copy. Uninstalling Vox erases its private cache.
3. Enable **Monitor after boot and on resume** for checks and issue alerts.
   The separate automatic repair switch explains the three sensitive grants
   before enabling it. A one-time restore is also available when eligible.
   Switching monitoring off cancels future checks, clears its alert and
   disables automatic repair. An already issued root operation can finish.

## Recovery choices

- **Missing or disabled apps** — Keep a fallback dialer. Review Android app
  info and the module in your manager. Leave an intentional disable alone.
  For an unintended disable, enable only the affected component. Review
  staged updates and removals before rebooting once and checking again.
- **Intact module but absent live files** — Compare the current Android
  packages, root view and PID 1 view. For OverlayFSx, check the current
  image mount in the manager. Namespaces can disagree. A missing view, stale
  log, empty WebUI list or fallback usage number cannot prove data loss.
  Vox never repairs the image, changes the metamodule or alters other modules.
- **Missing grants** — Vox can run the verified module's activation for
  `CAPTURE_AUDIO_OUTPUT`, `MODIFY_AUDIO_ROUTING` and `MODIFY_PHONE_STATE`.
  It requires the Android 17 arm64 owner, the exact enabled system APKs,
  matching current signer and versions, active payload, original metadata
  and helper, both roles already held by Phone+, and agreement between
  Android and the helper about missing grants. The attempt is recorded
  before activation, limited to once per boot and followed by verification.
  An uncertain result blocks further automatic activation pending review.
- **Default apps or microphone** — Review Android Default apps for Phone
  and Caller ID & spam. A failed or restricted query is unknown. In Phone+
  open Settings → Call screening → Setup and use Fix for the Transcriber
  microphone if needed. A generic reminder from the module is inconclusive.
  Vox checks the exported service, signature permission and grant, without
  impersonating the dialer or testing a live Binder conversation.
- **Missing or incompatible installer** — Use the original ZIP below, or
  recover it through Flash-a-holic's verified backup export. Repacked or
  changed copies of this release are refused. A snapshot tar is only recovery
  evidence. Preserve calls and recordings before any change. If versions or
  signers differ, stop and verify compatibility. In-place installation is a
  manual KernelSU Next decision for the matching build. Vox never uninstalls,
  wipes data, flashes, changes defaults or reboots.

## Evidence and scope

The original `PhonePlus-Systemless-KSU-0.2.0.zip` is 7,696,085 bytes,
module `vox_phoneplus_live`, version 0.2.0, code 3, SHA-256
`c51b7075568a43056eff9fc7262cb44a28290f5d6ee558bc4bb9ca6f65c6efc3`.
It stays outside Git and the Vox APK. The contained APKs match the
[upstream catalog](https://github.com/plus-for-grapheneos/catalog/tree/8fb02059a3964a2dd0990762cbeeb865670f3ae4)
for Phone+ 2900018 and Transcriber 39. See the
[service contract](https://github.com/plus-for-grapheneos/phone-plus/blob/47a8f5530cc57c6591c4c40abcae74f4568eca89/callscreen/transcriber/TranscriberManifest.xml)
and [OverlayFSx mount layout](https://github.com/RipperHybrid/Meta-Overlayfsx/blob/v1.4.0/metamodule/metamount.sh).

The incident report describes both packages disappearing despite intact module
files, then returning with matching APKs, binding permission and three grants.
The user corrected the microphone setting. The trigger and recovery sequence
are unconfirmed. The report did not establish working screening or two-sided
audio.

The existing receiver is not [Direct Boot aware](https://developer.android.com/privacy-and-security/direct-boot).
Checks wait for unlocked credential storage. Boot, unlock and Vox replacement
events coalesce. Resume covers missed delivery and rechecks after six hours.
A one-shot [JobScheduler job](https://developer.android.com/reference/android/app/job/JobInfo.Builder#setMinimumLatency(long))
requests a 45-second delay. Transient cases allow two more delays of 120 and
360 seconds. Each step requests a deadline 30 seconds after its minimum.
Android can defer work. No periodic service, exact alarm or new wake lock.
Root denial pauses unattended requests until a manual check succeeds.
Force-stopped Vox needs reopening. Missing events and blocked notifications
are shown separately. Only the latest bounded findings are kept locally.

## Verification on December 31, 2026

- Local debug APK, 98,353,940 bytes. SHA-256
  `9d3add96bcad40eaebc3c4420fcfd05ea84b92c6e5984873383f87e4f5f835d7`.
  Package, signing certificate, declared permissions and native libraries
  matched alpha5. ZIP CRC and 16 KiB ZIP and ELF checks passed on all four ABIs.
- JDK 21 and SDK 36. The Gradle wrapper ran `:app:testDebugUnitTest`,
  `:app:assembleDebug`, `:app:assembleDebugAndroidTest` and `:app:lintDebug`.
  All 335 JVM tests passed. Lint had 0 errors and 238 warnings. The 11 pump,
  32 mocked cooling and 8 offline recovery checks passed.
- Disposable API 31 and 37 AVDs ran PhonePlusAndroidTest, FlashAndroidTest
  and FlashUiTest. API 37 also ran PlusAiAndroidTest and FileTransferStorageTest.
  Counting executed checks only, 13 passed on API 31 and 28 on API 37.
  The original ZIP fixture ran only on API 37. It accepted repeat imports,
  verified exported bytes and rejected a one-byte change. The actual
  Transcriber installed as a user app was correctly distinguished from
  a system installation. The arm64 dialer could not install on x86-64.
- The separately selected API 37 reboot fixture enabled monitoring with
  root requests paused. After reboot the final build received the event and
  saved the missing-dialer result about 75 seconds into boot. Notifications
  were blocked at that point. Granting notification access and resuming Vox
  posted the pending issue. Repeat checks and cancellation were tested.
- An unprivileged Android shell fixture exercised the pinned helper with
  redirected paths and simulated package, role and permission commands.
  A single missing grant produced one simulated write and none on repeat.
  Failed, empty and other-app role results blocked the action.

Physical acceptance remains open. On an authorized installation verify a
real reboot, representative root update, mount and permission recovery.
Use a consenting caller to check manual and automatic screening, takeover
audio, both sides of a transcript and a local summary if configured. No
physical phone, production root manager or model was used for these checks.

# Taildrop files in Vox Automation

## Compare upload speeds on 0.10.0-alpha5

Use the same local file, phone, destination and Wi-Fi connection. Leave the
standalone VPN off throughout a Vox send. Test once with **Test RACK recovery
for this batch** off, then start a new share with it on. Each send is explicit.
Wait for a final outcome before changing VPNs. Compare with the standalone app
separately. A repeated share may produce another copy on the destination.

* **Prep** includes any staging required for temporary URI access. **Send**
  covers the native Taildrop call, including resume negotiation and response.
  Speed is decimal MB/s from bytes read by the native sender, sampled during
  upload. The final average includes response time. Resume checks and buffering
  can make this differ from throughput on the wire. The final outcome is separate.
* Route samples use only the chosen peer. **Direct**, **Peer relay** and
  **DERP relay** describe the path reported by Tailscale. **Route unknown**
  means the path was unavailable. A change between known routes is indicated.
  The last sample cannot rule out short changes between samples.
* **Vox TCP retransmissions** is the change in the embedded node's TCP counter
  over that interval. Other Vox connections can contribute. This cannot by
  itself prove actual loss. Missing counters show as unavailable.
* Standard mode retains upstream recovery. RACK is an experiment for reordered
  packets and can stall under burst loss. It applies to new TCP connections
  opened by Vox while the file is being sent. Existing connections keep their
  negotiated settings. After the trial, new connections use standard recovery.
  Retrying the same item retains its choice. New shares default to standard.
  No setting changes in the Android Tailscale app.
* Speed, durations, route categories, mode and counters remain in the existing
  encrypted transfer record. The readings add no addresses or file contents.

Vox uses one persistent, private embedded Tailscale node. Android's VPN slot and
the standalone Tailscale app are not required on either Vox phone. Ordinary
internet access is required; Tailscale coordination and encrypted relay fallback
may be used. Another active Android VPN can still restrict that underlying access.
Embedded transport requires Android 8/API 26 or newer; older supported Vox
installations retain their unrelated automation features.

## Enroll and receive

1. Update Vox in place with its existing signing identity. Open shared Tailscale
   setup and enroll through the system browser. Wait for connected status;
   displaying a login URL is not completed enrollment.
2. Use your personal, untagged Tailscale user on the sending and receiving nodes.
   Enable **Send Files** in the tailnet's settings if necessary. Arbitrary tailnet
   membership is not sufficient; tagged or different-user devices are outside the
   ordinary same-user Taildrop setup. Notification pairing does not grant Taildrop
   permission and is not required for standard file senders.
3. Give Vox recognizable node names, for example `vox-red-magic` and
   `vox-pixel-fold`. They are separate from any standalone Tailscale node already
   on the same physical phone.
4. Under **Files via Taildrop**, open **Incoming destination**. Choose a folder
   with the Android folder picker, or deliberately choose the private Vox inbox.
   A folder must still exist, support creation, and retain read/write access.
5. Turn **Receive files via Taildrop** on independently on either phone. It works
   in either notification role and with notification forwarding off.
6. From an eligible normal Tailscale client, select the Vox node's name and send
   a nonsensitive file. The receiving phone's standalone Tailscale VPN may be off
   or the standalone application may be absent.

The incoming peer API enforces upstream Taildrop eligibility and its receive gate.
Off rejects new and resumed incoming requests and cancels active reception at a
safe I/O boundary. A transfer already durably received remains received and can
finish its local save. Off does not log out the node, delete files, stop an
outgoing send, or change notification forwarding.

Files first arrive in a durable private native spool. A successful sender receipt
means that spool receipt and its transfer record succeeded. It does not mean a
subsequent Android document-provider save succeeded, or that anyone opened the
file. History distinguishes received, waiting to save, saving, and saved. A failed
save retains the completed private data and offers **Retry save** and **Save
elsewhere**. Open, Share, and Send via Taildrop are explicit user actions; nothing
is executed, extracted, installed, synchronized, or automatically forwarded.

After a file is saved, tapping its **Vox received a file** notification opens
Android's **Open with** app picker for that exact file. Choose a compatible app
to view it. This works for both the private Vox inbox and a selected destination
folder, and grants the chosen app read access to that file.

Each received transfer has its own generation. Folder exports add a short unique
`(Vox ...)` suffix before the extension so repeated intentional sends remain
separate and existing user documents are not overwritten. The destination URI is
journaled before writing. A crash between provider creation and journaling its
URI cannot be resolved atomically across Android and Vox: Vox preserves its
private copy, reports interrupted creation, and requires **Save elsewhere**.
Check the previous folder for an incomplete copy. An ordinary interrupted write
with a recorded URI retries that same Vox-created output rather than blindly
creating duplicates. Changing the default folder affects new incoming transfers;
an existing item's destination changes only through its own Save elsewhere action.

After a successful export and durable bookkeeping, Vox releases its private
duplicate and uses the chosen document for Open/Share/Send onward. Files explicitly
kept in the private inbox stay inside Vox until deliberately saved elsewhere;
uninstalling Vox removes them. Clearing outgoing history does not delete originals,
received private files, or exported user documents.

## Send from Share or inside Vox

1. In a gallery or file manager, select one or more files and use
   **Share → Vox — Send via Taildrop**. Alternatively select **Send files** in Vox
   and choose files with Android's document picker.
2. Review filenames. Choose an **eligible Taildrop device**. This list comes from
   Tailscale's file-target API and includes normal Tailscale recipients; it is
   independent of the notification destination and pairing.
3. Press **Send** explicitly. Opening a share intent never transmits automatically.
   Sign in through Vox's shared setup first if prompted. Neither background switch
   needs to be enabled; enrollment does not change either switch.
4. View per-file preparation, byte progress, accepted/failure outcomes, and Cancel
   in the review screen or transfer history. Unknown lengths use indeterminate
   progress. Preparing a local copy and recipient acceptance are separate stages.
5. Retry only failed files. An uncertain outcome warns that the recipient may
   already have accepted a copy. Check there before choosing Retry anyway.

Use this flow with a stock Tailscale recipient and with either receiving Vox phone.
The sender's standalone Tailscale VPN may be off or its app absent. A stock
recipient needs its usual Tailscale connection and file-receiving support. A Vox
recipient additionally needs its independent receiving switch and usable storage.
Discovery is not proof that a transfer will succeed.

Manual sending temporarily acquires the same enrolled node and releases its demand
after completion, cancellation, or failure. If notification forwarding and receiving
are both off and no other temporary work needs it, the node disconnects afterward.
It retains enrollment. Incoming reception stays gated off throughout a send-only
session. Toggling either persistent feature or changing notification role/pairing
does not retarget or cancel that outgoing batch. Android force-stop or Task Manager
termination can stop the entire app; it is broader than Vox's per-transfer Cancel.

## Source access, limits, and recovery

- At most 32 distinct file URIs per submitted batch. Duplicate ClipData and
  EXTRA_STREAM references within one share are normalized; later intentional
  shares are new transfers. Text-only/link shares and arbitrary filesystem paths
  are unsupported.
- Content is streamed through read-only descriptors with 64 KiB buffers, never a
  whole-file Java/Go byte array. Original files are never modified or deleted.
- Persistable read grants are taken only when actually offered by the provider
  and intent. UIDT jobs explicitly receive legitimate source URI grants through
  JobInfo ClipData; the older finite foreground-service fallback receives the
  grants on its start Intent. Nonpersistent sources are staged privately while
  access is valid. Saving a URI string alone is not durable file access.
- Unknown lengths, zero-byte files, cloud/nonseekable providers, and absent size
  metadata are supported subject to provider access and space. A detectable source
  size change requires reselection. Vox does not promise detection of all same-size
  content changes in external providers.
- The combined private incoming spool/partials, private inbox, and outgoing staging
  budget is 2 GiB with a 256 MiB free-space reserve. Native receiving also has its
  documented per-file cap. Temporary duplication while materializing/exporting
  needs additional room within those limits; a maximum-size file is not guaranteed
  to fit a nearly full budget. No unmetered-network restriction is imposed.
- One outgoing batch streams at a time; notifications and incoming handling use
  separate executors. A stalled send stops after three minutes without progress;
  the pinned native send is bounded to 30 minutes and Android may stop it sooner.
- Android 14+ uses user-initiated data-transfer jobs scheduled by the visible Send
  action, with required progress notifications. Android 8–13 uses a finite dataSync
  foreground service. Neither path is a permanent synchronization service or wake
  lock. Ordinary screen-off operation remains subject to OS and vendor behavior.
- A confirmed member of a multi-file batch is preserved; retrying another member
  cannot silently resend it. Native send completion uncertainty or process death
  while sending is recorded as uncertain and never automatically retransmitted.
  A new explicit Retry keeps the file and target identities while creating an
  independent batch execution. Revoked or temporary source access may require
  reselection. Byte resume is only what the pinned upstream protocol supports;
  Vox does not invent exactly-once file delivery or arbitrary-source resume.
- Failed/canceled outgoing staging and abandoned partial copies expire after seven
  days. Finished outgoing/exported incoming history lasts 30 days with a 1,000-record
  admission limit; when full, clear finished records before accepting more. Private
  inbox records remain necessary to access those user files. Confirmed outgoing
  staging is removed promptly. Completed unsaved incoming
  files do not expire with notification history. Retry records do not keep a node
  connected indefinitely.
- Node keys, encrypted transfer records, source URI metadata, and private staging
  are excluded from automatic backup/device transfer. Loss of the established
  Keystore key requires explicit recovery; Vox preserves inaccessible records and
  does not silently recreate identities or discard queues.

## Troubleshooting

No targets: finish interactive enrollment, check the personal same-user/untagged
configuration and Send Files setting, and refresh eligible devices. The notification
peer picker and pairing do not supply Taildrop permission. A timeout alone does not
establish policy denial or disabled receiving.

Incoming unavailable: check the receiving switch, folder permission/provider,
combined private budget, and free reserve. Choose a different folder or private
inbox. An unavailable save destination never turns a partial upload into a saved
file. Notification permission denial can hide progress/completion notifications;
durable receipt and history remain available.

Sending failed: check source readability, cloud-provider availability, recipient
connection/eligibility, and enrollment. An expired grant requires reselection.
For an uncertain outcome, inspect the recipient before retrying. Cancel cannot
recall a file already accepted there.

There is no offline cloud inbox. A force-stopped receiver cannot be awakened by an
incoming packet; reopen Vox. Overnight deep Doze can delay delivery and no permanent
wake lock or global Doze bypass is used. Native stack details belong in sanitized
diagnostics, which must not include source URIs, filenames, file contents, pairing
credentials, or login URLs.

## Validation record and manual interoperability checklist

The host has Android SDK 36, JBR 21, NDK 28.2, and an API 36 x86_64 image. Initial
inspection found no attached phone. A separate isolated emulator was subsequently
created for the real JNI startup and Android storage tests; all 28 instrumentation
tests passed. See the [0.3.0 verification record](verification-0.3.0.md).
Stock Taildrop interoperability, actual phone latency/battery, VPN coexistence,
and vendor screen-off/Doze behavior have **not** been established by host tests.
Build/test results and native toolchain versions are recorded with the delivered
artifact rather than inferred here.

On each real phone, use nonsensitive fixtures and record platform/version,
standalone Tailscale app absent/VPN off, source and destination SHA-256, and outcomes:

1. Discover `vox-red-magic` and `vox-pixel-fold` from an eligible stock client;
   transfer a small file and a large file to each, in both notification roles.
   An eligible unpaired file sender must work and must still fail notification
   injection. State which stock desktop/mobile senders were actually tested.
2. Exercise all four notification/receiving switch combinations. During a manual
   outgoing send with both off, attempt a real stock inbound transfer and resume:
   both must be rejected. Finish/cancel the send and confirm connection release.
   Repeat with notification delivery active and with receiving enabled.
3. Share single/multiple fixtures from a gallery and file manager, use the in-app
   picker, rotate, cold launch, deliver a new Share intent, and send to both a stock
   recipient and a Vox recipient. Opening review must not send. Check zero-byte,
   unknown-length/cloud sources, source removal, revoked grants, and full storage.
4. Interrupt Wi-Fi/cellular and kill/restart the process during staging, upload,
   native receipt, and destination writing. Check no incomplete file is saved,
   accepted members are not blindly resent, unknown outcomes warn before Retry,
   and the retained private received copy supports recovery after a save failure.
5. Disable receiving during an actual upload: admission closes and the active
   incoming stream stops without canceling an outgoing transfer or notifications.
   Already completed receipts can finish saving. Test duplicate names and repeated
   intentional sends, a changed folder, revoked destination grant, and incomplete
   provider creation. Clearing history/Off must not erase user files.
6. Verify bounded memory and continued notification delivery during a large file.
   Check active Android VPN coexistence and ordinary screen-off behavior. Report
   deep Doze/hardware outcomes separately from compilation, hashes, and installation.

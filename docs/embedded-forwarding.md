# Notification forwarding over embedded Tailscale

Vox 0.3.0 replaces carrier-SMS forwarding with private device-to-device notification
delivery. Each installation has its own persistent Tailscale identity, separate from
any standalone Tailscale app on that phone. Vox never requests the Android VPN slot.
Its sockets use the phone's normal connection and any applicable VPN restrictions.
Tailscale coordination and encrypted relays can be used; direct peer-to-peer delivery
is not guaranteed.

The same APK supports either notification role. Notification forwarding and Taildrop
reception have independent switches. Manual Taildrop sending is available with both
switches Off. New networking features require Android 8 or later; existing unrelated
Vox features retain the application's Android 6 minimum.

## Pair devices (0.5.4)

Pairing now uses a device picker and approval notification. No invitation needs to
be copied, and there is no manual completion step. Either role may start pairing.
Existing approved pairs remain usable after updating.

1. Update both phones using the same signature-compatible APK. Do not uninstall or
   import the other phone's settings. Existing RedMagic hardware settings stay local.
2. On each phone, choose a recognizable Vox device name, such as `vox-red-magic` and
   `vox-pixel-fold`. Use **Sign in / connection status**, open the Tailscale browser
   sign-in page, and authorize each Vox node under your personal Tailscale user.
   A sign-in URL alone does not mean authorization completed; wait for Connected.
3. On Red Magic choose notification **Sender**. On Pixel Fold choose **Receiver**.
   Phone model never selects or locks either role.
4. Keep Vox open on the other device during setup, or enable notification
   forwarding there to keep its connection available. Allow **Device pairing
   requests** notifications on that device. Opening Vox with a selected role
   starts a temporary ten-minute setup connection even with forwarding Off.
5. On either phone tap **Choose Tailscale device and pair**, then select the other
   phone. All visible tailnet devices appear, with online/offline status. The
   selected device must run this Vox version with the opposite role. The
   standalone `pixel-fold` node is a separate installation from `vox-pixel-fold`;
   selecting a standalone node cannot deliver an approval notification to Vox.
   Unavailable, older, and wrong-role targets produce an explanation.
6. On the selected phone tap the **Vox device pairing request** notification,
   check the verified Tailscale name, StableID, and roles, then tap **Approve**.
   The requesting phone finishes automatically and shows **Paired with…**.
   If alerts are blocked, open Vox and tap **Review device pairing request**.
   Requests expire after ten minutes; **Reject** declines the request and
   **Cancel waiting pairing request** stops the requester's local attempt.
   Pairing is separate from Tailscale enrollment and Taildrop eligibility, and
   does not automatically enable forwarding or broaden source-app rules.
7. On Red Magic explicitly select source apps and configure an enabled default rule
   or app-specific rules. Set allowed days and hours; equal start/end means all day.
   **All day, every day** is an explicit choice, not an automatically enabled rule.
   Existing imported **Do not forward** settings remain exclusion windows.
8. Grant notification-listener access on the Sender. Grant notification-posting
   permission/channels on the Receiver. Receiver-only operation does not need
   notification-listener access. Enable notification forwarding on both phones.
9. On Sender tap **Send test notification**. Vox confirms the exact event's
   durable receipt and makes one status-only query for Android posting or a
   blocking reason. Posting pending/unconfirmed is separate from saved, and
   Android posting does not prove the alert was seen or heard. On Receiver,
   **Check receiver readiness** inspects local pairing, forwarding and posting
   permission/channel state; it does not contact the Sender or prove delivery.
   Then post a nonsensitive notification from a selected app during an allowed
   window. Check another Wi-Fi network and cellular separately.

Configuration remains editable while Off. Temporary setup uses the same node and
expires after ten minutes. When no enabled feature, setup session, or active manual
transfer needs it, the node disconnects while preserving enrollment and settings.
Do not force-stop Vox if you expect receiving: Android force-stop requires reopening.

Direct approval requests are bound to the socket's WhoIs-authenticated StableID,
the installation identities, chosen roles, local node identity, and an exact
request ID. A random 256-bit temporary credential remains in encrypted private
storage and travels only over that verified tailnet connection. Duplicate
requests do not create repeated approval prompts. Stale notification actions,
identity/role changes, expired requests, and unapproved requests cannot complete
pairing. A previous pairing is replaced only after approval; its unsent events
are canceled instead of redirected to the new device.

## Rules, capture, and delivery

- Source apps default empty. Schedules use the Sender's timezone and observation
  time, with weekday anchoring to the start of overnight intervals. App-controlled
  notification timestamps do not establish eligibility.
- Include/exclude filters are case-insensitive literal text matches. Existing Work
  exclusions retain their combined day/time/location meaning and fail closed when
  required Work presence is unknown.
- A notification observed outside its rule is not queued when the schedule opens.
  Matching events are saved before an immediate send attempt. Retries normally wait
  for allowed delivery windows; finishing outside them requires an explicit option.
- The app compares meaningful content and observed MessagingStyle entries rather
  than globally deduplicating message bodies. Reconnect/setup snapshots become a
  baseline. Two truly indistinguishable app snapshots cannot reliably reveal a new
  message; Android redaction and missing notification previews cannot be bypassed.
- Receiver mode never forwards its own notifications. Vox status, received-item,
  transfer, and test notifications are excluded from normal source capture.
- Disabling a feature/rule, changing role/destination, or revoking pairing cancels
  affected unsent events. They are never redirected or resurrected by re-enabling.
  A request already accepted remotely cannot be recalled. An interrupted request
  can have an uncertain outcome; retries retain the event ID.
- Unique accepted message events remain in history even when revisions arrive in
  reverse order. Current display state and removal tombstones prevent older updates
  from restoring stale notifications. Dismissal does not erase durable history.
- Ringing-like state expires after 60 seconds. Notification removal alone never
  proves a call was answered, missed, or ended. There is no call audio, remote reply,
  SMS database backfill, or remote notification action execution.

Ordinary events expire after 24 hours. The outbox permits 5,000 events or 16 MiB;
terminal history is bounded to seven days, 10,000 records, and 32 MiB. Separate
deduplication/tombstone information lasts eight days. A full queue is visible and
does not silently evict pending events. History supports deliberate retry/cancel;
expired calls and canceled events are not replayed.

**Received** means the Receiver committed the event. **Posted** means submission to
Android's notification manager, not proof someone saw/heard/read it. Blocked
permissions/channels are recorded without making the Sender resend forever. Crash
recovery is quiet; database commit and Android alerting cannot be one transaction.

## Tailnet policy

Notification traffic uses only the selected Receiver's tailnet TCP port **8765**.
For a restricted tailnet, add a narrow grant using your actual two Vox node addresses.
For example, these documentation-only addresses must be replaced:

```json
{
  "hosts": {
    "vox-sender": "100.100.20.10",
    "vox-receiver": "100.100.20.11"
  },
  "grants": [
    { "src": ["vox-sender"], "dst": ["vox-receiver"], "ip": ["tcp:8765"] }
  ]
}
```

Merge this into the existing policy; do not replace unrelated grants. Tailnet access
does not authorize notification injection: Vox additionally verifies both node and
installation identities and its revocable pairing credential. No public port,
Funnel, public certificate, or admin API token is required. Taildrop uses its upstream
authorization; notification-port grants do not substitute for Send Files eligibility.

## Migration and private data

Upgrade archives legacy SMS batches/status/settings as retired local records. Only
the selected-app list and compatible exclusion settings become an inactive draft.
Phone numbers, carrier SMS/RCS, missed-call and battery source switches are not
Tailscale destinations or new notification sources. Neither new background feature
is automatically enabled. Legacy receivers are disabled and all SMS send paths are
retired, including stale callbacks.

Portable settings schema 4 retains older imports and exports nonsecret rule/display
configuration. Node identities, pairing, queues, file records, URI grants and staging
never export. Settings import disables the new background features. Do not copy
private application directories between phones: that could duplicate identities.

Sensitive records and node state use Keystore-backed authenticated encryption and
atomic/transactional private storage, excluded from cloud backup/device transfer.
Files use private Android storage and upstream partial-file semantics before explicit
export. A locked or missing established key is an error, not permission to create a
new identity. Unlock/reopen first; unrecoverable credentials require explicit recovery
and re-enrollment/re-pairing. Native key material still exists in process memory.

Optional Tailscale client diagnostic uploads are omitted in the native build.
Diagnostics show versions, states, IDs and sanitized failure categories; never copy
authentication URLs, pairing credentials, message contents, filenames or source URIs
into logs or issue reports. Open-source notices ship in the APK assets.

## Troubleshooting and device checks

- **Sign-in required:** finish browser authorization, refresh status, and check whether
  authorization was expired/revoked. Keep Vox's node distinct from the standalone app.
- **Peer unavailable:** refresh local peers, check the Receiver is enabled/running and
  port policy permits access. A timeout alone cannot distinguish policy denial,
  offline state, or disabled reception.
- **Setup required:** select the role, pair, select source apps, enable a rule/schedule,
  and grant only the permissions needed by that role.
- **Saved but no alert:** check Receiver posting permission, channel importance and DND.
- **Deferred/failed queue:** inspect expiry, allowed windows, Work presence, pairing and
  connection. Retry only eligible failures; destination changes never retarget them.
- **Background stopped:** reopen Vox and inspect its visible private-connection status.
  Battery exemption may improve vendor behavior. Deep-Doze delays are expected;
  no permanent wake lock or global Doze changes are used.

Use synthetic notifications and nonsensitive files for validation. Measure observed
latency under ordinary screen-off use, Wi-Fi/cellular transitions, and any other
active Android VPN. Verify that VPN stays active. Emulator/host tests cannot prove
phone firmware, overnight Doze behavior, carrier behavior, or stock-client Taildrop
interoperability. Consult the build's validation record for checks actually performed.

See [Taildrop sending and receiving](taildrop.md), [native build details](../native/README.md),
[Tailscale grants](https://tailscale.com/docs/features/access-control/grants), and
[Android notification restrictions](https://developer.android.com/about/versions/15/behavior-changes-all).

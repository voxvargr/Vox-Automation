# Tailscale advisory update checker

Vox 0.4.5/code 11 checks the official stable Tailscale release metadata at
`https://pkgs.tailscale.com/stable/?mode=json`. It compares the core `Version`
against the actual bundled version copied from the native source-build
`versions.json` into the APK. No second Tailscale version pin is maintained.
The existing bundled transport is unchanged by this feature.

A daily inexact **non-wakeup** `ELAPSED_REALTIME` alarm offers a check after the
phone is already awake. Doze, battery saver, vendor restrictions, no validated
internet connection, and force-stop can delay it. Opening/resuming Vox offers
another opportunity. Reboot/package-start scheduling is restored when Android
starts the existing application/boot receiver. There is no precise daily-time
guarantee, exact alarm, idle bypass, foreground service, held wake lock, or
continuous polling for this checker. The embedded node is not started for it.
Android 6/7 skip the check because the embedded component requires Android 8+.

One connected attempt is durably claimed per rolling 24 hours, including failed
requests; offline opportunities do not consume an attempt. A backwards wall
clock correction allows a fresh check so an old future timestamp cannot block
checks indefinitely. Concurrent callbacks share one admission gate. HTTP uses
TLS to the fixed official URL, rejects redirects and non-200 responses, allows
at most 64 KiB, sets 2.5-second connect/read timeouts, and imposes a six-second
body-read deadline. A separate nine-second cancellation guard releases a
broadcast callback and requests connection closure even if platform DNS/TLS
outlasts socket timeouts; another request cannot pile up behind that worker.
No app or phone data is included in the request.

Only a strictly newer stable release produces a **Component updates** notice.
Equal/older releases, malformed/development/prerelease metadata, and errors stay
quiet. A durable highest-announced version prevents daily reminders, including
after dismissing the notice or restarting Vox. Android notification permission,
the global app notification setting, and channel controls are respected. If
posting is blocked, the available version stays cached and a later opportunity
can notify after posting is allowed without repeating the network request.
The advisory uses its own event identity and does not change ongoing service or
transfer notification ownership.

Tap the notice to open the official Tailscale changelog. Updating the embedded
component requires a separately built Vox APK and review of its pinned adapter;
this checker installs neither Tailscale nor an APK. Advisory attempt/cache/notice
state stays in installation-local preferences, outside portable settings exports.
As with other Android notifications, a crash between system posting and saving
the announcement marker is not a cross-process exactly-once delivery guarantee.

The implementation has JVM policy/response-limit tests and isolated Android
framework tests for durable admission, error/offline behavior, duplicate
suppression, concurrent opportunities, blocked notifications/recovery, packaged
version metadata, and actual alarm registration/receiver privacy. Results and
remaining physical-device gates are in the [0.4.5 verification record](verification-0.4.5.md).

Primary contracts:

- [Tailscale's release metadata consumer and schema](https://github.com/tailscale/tailscale/blob/main/clientupdate/clientupdate.go)
- [Official stable packages](https://pkgs.tailscale.com/stable/)
- [Android inexact and non-wakeup alarms](https://developer.android.com/develop/background-work/services/alarms)
- [Android notification permission](https://developer.android.com/develop/ui/views/notifications/notification-permission)

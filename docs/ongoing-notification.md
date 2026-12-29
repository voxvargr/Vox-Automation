# One ongoing Vox status notification

Version 0.4.4/code 10 combines background status into one silent **Vox Automation**
notification. Cooling, RedMagic lights, VPN/Private DNS monitoring, private
connection status, finite location refreshes, and outgoing Taildrop transfers all
use notification ID 7043 and channel `vox_ongoing_activity` (**Ongoing activity**).
The expanded card lists currently active features and outgoing transfer progress.
Available transfer Cancel actions remain attached to that same card.

Open **Ongoing notification settings** in Vox to control that category in Android.
Turn off **Ongoing activity** there to hide its notification shade entry. Keep
Vox's other categories enabled for forwarded notifications, received-file alerts,
and dashcam reminders; these events retain their own behavior and identities.
The Android setting is per installation and is not part of portable settings.
Older Android/OEM settings pages may expose fewer category controls.

Root is not required for consolidation or Android's category controls. Android
still requires each foreground service to supply an internal notification, even
when the user blocks its category. Android may also show the app in **Active
apps**. This change does not modify system services, revoke Vox's global posting
permission, introduce a privileged daemon, or weaken the existing foreground
service types and lifecycle.

## Ownership and cleanup

`OngoingNotification` owns the aggregate. Each foreground service attaches its
own instance and removes it during teardown. The two-argument `startForeground`
retains the service's manifest type. Stopping one service updates the aggregate;
the final owner clears the card. Repeated status updates cannot create new
owners or additional cards. Ordinary updates are coalesced to at most two per
second; foreground promotion and initial job association still happen promptly.

Version 0.8.2 skips unchanged plain status and a coalesced change back to already
submitted content. Foreground promotion remains mandatory, and the refresh after
an asynchronous job association still runs. Transfer-bearing cards retain all
progress/action updates. Re-enabling this category or app notifications refreshes
current status through Android's settings-change events, without a polling loop.
See the [battery audit](../BATTERY_OPTIMIZATION_AUDIT.md) for tests and limits.

Android 14+ user-initiated transfer jobs share the same ID and use
`JOB_END_NOTIFICATION_POLICY_DETACH`. Android's automatic job removal otherwise
does not account for foreground-service owners. Foreground services also detach
when other owners remain. Job keys use the service instance and job ID:
`onStopJob` receives a fresh Parcelable, while worker updates/completion must
match the original run's parameters to avoid finishing a replacement run.

Job notification messages and completion are asynchronous. A fresh aggregate
publication follows initial job association. The final owner attempts immediate
removal plus four finite, generation-guarded retries within three seconds,
because Android temporarily rejects cancellation while a UIDT flag remains.
New work invalidates old cleanup attempts. There is no continuing notification
watcher or root helper. On a subsequent process start, unused detached status is
also cleared. A process killed before detached-job cleanup can leave a stale
card until the process restarts; no cleanup is promised while that process is
dead. Reboot, forced stops, OEM notification behavior, and physical firmware
acceptance are separate checks.

Relevant platform contracts:

- [Foreground-service notification requirements](https://developer.android.com/develop/ui/compose/notifications/notification-permission)
- [Notification channel controls](https://developer.android.com/develop/ui/compose/notifications/channels)
- [JobService notification ownership and policies](https://developer.android.com/reference/android/app/job/JobService#setNotification(android.app.job.JobParameters,int,android.app.Notification,int))
- [AOSP shared foreground notification handling](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/am/ActiveServices.java)

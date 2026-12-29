# Pixel light controls (0.7.1)

Vox requires Android 12/API 31 or newer. The optional rear-ring controller needs
Android 17/API 37 and a verified eight-light RGB application ring with firmware
animation support. It starts Off and does not depend on notification forwarding
role, RedMagic controls, or the Android VPN slot.

## Setup and physical acceptance

1. Open **Pixel light controls**, choose Root or Shizuku, and explicitly grant that
   access. Start Shizuku separately if selected. Vox does not switch access methods
   after a failure and does not provide Wireless ADB pairing.
2. **Check support** reads capabilities and existing Google HiLight switches. It
   does not open a light session or change settings. The ring is ordered by physical
   ordinal, never by an assumed light ID.
3. With persistent Pixel controls Off, test the selected pattern, LED order folded
   and unfolded, and helper exit. The latter deliberately kills only Vox's dedicated
   light helper during a finite effect. Observe that the ring goes dark within five
   seconds. Normal test expiry leaves a 30-second observation window before cleanup;
   pressing Stop performs immediate cleanup and does not prove natural expiry.
4. **Accept tested hardware** records only the checks the user says they observed.
   It is bound to firmware fingerprint, Android user/app UID, access method, actual
   helper UID, and ring capabilities. This is user-reported evidence, not an automatic
   optical measurement. Persistent modes remain unavailable without that record.
5. Enable the master. Review Google's supported call/message/Gemini light switches
   before Vox temporarily disables them. Stop other ring-control apps. Unknown
   stock settings are shown as unknown, never created or assumed disabled.

Disabling stops Vox's effect and attempts to restore its still-owned Google
switches. Restore also disables Vox. Each setting is compared independently;
externally changed or failed keys retain recovery information while eligible
keys restore. Build/access changes require resolving the original recovery record.
No other process's light sessions are closed.

## Controls

**Ambient lighting** is an optional background look, independent of the selected
notification apps. Enable it to keep a steady or animated ring between events.
Notifications, calls and other enabled indicators take priority; their finite
effects can queue the ambient loop in hardware so the baseline returns without
keeping the CPU awake. Removing an alert also restores ambient immediately.
Ambient has its own color/pattern/speed and screen/quiet-hours/DND choices. Its
brightness starts at 90 and is limited to 90 by software. While the phone is
screen-off, locked or dozing, it drops by 10 percentage points per completed hour:
90, 80, 70, 60, 50, 40, 30, then 25. Using the unlocked phone resets this idle
timer and restores the selected starting brightness. An explicit setting below
25 stays lower. These are commanded color levels, not measured optical or power
percentages or a manufacturer-certified thermal limit. The main master,
pause, Battery Saver, camera and selected posture/pocket guards still apply.
While unplugged, ambient also shares the configured low-battery cutoff (15% by
default); the current settings label describes this as a notification-light cutoff.
Ambient starts Off after upgrading older settings.

The section contains 33 original looks, brightness/speed and color choices,
icon/wallpaper palettes, a custom hex picker, rainbow, and an on-screen scrubbed
preview. Twinkle, Meter and Glitch are deterministic repeating equivalents.
Notification modes are newest, cycling, split arcs, and one LED per app. Split
effects have independent appearance controls and an optional arrival announcement.

Choose notification apps explicitly. Text rules support case-insensitive exact or
contains matches. People/conversation rules require stable notification identity
scoped to the original app and Android profile. Optional contact rules/favourites
use contact identifiers and Contacts permission; matching labels never merge
people. Redacted/ambiguous caller identities use the unidentified default. Generic
incoming/missed-call lighting uses notifications without new phone/SMS permissions.

Settings cover global/per-rule quiet hours, weekdays, category/global pause,
scheduled resume, screen-off and face-down conditions, pocket suppression,
notification battery cutoff, Battery Saver, charging/full-charge/low-battery
indicators and DND glyphs/transition sweeps. Lower-priority indicator categories
can be reordered. Camera modes are mutually exclusive: ignore, rear-camera guard,
all-camera guard, or camera-use indication. Microphone and Gemini indicators start
Off. Missing camera-guard state blocks guard-dependent lighting.

The app reuses its existing notification listener and one shared ongoing status
card. Received forwarded alerts use the authenticated source-package metadata
after Android posting; delayed quiet recovery does not create new light alerts.
Lighting failures cannot change durable forwarding receipts or ACKs.

## Operating bounds and privacy

Ordinary alert commands have at most nine control points per LED, finite positive
iterations, no more than 60 seconds of actual playback, and a terminal opaque
black frame. Ambient is an explicit exception: a closed hardware loop with zero
iterations (continuous playback), at most nine points and RGB channels capped at
230 (90%). Stop replaces both the pending and active effect with finite black before
closing, so a queued ambient effect cannot restart after stopping. Effects
are cached and renewed by deadlines; there is no continuous CPU frame renderer,
per-frame root command, or permanent wake lock.

The conservative alert budget reserves at most five minutes per ten minutes
before submission, persists reservations, and never refunds uncertain playback.
Corrupt state or clock rollback causes a temporary rest. These are Vox operating
limits, not manufacturer-certified thermal limits. Continuous
ambient does not consume that alert budget or enter its periodic rest. Ambient
quiet/pause and hourly dimming boundaries use sparse Android wakeup alarms; without exact-alarm
access, their timing is best effort. A helper death permits one bounded reconnect.
Hardware-stop failures are reported as unconfirmed, rather than as successful dark.
New and upgraded light settings start at 90%, including existing per-app/rule
brightness overrides. Later custom brightness choices survive saves and imports.
Notification and other finite indicators drop 10 percentage points each 10 seconds
to 25%, without raising a deliberately lower starting level. Fresh notifications
restart their own fade; unchanged callbacks, cycling and ambient interruptions do
not restart an existing notification's age. Ambient idle age uses elapsed realtime
(including sleep); a full app-process restart or explicit disable starts a new
idle session because use while Vox was absent cannot be inferred. Hourly
dimming stops scheduling at the floor, and late callbacks catch up elapsed hours.
Sensors are registered only when selected conditions and
pending work need them. Actual Doze delivery and battery use require measurement.

Privileged Binder calls authenticate Vox's installed UID and session generation.
The helper receives effect parameters, not notification contents. Camera/microphone
observation uses privileged AppOps activity signals and does not record media.
Optional Gemini parsing reads a bounded Google-app-UID-filtered log stream,
discards raw lines, expires stale states, and stops/re-resolves on package changes.
Google-app updates can break that detector; unavailable is reported truthfully.

Settings schema 5 imports schemas 1-5. Exported choices never contain hardware
acceptance, permission grants, helper sessions, budgets or stock ownership; import
forces the master Off. Existing private export handling still applies to rule data.
Packaged dependency licenses are available from **Open-source licenses**.

Normal lighting requires an eligible trigger. Enabling the master with no apps
or rules selected does not create an idle glow; use Ambient for that. A physical
preview bypasses normal trigger selection and screen conditions. Diagnostics now
separate live screen/listener state, runtime/session snapshots and cached
capability checks, with selected-app counts and last effect results.

See [research provenance](pixel-light-research.md),
[original verification](verification-0.6.0.md), and
[ambient/live verification](verification-0.7.0.md).

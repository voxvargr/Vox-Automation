# Pixel rear-light research provenance

Read-only reference analysis preceded the original Vox implementation. Neither
reference app was installed, modified, unlocked or bundled with Vox. Decompiled
source/assets and downloaded analysis tools remain outside the source tree. The
proprietary AuraGlow implementation and GPL HiLight source were not copied into
the new Java implementation.

| Supplied artifact | Identity | SHA-256 |
| --- | --- | --- |
| HiLight Plus_1.3.0.apks | com.mwilky.hilight.plus, 1.3.0/code 25 | d970c70cdd412d9434057878337cb525c470bd290437a115f8bde101e129dfbc |
| AuraGlow_1.2.0.apks | app.llcloud.auraglow, 1.2.0/code 9 | aee78ef114f2a534ba17ed0f9f58b6708cc811a8cc05fd56e17665edaac1b98d |

HiLight source was inspected at
`ef8d6c892e56115fa9fe52e61fcc5124fe39190b` (2026-10-31). The older local
checkout was 1.2.4, so it was not treated as equivalent to the attached binary.
The pinned upstream retained a 1.3.0 version label while adding text rules absent
from the supplied APK. Decompiled methods were partially obfuscated and some
methods failed Java reconstruction; inventories combine readable code, resources,
models and official source, without claiming every reference behavior was tested.

Both apps reach Android's privileged `lights` service through
`ILightsManager`, application light type 10, Binder-owned sessions, and
`MultiLightEffect`/`ColorSequence`. The installed API-37 SDK was independently
inspected with javap to confirm public Light/builder method signatures.

Primary interface references:

- [Pinned HiLight backend](https://github.com/mwilky/hilight-plus/blob/ef8d6c892e56115fa9fe52e61fcc5124fe39190b/app/src/main/java/com/mwilky/hilight/plus/core/PixelLightsManager.kt)
- [Pinned effect/compiler investigation](https://github.com/mwilky/hilight-plus/blob/ef8d6c892e56115fa9fe52e61fcc5124fe39190b/app/src/main/java/com/mwilky/hilight/plus/core/RingEffect.kt)
- [Pinned call notification processing](https://github.com/mwilky/hilight-plus/blob/ef8d6c892e56115fa9fe52e61fcc5124fe39190b/app/src/main/java/com/mwilky/hilight/plus/telephony/IncomingCallProcessor.kt)
- [AuraGlow developer feature/changelog page](https://llcloud.app/auraglow/)
- [Light ordinal/capability documentation](https://developer.android.com/reference/android/hardware/lights/Light)
- [Finite light effects](https://developer.android.com/reference/android/hardware/lights/MultiLightEffect.Builder)
- [libsu RootService](https://github.com/topjohnwu/libsu/tree/6.0.0)
- [Shizuku API and user-service guide](https://github.com/RikkaApps/Shizuku-API)

The nine-control-point ceiling follows a reported Pixel HAL fixed-buffer crash,
not an assumption that all arbitrary devices accept larger sequences. Upstream
also reports that black states/session closure can fail to cancel a running
animation. Vox submits finite opaque-black effects and requires observed natural
expiry/helper-exit acceptance on each hardware profile.

AuraGlow's ten-minute 50% duty window and sustained dimming are software policies,
not measured manufacturer limits. Vox implements its own conservative rolling
reservation budget. Reference sender-name fallbacks could collide; Vox instead
requires stable/profile-scoped identity. Reference camera-unavailable callbacks
could confuse busy with disconnected/blocked hardware; Vox distinguishes a
conservative camera guard from privileged AppOps use indication.

Reference feature union: app/contact/text rules, calls/missed calls, newest/cycle/
split/per-LED pending modes, color/brightness/speed, 33 combined named looks,
battery/DND/Gemini/usage indications, posture/pocket and scheduling conditions,
pause/tile, preview/test, settings transfer and diagnostics. Wireless ADB pairing,
paid entitlements, accounts and analytics were outside the chosen Vox design.

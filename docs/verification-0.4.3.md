# Vox Automation 0.4.3 live-device repair

October 28, 2026. This records current source/build checks and the physical
checks performed on the user's two explicitly connected test phones. Earlier
0.4.x reports remain historical.

## Confirmed cause and repair

The Pixel and RedMagic both reported a loaded legacy display store with
`mDirty=true`. The original code rejected that whole-store flag before comparing
the relevant brightness record. A read-only experiment on each phone changed
only the captured dump string in process memory and reran the old predicate:
all three physical displays then passed complete curve/attribution comparison.
No Android flag or configuration was changed by that experiment.

`mDirty` also covers unrelated brightness scalar, HDR, color, connection,
resolution, and Wi-Fi display changes. Furthermore, the reviewed native
`saveIfNeeded()` clears it before asynchronous disk I/O finishes. It is neither
a per-curve ownership marker nor proof of durability. The repaired legacy path
requires exact, unique state fields and `mLoaded=true`, records dirty state as
information, and still requires the actual stored/native/in-memory curve,
attribution, user, display, global context, and metadata to agree.

Reviewed source:
[Android 17 LegacyPersistentDataStore](https://android.googlesource.com/platform/frameworks/base/+/94b4c163b7dfe5ce3607f7bb8456f9573f7de57d/services/core/java/com/android/server/display/LegacyPersistentDataStore.java).
Immediate pre-write comparisons, post-write configuration/ownership readback,
durable journals, and external-change preservation remain in place. The native
setter still has the documented non-atomic race; there is no new watcher or
persistent helper.

Unfolding the Pixel exposed another real case: the inner physical screen became
logical display 0, while the now-inactive outer screen became logical display 3.
The latter had a physical mapper with stale/default live configuration. The app
now keeps bounded, durable evidence that this exact physical screen's native
mapper was verified on the same build, adapter, and Android user/serial. An
inactive screen may use that compatibility evidence for stored operations only;
current XML/Binder/memory/owner checks remain mandatory. It cannot yield active
verification, override a known Simple/unknown/ambiguous mapper, or be reused for
another panel/build/user. Active screens still require current live evidence.

Diagnostics now identify individual service-comparison failures rather than
describing every failure as pending persistence. They contain bounded flags,
counts, lengths, and hashes for only the requested user/display, without raw
display dumps or unrelated users' contents.

## Shared artifact and preservation

- Package `dev.voxvargr.automation`, **0.4.3 / code 9**, debug.
- One universal APK for both phones; no model-based role/weight selection.
- Canonical: `app/build/outputs/apk/debug/app-debug.apk`.
- Delivery: `build/VoxAutomation-0.4.3-debug.apk`.
- Size: **90,146,334 bytes**.
- SHA-256: `d9f2b319af0edd338221acafd76f976fe63b537b771e63e0d361a085a8d3549c`.
- Certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.

Both initially installed APKs matched the known 0.4.2 hash before updating with
the same key. No uninstall/reset or identity migration was performed. The twelve
existing `enabled_*` feature switches on each phone and each phone's brightness
preferences were checked during the update. RedMagic's existing +10 curve and
metadata were preserved apart from the ownership transaction marker created
during the bounded test cycle.

## Fresh automated checks

- JBR 21, SDK/build tools 36, included Gradle wrapper; normal debug APK/test APK
  build, JVM tests, and lint passed.
- **94 JVM tests passed**, zero failures/errors.
- **31 isolated API 36 x86_64 instrumentation tests passed**, including the
  existing forwarding/file/real-JNI regression tests. No destructive fixture ran
  on either personal phone.
- **73 real-framework legacy-memory comparison checks**, **172 metadata/legacy
  XML/ABX checks**, and **155 v2 XML/ABX/memory checks** passed on the isolated
  emulator: 400 checks total. Fixture processes do not call display setters.
- Lint: **zero errors, 77 warnings**; no baseline or error suppression added.
- `apksigner` signature verification, 16 KiB APK alignment, and
  `git diff --check` passed.
- The real Go transport was unchanged/up to date. Historical pump/cooling and
  Go host-network tests were not rerun for this scoped Java repair.

## Physical evidence

**Google Pixel 11 Pro Fold:** Android 17 / API 37,
`google/yogi/yogi:17/CD1A.261005.003/16262255:user/release-keys`.
Actual UID 0 was confirmed through the app's existing KernelSU grant.

- A +20 application through Vox's own UI/journal verified the outer screen's
  live mapper and stored the inactive inner screen separately.
- Restore original returned both complete configuration fingerprints to their
  originals, including metadata and original per-display ownership semantics.
- After unfolding, the inner screen's +20 application obtained current live
  mapper verification. The inactive outer screen's +20 was stored using its own
  previous physical-mapper evidence. Logical IDs changed; physical IDs/baselines
  remained separate.

**RedMagic NX809J:** Android 16 / API 36,
`REDMAGIC/NX809J-UN/NX809J:16/BQ2A.250705.001-BP2A.250605.031.A3/20260408.075725:user/release-keys`.
Actual UID 0 was confirmed through the existing KernelSU grant.

- Its existing +10 adjustment obtained current live mapper verification.
- Repeating +10 through the UI was a no-op: the transaction stayed unchanged.
- Restore original matched the complete original configuration fingerprint.
- Reapplying +10 returned the same curve and metadata apart from the new
  transaction marker, with current live mapper verification.
- Subsequent work on RedMagic was restricted to the final shared APK update,
  as requested; no further RedMagic brightness tests were performed.

The user then folded and unlocked the Pixel. A fresh Check status through Vox
verified the outer screen's +20 with its current native mapper. Transaction IDs
were unchanged across the fold: this check did not rewrite/reapply either curve.
The inner screen correctly became inactive/pending. Both physical screens have
therefore obtained active native verification separately at +20, including the
unfolded-to-folded transition after the inactive-panel fix.

Final delivered states:

- **Pixel:** enabled, independent per-screen weights +20/+20; outer currently
  active/verified, inner inactive/pending. The +20 curves remain installed.
- **RedMagic:** enabled at its original +10; final shared APK installed, twelve
  existing feature switches preserved. No further UI or brightness action ran
  after the final update, as requested.
- The APK hashes on both phones match the single delivery hash above. Settings
  were preserved, and original snapshots/journals remain app-private.

Native learning/manual adjustment behavior over time,
controlled-light direction, overnight/reboot retention, physical 16 KiB
execution, and other OEM/build coverage are not established by these checks.

Physical reports are ignored under `build/brightness-physical-*`; no tailnet
addresses, pairing credentials, private settings exports, or raw unrelated
display-store contents are committed.

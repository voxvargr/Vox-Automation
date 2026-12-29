# Brightness compatibility and validation

This record describes the native adaptive-brightness implementation and its
evidence boundaries. A successful host test or APK build does not prove the
feature's behavior on a particular phone.

## Adapter contract

The finite root helper is packaged in the app's base DEX and invoked through
`app_process`. Requests and responses use a bounded, versioned JSON protocol.
The ordinary app UID does not receive a new privileged display permission.
The transport enforces an operation deadline; an uncertain mutation must be
reconciled against the durable journal before another mutation is attempted.
An app-owned private file lock serializes helpers across app-process crashes,
so a surviving helper finishes or times out before a replacement app process
can inspect state and consider another write.

The initial adapter attempts Android API 31 through 37; this version range is a
probe boundary, not a claim that every device in it supports mutation. It
requires per-display APIs and internal physical IDs beginning with `local:`.
The backend resolves the installed platform's `IDisplayManager` interface and
`Stub.asInterface` at runtime. It checks method signatures and types instead of
using Binder transaction numbers. Native curve submissions use per-display
physical unique IDs and the intended Android user's current ID and serial.
An unverified legacy/global adapter is not used as a foldable fallback.

Configuration capture supports an explicitly recognized AOSP metadata shape:
the lux/nits curve, description, package/category corrections, color sampling,
short-term model timeout, and lower/upper lux multipliers. A neutral reconstruction
must equal the complete captured configuration. Unknown instance fields,
unrecognized correction implementations, or a failed round trip prevent writes.
The backup is a versioned semantic representation, not a portable raw Parcel.

The policy is `gain = 2^(weight / 100)`, always derived from the saved unweighted
baseline. Negative weights require the actual native minimum curve, sampled at
the baseline coordinates using the platform spline implementation. A minimum
above a baseline node rejects dimming. Native configuration rejection remains
a failure; no guessed hardware ceiling, HBM override, or thermal bypass is used.

## Provenance and restoration

The backend reads relevant entries from Android's display-manager store through
an XML/ABX-aware parser and cross-checks the effective native configuration.
It does not edit, replace, chmod, or restore that system file.

Version 0.4.1 explicitly recognizes the independent `connection-preference`
scalar written by newer AOSP display stores. Unknown brightness structures
remain rejected; diagnostic failures now identify the sanitized tag path.
See [the compatibility repair and fresh checks](verification-0.4.1.md).

Version 0.4.2 also recognizes Android 17's independent integer `hdr-preference`
and its renamed legacy store. When the service activates version-2 persistence,
both stored formats and both scoped memory dumps must agree. Active-v2 original
default/null removal and unattributed original restoration remain unsupported
because the reviewed native serializer has no verified safe route for those
cases. See [Android 17 repair and fresh checks](verification-0.4.2.md).

Version 0.4.3 compares the relevant stored/native/in-memory entries even when the
legacy store has unrelated pending changes. That shared dirty flag does not
establish curve ownership or persistence. Inactive foldable panels can use prior
native-mapper evidence scoped to their physical ID and current build/user/adapter,
while retaining current ownership checks and pending live status. An active
screen always requires current live mapper verification. See the
[live-device repair and evidence](verification-0.4.3.md).

| Original provenance | Intended restore path |
| --- | --- |
| Explicit per-display override | Submit the complete saved original configuration and original stored package attribution for that display/user. |
| Default, with no global fallback | Remove Vox's per-display override and verify the native controller returns to its expected default. |
| Global fallback | Read-only: removing an override can select the live factory default even when a getter reports the global fallback. A separate verified reload route is required. |
| Unknown or inconsistent | Read-only until provenance and a reliable restoration route can be established. |

The system store is written asynchronously. Relevant stored entries are also
corroborated against the native service's in-memory persistence dump. An unknown
dump/store layout remains read-only. A stored/effective mismatch must be
treated as pending or unsupported rather than guessed away. There is also no
atomic compare-and-swap native setter: another component can change the state
between the immediate pre-write comparison and setter call. Post-write semantic
and ownership checks reduce this risk but cannot remove that race. A stable XML
read alone cannot mathematically prove that an equal-valued in-memory override
was not created concurrently.

Ownership comparisons include the relevant underlying global configuration and
its package attribution as well as the per-display configuration. Display mapping
is rediscovered during verification and checked again after the mapper dump;
a fold transition cannot be assumed to keep the same logical panel number.
If only the underlying fallback changes while Vox's complete per-display output,
package, and marker still match, Vox retains ownership and the recovery snapshot,
blocks further mutation, and reports restoration pending. It does not claim the
remaining override was released. A later status check can recognize restoration
of the original context without rewriting Android's configuration.

Writes are serialized and journaled before mutation. All target screens are
snapshotted before the first write. Partial failure restores only outputs that
still match the interrupted transaction; newer external state is preserved.
After a build/adapter/identity change, old serialized state is not blindly
replayed. Check status and inspect diagnostics before deciding recovery.

## Status evidence

| Status | Meaning |
| --- | --- |
| `ROOT_DENIED` | Actual root access could not be established. |
| `READABLE` | Read access exists; this alone does not prove mutation or restoration support. |
| `STORED` | Native configuration readback/storage was observed; active mapper proof is incomplete. |
| `ACTIVE_VERIFIED` | The implemented adapter obtained matching native configuration and active native mapper evidence. This is not a measured output-brightness claim. |
| `INACTIVE_PENDING` | The panel is inactive; live acceptance must be checked when it is active. |
| `CHANGED_EXTERNALLY` | Expected ownership/configuration no longer matches; automatic replacement or stale restoration stops. |
| `UNSUPPORTED` / `REJECTED` | A required compatibility gate failed or Android rejected the configuration. |
| `TIMEOUT` / `ERROR` | Completion was not established; a status check must reconcile any prepared transaction. |

`PhysicalMappingStrategy` is a promising implementation; merely finding its name
does not prove acceptance. AOSP's `SimpleMappingStrategy` ignores custom native
configurations and does not qualify. Complete semantic comparison is separate
from textual mapper corroboration; native `toString()` output is not the snapshot
or fingerprint format.

## Physical acceptance still required

No historical starter test, previous brightness dump, emulator result, or host
fixture establishes this feature's physical compatibility. On an intentionally
authorized rooted test phone, verify:

- Native readback and live mapper acceptance after one positive and one negative
  preference, with the expected direction under comparable lighting.
- Android still responds to ambient light after the helper exits; manual
  adjustment still works and is not repeatedly reset.
- Each foldable panel separately, including fold/unfold transitions and inactive
  stored-to-active verification.
- Disable, Neutral, and Restore original preserve all metadata and the original
  override/default semantics.
- Native minimum limits, rejected configurations, unavailable root, and helper
  timeout produce truthful status and recoverable state.
- A controlled external configuration change is preserved, and explicit adoption
  starts from that new unweighted baseline without compounding.
- App exit and reboot separately; report observed retention for that build.
- No continuing helper, new light listener, wake lock, foreground service,
  brightness polling loop, or repeated screen-on write is introduced.

The user's supplied Pixel Fold/Android 17 dump predates this implementation. It
shows native auto-brightness and a physical mapper, not successful native curve
weighting or restoration. The helper must probe the actual firmware again.

## Primary implementation references

- [DisplayManagerService](https://android.googlesource.com/platform/frameworks/base/+/master/services/core/java/com/android/server/display/DisplayManagerService.java)
- [BrightnessConfiguration](https://android.googlesource.com/platform/frameworks/base/+/master/core/java/android/hardware/display/BrightnessConfiguration.java)
- [PersistentDataStore](https://android.googlesource.com/platform/frameworks/base/+/master/services/core/java/com/android/server/display/PersistentDataStore.java)
- [BrightnessMappingStrategy](https://android.googlesource.com/platform/frameworks/base/+/master/services/core/java/com/android/server/display/BrightnessMappingStrategy.java)
- [DisplayPowerController](https://android.googlesource.com/platform/frameworks/base/+/master/services/core/java/com/android/server/display/DisplayPowerController.java)

These are source references, not a promise that every OEM or future Android build
has the same implementation. Fresh build/test results belong in the current
verification record and must remain distinct from this physical acceptance list.

# Vox Automation 0.4.2 Android 17 compatibility repair

Fresh local results, October 28, 2026. A user-supplied phone diagnostic now
identifies the exact rejected path:
`/display-manager-state/display-states/display/hdr-preference`.
This corrects the earlier assumption that `connection-preference` explained
that phone's rejection. Curve/metadata and native-minimum reads already worked;
the reported operation stopped during provenance inspection before mutation.

## Changes

Android 17 renamed the older display store to `LegacyPersistentDataStore` and
added integer `hdr-preference` siblings. The parser now accepts that known scalar
without changing it. Invalid/nested/overflowing values remain unsupported, and
changing HDR preference alone does not change brightness ownership or snapshots.

Pinned official source:
[LegacyPersistentDataStore.java](https://android.googlesource.com/platform/frameworks/base/+/94b4c163b7dfe5ce3607f7bb8456f9573f7de57d/services/core/java/com/android/server/display/LegacyPersistentDataStore.java),
tag declaration line 143, integer loading lines 1034-1036, saving lines 1062-1064.

The same Android 17 build can optionally use a new authoritative v2 store while
mirroring writes to the legacy store. The repair distinguishes exact dump
headers and reads the v2 format when the service reports it active. It requires
complete native configuration, attribution, per-user/display/global provenance,
both stored representations, and both scoped in-memory stores to agree.
Merely finding an old XML file or a readable curve does not enable mutations.

Reviewed pinned sources include
[PersistentDataStoreDelegate.java](https://android.googlesource.com/platform/frameworks/base/+/94b4c163b7dfe5ce3607f7bb8456f9573f7de57d/services/core/java/com/android/server/display/persistence/PersistentDataStoreDelegate.java),
[PersistentDataStore.java](https://android.googlesource.com/platform/frameworks/base/+/94b4c163b7dfe5ce3607f7bb8456f9573f7de57d/services/core/java/com/android/server/display/persistence/PersistentDataStore.java),
and its configuration serializer. Relevant official source copies remain ignored
under `build/hdr-*.java` for local inspection.

The reviewed v2 delegate wraps a null original configuration in a non-null
persistence object; its serializer dereferences that configuration and writes
package attribution unconditionally. Accordingly, active-v2 mutation support
requires an original explicit per-display override with nonempty attribution.
Default removal and unattributed-original restoration remain unsupported on
that path. Both initial and immediate pre-write checks enforce this. An existing
Vox override whose older snapshot becomes unsafe to restore stays owned and
recovery-pending; the coordinator does not claim it has been released.

Unknown legacy schema siblings are collected in a bounded `schemaIssues` array
(up to eight sanitized tag paths) before ownership interpretation. No attribute
or text values are included. This exposes multiple schema incompatibilities in
one read-only status check while retaining rejection of unknown structures.

## Fresh verification

- Normal Gradle debug APK/test APK build, unit tests, and lint passed using
  JBR 21, SDK/build tools 36, and the existing pinned native prerequisite.
- **84 JVM tests passed**, zero failures/errors. New cases cover exact legacy/v2
  dump selection, ambiguous/unknown ownership formats, v2 restore restrictions,
  and retaining an owned default-origin curve across an unsupported store change.
- Lint: **zero errors, 77 warnings**. No baseline or error suppression added.
- **31 instrumentation tests passed** on isolated `emulator-5582`, API 36 x86_64,
  with 4 KiB pages. These include the existing forwarding/file/JNI regressions.
- **172 real-framework metadata/legacy XML/ABX checks passed**, including HDR
  before/after ownership, legacy stores without HDR, malformed HDR, and reporting
  multiple unknown sibling paths without leaking values.
- **155 real-framework v2 XML/ABX/in-memory ownership checks passed**, covering
  explicit/default/global provenance, complete metadata, distinct users/panels,
  underlying globals, attributed owners, typed serials, absent native version
  attributes, dirty/unloaded/ambiguous stores, changed ownership, malformed
  structures, and unknown metadata rejection.
- An Android ICU regex difference caught during the v2 fixture was fixed before
  the final successful run. Both fixture entry points now pass on Android.
- Neither fixture invokes a display setter. They use synthetic in-memory XML,
  ABX, and dump data plus the actual framework configuration classes.
- Signature verification (v1/v2), 16 KiB APK alignment, and `git diff --check` passed.

The real Go transport was unchanged and its build prerequisite was up to date.
Historical pump/cooling and native host-network checks were not rerun for this
Java-only repair. No personal phone or TV was operated, installed, reset, or
enrolled. The disposable emulator was stopped afterward.

## Artifact

- Package `dev.voxvargr.automation`, **0.4.2 / code 8**, debug.
- Canonical APK: `app/build/outputs/apk/debug/app-debug.apk`.
- Versioned delivery: `build/VoxAutomation-0.4.2-debug.apk`.
- **90,142,588 bytes**.
- SHA-256: `a50a77608542bbc10de25c2d0977f82ef06ae5ad710751299a3f432965ed346c`.
- Certificate SHA-256:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.

This is the same local signing identity as 0.4.0 and 0.4.1. Install over the
previous local build, preserving data, then use **Check status**. Actual Android
17/KernelSU execution, native weighting, native learning, fold transitions, and
restoration still require the user's phone; emulator/source checks do not prove
them. A remaining unsupported status must retain its specific gate and recovery
state, rather than being bypassed to advertise compatibility.

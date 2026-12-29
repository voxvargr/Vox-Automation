# Flash-a-holic — 0.10.0-alpha1

Flash-a-holic opens from the final section below Places on the main screen.
It provides real local root backups, selective recovery and embedded Taildrop
sending. It is an alpha with explicit acceptance limits, not a claim of complete
Swift Backup replacement. The [original goal](requirements/FLASH_A_HOLIC_GOAL.txt)
and [accepted scope clarifications](requirements/FLASH_A_HOLIC_SCOPE_2026-12-29.md)
are retained.

The user prioritizes preserving unfamiliar ordinary files and the correct original
module installers. App-specific understanding and root-framework identification
are not prerequisites for capture. Non-restorable hardware/Keystore-bound state
is excluded from the migration requirement. Password encryption of the backup is
independent of those device-bound keys.

## Use

1. Scan installed applications and root modules. Open an application group and
   select its APKs, whole private directory, individual folders, direct-boot data,
   and external data/OBB/media roots as needed. Select All/Deselect All work per
   application, category and globally; expansion and selections are remembered.
2. Select whole shared-storage volumes, specific directories, whole `/data/adb`,
   other root/system snapshots/reports or explicit custom root paths. Include
   recordings, transcription sidecars, downloaded models and scripts wherever they
   actually live. Unfamiliar contents are copied without application parsers.
3. Review the source-size estimate and free working space, then create the
   password-encrypted backup. Compression is selectable. Keep the password outside
   the phone. Local private backups are erased by uninstall or factory reset.
4. Every published container is reopened and all payload hashes verified. Source
   failures and absent/not-applicable directories remain separately listed; a
   partial selection capture is never called a complete capture.
5. A result notice and automatic foreground prompt ask for a Tailscale destination,
   even when a local copy exists. Select one or more eligible peers. Remembered
   preferences preselect currently eligible peers; sending still requires Send.
   Existing transfer history provides progress, cancellation and retry.
6. Export to local/provider storage or compare a destination copy by SHA-256.
   Reopening the copied document verifies its actual complete bytes. Confirm that
   the provider/copy really is off-device before flashing.
7. On the new installation, import a local/transferred `.vfa`, enter the password,
   review contents/compatibility and choose components. Tailscale enrollment is
   not needed for local import. After enrollment, ordinary embedded Taildrop
   receive remains available. Original module ZIPs have individual **Save exact
   original installer ZIP** actions for use in the chosen root manager.
8. Review the detailed restore/verification report and required manual actions.

The interface contains Create Backup, Restore Backup, Vox Ecosystem, Applications
& Data, Root Modules, Root & System Settings, Files & Storage, Remote Backups,
Scheduled Backups, Backup History, and Compatibility & Verification.

## Whole-file coverage and consistency

Whole private-directory capture includes unknown top-level files, caches and other
application-owned directories. If individual private folders are selected as well,
those folders are excluded from the whole-directory tar and saved as their own
components; their bytes are not duplicated or silently omitted. Direct-boot and
external storage are separate roots and remain individually selectable. Whole
shared-storage volumes include Downloads and Android external application trees.
Custom ordinary paths under `/data`, `/system`, `/vendor`, `/product`, `/system_ext`,
`/odm` and mounted media can be preserved without a parser. Virtual filesystems,
block devices and sources containing active backup output are refused.

System selections include identifiable Wi-Fi/Bluetooth paths, fonts and boot
animations. Contacts, SMS/MMS and call-history provider authorities are resolved
to their actual installed owner packages; selected provider backups capture the
available credential/device-protected roots. These are live recovery snapshots,
with raw/manual restoration and no claim of portable system-database migration.

Other user applications, including user-only shared-UID groups, are stopped before
capture and their UID checked for running processes before/afterward. Database
folders include WAL/SHM files; a selected database file also captures existing
same-stem WAL/SHM/journal files. Source version/signing changes fail the component.
System/shared-storage and own ordinary-file snapshots are live recovery evidence,
not a guarantee of an online-consistent system database. Stop external writers.
Symbolic links are retained as links; select target roots separately when their
contents live outside selected roots. Original APKs include split APKs.

Own Vox uses its existing portable settings adapter plus separately selectable
ordinary files/preferences and received-file recovery. Own encrypted chats,
Keystore keys, enrolled node identity, pairing secrets and live queue ownership
are not transplanted. This preserves the accepted exclusion and avoids duplicate
Tailscale nodes or rerouting previously accepted work. Generic opaque application
files can still include ciphertext; preserving those bytes does not claim their
hardware credentials can be restored.

## Exact module installers

Root access and installed `module.prop` metadata identify module name/ID, version,
version code, update URL and enable state. Capture does not need to determine
Magisk, KernelSU/Next or APatch. The selected module follows this order:

1. Search Downloads and configured directories, then retained original ZIP caches.
2. Match module ID, version and version code exactly; validate ZIP paths, payload
   sizes and every payload CRC. Record the unchanged installer's SHA-256.
3. Check its declared public GitHub update metadata and matching release/tag assets.
   Verify exact installed ZIP metadata, advertised size and publisher SHA-256 when
   provided. Redirects stay on explicit HTTPS GitHub asset hosts. Nothing executes.
4. If an exact original is found, store that installer instead of manufacturing a
   ZIP from installed files. No newer release is substituted.
5. If unavailable, retain the installed-files recovery tar and explicitly record
   the missing installer as a capture failure. That fallback is not an installer.

Non-GitHub/private release hosts and unmatched release naming require the original
ZIP picker or a configured local directory. Remote downloads are capped at 512 MiB,
local original ZIPs at 2 GiB, and expanded ZIP integrity checking at 8 GiB. Larger
files can still be preserved through filesystem snapshots, but are not claimed as
verified module-installer discovery. ZIP metadata alone is not publisher identity
or proof that a package supports every destination kernel/ROM/root manager.
Root-manager installation remains an explicit manual action; Vox never reboots or
flashes reconstructed data. Module configuration outside the directory can be
captured through `/data/adb`, ACC/LSPosed/script selections and custom root paths.

The installer/snapshot distinction follows [Magisk's guide](https://topjohnwu.github.io/Magisk/guides.html),
[KernelSU's guide](https://kernelsu.org/guide/module.html), and
[APatch's guide](https://apatch.dev/apm-guide.html).

## Restore safeguards

Authentication and every payload checksum precede any restore. Imported tars are
parsed unprivileged; they are never passed to root tar for automatic extraction.
Traversal, duplicate paths, links, device nodes/FIFOs and unsupported extensions
are refused. Unsupported recovery archives remain exportable as original bytes.
Exports include the authenticated manifest so component folders remain identifiable.

Automatic private-data application requires the same build/SDK/device target/ABI
and exact app version/current signer. System/shared-UID data, active launcher
replacement, cross-ROM raw data, direct-boot/no-backup identities, unknown ecosystem
contracts and own Vox/Tailscale identities remain gated. Whole unknown directories
are preserved as recovery archives; lack of a bespoke restorer never blocks their
backup. Files/storage restore extracts into a new private recovery directory for
verified export, preserving destination originals. APK restoration uses Android
Package Manager create/write/commit sessions and retains signing/downgrade checks.

A directory swap keeps a before-image and records its package, UID, signer,
version, firmware and boot identity. Destination ownership, restricted modes and
`restorecon` replace source UID/SELinux assumptions. An interrupted journal blocks
new backups/restores until resolved. Uncertain root work requires a device reboot
before recovery, so an old root process cannot race rollback. Private-data recovery
validates and restores the before-image while retaining the uncertain replacement;
APK recovery checks the actual installed package after reboot. Changed/incomplete
recovery evidence stops automatic action. Completed before-images are retained;
space is not silently reclaimed. Restore selections and installer exports are bound
to the verified import revision and cannot carry over to another imported backup.

## Scheduling, remote copies and current limits

Default-Off daily JobScheduler work requires charging, idle and battery-not-low.
Android may defer it. A slice cancels after eight minutes or an OS stop; it never
launches a foreground service from the background. Custom directory/ZIP-source
schedules are refused when they cannot be resolved through fresh inventory.
Selected apps/shared-UID peers may be stopped. The schedule password is locally
wrapped with SecureVault; archive decryption itself only needs the retained
password. Disabling cancels the job and deletes its saved password.

Manual work uses a finite user-started dataSync service and the existing shared
ongoing card, including the platform timeout callback. Incomplete containers do
not enter history. Stale service/job tokens cannot cancel a newer operation.
No native dependency, root framework, production helper, model setting, inference
reservation, VPN slot or existing node enrollment is changed.

The existing native/Java transfer subsystem has a **2 GiB staging/file ceiling**.
Larger archives currently require local/provider export. Taildrop acceptance is
not destination-checksum attestation. A document-provider byte comparison does not
prove the provider's physical location or the identity of a Tailscale peer.
Authenticated remote receipts, direct remote browsing, large-volume Taildrop
splitting, incremental storage and automatic preferred-peer background transfer
are not implemented. No local backup is automatically deleted. Retention is an
advisory count plus explicit deletion until trusted remote receipts exist.

Read-only verification checks root, installed package/version/permissions and
embedded Tailscale status. Actual model generation, desktop backend reachability,
transcription, Phone+ screening, notification forwarding, reboot/background rules,
Android role/special access and module boot compatibility remain clearly marked
manual functional checks. There is no claim that a restored file proves them.
Wi-Fi/Bluetooth/provider/SMS/contact and root-policy/LSPosed migration remain raw
recovery/manual work; no system database is blindly overwritten. Boot partitions
are absent and never automatically restored.

## Audit and evidence

Actual starting source was 0.9.13/code38 at
`7544e7e2f55f3ae25a088fce7693f18fa818ff01`, with 256 dirty/untracked entries.
Existing work was preserved. Scoped existing-file before-images were hash-checked
under ignored `build/backups/flash-a-holic-20261228-173658/`.

- Automation: `dev.voxvargr.automation`; portable settings reuse SettingsTransfer.
- Advanced Debloater: `F:\Vox Advanced Debloater`, `org.vox.vad`; sessions/catalog,
  profiles/recovery history and software ADB identity were inspected read-only.
- Call Library: `F:\BCR-GUI-Transcripts`, `dev.voxvargr.bcrgui`; shared recordings
  and sidecars require their actual storage-root selections.
- Vox Plus AI and Phone+: user confirmed their sources were never here. Installed
  display-label matching shows actual package/version/signer for review. Generic
  root directory capture does not invent their storage schema.

No other ecosystem project was edited. No personal phone was installed/reset or
root framework changed. See [portable format and offline recovery](flash-backup-format-v1.md)
and [fresh verification](verification-flash-a-holic-2026-12-28.md).

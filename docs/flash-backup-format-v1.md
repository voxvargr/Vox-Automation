# Flash-a-holic portable container, version 1

The `.vfa` format is password-based. Android Keystore is not used to derive the
container key. All implementations must authenticate the entire framed container
and verify every manifest entry before an OS/application restore is allowed.
Private plaintext staging is removed on failure/completion and recovered on next
process start; flash storage does not provide a secure-erasure guarantee.

## Binary framing

Integers are unsigned, big-endian; the Java implementation bounds lengths to
nonnegative signed values before allocation. Sequence numbers begin at zero.

| Field | Bytes | Meaning |
| --- | ---: | --- |
| Magic | 10 | ASCII `VOXFLASH1` followed by LF |
| KDF iterations | 4 | Exactly 310000 for v1; other values rejected |
| Salt | 16 | Fresh SecureRandom bytes per archive |
| Base nonce | 12 | Fresh SecureRandom bytes per archive |
| Repeated frame length | 4 | Plaintext bytes, 0–1048576 |
| Frame ciphertext + tag | length + 16 | AES-256-GCM, 128-bit tag |

PBKDF2-HMAC-SHA256 derives 32 key bytes from the password and salt. Passwords are
not trimmed. The desktop implementation encodes them as UTF-8, matching Android's
PBKDF2-HMAC-SHA256 implementation. Retain the exact password and normalization.

For each frame, XOR the eight-byte big-endian sequence number into the final
eight bytes of the base nonce. The first four nonce bytes remain unchanged.
Associated data is the complete 42-byte header, followed by the eight-byte
sequence and four-byte plaintext length. Increment sequence after every frame.
A final frame authenticates an empty plaintext (length zero, tag only). EOF
before this frame, reordered/modified frames, and any bytes after it are errors.
Framing bounds encryption/decryption buffers even for large models and recordings.
Encryption uses the platform JCA primitives; the desktop tool uses the FOSS
[PyCA AESGCM API](https://cryptography.io/en/latest/hazmat/primitives/aead/).

## Authenticated plaintext

The plaintext is a ZIP, DEFLATE level six or zero according to the compression
option. It contains exactly `manifest.json` and its listed regular payload files.
Directory entries, duplicate ZIP paths, unlisted payloads, traversal, absolute
paths, backslashes, control characters and colons are refused. Java accepts up
to 200000 payload entries, 16 MiB of manifest JSON and 10000 components.

The manifest contains:

- `format`: `dev.voxvargr.flash-a-holic`; `version`: integer `1`.
- `id`: archive UUID; `created`: epoch milliseconds.
- `device`: fingerprint, device, model, SDK, release, ABI list, kernel and available
  root version evidence. These are compatibility evidence, not command authority.
- `components`: individually selected successfully captured components with local
  `cNNNNNN` IDs and exactly bound `payload/cNNNNNN` directories. App metadata
  includes actual package, version/code, current signer SHA-256s and source UID.
  Restores derive all destinations and command templates from current trusted code.
- `failures`: each selected component that failed capture, with a fixed/bounded
  reason. A container containing failures is a partial selection capture.
- `entries`: path, exact byte size and lowercase SHA-256 for each payload file.

Component kinds currently include `portable`, `apk`, `app_data`, `files`,
`app_raw`, `app_external`, `storage_all`, `vox_files`, `root_custom`,
`module_snapshot`, `module_zip`, `system_snapshot`, `system_provider` and
`system_report`.
Unknown component kinds never grant restore authority.
`sourceRoot` records the actual selected path. Whole private snapshots list
`subdirectoriesBackedUpSeparately` when granular folders are captured in their
own components. `notApplicable` separately records confirmed absent directories;
it does not replace capture failures. The authenticated manifest is retained
beside extracted payloads for meaningful recovery exports.

Provider snapshots record the resolved authority and actual owning package,
`capturedRoots` and `absentRoots` for its credential/device-protected directories.
They are live filesystem recovery archives; they never authorize automatic
contacts, SMS/MMS or call-history database replacement.

APKs use `base.apk` and `split-N.apk`. Application data/storage/module/system
snapshots use separate tar files. A module's copied original installer is
`original.zip`; installed-directory recovery is `recovery.tar`. No reconstruction
changes this distinction. Portable settings retain `.voxsettings.json` and the
existing settings schema. Raw reference reports remain plain text inside the
encrypted payload.

Tar restoration accepts bounded USTAR regular files/directories with valid header
checksums. Links, PAX/GNU extensions, device nodes, FIFOs and duplicate/escaping
names are rejected for automatic extraction. Source ownership, suid and contexts
are never applied by the reader. Unsupported recovery archives remain available
as their authenticated original bytes through an explicit plaintext export.

## Offline desktop recovery

Use a separate Python environment; no Vox service, phone, network or Android
Keystore is needed after installing the optional FOSS dependency:

```powershell
python -m venv flash-recovery-env
.\flash-recovery-env\Scripts\python.exe -m pip install -r tools/flash-recovery-requirements.txt
.\flash-recovery-env\Scripts\python.exe tools/flash-recovery.py verify X:\backup.vfa
.\flash-recovery-env\Scripts\python.exe tools/flash-recovery.py contents X:\backup.vfa
.\flash-recovery-env\Scripts\python.exe tools/flash-recovery.py extract X:\backup.vfa --output X:\new-recovery-folder
```

Passwords are requested using `getpass`, never command-line arguments. Extraction
requires a new destination and publishes it only after container authentication
and all hashes pass. The tool does not install packages, execute scripts, unpack
the inner root tars or apply settings. On Windows it also rejects reserved device
names and trailing-dot/space aliases. Keep extracted credentials/personal data private.

The outer encrypted file's SHA-256 is recorded in local history. Comparing it to
another selected document verifies identical file bytes, not the identity or
physical location of the document provider. There is no v1 remote-attestation
claim and no automatic retention deletion based on Taildrop acceptance.

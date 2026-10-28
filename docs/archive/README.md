# Historical recovery and release evidence

These files were copied on 2026-10-28 from the existing, ignored local
`artifacts/recovery-20261001/` and `artifacts/unified-20261007/` directories so
another machine can inspect the source-recovery and APK comparison evidence.
They record historical checks, not checks newly performed during this handoff.

## October 1 recovery

- `recovery-20261001/apk-comparison.json` records the recovered 0.2.0 source
  comparison, including matching APK entries despite different whole-file hashes.
- `recovery-20261001/source-file-sha256.json` is the historical recovered-source
  manifest. Its hashes describe that source snapshot, not today's checkout.
- `recovery-20261001/pump-build-verification.json` records the subsequent 0.2.1
  pump-repair validation.

Fields such as `pushedToRemote`, `pumpRepairBranchMerged`, source branch names,
test counts, and version numbers retain their original point-in-time meanings.
They are not statements about the current repository or current phone state.

## October 7 unified build

- `unified-20261007/release-notes.md` describes the historical 0.2.2 release.
- `unified-20261007/SHA256SUMS.txt` identifies that release's APK and source ZIP.
  Those binaries are not included here; the list is retained as provenance.
- `unified-20261007/apk-audit/apk-payload-comparison.json` records the supplied
  OnePlus and RedMagic APK comparison and the unified payload comparison.
- `unified-20261007/apk-audit/DisassembleApk.java` is the small audit utility used
  with Android SDK smali/baksmali libraries; it is not part of the Android app.

All seven copied files were reviewed for credentials and personal location or
telephone values. No redactions were needed, and each copy's SHA-256 was checked
against its local original. Public APK hashes and signer fingerprints were kept.
Historical APKs, source ZIPs, decompiled class trees, the pre-recovery working-tree
patch, private phone settings, and build caches were not duplicated here.

For the maintained implementation, use the current repository source and
`docs/verification-0.3.0.md`. Old SMS-forwarding release notes do not override the
current embedded notification-forwarding and Taildrop implementation.

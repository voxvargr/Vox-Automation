# Preserved project requirements

These source briefs were recovered on 2026-10-28 for the project migration. Read
the current repository implementation and verification documents before acting
on historical instructions.

## Current implementation versus pending work

- `Vox-Automation-Tailscale-Notification-Forwarding-Codex-Prompt.txt` is the
  original notification forwarding and Taildrop implementation brief, last
  updated 2026-10-21. Its implemented baseline is app 0.3.0 / version code 5.
  The brief is requirements history, not proof of completed device validation.
  Use `../embedded-forwarding.md`, `../taildrop.md`, and
  `../verification-0.3.0.md` for the implemented behavior and actual test record.
- `VOX_AUTO_BRIGHTNESS_CODEX_PROMPT.txt` is the feature brief created
  2026-10-28. The 0.4.0 sources integrate the brightness preference; consult
  [current behavior](../adaptive-brightness.md) and
  [compatibility limits](../brightness-compatibility.md) for implementation and
  device-verification boundaries.
  The user's requested Dimmer / Neutral / Brighter weighting must retain native
  adaptive brightness and use finite root operations. It must add no persistent
  helper, polling loop, sensor controller, LSPosed dependency, or overlay.
  Do not infer device support from API presence or from starter host tests.
- [Desktop call transcription plan](CALL_TRANSCRIPTION_DESKTOP_PLAN.txt) records
  the October 29 research and Vox/BCR GUI/Windows worker architecture. Its first
  manual milestone is implemented through app 0.5.3, the local desktop worker,
  and the separately named companion source. RedMagic `.oga` upload and verified
  returns are partially accepted; the plan's automatic call-end flow and remaining
  device/cloud/model-quality acceptance are pending. Use
  [the current feature guide](../call-transcripts.md) and
  [0.5.3 verification](../verification-0.5.3.md) for the current evidence boundary.

## Recovery provenance

The two text files were read in full from their original saved artifacts.
All reported lines were returned without truncation. A final LF was restored;
the UTF-8 file sizes match the source metadata exactly. They are preserved as
briefs, with no new implementation or compatibility claims.

| File | Source bytes | SHA-256 of recovered copy |
| --- | ---: | --- |
| `VOX_AUTO_BRIGHTNESS_CODEX_PROMPT.txt` | 24,207 | `afb4c73b9d1e0d4303ce3351917a990aaca01f8c10fd664b1eec13b356e1d83b` |
| `Vox-Automation-Tailscale-Notification-Forwarding-Codex-Prompt.txt` | 69,045 | `490442ae6dd78f296ba4280bf82d2911b63afdbfc6358eff9f40a1effa775b57` |

Original saved artifacts:

- [Brightness brief](https://chatgpt.com/library?file_id=libfile_491ff9ac4e1c81919dc76448de58be12&account_id=personal)
- [Forwarding/Taildrop brief](https://chatgpt.com/library?file_id=libfile_e55f6714ad5c8191bb6527a6f6a0b326&account_id=personal)

## Companion brightness starter archive: recovered for implementation

The supplied `vox_auto_brightness_handoff.zip` (31,758 bytes, created
2026-10-28) contains the companion Java core, read-only Android probe, tests, and
notes described by the brightness brief. It could not be transferred during the
earlier migration. The user subsequently supplied the local ZIP, which was
inspected and safely extracted to `extras/adaptive-brightness-starter/` for the
implementation. Its original sources, tests, license, and historical validation
remain together there.

[Retrieve the original brightness starter archive](https://chatgpt.com/library?file_id=libfile_17c16f9044c8819193777b3be10c3c36&account_id=personal)

The complete feature contract remains in the preserved brightness brief. The
production integration reuses its engine and adapts the runtime probe contract;
the original starter remains separate as reference material. Its 14 engine
groups were rerun on this host (675,806 checks). Those mathematical checks do not
establish device compatibility. See [0.4.0 verification](../verification-0.4.0.md)
for current build, host, emulator, and still-pending physical evidence.

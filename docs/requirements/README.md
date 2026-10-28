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
- `VOX_AUTO_BRIGHTNESS_CODEX_PROMPT.txt` is a pending feature brief created
  2026-10-28. The current app does **not** implement this brightness preference.
  The user's requested Dimmer / Neutral / Brighter weighting must retain native
  adaptive brightness and use finite root operations. It must add no persistent
  helper, polling loop, sensor controller, LSPosed dependency, or overlay.
  Do not infer device support from API presence or from starter host tests.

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

## Companion brightness starter archive: not recovered

An existing `vox_auto_brightness_handoff.zip` (31,758 bytes, created
2026-10-28) contains the companion Java core, read-only Android probe, tests, and
notes described by the brightness brief. Its contents could not be transferred
during this migration: the download helper failed resolving its hosted app
endpoint, and text extraction returned no archive content. No archive bytes,
Java sources, or original starter tests were reconstructed or invented.

[Retrieve the original brightness starter archive](https://chatgpt.com/library?file_id=libfile_17c16f9044c8819193777b3be10c3c36&account_id=personal)

The complete feature contract is in the preserved brightness brief and can be
implemented without the optional starter. If the archive is recovered, inspect
its paths and contents, place its source under
`extras/adaptive-brightness-starter/`, and keep it separate from the production
app until the integration and verification required by the brief are complete.
Previously reported 14 starter engine test groups are historical results; they
were not rerun here and do not validate an Android backend.

# Accepted Flash-a-holic scope clarifications

The user clarified the original goal during implementation:

> I'm fine with backup without the app knowing everything, as long as everything is backed up

> Thats fine no need for those encrypted things anyway, they don't restore right anyway. No need to know if its apatch, magisk, or KSU so long as the correct installable zip file is backed up

Implementation consequence: prioritize whole ordinary application/filesystem
capture, including unfamiliar files and settings, instead of requiring a bespoke
application parser. Preserve the actual selected source roots and report every
failure. Non-restorable hardware/Keystore-bound state is outside the accepted
migration requirement; do not spend the feature on exporting it or clone Vox's
Tailscale identity. Password encryption of the portable backup is separate from
those excluded device-bound keys.

For modules, source the unchanged original installer using exact module ID,
version and version code, validate its payload and available checksums, and store
the actual ZIP. Root-framework identification is not a prerequisite for capture.
A recovery tar of installed files is still not an installer. If the exact ZIP
cannot be obtained, say it is missing; never substitute a newer version or claim
the installed-files fallback satisfies the installer requirement.

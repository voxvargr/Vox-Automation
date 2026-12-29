# Vox Automation icon proposal v1

Prepared 2026-11-10. **Review only, awaiting the user's approval of both icons.**
No app resources, Java source, manifest, version or installed phone were changed.
No new APK was built. Existing dirty project work was preserved.

## Review files

- `icon-preview.png`: both proposed icons, launcher shape/size previews and
  simulated light/dark status bars with a 24px notification icon.
- `app-icon-master.png`: original 1254x1254 full-color generated launcher master.
- `notification-icon.svg`: clean white monochrome vector on transparency.
- `ic_stat_vox.xml`: matching proposed Android VectorDrawable, 24dp/24 viewport.
- `notification-icon-512.png`, `notification-icon-48.png` and
  `notification-icon-24.png`: exact SVG rasterizations for inspection.
- `generation-prompts.txt`: complete prompts used with built-in image_gen.
- `verification.json`: dimensions, transparency checks, geometry match and hashes.

The launcher keeps the supplied reference's gold holographic globe, core,
network and orbit, removing the workshop background. Built-in image_gen used the
original photo to make the launcher, then both original photo and new launcher
to make the notification concept. The generated notification bitmap contained
transparency artifacts, so the final review candidate redraws the shared
globe/orbit/core motif as clean original native vector geometry. The rejected
bitmap is not a project asset. The SVG and Android path coordinates match.

The preview's dark panels are presentation backgrounds. The actual notification
asset has no background. Black in the light status bar mockup represents system
tinting of the same monochrome shape. These are design mockups, not device proof.

## Confirmed white-square source cause

`app/src/main/res/drawable/ic_launcher.xml` begins with an opaque full-canvas
background. These production builders pass it to `setSmallIcon()`:

- `OngoingNotification.java`
- `ForwardNotifications.java`
- `PairingNotifications.java`
- `CallTranscriptWork.java`
- `CallTranscriptOptions.java`
- `TailscaleUpdateChecker.java`

The opaque background gives Android a square alpha silhouette. A dedicated
transparent notification drawable resolves that source defect when integrated.
The current manifest also routes launcher icons directly to the old drawable,
bypassing existing adaptive mipmap resources.

## Integration after approval

1. Package the approved launcher for Android's launcher masks and point manifest
   icon/roundIcon to the matching mipmap resources. Recheck mask margins.
2. Add the approved `ic_stat_vox.xml` under app drawables and replace the six
   affected notification references. Update matching notification test fixtures.
3. Replace the old opaque launcher used as the Pixel Quick Settings tile symbol
   with the approved monochrome symbol, without changing tile behavior.
4. Run applicable JVM tests, Android build/lint and isolated emulator visual
   checks. Verify the actual resulting APK/signing/alignment before delivery.

No notification channels, IDs, service/job ownership, cleanup, permissions,
settings, identities or private data need to change for this icon fix.

## Reproduce review rendering

FOSS renderer: resvg-py 0.5.0. Pillow 13.0.0 is used only to inspect PNG pixels.
Dependencies remain in ignored build output, outside application dependencies.

```powershell
python -m pip install --target build/icon-preview-deps resvg-py==0.5.0 pillow==13.0.0
python design/icon-review-v1/render-review.py
```

Checks cover XML parsing, exact SVG/Android paths, white foreground, transparent
corners/interior gaps, visible center and edge padding at 24/48/512 pixels.
The saved preview was visually inspected. No Android or physical rendering
acceptance is claimed by these asset checks.

Official reference: https://developer.android.com/studio/write/create-app-icons

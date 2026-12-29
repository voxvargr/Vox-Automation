# Places map pinch zoom - 0.9.10/code 35

## Behavior

The existing OpenStreetMap location picker supports spreading two fingers to
zoom in and pinching them together to zoom out. Zoom changes continuously within
the existing 2-19 limits, anchored to the geographic point between the fingers.
Moving the midpoint also moves the map. Lifting either finger returns to dragging
without a jump; a multi-finger sequence cannot become a tap that recenters the pin.

One-finger drag, tap-to-center, +/− buttons and Save pin remain available. Zoom
gestures and buttons count as user movement so a pending GPS fix cannot reset
the chosen view. The saved radius remains in meters; its drawn size scales with
the map. Tile requests keep integer zoom levels, while tile destinations, map
projection and the radius use fractional zoom. Marker icons, center pin and map
attribution keep their screen size. No new map SDK or service was added.

## Validation

Fresh checks on 2026-12-06:

- JDK 21/Gradle debug APK, instrumentation APK, **263 JVM tests** and lint passed.
  Lint: **0 errors, 223 warnings**, one fewer than 0.9.9 after adding the map's
  `performClick` accessibility path.
- Isolated API 31 `emulator-5624` and API 36 `emulator-5626`: **19 tests passed on
  each**, zero failures/skips. Each run includes eight new map gesture tests and
  the 11 Places sound regressions. Multi-pointer events go through the real view
  and Android's `ScaleGestureDetector`; tests do not call the scale callback.
- Gesture checks cover spread/pinch, fractional and reversing zoom, fixed/moving
  focal anchors, unchanged radius, pointer handoff including a third finger,
  no accidental recenter, limits, +/−, single-finger tap/drag and cancellation.
- The first gesture fixtures began below Android's scaling threshold; they were
  corrected to read the public minimum span/touch slop and establish active
  scaling before measuring an anchor. Final production code did not override
  Android's gesture thresholds. See [ViewConfiguration](https://developer.android.com/reference/android/view/ViewConfiguration#getScaledMinimumScalingSpan()).
- Final APK signature, ZIP CRC, four ABIs and 16 KiB ZIP alignment passed.
  Signer matches the actual local 0.9.9 APK:
  `5698d734ba882adcc3e19e3b059fb771de945dfd85fb8991b96b8bf095c5a3db`.
- Native source/pins were unchanged. Gradle reused the existing source-built
  Tailscale v1.104.7 / Go 1.27.4 bridge through its up-to-date prerequisite.
- Independent source review and whitespace checks passed. No commit or push.
- API 31 map UI inspected: OpenStreetMap tiles, pin, radius, new gesture hint and
  all controls render without clipping. Screenshot: `build/map-pinch-0.9.10/map-ui.png`.
  Both task-owned emulators were stopped after verification.

Artifact: `F:\Vox-Automation\VoxAutomation-0.9.10-debug.apk`, **94,799,493 bytes**.
Saved copy and build output SHA-256 match:

```text
6ba83641342bee6b48cc1cb007becda370a66eeebc8ffe77f4cb54d4e4d34960
```

Logs: `build/map-pinch-0.9.10/gradle-final.log`,
`gesture-fixture-build.log`, and `api{31,36}-tests-final.log`. Earlier non-final
test logs record the initial fixture threshold failures.

The user requested Tailscale delivery after validation. At 11:21 America/Chicago,
the Pixel's existing embedded Vox node accepted the APK; `tailscale file cp`
completed with exit 0. See `build/map-pinch-0.9.10/send-pixel.log`.
Transfer acceptance is separate from opening or installing the APK.

## Physical acceptance

Emulator MotionEvents exercise Android's real gesture detector and map view.
They do not establish the feel or touch calibration of the Pixel's physical
screen. No physical phone installation or data reset is part of these checks.

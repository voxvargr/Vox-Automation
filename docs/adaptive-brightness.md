# Adaptive brightness preference

Vox adds an **Adaptive brightness** control to the main options area, above the
RedMagic and forwarding sections. It starts **disabled**, with a **Neutral (0)**
preference. The controls are independent of device roles.

Android continues controlling automatic brightness, light sensing, transitions,
manual adjustments, and normal brightness limits. Vox makes a finite root
operation when requested; it does not run another brightness controller.

## Use

1. Leave Android's adaptive brightness enabled in Android Settings.
2. Open Vox and select **Check status**. Grant root access if requested.
3. Enable the brightness preference and choose **Dimmer**, **Neutral**, or
   **Brighter**. The signed weight is an integer from -100 to +100; presets are
   -20, -10, 0, +10, and +20.
4. Select **Apply** once. Dragging the slider and selecting presets only edit the
   pending preference; they do not write Android configurations.
5. Read the resulting status. An inactive internal screen may have its
   configuration stored while live verification remains pending. Activate that
   screen and use **Check status** again.

Weights are preferences, not brightness percentages. The effect depends on the
phone, its current native curve, its calibration, and Android's limits. Native
dimming limits can reduce the effect of a negative weight.

**Use the same preference for all internal screens** links the weight only. Each
discovered screen keeps its own original configuration, baseline, constraints,
and recovery record. Turn linking off to choose a separate weight for each
screen. Logical display numbers are not treated as permanent panel identities.

## Restore and Android learning

**Neutral**, turning **Enable brightness preference** off, and **Restore
original** release Vox's adjustment through the supported restoration path.
They do not install a gain-1 copy as a substitute for releasing an override.
Restoration checks that Vox still owns the current configuration first.

If root access or a safe restoration route is unavailable, Disable still stops
future Vox management, but Android may retain the earlier adjustment. The status
shows that restoration is pending; restore access and check again before
uninstalling.

If Android or another privileged component replaces the curve, Vox reports
**Android updated the brightness curve** and preserves that newer configuration.
Use **Adopt Android's current curve as baseline** deliberately to save that
external curve as a new unweighted baseline, then select **Apply**. Previous
recovery snapshots are retained within the repository's bounded history.
An already installed Vox adjustment cannot be adopted as an unweighted baseline.

Apply sparingly: installing a changed native curve can reset Android's temporary
manual brightness anchor. Applying an already installed identical preference is
a no-op. Vox does not erase learning data, disable learning components, alter
learning timeouts, or repeatedly reinstall the curve after normal brightness
changes. Native learning may eventually replace the custom configuration.

**Restore before uninstalling.** Android may retain a custom configuration after
Vox is removed; an uninstalled app cannot run cleanup.

## Compatibility and privacy

Root access and the presence of a native brightness API are insufficient to
establish safe support. Vox checks the runtime interface, complete metadata,
display/user identity, original override provenance, restoration feasibility,
and native mapper evidence. Unsupported or ambiguous cases remain read-only.
See [the compatibility record](brightness-compatibility.md).

The versioned snapshots and transaction journal stay in Vox's private
`no_backup` storage. They are not included in portable settings exports.
Importing ordinary Vox settings does not replay brightness configurations on
another phone. No brightness service, light-sensor listener, screen overlay,
accessibility workaround, new polling job, or persistent root daemon is added.
Technical details are available under the expandable **Diagnostics** control.

package dev.voxvargr.automation;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Sparse ambient policy boundaries, never a frame-rendering or minute-poll alarm. */
public final class PixelLightDeadlineReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if ("dev.voxvargr.automation.PIXEL_AMBIENT_DEADLINE".equals(intent.getAction())) {
            BatteryDiagnostics.event("PixelLightDeadlineReceiver", "PIXEL_AMBIENT_DEADLINE");
            PixelLightRuntime.reconcile(context);
        }
    }
}

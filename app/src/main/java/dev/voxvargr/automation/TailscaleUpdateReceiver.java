package dev.voxvargr.automation;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Manifest-private receiver for the non-wakeup daily advisory opportunity. */
public final class TailscaleUpdateReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !TailscaleUpdateChecker.ACTION.equals(intent.getAction())) return;
        PendingResult pending = goAsync();
        TailscaleUpdateChecker.maybeCheck(context, pending::finish);
    }
}

package dev.voxvargr.automation;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.telephony.TelephonyManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Protected system call-state and restart opportunities; no phone numbers are read. */
public final class CallTranscriptAutoReceiver extends BroadcastReceiver {
    private static final ExecutorService EVENTS = Executors.newSingleThreadExecutor(r ->
            new Thread(r, "vox-call-state"));

    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(action)
                && !Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                && !Intent.ACTION_USER_UNLOCKED.equals(action)) return;
        PendingResult pending = goAsync();
        EVENTS.execute(() -> {
            try {
                if (TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(action)) {
                    CallTranscriptAuto.onPhoneState(context, intent);
                } else if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
                    CallTranscriptAuto.afterBoot(context);
                } else {
                    CallTranscriptAuto.reconcile(context);
                }
            } finally {
                pending.finish();
            }
        });
    }
}

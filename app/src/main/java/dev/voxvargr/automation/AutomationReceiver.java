package dev.voxvargr.automation;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class AutomationReceiver extends BroadcastReceiver {
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    @Override
    public void onReceive(Context context, Intent intent) {
        PendingResult pendingResult = goAsync();
        Context appContext = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            try {
                new AutomationEngine().handleBroadcast(appContext, intent);
                String action = intent == null ? "" : intent.getAction();
                if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                        || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                        || Intent.ACTION_USER_UNLOCKED.equals(action)) {
                    ForwardRuntime.get(appContext).reconcile();
                } else if (Intent.ACTION_TIMEZONE_CHANGED.equals(action)
                        || Intent.ACTION_TIME_CHANGED.equals(action)) {
                    Forwarding.get(appContext).reconsiderDelivery();
                }
            } finally {
                pendingResult.finish();
            }
        });
    }
}

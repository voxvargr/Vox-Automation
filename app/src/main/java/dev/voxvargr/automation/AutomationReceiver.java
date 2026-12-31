package dev.voxvargr.automation;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.app.NotificationManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class AutomationReceiver extends BroadcastReceiver {
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent != null && (NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED.equals(intent.getAction())
                || NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED.equals(intent.getAction()))) {
            OngoingNotification.notificationSettingsChanged(context, intent);
            return;
        }
        if (intent != null && AutomationEngine.ACTION_HEALTH_CHECK.equals(intent.getAction())) {
            BatteryDiagnostics.event("AutomationReceiver", "ACTION_HEALTH_CHECK");
        }
        PendingResult pendingResult = goAsync();
        Context appContext = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            try {
                if (intent != null) PhonePlusMonitor.event(appContext, intent.getAction());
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

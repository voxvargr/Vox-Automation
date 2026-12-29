package dev.voxvargr.automation;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;

public final class RedMagicNotificationListener extends NotificationListenerService {
    private static WeakReference<RedMagicNotificationListener> activeListener =
            new WeakReference<>(null);

    private Handler workPhoneHandler;

    @Override
    public void onCreate() {
        super.onCreate();
        workPhoneHandler = new Handler(Looper.getMainLooper());
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        activeListener = new WeakReference<>(this);
        ForwardRuntime.get(this).reconcile();
        dismissActiveBatteryWarnings("notification access connected");
        try {
            Forwarding.get(this).baseline(getActiveNotifications());
            PixelLightRuntime.baseline(this, getActiveNotifications(), getCurrentRanking());
        } catch (RuntimeException ignored) {
            AutomationPrefs.log(this, "Notification baseline is unavailable.");
        }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (dismissBatteryWarning(sbn)) {
            return;
        }
        Forwarding.get(this).capture(sbn, System.currentTimeMillis());
        PixelLightRuntime.posted(this, sbn, true, getCurrentRanking());
        if (sbn == null || getPackageName().equals(sbn.getPackageName()) || sbn.isOngoing()) {
            return;
        }
        if (!RedMagicLedController.enabled(this)) {
            return;
        }
        if (shouldStrobe(sbn)) {
            RedMagicLightsService.triggerNotification(this);
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification notification) {
        Forwarding.get(this).remove(notification, System.currentTimeMillis());
        PixelLightRuntime.removed(this, notification);
    }

    @Override
    public void onDestroy() {
        if (activeListener.get() == this) {
            activeListener.clear();
        }
        super.onDestroy();
    }

    @Override
    public void onListenerDisconnected() {
        PixelLightRuntime.listenerLost(this);
        if (activeListener.get() == this) {
            activeListener.clear();
        }
        super.onListenerDisconnected();
    }

    @Override public void onNotificationRankingUpdate(RankingMap rankings) {
        super.onNotificationRankingUpdate(rankings);
        try { PixelLightRuntime.baseline(this, getActiveNotifications(), rankings); }
        catch (RuntimeException ignored) { PixelLightRuntime.listenerLost(this); }
    }

    static void refreshPixelBaseline(android.content.Context context) {
        RedMagicNotificationListener listener = activeListener.get();
        if (listener != null && listener.workPhoneHandler != null) listener.workPhoneHandler.post(() -> {
            try { PixelLightRuntime.baseline(listener, listener.getActiveNotifications(), listener.getCurrentRanking()); }
            catch (RuntimeException ignored) { PixelLightRuntime.listenerLost(listener); }
        });
    }

    static void dismissPixelLiveProbeNotification() {
        RedMagicNotificationListener listener = activeListener.get();
        if (listener == null || listener.workPhoneHandler == null) return;
        listener.workPhoneHandler.post(() -> {
            try {
                for (StatusBarNotification item : listener.getActiveNotifications())
                    if ("com.android.shell".equals(item.getPackageName()) && "vox_pixel_probe".equals(item.getTag()))
                        listener.cancelNotification(item.getKey());
            } catch (RuntimeException ignored) { }
        });
    }

    static boolean refreshBatteryWarningBlocking() {
        RedMagicNotificationListener listener = activeListener.get();
        if (listener == null || listener.workPhoneHandler == null) {
            return false;
        }
        listener.workPhoneHandler.post(() ->
                listener.dismissActiveBatteryWarnings("settings changed"));
        return true;
    }

    static boolean refreshForwardingBaseline() {
        RedMagicNotificationListener listener = activeListener.get();
        if (listener == null || listener.workPhoneHandler == null) return false;
        listener.workPhoneHandler.post(() -> {
            try { Forwarding.get(listener).baseline(listener.getActiveNotifications()); }
            catch (RuntimeException ignored) { }
        });
        return true;
    }

    private boolean dismissBatteryWarning(StatusBarNotification sbn) {
        if (!RedMagicBatteryWarningBlocker.shouldBlock(this, sbn)) {
            return false;
        }
        try {
            cancelNotification(sbn.getKey());
            AutomationPrefs.log(this,
                    "Dismissed a RedMagic battery drain reminder.");
        } catch (RuntimeException e) {
            AutomationPrefs.log(this,
                    "Could not dismiss RedMagic battery drain reminder: " + e.getMessage());
        }
        return true;
    }

    private void dismissActiveBatteryWarnings(String reason) {
        if (!RedMagicBatteryWarningBlocker.enabled(this)) {
            return;
        }
        StatusBarNotification[] active;
        try {
            active = getActiveNotifications();
        } catch (RuntimeException e) {
            AutomationPrefs.log(this,
                    "Could not inspect active battery drain reminders: " + e.getMessage());
            return;
        }
        if (active == null) {
            return;
        }
        int dismissed = 0;
        for (StatusBarNotification sbn : active) {
            if (!RedMagicBatteryWarningBlocker.shouldBlock(this, sbn)) {
                continue;
            }
            try {
                cancelNotification(sbn.getKey());
                dismissed++;
            } catch (RuntimeException e) {
                AutomationPrefs.log(this,
                        "Could not dismiss RedMagic battery drain reminder: " + e.getMessage());
            }
        }
        if (dismissed > 0) {
            AutomationPrefs.log(this,
                    "Dismissed " + dismissed + " RedMagic battery drain reminder"
                            + (dismissed == 1 ? "" : "s") + " after " + reason + ".");
        }
    }

    private boolean shouldStrobe(StatusBarNotification sbn) {
        Notification notification = sbn.getNotification();
        if (notification == null) {
            return false;
        }
        if ((notification.defaults & Notification.DEFAULT_SOUND) != 0 || notification.sound != null) {
            return true;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationListenerService.Ranking ranking = new NotificationListenerService.Ranking();
            if (getCurrentRanking().getRanking(sbn.getKey(), ranking)) {
                NotificationChannel channel = ranking.getChannel();
                return channel != null
                        && channel.getImportance() >= NotificationManager.IMPORTANCE_DEFAULT
                        && channel.getSound() != null;
            }
        }
        return false;
    }
}

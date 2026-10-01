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
    private static final long GOOGLE_MESSAGES_CORRELATION_DELAY_MS = 5_000L;
    private static WeakReference<RedMagicNotificationListener> activeListener =
            new WeakReference<>(null);

    private final Map<String, Runnable> pendingGoogleMessages = new HashMap<>();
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
        dismissActiveBatteryWarnings("notification access connected");
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (dismissBatteryWarning(sbn)) {
            return;
        }
        queueWorkPhoneForwarding(sbn);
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
    public void onDestroy() {
        clearPendingGoogleMessages();
        if (activeListener.get() == this) {
            activeListener.clear();
        }
        super.onDestroy();
    }

    @Override
    public void onListenerDisconnected() {
        clearPendingGoogleMessages();
        if (activeListener.get() == this) {
            activeListener.clear();
        }
        super.onListenerDisconnected();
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

    private void clearPendingGoogleMessages() {
        if (workPhoneHandler != null) {
            for (Runnable pending : pendingGoogleMessages.values()) {
                workPhoneHandler.removeCallbacks(pending);
            }
        }
        pendingGoogleMessages.clear();
    }

    private void queueWorkPhoneForwarding(StatusBarNotification sbn) {
        if (!isGoogleMessageCandidate(sbn) || workPhoneHandler == null) {
            forwardForWorkPhone(sbn);
            return;
        }
        long receivedAtMs = System.currentTimeMillis();
        if (!WorkPhoneForwarder.shouldQueueGoogleMessagesNotification(this, receivedAtMs)) {
            return;
        }
        String key = googleMessageEventKey(sbn);
        Runnable previous = pendingGoogleMessages.remove(key);
        if (previous != null) {
            workPhoneHandler.removeCallbacks(previous);
        }
        final String pendingKey = key;
        Runnable pending = () -> {
            pendingGoogleMessages.remove(pendingKey);
            forwardForWorkPhone(sbn, receivedAtMs);
        };
        pendingGoogleMessages.put(key, pending);
        workPhoneHandler.postDelayed(pending, GOOGLE_MESSAGES_CORRELATION_DELAY_MS);
    }

    private static String googleMessageEventKey(StatusBarNotification sbn) {
        String notificationKey = sbn.getKey();
        if (notificationKey == null || notificationKey.length() == 0) {
            notificationKey = sbn.getPackageName()
                    + "|" + sbn.getId()
                    + "|" + String.valueOf(sbn.getTag());
        }
        Notification notification = sbn.getNotification();
        Bundle extras = notification.extras == null ? Bundle.EMPTY : notification.extras;
        Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (messages != null) {
            for (int index = messages.length - 1; index >= 0; index--) {
                if (!(messages[index] instanceof Bundle)) {
                    continue;
                }
                Bundle message = (Bundle) messages[index];
                CharSequence text = message.getCharSequence("text");
                if (text == null || text.length() == 0) {
                    long messageTime = message.getLong("time", 0L);
                    if (messageTime <= 0L) {
                        messageTime = notification.when > 0L
                                ? notification.when
                                : sbn.getPostTime();
                    }
                    return notificationKey + "|" + messageTime + "|empty";
                }
                long messageTime = message.getLong("time", 0L);
                if (messageTime <= 0L) {
                    messageTime = notification.when > 0L
                            ? notification.when
                            : sbn.getPostTime();
                }
                return notificationKey
                        + "|" + messageTime
                        + "|" + Integer.toHexString(text.toString().hashCode());
            }
        }
        CharSequence title = extras.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence text = extras.getCharSequence(Notification.EXTRA_TEXT);
        long messageTime = notification.when > 0L ? notification.when : sbn.getPostTime();
        int contentHash = 31 * String.valueOf(title).hashCode() + String.valueOf(text).hashCode();
        return notificationKey
                + "|" + messageTime
                + "|" + Integer.toHexString(contentHash);
    }

    private static boolean isGoogleMessageCandidate(StatusBarNotification sbn) {
        if (sbn == null
                || !WorkPhonePolicy.GOOGLE_MESSAGES_PACKAGE.equals(sbn.getPackageName())) {
            return false;
        }
        Notification notification = sbn.getNotification();
        return notification != null
                && Notification.CATEGORY_MESSAGE.equals(notification.category);
    }

    private void forwardForWorkPhone(StatusBarNotification sbn) {
        forwardForWorkPhone(sbn, System.currentTimeMillis());
    }

    private void forwardForWorkPhone(StatusBarNotification sbn, long receivedAtMs) {
        try {
            WorkPhoneForwarder.onNotificationPosted(this, sbn, receivedAtMs);
        } catch (RuntimeException e) {
            AutomationPrefs.log(this, "Work Phone notification forwarding failed.");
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

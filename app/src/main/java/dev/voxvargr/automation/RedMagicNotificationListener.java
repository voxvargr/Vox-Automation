package dev.voxvargr.automation;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.os.Build;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

public final class RedMagicNotificationListener extends NotificationListenerService {
    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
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

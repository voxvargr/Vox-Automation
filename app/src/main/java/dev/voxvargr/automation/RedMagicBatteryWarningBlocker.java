package dev.voxvargr.automation;

import android.app.Notification;
import android.content.Context;
import android.os.Build;
import android.service.notification.StatusBarNotification;

/** Matches only RedMagic's locked high-power app reminder channel. */
final class RedMagicBatteryWarningBlocker {
    static final String POWER_SAVER_PACKAGE = "com.zte.powersavemode";
    static final String BATTERY_DRAIN_CHANNEL = "com.zte.powersavemode.highpower";

    private RedMagicBatteryWarningBlocker() {
    }

    static boolean enabled(Context context) {
        return RedMagicCoolingStatus.enabled(context)
                && AutomationPrefs.enabled(
                context,
                AutomationPrefs.ENABLED_REDMAGIC_BLOCK_BATTERY_DRAIN_REMINDERS,
                true
        );
    }

    static boolean matches(String packageName, String channelId) {
        return POWER_SAVER_PACKAGE.equals(packageName)
                && BATTERY_DRAIN_CHANNEL.equals(channelId);
    }

    static boolean shouldBlock(Context context, StatusBarNotification sbn) {
        if (!enabled(context) || sbn == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return false;
        }
        Notification notification = sbn.getNotification();
        return notification != null
                && matches(sbn.getPackageName(), notification.getChannelId());
    }
}

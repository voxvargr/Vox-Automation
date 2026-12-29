package dev.voxvargr.automation;

import android.app.Notification;
import android.os.Build;

/** Keep notification row-icon preference and status-bar symbols consistent. */
final class NotificationIcons {
    // Public Notification.EXTRA_PREFER_SMALL_ICON on API37; compile SDK stays36.
    // Older Android/OEM builds can require a privileged permission for this hint;
    // leave their app-badge fallback to the launcher rather than request it there.
    static final String PREFER_SMALL_ICON = "android.app.preferSmallIcon";

    private NotificationIcons() { }

    static Notification.Builder apply(Notification.Builder builder, boolean transfer) {
        if (Build.VERSION.SDK_INT >= 37) builder.getExtras().putBoolean(PREFER_SMALL_ICON, true);
        return builder.setSmallIcon(transfer ? R.drawable.ic_stat_vox_transfer : R.drawable.ic_stat_vox);
    }
}

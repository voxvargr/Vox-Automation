package dev.voxvargr.automation;

import android.app.*;
import android.content.*;

final class FlashNotices {
    static void destination(Context context, String file) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(
                new NotificationChannel(
                        "flash_backup_results",
                        "Flash-a-holic backup results",
                        NotificationManager.IMPORTANCE_DEFAULT));
        Intent intent = new Intent(context, FlashActivity.class).putExtra("destination", file);
        PendingIntent open =
                PendingIntent.getActivity(
                        context,
                        7159,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(context, "flash_backup_results");
        NotificationIcons.apply(builder, false)
                .setContentTitle("Backup needs an off-device destination")
                .setContentText(
                        "Open Flash-a-holic to choose a Tailscale peer. Local storage is erased by"
                                + " a factory reset.")
                .setContentIntent(open)
                .setAutoCancel(true);
        try {
            manager.notify(7159, builder.build());
        } catch (SecurityException denied) {
            /* Durable pending destination remains visible on next open. */
        }
    }
}

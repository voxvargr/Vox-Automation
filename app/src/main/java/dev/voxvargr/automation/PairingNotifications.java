package dev.voxvargr.automation;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;

import org.json.JSONObject;

/** Explicit device approval has its own alert category, independent of ongoing status. */
final class PairingNotifications {
    static final String CHANNEL = "vox_pairing_requests";
    static final int ID = 7045;
    private static String shownRequest = "";
    private PairingNotifications() { }

    static boolean available(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return false;
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return false;
        if (Build.VERSION.SDK_INT >= 24 && !manager.areNotificationsEnabled()) return false;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
            if (channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
        }
        return true;
    }

    static synchronized void show(Context context, JSONObject pending) {
        if (pending == null || !available(context)) return;
        long remaining = pending.optLong("expiresMs") - System.currentTimeMillis();
        String requestId = pending.optString("requestId");
        if (remaining <= 0 || requestId.isEmpty()) { clear(context); return; }
        if (requestId.equals(shownRequest)) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.cancel(ID);
        BatteryDiagnostics.notification("cancel", ID, null, "PairingNotifications",
                "replace_pairing_request", "unknown");
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "Device pairing requests",
                    NotificationManager.IMPORTANCE_DEFAULT);
            channel.setDescription("Approve or reject another Vox device before notification pairing");
            manager.createNotificationChannel(channel);
        }
        Intent intent = new Intent(context, PairingApprovalActivity.class)
                .setData(Uri.parse("voxautomation://pairing/" + Uri.encode(requestId)))
                .putExtra("requestId", requestId);
        PendingIntent review = PendingIntent.getActivity(context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String peer = pending.optString("peerName", pending.optString("peerId", "Tailscale device"));
        String text = peer + " wants to pair with Vox. Check the device and approve.";
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, CHANNEL) : new Notification.Builder(context);
        NotificationIcons.apply(builder, false).setContentTitle("Vox device pairing request")
                .setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(review).setAutoCancel(true).setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .addAction(new Notification.Action.Builder(null, "Review / approve", review).build());
        if (Build.VERSION.SDK_INT >= 26) builder.setTimeoutAfter(remaining);
        try {
            manager.notify(ID, builder.build());
            BatteryDiagnostics.notification("notify", ID, null, "PairingNotifications",
                    "new_pairing_request", "unknown");
            shownRequest = requestId;
        }
        catch (RuntimeException ignored) { /* Pending approval remains available inside Vox. */ }
    }

    static synchronized void clear(Context context) {
        shownRequest = "";
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.cancel(ID);
            BatteryDiagnostics.notification("cancel", ID, null, "PairingNotifications",
                    "no_pending_pairing_request", "unknown");
        }
    }
}

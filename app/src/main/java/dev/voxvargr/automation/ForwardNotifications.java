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

import org.json.JSONArray;
import org.json.JSONObject;

/** Rendering is recoverable work after durable receipt; it is never the receipt transaction. */
final class ForwardNotifications {
    private static final String NORMAL = "vox_forward_messages";
    private static final String QUIET = "vox_forward_delayed";
    private static final int ID = 41;
    private final Context context;

    ForwardNotifications(Context context) { this.context = context.getApplicationContext(); }

    /** Local posting prerequisites only; this does not contact or test the paired Sender. */
    String readiness() {
        try { return availability(NORMAL); }
        catch (RuntimeException unavailable) { return "notification_service_unavailable"; }
    }

    private String availability(String channel) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return "notification_service_unavailable";
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return "notification_permission_blocked";
        if (Build.VERSION.SDK_INT >= 24 && !manager.areNotificationsEnabled()) {
            return "notifications_disabled";
        }
        channels(manager);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel configured = manager.getNotificationChannel(channel);
            if (configured != null && configured.getImportance() == NotificationManager.IMPORTANCE_NONE) {
                return "notification_channel_blocked";
            }
        }
        return "";
    }

    String post(JSONObject event, boolean alert) throws Exception {
        String channel = alert ? NORMAL : QUIET;
        String unavailable = availability(channel);
        if (!unavailable.isEmpty()) return unavailable;
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return "notification_service_unavailable";
        JSONObject content = event.getJSONObject("content");
        String source = event.optString("sourceName", "Vox device");
        String app = content.optString("appLabel", content.optString("package", "Notification"));
        String title = content.optString("title", "");
        String body = content.optString("expandedText", "");
        if (body.isEmpty()) body = content.optString("text", "");
        JSONArray messages = content.optJSONArray("messages");
        if (messages != null && messages.length() > 0) {
            StringBuilder lines = new StringBuilder();
            for (int index = 0; index < messages.length(); index++) {
                JSONObject entry = messages.getJSONObject(index);
                if (index > 0) lines.append('\n');
                String sender = entry.optString("sender");
                if (!sender.isEmpty()) lines.append(sender).append(": ");
                lines.append(entry.optString("text"));
            }
            body = lines.toString();
        }
        if (body.isEmpty()) body = content.optBoolean("contentUnavailable")
                ? "Notification content is unavailable or redacted." : "Forwarded notification";
        Intent record = new Intent(context, MainActivity.class)
                .setData(Uri.parse("voxautomation://forward/" + event.getString("eventId")))
                .putExtra("vox_forward_event_id", event.getString("eventId"));
        PendingIntent open = PendingIntent.getActivity(context, 0, record,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, channel) : new Notification.Builder(context);
        NotificationIcons.apply(builder, false)
                .setContentTitle(source + " · " + app + (title.isEmpty() ? "" : " · " + title))
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setContentIntent(open).setAutoCancel(true)
                .setOnlyAlertOnce(!alert).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setWhen(event.optLong("observedMs"));
        if (Build.VERSION.SDK_INT < 26 && alert) builder.setDefaults(Notification.DEFAULT_ALL);
        if (!alert) builder.setPriority(Notification.PRIORITY_LOW);
        manager.notify(tag(event), ID, builder.build());
        BatteryDiagnostics.notification("notify", ID, tag(event), "ForwardNotifications",
                alert ? "accepted_event_alert" : "accepted_event_quiet", "unknown");
        // Local lighting is best effort and never changes durable delivery/ACK semantics.
        try { PixelLightRuntime.forwarded(context, event, alert); } catch (RuntimeException ignored) { }
        return "";
    }

    void remove(JSONObject event) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.cancel(tag(event), ID);
            BatteryDiagnostics.notification("cancel", ID, tag(event), "ForwardNotifications",
                    "event_removed_or_expired", "unknown");
        }
        try { PixelLightRuntime.removeForwarded(context, event); } catch (RuntimeException ignored) { }
    }

    private String tag(JSONObject event) {
        return "vox:" + event.optString("sourceInstallationId") + ":" + event.optString("instanceId");
    }

    private void channels(NotificationManager manager) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationChannel normal = new NotificationChannel(NORMAL, "Forwarded notifications",
                NotificationManager.IMPORTANCE_DEFAULT);
        normal.setDescription("Notifications accepted from the authorized Vox sender");
        NotificationChannel delayed = new NotificationChannel(QUIET, "Delayed forwarded notifications",
                NotificationManager.IMPORTANCE_LOW);
        delayed.setDescription("Quiet recovery and delayed delivery updates");
        manager.createNotificationChannel(normal);
        manager.createNotificationChannel(delayed);
    }
}

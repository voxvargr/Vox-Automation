package dev.voxvargr.automation;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.service.notification.StatusBarNotification;

/** Retired compatibility surface. Old broadcasts can never send a carrier SMS after upgrade. */
final class WorkPhoneForwarder {
    private WorkPhoneForwarder() { }
    static synchronized boolean commitSettingsImport(SharedPreferences.Editor editor) {
        return editor != null && editor.commit();
    }
    static void onNotificationPosted(Context context, StatusBarNotification notification) { }
    static void onNotificationPosted(Context context, StatusBarNotification notification, long time) { }
    static void onIncomingSms(Context context, Intent intent) { }
    static void onIncomingSms(Context context, Intent intent, long time) { }
    static void onSmsPartSent(Context context, String batch, int part, int result) { }
    static void checkBattery(Context context) { }
    static void checkBattery(Context context, int percent) { }
    static void onPresenceChanged(Context context) { }
    static void onPresenceChanged(Context context, int percent) { }
    static boolean shouldQueueGoogleMessagesNotification(Context context, long time) { return false; }
    static SendResult sendTest(Context context) {
        return new SendResult(false, "SMS forwarding is retired. Configure Notification forwarding.");
    }
    static final class SendResult {
        final boolean success;
        final String message;
        SendResult(boolean success, String message) { this.success = success; this.message = message; }
    }
}

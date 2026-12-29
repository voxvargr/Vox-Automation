package dev.voxvargr.automation;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

final class DashcamReminder {
    static final String ACTION_REMINDER =
            "dev.voxvargr.automation.ACTION_DASHCAM_REMINDER";
    static final String ACTION_TURN_OFF =
            "dev.voxvargr.automation.ACTION_DASHCAM_TURN_OFF";

    private static final String CHANNEL_ID = "dashcam_reminders";
    private static final int NOTIFICATION_ID = 4103;
    private static final int REQUEST_REMINDER = 4104;
    private static final int REQUEST_TURN_OFF = 4105;
    private static final int REQUEST_OPEN_APP = 4106;
    private static final long REMINDER_DELAY_MS = 10L * 60L * 1000L;
    private static final Object LOCK = new Object();

    private DashcamReminder() {
    }

    static void onEnabled(Context context, boolean newActivation) {
        Context appContext = context.getApplicationContext();
        SharedPreferences prefs = AutomationPrefs.get(appContext);
        long enabledAt = prefs.getLong(AutomationPrefs.DASHCAM_ENABLED_AT_MS, 0L);
        if (newActivation || enabledAt <= 0L) {
            prefs.edit()
                    .putLong(AutomationPrefs.DASHCAM_ENABLED_AT_MS, System.currentTimeMillis())
                    .putBoolean(AutomationPrefs.DASHCAM_REMINDER_SHOWN, false)
                    .apply();
        }
        schedule(appContext);
    }

    static void onDisabled(Context context) {
        Context appContext = context.getApplicationContext();
        AutomationPrefs.get(appContext).edit()
                .remove(AutomationPrefs.DASHCAM_ENABLED_AT_MS)
                .remove(AutomationPrefs.DASHCAM_REMINDER_SHOWN)
                .apply();
        cancelAlarm(appContext);
        cancelNotification(appContext);
    }

    static void reconcile(Context context) {
        if (AutomationPrefs.get(context).getBoolean(AutomationPrefs.DASHCAM_MODE, false)) {
            onEnabled(context, false);
        } else {
            cancelAlarm(context);
            cancelNotification(context);
        }
    }

    static void showIfNeeded(Context context) {
        synchronized (LOCK) {
            Context appContext = context.getApplicationContext();
            SharedPreferences prefs = AutomationPrefs.get(appContext);
            if (!prefs.getBoolean(AutomationPrefs.DASHCAM_MODE, false)) {
                onDisabled(appContext);
                return;
            }
            if (prefs.getBoolean(AutomationPrefs.DASHCAM_REMINDER_SHOWN, false)) {
                return;
            }

            long enabledAt = prefs.getLong(AutomationPrefs.DASHCAM_ENABLED_AT_MS, 0L);
            long now = System.currentTimeMillis();
            if (enabledAt <= 0L) {
                prefs.edit().putLong(AutomationPrefs.DASHCAM_ENABLED_AT_MS, now).apply();
                schedule(appContext);
                return;
            }
            if (now < enabledAt + REMINDER_DELAY_MS) {
                schedule(appContext);
                return;
            }

            prefs.edit().putBoolean(AutomationPrefs.DASHCAM_REMINDER_SHOWN, true).apply();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    && appContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                AutomationPrefs.log(appContext,
                        "Dashcam reminder could not post because notification permission is disabled.");
                return;
            }

            NotificationManager manager = (NotificationManager)
                    appContext.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager == null) {
                return;
            }
            ensureChannel(appContext, manager);
            try {
                manager.notify(NOTIFICATION_ID, buildNotification(appContext));
                BatteryDiagnostics.notification("notify", NOTIFICATION_ID, null,
                        "DashcamReminder", "ten_minute_reminder", "unknown");
                AutomationPrefs.log(appContext, "Dashcam mode ten-minute reminder posted.");
            } catch (SecurityException e) {
                AutomationPrefs.log(appContext,
                        "Dashcam reminder notification was blocked: " + e.getMessage());
            }
        }
    }

    private static void schedule(Context context) {
        SharedPreferences prefs = AutomationPrefs.get(context);
        if (!prefs.getBoolean(AutomationPrefs.DASHCAM_MODE, false)
                || prefs.getBoolean(AutomationPrefs.DASHCAM_REMINDER_SHOWN, false)) {
            return;
        }
        long enabledAt = prefs.getLong(AutomationPrefs.DASHCAM_ENABLED_AT_MS, 0L);
        if (enabledAt <= 0L) {
            enabledAt = System.currentTimeMillis();
            prefs.edit().putLong(AutomationPrefs.DASHCAM_ENABLED_AT_MS, enabledAt).apply();
        }
        AlarmManager manager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (manager == null) {
            return;
        }
        long triggerAt = Math.max(
                enabledAt + REMINDER_DELAY_MS,
                System.currentTimeMillis() + 1000L
        );
        PendingIntent pendingIntent = reminderIntent(context);
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent);
    }

    private static Notification buildNotification(Context context) {
        PendingIntent openApp = PendingIntent.getActivity(
                context,
                REQUEST_OPEN_APP,
                new Intent(context, MainActivity.class),
                pendingIntentFlags()
        );
        PendingIntent turnOff = PendingIntent.getBroadcast(
                context,
                REQUEST_TURN_OFF,
                new Intent(context, AutomationReceiver.class).setAction(ACTION_TURN_OFF),
                pendingIntentFlags()
        );
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(context, CHANNEL_ID)
                : new Notification.Builder(context);
        return NotificationIcons.apply(builder, false)
                .setContentTitle(context.getString(R.string.dashcam_reminder_title))
                .setContentText(context.getString(R.string.dashcam_reminder_text))
                .setStyle(new Notification.BigTextStyle().bigText(
                        context.getString(R.string.dashcam_reminder_text)
                ))
                .setContentIntent(openApp)
                .addAction(new Notification.Action.Builder(
                        null,
                        context.getString(R.string.dashcam_reminder_turn_off),
                        turnOff
                ).build())
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_REMINDER)
                .setPriority(Notification.PRIORITY_DEFAULT)
                .build();
    }

    private static void ensureChannel(Context context, NotificationManager manager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.dashcam_reminder_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
        );
        channel.setDescription(context.getString(R.string.dashcam_reminder_channel_description));
        manager.createNotificationChannel(channel);
    }

    private static void cancelAlarm(Context context) {
        AlarmManager manager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (manager != null) {
            manager.cancel(reminderIntent(context));
        }
    }

    private static void cancelNotification(Context context) {
        NotificationManager manager = (NotificationManager)
                context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.cancel(NOTIFICATION_ID);
            BatteryDiagnostics.notification("cancel", NOTIFICATION_ID, null,
                    "DashcamReminder", "reminder_cleared", "unknown");
        }
    }

    private static PendingIntent reminderIntent(Context context) {
        Intent intent = new Intent(context, AutomationReceiver.class).setAction(ACTION_REMINDER);
        return PendingIntent.getBroadcast(
                context,
                REQUEST_REMINDER,
                intent,
                pendingIntentFlags()
        );
    }

    private static int pendingIntentFlags() {
        return PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
    }
}

package dev.voxvargr.automation;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;

/** User-enabled persistent private peer listener. File sends have their own UIDT lifecycle. */
public final class ForwardConnectionService extends Service {
    private static final String CHANNEL = "vox_private_connection";
    private static final int ID = 3040;
    static boolean start(Context c) {
        if (Build.VERSION.SDK_INT < 26)
            return false;
        if (active != null)
            return true;
        try {
            c.startForegroundService(new Intent(c, ForwardConnectionService.class));
            return true;
        } catch (RuntimeException e) {
            AutomationPrefs.log(
                c, "Private connection needs Vox reopened: " + e.getClass().getSimpleName());
            return false;
        }
    }
    static void update(Context c) {
        // Status callbacks must not start another service from the background.
        if (active != null)
            active.showNotification();
    }
    private static volatile ForwardConnectionService active;
    static boolean isRunning() {
        return active != null;
    }
    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT < 26) {
            stopSelf();
            return;
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(
            CHANNEL, "Private connection", NotificationManager.IMPORTANCE_LOW));
        Notification n = notification();
        try {
            if (Build.VERSION.SDK_INT >= 34)
                startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else
                startForeground(ID, n);
            active = this;
        } catch (RuntimeException failure) {
            ForwardRuntime.get(this).serviceUnavailable();
            stopSelf();
        }
    }
    private Notification notification() {
        PendingIntent open =
            PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, CHANNEL)
            : new Notification.Builder(this);
        return builder.setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Vox private connection")
            .setContentText(ForwardRuntime.get(this).status())
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build();
    }
    private void showNotification() {
        try {
            getSystemService(NotificationManager.class).notify(ID, notification());
        } catch (SecurityException ignored) {
        }
    }
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (active != this) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        ForwardRuntime.get(this).restore();
        return START_STICKY;
    }
    @Override
    public void onDestroy() {
        active = null;
        ForwardRuntime.get(this).serviceUnavailable();
        super.onDestroy();
    }
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

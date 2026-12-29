package dev.voxvargr.automation;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/** User-enabled persistent private peer listener. File sends have their own UIDT lifecycle. */
public final class ForwardConnectionService extends Service {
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
        ForwardConnectionService current = active;
        if (current != null)
            current.showNotification();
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
        try {
            OngoingNotification.start(this, "Private connection: " + ForwardRuntime.get(this).status());
            active = this;
        } catch (RuntimeException failure) {
            ForwardRuntime.get(this).serviceUnavailable();
            stopSelf();
        }
    }
    private void showNotification() {
        OngoingNotification.update(this, "Private connection: " + ForwardRuntime.get(this).status());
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
        OngoingNotification.stop(this);
        super.onDestroy();
    }
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

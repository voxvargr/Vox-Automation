package dev.voxvargr.automation;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/** Ordinary app FGS; privileged services never own a second notification. */
public final class PixelLightsService extends Service {
    @Override public void onCreate() {
        super.onCreate();
        OngoingNotification.start(this, "Pixel lights: starting");
        PixelLightRuntime.attach(this);
    }
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!PixelLightStore.enabled(this)) { stopSelf(); return START_NOT_STICKY; }
        PixelLightRuntime.reconcile(this);
        return START_NOT_STICKY;
    }
    @Override public void onDestroy() {
        PixelLightRuntime.detach(this);
        OngoingNotification.stop(this);
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}

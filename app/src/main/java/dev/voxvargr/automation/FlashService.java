package dev.voxvargr.automation;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/** Finite user-started disk work; reuses the existing single ongoing status card. */
public final class FlashService extends Service {
    private FlashManager manager;
    private String owner;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        manager = FlashManager.get(this);
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        OngoingNotification.start(this, "Flash-a-holic: preparing backup / restore");
        String run = intent.getStringExtra("token");
        owner = run;
        manager.setForegroundUpdate(
                () -> OngoingNotification.update(this, "Flash-a-holic: " + manager.status));
        if (!manager.launch(
                run,
                () -> {
                    if (!java.util.Objects.equals(owner, run)) return;
                    manager.setForegroundUpdate(null);
                    OngoingNotification.stop(this);
                    stopSelf(startId);
                })) {
            manager.setForegroundUpdate(null);
            OngoingNotification.stop(this);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onTimeout(int startId, int type) {
        if (manager != null) manager.cancel(owner);
        OngoingNotification.stop(this);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        if (manager != null) {
            manager.setForegroundUpdate(null);
            if (manager.busy()) manager.cancel(owner);
        }
        OngoingNotification.stop(this);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

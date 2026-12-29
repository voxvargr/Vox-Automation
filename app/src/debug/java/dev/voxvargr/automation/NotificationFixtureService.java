package dev.voxvargr.automation;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/** Debug-only foreground service without hardware, network, or preference side effects. */
public abstract class NotificationFixtureService extends Service {
    static final String UPDATE = "dev.voxvargr.automation.fixture.UPDATE";
    static final String STOP = "dev.voxvargr.automation.fixture.STOP";
    static final String LABEL = "label";
    static final String TRANSFER_STATUS = "dev.voxvargr.automation.fixture.TRANSFER_STATUS";

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || STOP.equals(intent.getAction())) {
            OngoingNotification.stop(this);
            stopSelf();
            return START_NOT_STICKY;
        }
        String label = intent.getStringExtra(LABEL);
        if (TRANSFER_STATUS.equals(intent.getAction())) OngoingNotification.startTransferStatus(this, label);
        else if (UPDATE.equals(intent.getAction())) OngoingNotification.update(this, label);
        else OngoingNotification.start(this, label);
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        OngoingNotification.stop(this);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    public static final class First extends NotificationFixtureService { }
    public static final class Second extends NotificationFixtureService { }
    public static final class Third extends NotificationFixtureService { }
}

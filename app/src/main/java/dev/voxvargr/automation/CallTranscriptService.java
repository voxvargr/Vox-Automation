package dev.voxvargr.automation;

import android.app.Service;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/** Android 8-13 finite foreground fallback for an explicit Check recordings tap. */
public final class CallTranscriptService extends Service {
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean ownsRun;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (ownsRun) return START_NOT_STICKY;
        OngoingNotification.startTransferStatus(this, "Checking call recordings");
        CallTranscriptManager manager = CallTranscriptManager.get(this);
        boolean started = manager.start(new CallTranscriptManager.Listener() {
            @Override public void status(String message) {
                main.post(() -> OngoingNotification.update(CallTranscriptService.this, message));
            }

            @Override public void complete(String message) {
                main.post(() -> {
                    ownsRun = false;
                    OngoingNotification.stop(CallTranscriptService.this);
                    stopSelf();
                });
            }
        });
        if (started) {
            ownsRun = true;
        } else {
            OngoingNotification.stop(this);
            stopSelf(startId);
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        if (ownsRun) CallTranscriptManager.get(this).cancel();
        ownsRun = false;
        main.removeCallbacksAndMessages(null);
        OngoingNotification.stop(this);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}

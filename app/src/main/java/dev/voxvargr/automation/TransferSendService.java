package dev.voxvargr.automation;

import android.app.Service;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.HashSet;
import java.util.Set;

/** Android 8–13 finite, user-started dataSync fallback; also receives notification Cancel actions. */
public final class TransferSendService extends Service {
    // Service lifecycle and notification ownership are serialized on Android's main thread.
    private final Set<String> active = new HashSet<>();
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (android.os.Build.VERSION.SDK_INT < 26) { stopSelf(startId); return START_NOT_STICKY; }
        if (intent == null) { stopSelf(startId); return START_NOT_STICKY; }
        String batch = intent.getStringExtra(FileTransfers.EXTRA_BATCH);
        if (batch == null) { stopSelf(startId); return START_NOT_STICKY; }
        FileTransfers files = FileTransfers.get(this);
        if ("cancel".equals(intent.getAction())) {
            files.cancelBatch(batch);
            if (active.isEmpty()) stopSelf(startId);
            return START_NOT_STICKY;
        }
        OngoingNotification.startTransfer(this, files.progressNotification(batch));
        if (active.add(batch)) files.io.execute(() -> {
            try {
                files.runBatch(batch, () -> main.post(() -> {
                    if (active.contains(batch)) {
                        OngoingNotification.updateTransfer(this, files.progressNotification(batch));
                    }
                }));
            }
            finally {
                main.post(() -> {
                    if (!active.remove(batch)) return;
                    if (active.isEmpty()) {
                        OngoingNotification.stop(this);
                        stopSelf();
                    } else {
                        OngoingNotification.updateTransfer(this, files.progressNotification(active.iterator().next()));
                    }
                });
            }
        });
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        for (String batch : active) FileTransfers.get(this).cancelBatch(batch);
        active.clear();
        main.removeCallbacksAndMessages(null);
        OngoingNotification.stop(this);
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}

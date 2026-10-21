package dev.voxvargr.automation;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/** Android 8–13 finite, user-started dataSync fallback; also receives notification Cancel actions. */
public final class TransferSendService extends Service {
    private final java.util.Set<String> active = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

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
        startForeground(FileTransfers.NOTIFICATION_ID, files.progressNotification(batch));
        if (active.add(batch)) files.io.execute(() -> {
            try { files.runBatch(batch, () -> {
                android.app.NotificationManager manager = getSystemService(android.app.NotificationManager.class);
                try { manager.notify(FileTransfers.NOTIFICATION_ID, files.progressNotification(batch)); } catch (SecurityException ignored) { }
            }); }
            finally {
                active.remove(batch);
                if (active.isEmpty()) { stopForeground(true); stopSelf(); }
            }
        });
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        for (String batch : active) FileTransfers.get(this).cancelBatch(batch);
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}

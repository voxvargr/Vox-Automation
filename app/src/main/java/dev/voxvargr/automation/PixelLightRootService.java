package dev.voxvargr.automation;

import android.content.Intent;
import android.os.IBinder;

import com.topjohnwu.superuser.ipc.RootService;

/** libsu starts this service only after the user explicitly chooses root access. */
public final class PixelLightRootService extends RootService {
    private PixelLightBackend backend;

    @Override public IBinder onBind(Intent intent) {
        if (backend == null) backend = new PixelLightBackend(this);
        return backend;
    }

    @Override public boolean onUnbind(Intent intent) {
        if (backend != null) backend.shutdown();
        backend = null;
        return false;
    }

    @Override public void onDestroy() {
        if (backend != null) backend.shutdown();
        backend = null;
        super.onDestroy();
    }
}

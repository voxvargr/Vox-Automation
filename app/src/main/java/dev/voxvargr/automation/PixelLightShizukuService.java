package dev.voxvargr.automation;

import android.content.Context;

/** Shizuku supplies the package Context; the caller cannot supply a trusted UID in IPC. */
public final class PixelLightShizukuService extends PixelLightBackend {
    public PixelLightShizukuService(Context context) { super(context); }

    @Override public void destroy() {
        super.destroy();
        // This is a dedicated, non-daemon Shizuku user-service process.
        System.exit(0);
    }
}

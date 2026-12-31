package dev.voxvargr.automation;

import android.app.Application;

/** Migration precedes every activity, system listener, receiver and native handler. */
public final class VoxApplication extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        OngoingNotification.initialize(this);
        TranscriptRetirement.apply(this);
        PlusAiLegacyCleanup.run(this);
        if (!AutomationPrefs.get(this).contains(Forwarding.NODE_NAME)) {
            String name = ("vox-" + android.os.Build.MODEL)
                              .toLowerCase(java.util.Locale.ROOT)
                              .replaceAll("[^a-z0-9]+", "-")
                              .replaceAll("-+$", "");
            AutomationPrefs.get(this)
                .edit()
                .putString(Forwarding.NODE_NAME, name.substring(0, Math.min(63, name.length())))
                .apply();
        }
        Forwarding.get(this);
        FileTransfers.get(this);
        TailscaleUpdateChecker.initialize(this);
    }
}

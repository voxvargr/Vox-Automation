package dev.voxvargr.automation;

import android.app.job.*;
import android.os.*;

/** Ordinary daily job. Android may defer or stop it; no background foreground-service launch. */
public final class FlashScheduleJob extends JobService {
    private final Handler main = new Handler(Looper.getMainLooper());
    private Object active;
    private FlashManager manager;
    private String owner;
    private final Runnable deadline =
            () -> {
                if (active != null) manager.cancel(owner);
            };

    @Override
    public boolean onStartJob(JobParameters parameters) {
        manager = FlashManager.get(this);
        if (manager.busy()) return false;
        Object run = new Object();
        active = run;
        try {
            manager.start(
                    "Daily Flash-a-holic backup",
                    p -> FlashSchedule.run(this, p),
                    false,
                    null,
                    () -> {
                        if (active != run) return;
                        active = null;
                        main.removeCallbacks(deadline);
                        jobFinished(parameters, false);
                    });
            owner = manager.operationToken();
            main.postDelayed(deadline, 8 * 60 * 1000L);
            return true;
        } catch (Exception failure) {
            active = null;
            return false;
        }
    }

    @Override
    public boolean onStopJob(JobParameters parameters) {
        if (active != null) {
            active = null;
            manager.cancel(owner);
        }
        main.removeCallbacks(deadline);
        return false;
    }

    @Override
    public void onDestroy() {
        if (active != null) {
            active = null;
            manager.cancel(owner);
        }
        main.removeCallbacks(deadline);
        super.onDestroy();
    }
}

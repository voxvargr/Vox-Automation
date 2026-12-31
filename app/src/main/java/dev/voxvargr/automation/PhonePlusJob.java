package dev.voxvargr.automation;

import android.app.job.*;
import android.os.Handler;
import android.os.Looper;

/** One non-persisted check per step. A later step uses a distinct job ID. */
public final class PhonePlusJob extends JobService {
    private final Handler main = new Handler(Looper.getMainLooper());
    private PhonePlusMonitor.Run active;
    private JobParameters current;

    @Override public boolean onStartJob(JobParameters params) {
        int step = params.getJobId() - PhonePlusMonitor.JOB;
        if (active != null || step < 0 || step >= PhonePlusMonitor.DELAYS.length) return false;
        current = params;
        active = PhonePlusMonitor.begin(this, step, () -> main.post(() -> {
            if (current != params) return;
            current = null;
            active = null;
            jobFinished(params, false);
        }));
        return active != null;
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (current == params && active != null) {
            active.stopped = true;
            current = null;
            active = null;
        }
        return false;
    }
}

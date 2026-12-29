package dev.voxvargr.automation;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.os.Handler;
import android.os.Looper;

/** Ordinary constrained jobs perform finite slices and release the node between desktop polls. */
public final class CallTranscriptAutoJobService extends JobService {
    private final Handler main = new Handler(Looper.getMainLooper());
    private Run active;

    private static final class Run {
        final JobParameters parameters;
        final long generation;
        final long scheduleToken;

        Run(JobParameters parameters, long generation, long scheduleToken) {
            this.parameters = parameters;
            this.generation = generation;
            this.scheduleToken = scheduleToken;
        }
    }

    @Override public boolean onStartJob(JobParameters parameters) {
        if (active != null) return false;
        long scheduleToken = parameters.getExtras().getLong(CallTranscriptAuto.SCHEDULE_TOKEN, 0L);
        long generation = CallTranscriptAuto.beginSlice(this, scheduleToken);
        if (generation < 0L) return false;
        Run run = new Run(parameters, generation, scheduleToken);
        active = run;
        boolean started = CallTranscriptManager.get(this).startAutomatic(new CallTranscriptManager.Listener() {
            @Override public void status(String message) { }

            @Override public void complete(String message) {
                main.post(() -> finish(run, false));
            }
        });
        if (!started) {
            active = null;
            // No asynchronous platform work started, so returning false finishes this run.
            main.post(() -> CallTranscriptAuto.completeSlice(this,
                    run.generation, run.scheduleToken, true));
            return false;
        }
        return true;
    }

    private void finish(Run run, boolean wasBusy) {
        if (active != run) return;
        active = null;
        // Finish the old platform run before scheduling another job with the same ID.
        jobFinished(run.parameters, false);
        CallTranscriptAuto.completeSlice(this, run.generation, run.scheduleToken, wasBusy);
    }

    @Override public boolean onStopJob(JobParameters parameters) {
        if (active == null || active.parameters.getJobId() != parameters.getJobId()
                || active.scheduleToken != parameters.getExtras()
                        .getLong(CallTranscriptAuto.SCHEDULE_TOKEN, 0L)) return false;
        Run stopped = active;
        active = null;
        CallTranscriptManager.get(this).cancelAutomatic();
        return CallTranscriptAuto.stopSlice(this, stopped.scheduleToken);
    }

    @Override public void onDestroy() {
        if (active != null) {
            Run stopped = active;
            active = null;
            CallTranscriptManager.get(this).cancelAutomatic();
            CallTranscriptAuto.stopSlice(this, stopped.scheduleToken);
        }
        // A queued busy-run completion must still release its scheduler token. Finished
        // worker callbacks are harmless because finish() verifies the exact Run instance.
        super.onDestroy();
    }
}

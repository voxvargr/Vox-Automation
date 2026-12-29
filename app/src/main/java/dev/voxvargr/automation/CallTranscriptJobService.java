package dev.voxvargr.automation;

import android.app.job.JobParameters;
import android.app.job.JobService;

import java.util.concurrent.ConcurrentHashMap;

/** Android 14+ user-initiated recording check; never scheduled without a visible tap. */
@android.annotation.TargetApi(34)
public final class CallTranscriptJobService extends JobService {
    private final ConcurrentHashMap<Integer, JobParameters> active = new ConcurrentHashMap<>();

    @Override public boolean onStartJob(JobParameters parameters) {
        if (active.containsKey(parameters.getJobId())) return false;
        OngoingNotification.startJob(this, parameters,
                CallTranscriptWork.notification(this, "Starting"), "Checking call recordings");
        active.put(parameters.getJobId(), parameters);
        boolean started = CallTranscriptManager.get(this).start(new CallTranscriptManager.Listener() {
            @Override public void status(String message) {
                OngoingNotification.updateJob(CallTranscriptJobService.this, parameters,
                        CallTranscriptWork.notification(CallTranscriptJobService.this, message),
                        "Checking call recordings");
            }

            @Override public void complete(String message) {
                if (!active.remove(parameters.getJobId(), parameters)) return;
                OngoingNotification.finishJob(CallTranscriptJobService.this, parameters);
                jobFinished(parameters, false);
            }
        });
        if (!started) {
            active.remove(parameters.getJobId(), parameters);
            OngoingNotification.finishJob(this, parameters);
            return false;
        }
        return true;
    }

    @Override public boolean onStopJob(JobParameters parameters) {
        if (active.remove(parameters.getJobId()) != null) CallTranscriptManager.get(this).cancel();
        OngoingNotification.stopJob(this, parameters);
        return false;
    }

    @Override public void onDestroy() {
        if (!active.isEmpty()) CallTranscriptManager.get(this).cancel();
        for (JobParameters parameters : active.values()) {
            OngoingNotification.finishJob(this, parameters);
        }
        active.clear();
        super.onDestroy();
    }
}

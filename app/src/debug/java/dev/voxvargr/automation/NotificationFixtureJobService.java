package dev.voxvargr.automation;

import android.app.Notification;
import android.app.job.JobParameters;
import android.app.job.JobService;

import java.util.concurrent.ConcurrentHashMap;

/** Debug-only real JobService; it holds no files, sockets, or device state. */
@android.annotation.TargetApi(34)
public final class NotificationFixtureJobService extends JobService {
    private static final ConcurrentHashMap<Integer, Running> running = new ConcurrentHashMap<>();

    private static final class Running {
        final NotificationFixtureJobService service;
        final JobParameters parameters;
        Running(NotificationFixtureJobService service, JobParameters parameters) {
            this.service = service;
            this.parameters = parameters;
        }
    }

    @Override public boolean onStartJob(JobParameters parameters) {
        OngoingNotification.startJob(this, parameters,
                progress(parameters.getExtras().getString("label")));
        running.put(parameters.getJobId(), new Running(this, parameters));
        return true;
    }

    @Override public boolean onStopJob(JobParameters parameters) {
        running.remove(parameters.getJobId());
        OngoingNotification.stopJob(this, parameters);
        return false;
    }

    static boolean isRunning(int id) { return running.containsKey(id); }

    static void finish(int id) {
        Running owner = running.remove(id);
        if (owner == null) return;
        OngoingNotification.finishJob(owner.service, owner.parameters);
        owner.service.jobFinished(owner.parameters, false);
    }

    static void update(int id, String label) {
        Running owner = running.get(id);
        if (owner != null) OngoingNotification.updateJob(owner.service, owner.parameters,
                owner.service.progress(label));
    }

    static Runnable lateCallbacks(int id, String label) {
        Running owner = running.get(id);
        if (owner == null) return null;
        return () -> {
            OngoingNotification.updateJob(owner.service, owner.parameters, owner.service.progress(label));
            OngoingNotification.finishJob(owner.service, owner.parameters);
            owner.service.jobFinished(owner.parameters, false);
        };
    }

    private Notification progress(String label) {
        return new Notification.Builder(this, OngoingNotification.CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_vox_transfer)
                .setContentTitle(label).setContentText(label)
                .setOngoing(true).setOnlyAlertOnce(true).setProgress(100, 10, false).build();
    }
}

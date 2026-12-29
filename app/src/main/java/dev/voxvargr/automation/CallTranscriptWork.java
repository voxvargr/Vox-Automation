package dev.voxvargr.automation;

import android.app.Notification;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;

/** Starts a finite manual transfer using the platform's user-visible work primitive. */
final class CallTranscriptWork {
    private static final int JOB_ID = 0x43414c4c;

    private CallTranscriptWork() { }

    static void schedule(Context context) throws Exception {
        if (TranscriptRetirement.retired()) throw new IllegalStateException("Desktop transcription is retired.");
        CallTranscriptManager.get(context).validateReadyForSchedule();
        if (Build.VERSION.SDK_INT >= 34) {
            JobInfo job = new JobInfo.Builder(JOB_ID,
                    new ComponentName(context, CallTranscriptJobService.class))
                    .setUserInitiated(true)
                    .setRequiredNetwork(new NetworkRequest.Builder()
                            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            .build())
                    .build();
            if (context.getSystemService(JobScheduler.class).schedule(job)
                    != JobScheduler.RESULT_SUCCESS) {
                throw new IllegalStateException("Android could not start the recording check");
            }
        } else if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(new Intent(context, CallTranscriptService.class));
        } else {
            throw new IllegalStateException("Call transcript transfers require Android 8 or newer");
        }
    }

    static Notification notification(Context context, String detail) {
        OngoingNotification.ensureChannel(context);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, OngoingNotification.CHANNEL)
                : new Notification.Builder(context);
        return NotificationIcons.apply(builder, true)
                .setContentTitle("Call transcript transfer")
                .setContentText(detail)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setProgress(0, 0, true)
                .build();
    }
}

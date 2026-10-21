package dev.voxvargr.automation;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.PersistableBundle;

/** Android 14+ user-initiated jobs; scheduled only by an explicit visible Send/Retry action. */
@android.annotation.TargetApi(34)
public final class TransferJobService extends JobService {
    static void schedule(Context context, String batch) {
        if (android.os.Build.VERSION.SDK_INT < 34) throw new IllegalStateException("User-initiated transfer jobs require Android 14 or newer.");
        PersistableBundle extras = new PersistableBundle(); extras.putString(FileTransfers.EXTRA_BATCH, batch);
        long size = 0;
        for (org.json.JSONObject file : FileTransfers.get(context).batch(batch)) size += Math.max(0, file.optLong("size", 0));
        JobInfo.Builder builder = new JobInfo.Builder(jobId(batch), new ComponentName(context, TransferJobService.class))
                .setUserInitiated(true).setRequiredNetwork(new NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()).setExtras(extras);
        if (size > 0) builder.setEstimatedNetworkBytes(0, size);
        android.content.ClipData grants = FileTransfers.get(context).sourceGrants(batch);
        if (grants != null) builder.setClipData(grants, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
        int result = context.getSystemService(JobScheduler.class).schedule(builder.build());
        if (result != JobScheduler.RESULT_SUCCESS) throw new IllegalStateException("Android could not start the transfer. Keep Vox open and try Send again.");
    }

    private static int jobId(String batch) { return 0x40000000 | (batch.hashCode() & 0x3fffffff); }

    @Override public boolean onStartJob(JobParameters parameters) {
        if (android.os.Build.VERSION.SDK_INT < 34) return false;
        String batch = parameters.getExtras().getString(FileTransfers.EXTRA_BATCH);
        if (batch == null) return false;
        FileTransfers transfers = FileTransfers.get(this);
        setNotification(parameters, jobId(batch), transfers.progressNotification(batch), JOB_END_NOTIFICATION_POLICY_REMOVE);
        transfers.io.execute(() -> {
            transfers.runBatch(batch, () -> {
                try { setNotification(parameters, jobId(batch), transfers.progressNotification(batch), JOB_END_NOTIFICATION_POLICY_REMOVE); }
                catch (RuntimeException ignored) { }
            });
            jobFinished(parameters, false);
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters parameters) {
        String batch = parameters.getExtras().getString(FileTransfers.EXTRA_BATCH);
        if (batch != null) FileTransfers.get(this).cancelBatch(batch);
        // A user stop is never an authorization to silently retransmit.
        return false;
    }
}

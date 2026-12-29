package dev.voxvargr.automation;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;

import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** One status card shared by independent foreground services and user-initiated transfers. */
final class OngoingNotification {
    static final String CHANNEL = "vox_ongoing_activity";
    static final int ID = 7043;
    private static final Map<Object, Entry> owners = new LinkedHashMap<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static long generation;
    private static long lastPostMs;
    private static boolean publishPending;
    private static final OngoingStatusPolicy statusPolicy = new OngoingStatusPolicy();

    private static final class Entry {
        final String text;
        final Notification transfer;
        final JobParameters parameters;
        final boolean transferIcon;
        Entry(String text, Notification transfer) {
            this(text, transfer, null);
        }
        Entry(String text, Notification transfer, JobParameters parameters) {
            this(text, transfer, parameters, transfer != null);
        }
        Entry(String text, Notification transfer, JobParameters parameters, boolean transferIcon) {
            this.text = text;
            this.transfer = transfer;
            this.parameters = parameters;
            this.transferIcon = transferIcon;
        }
    }

    private static final class JobKey {
        final JobService service;
        final int id;
        JobKey(JobService service, JobParameters parameters) {
            this.service = service;
            this.id = parameters.getJobId();
        }
        @Override public boolean equals(Object other) {
            return other instanceof JobKey && ((JobKey) other).service == service
                    && ((JobKey) other).id == id;
        }
        @Override public int hashCode() { return 31 * System.identityHashCode(service) + id; }
    }

    private OngoingNotification() { }

    static synchronized void initialize(Context context) {
        // Recover a detached card if Android killed the previous process before cleanup.
        if (owners.isEmpty()) publish(context);
    }

    static synchronized void notificationSettingsChanged(Context context, Intent intent) {
        if (owners.isEmpty() || intent.getBooleanExtra(NotificationManager.EXTRA_BLOCKED_STATE, false)) return;
        String action = intent.getAction();
        if (!NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED.equals(action)
                && !(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED.equals(action)
                && CHANNEL.equals(intent.getStringExtra(NotificationManager.EXTRA_NOTIFICATION_CHANNEL_ID)))) return;
        // Re-enabling the category must restore unchanged status without a periodic repost.
        statusPolicy.invalidate();
        diagnostic("update_request", "AutomationReceiver", "notification_settings_unblocked", "unknown");
        publish(context);
    }

    static synchronized void start(Service service, String text) {
        attachService(service, new Entry(text, null));
    }

    static synchronized void startTransferStatus(Service service, String text) {
        attachService(service, new Entry(text, null, null, true));
    }

    private static void attachService(Service service, Entry entry) {
        Entry previous = owners.put(service, entry);
        generation++;
        try {
            // The two-argument overload retains each service's own manifest foreground type.
            service.startForeground(ID, build(service));
            lastPostMs = SystemClock.uptimeMillis();
            statusPolicy.published(plainStatus());
            diagnostic("startForeground", service.getClass().getSimpleName(), "service_attach", "unknown");
        } catch (RuntimeException failure) {
            statusPolicy.invalidate();
            if (previous == null) owners.remove(service);
            else owners.put(service, previous);
            publish(service);
            throw failure;
        }
    }

    static synchronized void update(Service service, String text) {
        Entry previous = owners.get(service);
        if (previous == null) return;
        if (previous.transfer == null && Objects.equals(previous.text, text)) {
            // Retry an unsubmitted aggregate after a failed notify or queued job snapshot.
            if (statusPolicy.shouldPublish(plainStatus())) publish(service);
            else diagnostic("skip", service.getClass().getSimpleName(), "same_owner_status", "false");
            return;
        }
        owners.put(service, new Entry(text, null, null, previous.transferIcon));
        diagnostic("update_request", service.getClass().getSimpleName(), "owner_status", "true");
        publish(service);
    }

    static synchronized void startTransfer(Service service, Notification progress) {
        attachService(service, new Entry("Sending files via Taildrop", progress));
    }

    static synchronized void updateTransfer(Service service, Notification progress) {
        if (!owners.containsKey(service)) return;
        owners.put(service, new Entry("Sending files via Taildrop", progress));
        diagnostic("update_request", service.getClass().getSimpleName(), "transfer_progress", "unknown");
        publish(service);
    }

    static synchronized void stop(Service service) {
        if (owners.remove(service) == null) return;
        generation++;
        if (owners.isEmpty()) {
            service.stopForeground(true);
        } else if (Build.VERSION.SDK_INT >= 24) {
            // Android's FGS cleanup knows about other services, but not JobService owners.
            service.stopForeground(Service.STOP_FOREGROUND_DETACH);
        } else {
            service.stopForeground(false);
        }
        publish(service);
    }

    @android.annotation.TargetApi(34)
    static synchronized void startJob(JobService service, JobParameters parameters,
                                      Notification progress) {
        startJob(service, parameters, progress, "Sending files via Taildrop");
    }

    @android.annotation.TargetApi(34)
    static synchronized void startJob(JobService service, JobParameters parameters,
                                      Notification progress, String text) {
        JobKey key = new JobKey(service, parameters);
        Entry previous = owners.put(key, new Entry(text, progress, parameters));
        generation++;
        try {
            // REMOVE can cancel the shared card even when an unrelated FGS still owns it.
            service.setNotification(parameters, ID, build(service),
                    JobService.JOB_END_NOTIFICATION_POLICY_DETACH);
            lastPostMs = SystemClock.uptimeMillis();
            statusPolicy.invalidate();
            diagnostic("setNotification", service.getClass().getSimpleName(), "job_attach", "unknown");
            refreshAfterJobMessage(service);
        } catch (RuntimeException failure) {
            if (previous == null) owners.remove(key);
            else owners.put(key, previous);
            publish(service);
            throw failure;
        }
    }

    @android.annotation.TargetApi(34)
    static synchronized void updateJob(JobService service, JobParameters parameters,
                                       Notification progress) {
        updateJob(service, parameters, progress, "Sending files via Taildrop");
    }

    @android.annotation.TargetApi(34)
    static synchronized void updateJob(JobService service, JobParameters parameters,
                                       Notification progress, String text) {
        JobKey key = new JobKey(service, parameters);
        Entry current = owners.get(key);
        if (current == null || current.parameters != parameters) return;
        owners.put(key, new Entry(text, progress, parameters));
        diagnostic("update_request", service.getClass().getSimpleName(), "job_progress", "unknown");
        // The initial setNotification already associated this job with the shared ID.
        // Normal progress updates can be coalesced without repeatedly enqueueing a job message.
        publish(service);
    }

    static synchronized void finishJob(JobService service, JobParameters parameters) {
        JobKey key = new JobKey(service, parameters);
        Entry current = owners.get(key);
        // A late worker completion must not finish a replacement run of the same job ID.
        if (current == null || current.parameters != parameters) return;
        owners.remove(key);
        generation++;
        publish(service);
    }

    static synchronized void stopJob(JobService service, JobParameters parameters) {
        // onStopJob receives a fresh Parcelable, not the onStartJob object.
        if (owners.remove(new JobKey(service, parameters)) == null) return;
        generation++;
        publish(service);
    }

    private static void refreshAfterJobMessage(Context context) {
        Context app = context.getApplicationContext();
        // JobService.setNotification queues a message. Follow it with current aggregate
        // content so an already-finished job's queued snapshot cannot win the race.
        main.post(() -> {
            synchronized (OngoingNotification.class) {
                // An asynchronous job snapshot may have replaced even identical prior content.
                statusPolicy.invalidate();
                publish(app);
            }
        });
    }

    private static void publish(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        if (owners.isEmpty()) {
            statusPolicy.invalidate();
            manager.cancel(ID);
            diagnostic("cancel", "OngoingNotification", "no_owners", "unknown");
            // jobFinished is asynchronous. Cancellation is ignored until Android releases
            // FLAG_USER_INITIATED_JOB. Finite retries never recreate or prolong a service.
            long expected = generation;
            Context app = context.getApplicationContext();
            for (long delay : new long[] {100L, 300L, 1000L, 3000L}) {
                main.postDelayed(() -> cancelIfUnused(app, expected), delay);
            }
        } else {
            if (!statusPolicy.shouldPublish(plainStatus())) return;
            if (publishPending) return;
            publishPending = true;
            Context app = context.getApplicationContext();
            main.postDelayed(() -> publishCurrent(app), Math.max(0L,
                    500L - (SystemClock.uptimeMillis() - lastPostMs)));
        }
    }

    private static synchronized void publishCurrent(Context context) {
        publishPending = false;
        if (owners.isEmpty()) return;
        List<String> current = plainStatus();
        if (!statusPolicy.shouldPublish(current)) {
            diagnostic("skip", "OngoingNotification", "same_aggregate_status", "false");
            return;
        }
        long remaining = 500L - (SystemClock.uptimeMillis() - lastPostMs);
        if (remaining > 0) {
            publish(context);
            return;
        }
        try {
            String changed = current != null && statusPolicy.hasPublishedStatus() ? "true" : "unknown";
            context.getSystemService(NotificationManager.class).notify(ID, build(context));
            lastPostMs = SystemClock.uptimeMillis();
            statusPolicy.published(current);
            diagnostic("notify", "OngoingNotification", "aggregate_update", changed);
        } catch (SecurityException ignored) { /* A blocked channel does not stop the work. */ }
    }

    private static synchronized void cancelIfUnused(Context context, long expected) {
        if (generation != expected || !owners.isEmpty()) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.cancel(ID);
            diagnostic("cancel", "OngoingNotification", "finite_cleanup", "unknown");
        }
    }

    private static List<String> plainStatus() {
        List<String> result = new ArrayList<>(owners.size());
        boolean transferIcon = false;
        for (Entry entry : owners.values()) {
            // Keep every transfer update: equal text can still have a new Cancel PendingIntent.
            if (entry.transfer != null) return null;
            result.add(entry.text);
            transferIcon |= entry.transferIcon;
        }
        // Icon identity participates in deduplication even when the visible text is unchanged.
        result.add(0, Boolean.toString(transferIcon));
        return result;
    }

    private static void diagnostic(String operation, String component, String reason, String changed) {
        BatteryDiagnostics.notification(operation, ID, null, component, reason, changed);
    }

    static void ensureChannel(Context context) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Ongoing activity",
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Shared status for automation, private connection, and file transfers.");
        channel.setShowBadge(false);
        channel.setSound(null, null);
        channel.enableVibration(false);
        context.getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    static void openSettings(Activity activity) {
        ensureChannel(activity);
        Intent intent = Build.VERSION.SDK_INT >= 26
                ? new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName())
                    .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL)
                : new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName())
                    .putExtra("app_package", activity.getPackageName())
                    .putExtra("app_uid", activity.getApplicationInfo().uid);
        try { activity.startActivity(intent); }
        catch (ActivityNotFoundException unavailable) {
            activity.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + activity.getPackageName())));
        }
    }

    private static Notification build(Context context) {
        ensureChannel(context);
        PendingIntent open = PendingIntent.getActivity(context, ID,
                new Intent(context, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        StringBuilder compact = new StringBuilder();
        StringBuilder expanded = new StringBuilder();
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, CHANNEL) : new Notification.Builder(context);
        int actions = 0;
        int transfers = 0;
        boolean transferIcon = false;
        Notification progress = null;
        for (Entry entry : owners.values()) {
            transferIcon |= entry.transferIcon;
            if (compact.length() > 0) compact.append(" · ");
            compact.append(entry.text);
            if (expanded.length() > 0) expanded.append('\n');
            expanded.append(entry.text);
            if (entry.transfer != null) {
                transfers++;
                progress = entry.transfer;
                CharSequence detail = progress.extras.getCharSequence(Notification.EXTRA_TEXT);
                if (detail != null && detail.length() > 0) expanded.append("\n").append(detail);
                int maximum = progress.extras.getInt(Notification.EXTRA_PROGRESS_MAX);
                int current = progress.extras.getInt(Notification.EXTRA_PROGRESS);
                if (maximum > 0 && !progress.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)) {
                    expanded.append(" — ").append(Math.min(100, 100L * current / maximum)).append('%');
                }
                if (progress.actions != null) {
                    for (Notification.Action action : progress.actions) {
                        if (actions++ < 3) builder.addAction(action);
                    }
                }
            }
        }
        if (transfers == 1 && progress != null) {
            builder.setProgress(progress.extras.getInt(Notification.EXTRA_PROGRESS_MAX),
                    progress.extras.getInt(Notification.EXTRA_PROGRESS),
                    progress.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE));
        }
        NotificationIcons.apply(builder, transferIcon)
                .setContentTitle("Vox Automation")
                .setContentText(compact.toString())
                .setStyle(new Notification.BigTextStyle().bigText(expanded.toString()))
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPriority(Notification.PRIORITY_LOW);
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return builder.build();
    }
}

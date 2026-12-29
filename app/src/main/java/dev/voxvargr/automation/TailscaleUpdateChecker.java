package dev.voxvargr.automation;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Advisory only. The non-wakeup alarm and foreground opportunity never start the embedded node. */
final class TailscaleUpdateChecker {
    static final String ACTION = "dev.voxvargr.automation.CHECK_TAILSCALE_UPDATE";
    static final String PREFERENCES = "tailscale_update_checker";
    static final String LAST_ATTEMPT = "last_attempt_ms";
    static final String LATEST = "latest_stable";
    static final String NOTIFIED = "highest_notified_stable";
    static final String CHANNEL = "vox_component_updates";
    // Pairing approval owns untagged 7045. Keep advisories independently replaceable/cancelable.
    static final int NOTICE_ID = 7046;
    private static final int ALARM_ID = 7045;
    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private static final ScheduledThreadPoolExecutor DEADLINES = deadlines();
    private static final String ENDPOINT = "https://pkgs.tailscale.com/stable/?mode=json";
    private static final String CHANGELOG = "https://tailscale.com/changelog";

    interface ReleaseSource { String fetch() throws Exception; }
    interface NoticeSink { boolean post(String bundled, String latest) throws Exception; }

    private TailscaleUpdateChecker() { }

    private static ScheduledThreadPoolExecutor deadlines() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "vox-component-deadline");
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    static void initialize(Context context) {
        if (Build.VERSION.SDK_INT < 26) return; // No embedded component exists on Android 6/7.
        try {
            AlarmManager manager = context.getSystemService(AlarmManager.class);
            if (manager == null) return;
            long last = preferences(context).getLong(LAST_ATTEMPT, 0);
            long delay = TailscaleUpdatePolicy.nextDelay(System.currentTimeMillis(), last);
            // ELAPSED_REALTIME, deliberately without _WAKEUP. No exact/idle-bypass APIs.
            manager.setInexactRepeating(AlarmManager.ELAPSED_REALTIME,
                    SystemClock.elapsedRealtime() + delay, TailscaleUpdatePolicy.DAY_MS, alarm(context));
        } catch (RuntimeException ignored) {
            // Opening the app remains an opportunity when scheduling is unavailable.
        }
    }

    static PendingIntent alarm(Context context) {
        return PendingIntent.getBroadcast(context, ALARM_ID,
                new Intent(context, TailscaleUpdateReceiver.class).setAction(ACTION),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void maybeCheck(Context context) { maybeCheck(context, () -> { }); }

    static void maybeCheck(Context context, Runnable finished) {
        if (Build.VERSION.SDK_INT < 26 || !RUNNING.compareAndSet(false, true)) {
            finished.run();
            return;
        }
        Context app = context.getApplicationContext();
        AtomicBoolean completed = new AtomicBoolean();
        AtomicReference<HttpURLConnection> activeConnection = new AtomicReference<>();
        Runnable completeOnce = () -> { if (completed.compareAndSet(false, true)) finished.run(); };
        ScheduledFuture<?> timeout = DEADLINES.schedule(() -> {
            // Release goAsync even if platform DNS/TLS exceeds socket timeouts.
            // Keep RUNNING claimed until that worker actually exits, avoiding piled-up requests.
            completeOnce.run();
            HttpURLConnection connection = activeConnection.get();
            if (connection != null) connection.disconnect();
        }, 9, TimeUnit.SECONDS);
        new Thread(() -> {
            try {
                String bundled = bundledVersion(app);
                check(preferences(app), System.currentTimeMillis(), bundled, connected(app),
                        () -> {
                            String response = fetchStableRelease(activeConnection);
                            if (completed.get()) throw new IOException("Release check canceled");
                            return response;
                        },
                        (oldVersion, latest) -> postNotice(app, oldVersion, latest));
            } catch (Exception ignored) {
                // Routine failure is silent and the daily gate survives a process restart.
            } finally {
                RUNNING.set(false);
                timeout.cancel(false);
                completeOnce.run();
            }
        }, "vox-component-check").start();
    }

    static SharedPreferences preferences(Context context) {
        // Machine-local advisory state is intentionally outside portable automation settings.
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    static String bundledVersion(Context context) throws Exception {
        try (InputStream input = context.getAssets().open("embedded-transport-versions.json")) {
            String bundled = new JSONObject(TailscaleUpdatePolicy.readLimited(input)).getString("tailscale");
            if (TailscaleUpdatePolicy.normalize(bundled).isEmpty()) throw new IOException("Bundled version unavailable");
            return TailscaleUpdatePolicy.normalize(bundled);
        }
    }

    /** Synchronous seam for durable-state framework tests; normal callers use maybeCheck. */
    static synchronized void check(SharedPreferences state, long nowMs, String bundled, boolean connected,
                                   ReleaseSource source, NoticeSink notices) throws Exception {
        if (TailscaleUpdatePolicy.normalize(bundled).isEmpty()) return;
        maybeNotify(state, bundled, notices); // Permission restored: use cached result without another request.
        if (!connected || !TailscaleUpdatePolicy.due(nowMs, state.getLong(LAST_ATTEMPT, 0))) return;
        // Claim before I/O, including errors. If durable storage fails, do not issue the request.
        if (!state.edit().putLong(LAST_ATTEMPT, nowMs).commit()) return;
        String latest = TailscaleUpdatePolicy.stableRelease(source.fetch());
        if (!state.edit().putString(LATEST, latest).commit()) return;
        maybeNotify(state, bundled, notices);
    }

    private static void maybeNotify(SharedPreferences state, String bundled, NoticeSink notices) throws Exception {
        String latest = state.getString(LATEST, "");
        if (TailscaleUpdatePolicy.shouldNotify(bundled, latest, state.getString(NOTIFIED, ""))
                && notices.post(bundled, latest)) {
            state.edit().putString(NOTIFIED, latest).commit();
        }
    }

    private static boolean connected(Context context) {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        if (manager == null) return false;
        NetworkCapabilities capabilities = manager.getNetworkCapabilities(manager.getActiveNetwork());
        return capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    private static String fetchStableRelease(AtomicReference<HttpURLConnection> activeConnection) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(ENDPOINT).openConnection();
        activeConnection.set(connection);
        long deadline = SystemClock.elapsedRealtime() + 6000;
        try {
            connection.setConnectTimeout(2500);
            connection.setReadTimeout(2500);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "VoxAutomation-component-advisory");
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) throw new IOException("Release check failed");
            if (connection.getContentLength() > TailscaleUpdatePolicy.MAX_RESPONSE_BYTES) {
                throw new IOException("Release metadata too large");
            }
            try (InputStream input = new FilterInputStream(connection.getInputStream()) {
                @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                    if (SystemClock.elapsedRealtime() >= deadline) throw new IOException("Release check timed out");
                    return super.read(buffer, offset, length);
                }
            }) {
                return TailscaleUpdatePolicy.readLimited(input);
            }
        } finally {
            connection.disconnect();
            activeConnection.compareAndSet(connection, null);
        }
    }

    static boolean postNotice(Context context, String bundled, String latest) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null || (Build.VERSION.SDK_INT >= 24 && !manager.areNotificationsEnabled())) return false;
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return false;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "Component updates", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("New stable releases of the Tailscale component bundled in Vox");
            manager.createNotificationChannel(channel);
            if (manager.getNotificationChannel(CHANNEL).getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
        }
        String body = "Tailscale " + latest + " is available. Vox bundles " + bundled
                + ". Updating this embedded component requires a new Vox APK; this notice does not install anything.";
        PendingIntent open = PendingIntent.getActivity(context, NOTICE_ID,
                new Intent(Intent.ACTION_VIEW, Uri.parse(CHANGELOG)),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, CHANNEL) : new Notification.Builder(context);
        manager.notify(NOTICE_ID, NotificationIcons.apply(builder, false)
                .setContentTitle("New Tailscale release available").setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body)).setContentIntent(open)
                .setOnlyAlertOnce(true).setAutoCancel(true).setPriority(Notification.PRIORITY_LOW).build());
        BatteryDiagnostics.notification("notify", NOTICE_ID, null,
                "TailscaleUpdateChecker", "new_stable_component_release", "unknown");
        return true;
    }
}

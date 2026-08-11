package dev.voxvargr.automation;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class VpnPrivateDnsMonitorService extends Service {
    static final String ACTION_START = "dev.voxvargr.automation.action.START_VPN_PRIVATE_DNS";
    static final String ACTION_STOP = "dev.voxvargr.automation.action.STOP_VPN_PRIVATE_DNS";
    static final String ACTION_RECHECK = "dev.voxvargr.automation.action.RECHECK_VPN_PRIVATE_DNS";

    private static final String CHANNEL_ID = "vpn_private_dns";
    private static final int NOTIFICATION_ID = 7042;
    private static final long RECHECK_DELAY_MS = 500L;
    private static final long VPN_LOST_RESTORE_DELAY_MS = 8000L;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private String pendingReason = "network change";
    private final Runnable recheckRunnable = () -> {
        String reason = pendingReason;
        executor.execute(() -> VpnPrivateDnsController.applyCurrentVpnState(this, reason));
    };

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            executor.execute(() -> {
                VpnPrivateDnsController.restoreIfManaged(this, "settings");
                stopSelf(startId);
            });
            return START_NOT_STICKY;
        }
        if (!AutomationPrefs.enabled(this, AutomationPrefs.ENABLED_VPN_PRIVATE_DNS, false)) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        startForeground(NOTIFICATION_ID, buildNotification());
        registerNetworkCallback();
        scheduleRecheck(ACTION_RECHECK.equals(action) ? "manual check" : "monitor start");
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        unregisterNetworkCallback();
        handler.removeCallbacks(recheckRunnable);
        executor.shutdown();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void registerNetworkCallback() {
        if (networkCallback != null) {
            return;
        }
        connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (connectivityManager == null) {
            AutomationPrefs.log(this, "VPN Private DNS monitor could not read network state.");
            return;
        }
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                scheduleRecheck("VPN network available");
            }

            @Override
            public void onLost(Network network) {
                scheduleRecheck("VPN network lost", VPN_LOST_RESTORE_DELAY_MS);
            }

            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities networkCapabilities) {
                scheduleRecheck("VPN network changed");
            }
        };
        try {
            NetworkRequest request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build();
            connectivityManager.registerNetworkCallback(request, networkCallback);
        } catch (RuntimeException e) {
            AutomationPrefs.log(this, "VPN Private DNS network callback failed: " + e.getMessage());
            networkCallback = null;
        }
    }

    private void unregisterNetworkCallback() {
        if (connectivityManager == null || networkCallback == null) {
            return;
        }
        try {
            connectivityManager.unregisterNetworkCallback(networkCallback);
        } catch (RuntimeException ignored) {
        }
        networkCallback = null;
    }

    private void scheduleRecheck(String reason) {
        scheduleRecheck(reason, RECHECK_DELAY_MS);
    }

    private void scheduleRecheck(String reason, long delayMs) {
        pendingReason = reason;
        handler.removeCallbacks(recheckRunnable);
        handler.postDelayed(recheckRunnable, delayMs);
    }

    private Notification buildNotification() {
        ensureChannel();
        Intent activityIntent = new Intent(this, MainActivity.class);
        int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            pendingFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pendingIntent = PendingIntent.getActivity(this, 0, activityIntent, pendingFlags);
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return builder
                .setSmallIcon(getApplicationInfo().icon)
                .setContentTitle(getString(R.string.vpn_private_dns_notification_title))
                .setContentText(getString(R.string.vpn_private_dns_notification_text))
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .build();
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.vpn_private_dns_channel_name),
                NotificationManager.IMPORTANCE_LOW
        );
        manager.createNotificationChannel(channel);
    }
}

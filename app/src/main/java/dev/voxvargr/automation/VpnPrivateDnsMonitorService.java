package dev.voxvargr.automation;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class VpnPrivateDnsMonitorService extends Service {
    static final String ACTION_START = "dev.voxvargr.automation.action.START_VPN_PRIVATE_DNS";
    static final String ACTION_STOP = "dev.voxvargr.automation.action.STOP_VPN_PRIVATE_DNS";
    static final String ACTION_RECHECK = "dev.voxvargr.automation.action.RECHECK_VPN_PRIVATE_DNS";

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

        OngoingNotification.start(this, "VPN Private DNS monitor");
        registerNetworkCallback();
        scheduleRecheck(ACTION_RECHECK.equals(action) ? "manual check" : "monitor start");
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        unregisterNetworkCallback();
        handler.removeCallbacks(recheckRunnable);
        executor.shutdown();
        OngoingNotification.stop(this);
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

}

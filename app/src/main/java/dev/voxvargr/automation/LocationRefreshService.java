package dev.voxvargr.automation;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.Criteria;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

public final class LocationRefreshService extends Service implements LocationListener {
    static final String ACTION_POST_DRIVE = "dev.voxvargr.automation.ACTION_POST_DRIVE_LOCATION";
    static final String ACTION_WORK_POLICY = "dev.voxvargr.automation.ACTION_WORK_POLICY_LOCATION";

    private static final String CHANNEL_ID = "vox_location_refresh";
    private static final int NOTIFICATION_ID = 22;
    private static final long ACTIVE_WINDOW_MS = 4L * 60L * 1000L;
    private static final long MIN_UPDATE_MS = 15L * 1000L;
    private static final long MAX_CACHED_LOCATION_AGE_MS = 5L * 60L * 1000L;
    private static final float MIN_UPDATE_METERS = 25f;
    private static final float MAX_CACHED_LOCATION_ACCURACY_M = 500f;

    private final AutomationEngine engine = new AutomationEngine();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private LocationManager locationManager;
    private boolean startedUpdates;
    private boolean scanReceiverRegistered;
    private boolean locationFallbackStarted;
    private String reason = "drive ended";

    private final Runnable stopRunnable = () -> stopRefresh(true);
    private final Runnable locationFallbackRunnable = this::startLocationFallback;
    private final BroadcastReceiver scanReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            boolean matched = engine.refreshWifiState(LocationRefreshService.this,
                    "visible Wi-Fi scan after " + reason);
            if (matched) {
                AutomationPrefs.log(LocationRefreshService.this,
                        "Saved Wi-Fi seen after " + reason + "; GPS refresh skipped.");
                stopRefresh(true);
            }
        }
    };

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null
                || (!ACTION_POST_DRIVE.equals(intent.getAction())
                && !ACTION_WORK_POLICY.equals(intent.getAction()))) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        reason = intent.getStringExtra("reason");
        if (reason == null || reason.length() == 0) {
            reason = "drive ended";
        }
        startForeground(NOTIFICATION_ID, notification());
        startRefresh();
        handler.removeCallbacks(stopRunnable);
        handler.postDelayed(stopRunnable, ACTIVE_WINDOW_MS);
        return START_NOT_STICKY;
    }

    private void startRefresh() {
        if (!engine.placeTrackingNeeded(this)) {
            stopRefresh();
            return;
        }
        if (!hasLocationPermission()) {
            AutomationPrefs.log(this, "Location refresh skipped; permission missing.");
            stopRefresh();
            return;
        }
        locationManager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        if (locationManager == null) {
            stopRefresh();
            return;
        }
        registerScanReceiver();
        boolean matched = engine.refreshWifiState(this, "visible Wi-Fi after " + reason);
        if (matched) {
            AutomationPrefs.log(this, "Saved Wi-Fi seen after " + reason + "; GPS refresh skipped.");
            stopRefresh();
            return;
        }
        boolean scanStarted = WifiFingerprint.requestScan(this);
        handler.postDelayed(locationFallbackRunnable, scanStarted ? 3200L : 250L);
    }

    private void startLocationFallback() {
        if (locationFallbackStarted) {
            return;
        }
        locationFallbackStarted = true;
        Location last = bestLastLocation();
        if (usableCachedLocation(last)) {
            engine.refreshLocationState(this, last, "fresh cached location after " + reason);
            AutomationPrefs.log(this, "Fresh cached location used after " + reason + "; GPS refresh skipped.");
            stopRefresh();
            return;
        }
        if (engine.refreshWifiState(this, "visible Wi-Fi before GPS after " + reason)) {
            AutomationPrefs.log(this, "Saved Wi-Fi seen before GPS after " + reason + "; GPS refresh skipped.");
            stopRefresh();
            return;
        }
        try {
            Criteria criteria = new Criteria();
            criteria.setAccuracy(Criteria.ACCURACY_FINE);
            String provider = locationManager.getBestProvider(criteria, true);
            if (provider == null) {
                provider = LocationManager.NETWORK_PROVIDER;
            }
            locationManager.requestLocationUpdates(provider, MIN_UPDATE_MS,
                    MIN_UPDATE_METERS, this, getMainLooper());
            startedUpdates = true;
            AutomationPrefs.log(this, "Location refresh started for 4 minutes after " + reason + ".");
        } catch (SecurityException e) {
            AutomationPrefs.log(this, "Location refresh denied: " + e.getMessage());
            stopRefresh();
        } catch (RuntimeException e) {
            AutomationPrefs.log(this, "Location refresh failed: " + e.getMessage());
            stopRefresh();
        }
    }

    @Override
    public void onLocationChanged(Location location) {
        engine.refreshLocationState(this, location, "GPS refresh after " + reason);
        engine.refreshWifiState(this, "visible Wi-Fi after " + reason);
    }

    @Override
    public void onProviderEnabled(String provider) {
    }

    @Override
    public void onProviderDisabled(String provider) {
    }

    @Override
    public void onStatusChanged(String provider, int status, Bundle extras) {
    }

    private void stopRefresh() {
        stopRefresh(true);
    }

    private void stopRefresh(boolean finishSelf) {
        handler.removeCallbacks(stopRunnable);
        handler.removeCallbacks(locationFallbackRunnable);
        if (locationManager != null && startedUpdates) {
            try {
                locationManager.removeUpdates(this);
            } catch (SecurityException ignored) {
            }
        }
        if (scanReceiverRegistered) {
            try {
                unregisterReceiver(scanReceiver);
            } catch (RuntimeException ignored) {
            }
            scanReceiverRegistered = false;
        }
        startedUpdates = false;
        locationFallbackStarted = false;
        stopForeground(true);
        if (finishSelf) {
            stopSelf();
        }
    }

    private Location bestLastLocation() {
        Location best = null;
        String[] providers = {
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
        };
        for (String provider : providers) {
            try {
                Location location = locationManager.getLastKnownLocation(provider);
                if (location != null && (best == null || location.getTime() > best.getTime())) {
                    best = location;
                }
            } catch (SecurityException ignored) {
            }
        }
        return best;
    }

    private boolean usableCachedLocation(Location location) {
        if (location == null) {
            return false;
        }
        long ageMs = SystemClock.elapsedRealtime()
                - (location.getElapsedRealtimeNanos() / 1_000_000L);
        if (ageMs > MAX_CACHED_LOCATION_AGE_MS) {
            return false;
        }
        return !location.hasAccuracy() || location.getAccuracy() <= MAX_CACHED_LOCATION_ACCURACY_M;
    }

    private void registerScanReceiver() {
        if (scanReceiverRegistered) {
            return;
        }
        IntentFilter filter = new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(scanReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(scanReceiver, filter);
        }
        scanReceiverRegistered = true;
    }

    private Notification notification() {
        ensureChannel();
        Intent activityIntent = new Intent(this, MainActivity.class);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pendingIntent = PendingIntent.getActivity(this, 0, activityIntent, flags);
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return builder
                .setSmallIcon(getApplicationInfo().icon)
                .setContentTitle("Updating places")
                .setContentText("Checking saved Home and Work locations")
                .setContentIntent(pendingIntent)
                .setOngoing(false)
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
                "Location refresh",
                NotificationManager.IMPORTANCE_LOW
        );
        manager.createNotificationChannel(channel);
    }

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        stopRefresh(false);
        super.onDestroy();
    }
}

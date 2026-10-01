package dev.voxvargr.automation;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.File;
import java.io.FileReader;
import java.io.BufferedReader;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class CoolingService extends Service {
    static final String ACTION_START = "dev.voxvargr.automation.cooling.START";
    static final String ACTION_STOP = "dev.voxvargr.automation.cooling.STOP";
    static final String ACTION_MANUAL_BOOST = "dev.voxvargr.automation.cooling.MANUAL_BOOST";
    static final String ACTION_CANCEL_BOOST = "dev.voxvargr.automation.cooling.CANCEL_BOOST";

    private static final String CHANNEL_ID = "cooling_control";
    private static final int NOTIFICATION_ID = 41;
    private static final long BOOST_MS = 5L * 60L * 1000L;
    private static final long POLL_FAST_MS = 2000L;
    private static final long POLL_NORMAL_MS = 5000L;
    private static final long POLL_COOL_MS = 15000L;
    private static final long POLL_CHARGING_MS = 60000L;
    private static final long ICON_SYNC_FIRST_DELAY_MS = 30_000L;
    private static final long ICON_SYNC_INTERVAL_MS = 60_000L;
    private static final long ICON_VIEW_REFRESH_INTERVAL_MS = 5L * 60L * 1000L;

    private static final long PUMP_RECHECK_DELAY_MS = 1000L;
    private static final long PUMP_CHECK_MIN_INTERVAL_MS = 5000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            pollThermalFiles();
            handler.postDelayed(this, nextPollMs());
        }
    };
    private final Runnable pumpRecheckRunnable = this::pollThermalFiles;
    private final Runnable clearBoostRunnable = this::finishBoost;
    private final ContentObserver iconSettingsObserver = new ContentObserver(handler) {
        @Override
        public void onChange(boolean selfChange) {
            queueIconSettingRepair("vendor cooling icon setting changed", false);
        }
    };
    private final Runnable iconSyncGuardRunnable = new Runnable() {
        @Override
        public void run() {
            if (RedMagicCoolingStatus.hiddenIconsEnabled(CoolingService.this)) {
                long now = SystemClock.elapsedRealtime();
                boolean refreshView = now >= nextIconViewRefreshElapsedMs;
                if (refreshView) {
                    nextIconViewRefreshElapsedMs = now + ICON_VIEW_REFRESH_INTERVAL_MS;
                }
                queueIconSettingRepair("periodic cooling icon guard", refreshView);
            }
            handler.postDelayed(this, ICON_SYNC_INTERVAL_MS);
        }
    };
    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) {
                return;
            }
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_ON.equals(action)
                    || Intent.ACTION_SCREEN_OFF.equals(action)
                    || Intent.ACTION_USER_PRESENT.equals(action)
                    || PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED.equals(action)) {
                schedulePumpRecheck();
                return;
            }
            handleBattery(intent, false);
            if (Intent.ACTION_POWER_CONNECTED.equals(action)
                    || Intent.ACTION_POWER_DISCONNECTED.equals(action)) {
                schedulePumpRecheck();
            }
        }
    };
    private boolean receiverRegistered;
    private boolean iconSettingsObserverRegistered;
    private volatile boolean destroyed;
    private final AtomicBoolean iconRepairRunning = new AtomicBoolean();
    private final AtomicBoolean iconRepairRequested = new AtomicBoolean();
    private final AtomicBoolean iconViewRefreshRequested = new AtomicBoolean();
    private long nextIconViewRefreshElapsedMs;
    private volatile float lastTempC = Float.NaN;
    private volatile boolean lastCharging;
    private volatile boolean coolingStopped;
    private boolean pumpCheckFailureLogged;
    private long nextPumpCheckElapsedMs;
    private boolean loggedChargingSkip;
    private long boostUntilMs;

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        startForeground(NOTIFICATION_ID, buildNotification());
        restoreBoostDeadline();
        registerBatteryReceiver();
        boolean iconSettingsApplied = RedMagicCoolingStatus.applyIconPreferenceToCurrentHardware(
                this,
                "cooling service start"
        );
        registerIconSettingsObserver();
        if (iconSettingsApplied) {
            RedMagicCoolingStatus.notifyHiddenIconObservers(
                    this,
                    iconSettingsObserver,
                    "cooling service start"
            );
        }
        scheduleIconSyncGuard();
        handler.post(pollRunnable);
        AutomationPrefs.log(this, "Cooling service started.");
    }

    @Override
    public synchronized int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            turnOffCooling();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!RedMagicCoolingStatus.enabled(this)) {
            coolingStopped = true;
            clearBoostDeadline();
            AutomationPrefs.get(this).edit().putInt(AutomationPrefs.COOLING_LEVEL, 0).apply();
            AutomationPrefs.log(this, "RedMagic device controls disabled; cooling service inactive.");
            stopSelf();
            return START_NOT_STICKY;
        }
        coolingStopped = false;
        nextPumpCheckElapsedMs = 0L;
        registerIconSettingsObserver();
        RedMagicCoolingStatus.refreshIconPreferenceToCurrentHardware(
                this,
                iconSettingsObserver,
                "cooling service command"
        );
        registerBatteryReceiver();
        if (ACTION_MANUAL_BOOST.equals(action)) {
            startBoost();
        } else if (ACTION_CANCEL_BOOST.equals(action)) {
            cancelBoost();
        } else {
            applyFromState(true);
        }
        return START_STICKY;
    }

    @Override
    public synchronized void onDestroy() {
        destroyed = true;
        coolingStopped = true;
        if (receiverRegistered) {
            unregisterReceiver(batteryReceiver);
            receiverRegistered = false;
        }
        if (iconSettingsObserverRegistered) {
            try {
                getContentResolver().unregisterContentObserver(iconSettingsObserver);
            } catch (RuntimeException ignored) {
                // Service teardown should continue even if the vendor provider is unavailable.
            }
            iconSettingsObserverRegistered = false;
        }
        handler.removeCallbacks(pollRunnable);
        handler.removeCallbacks(clearBoostRunnable);
        handler.removeCallbacks(iconSyncGuardRunnable);
        handler.removeCallbacks(pumpRecheckRunnable);
        executor.shutdownNow();
        AutomationPrefs.log(this, "Cooling service destroyed.");
        super.onDestroy();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        AutomationPrefs.log(this, "Cooling service task removed; foreground service remains requested.");
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void registerBatteryReceiver() {
        if (receiverRegistered) {
            return;
        }
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(Intent.ACTION_POWER_CONNECTED);
        filter.addAction(Intent.ACTION_POWER_DISCONNECTED);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
        Intent sticky;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            sticky = registerReceiver(batteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            sticky = registerReceiver(batteryReceiver, filter);
        }
        receiverRegistered = true;
        if (sticky != null) {
            handleBattery(sticky, false);
        }
    }

    private void scheduleIconSyncGuard() {
        // RedMagic can restore or visually cache its vendor indicators after Vox has hidden them.
        // Check every minute, but wake an already-correct SystemUI view only every five minutes.
        handler.removeCallbacks(iconSyncGuardRunnable);
        nextIconViewRefreshElapsedMs = 0L;
        handler.postDelayed(iconSyncGuardRunnable, ICON_SYNC_FIRST_DELAY_MS);
    }

    private void registerIconSettingsObserver() {
        if (iconSettingsObserverRegistered) {
            return;
        }
        try {
            getContentResolver().registerContentObserver(
                    RedMagicCoolingStatus.fanIconUri(),
                    false,
                    iconSettingsObserver
            );
            getContentResolver().registerContentObserver(
                    RedMagicCoolingStatus.pumpIconUri(),
                    false,
                    iconSettingsObserver
            );
            iconSettingsObserverRegistered = true;
        } catch (RuntimeException e) {
            try {
                getContentResolver().unregisterContentObserver(iconSettingsObserver);
            } catch (RuntimeException ignored) {
                // The first URI may not have registered before the failure.
            }
            AutomationPrefs.log(this,
                    "Cooling icon observer registration failed: " + e.getMessage());
        }
    }

    private void queueIconSettingRepair(String reason, boolean refreshView) {
        if (destroyed || !RedMagicCoolingStatus.hiddenIconsEnabled(this)) {
            return;
        }
        iconRepairRequested.set(true);
        if (refreshView) {
            iconViewRefreshRequested.set(true);
        }
        if (!iconRepairRunning.compareAndSet(false, true)) {
            return;
        }
        executor.execute(() -> {
            try {
                if (destroyed) {
                    return;
                }
                do {
                    iconRepairRequested.set(false);
                    boolean notifyView = iconViewRefreshRequested.getAndSet(false);
                    boolean repaired = RedMagicCoolingStatus.repairHiddenIconSettings(this, reason);
                    if (repaired && notifyView && !destroyed) {
                        RedMagicCoolingStatus.notifyHiddenIconObservers(
                                this,
                                iconSettingsObserver,
                                reason
                        );
                    }
                } while (iconRepairRequested.get() && !destroyed);
            } finally {
                iconRepairRunning.set(false);
                if (iconRepairRequested.get() && !destroyed) {
                    handler.post(() -> {
                        if (iconRepairRequested.get() && !destroyed) {
                            queueIconSettingRepair(reason, false);
                        }
                    });
                }
            }
        });
    }

    private synchronized void schedulePumpRecheck() {
        if (coolingStopped) {
            return;
        }
        nextPumpCheckElapsedMs = 0L;
        handler.removeCallbacks(pumpRecheckRunnable);
        // Let vendor screen/power handlers settle before checking the real pump state.
        // This does not wake a suspended CPU; the check runs when execution resumes.
        handler.postDelayed(pumpRecheckRunnable, PUMP_RECHECK_DELAY_MS);
    }

    private synchronized void handleBattery(Intent intent, boolean force) {
        if (intent == null) {
            return;
        }
        if (Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction())) {
            int tenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
            if (tenths != Integer.MIN_VALUE) {
                lastTempC = tenths / 10f;
            }
            int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            lastCharging = plugged != 0;
        } else if (Intent.ACTION_POWER_CONNECTED.equals(intent.getAction())) {
            lastCharging = true;
        } else if (Intent.ACTION_POWER_DISCONNECTED.equals(intent.getAction())) {
            lastCharging = false;
        }
        applyFromState(force);
    }

    private synchronized void applyFromState(boolean force) {
        if (coolingStopped || !RedMagicCoolingStatus.enabled(this)) {
            return;
        }
        if (Float.isNaN(lastTempC)) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now < boostUntilMs) {
            applyLevel(5, false, "manual boost");
            return;
        }
        if (boostUntilMs != 0L) {
            clearBoostDeadline();
        }
        if (lastCharging) {
            RedMagicCoolingStatus.applyIconPreferenceToCurrentHardware(this, "charging cooling");
            if (!loggedChargingSkip) {
                AutomationPrefs.log(this, "Cooling idle while charging; phone charging settings own cooling.");
                loggedChargingSkip = true;
            }
            return;
        }
        loggedChargingSkip = false;
        int current = AutomationPrefs.get(this).getInt(AutomationPrefs.COOLING_LEVEL, -1);
        applyLevel(levelFor(lastTempC, current), force, "battery " + lastTempC + " C");
    }

    private void pollThermalFiles() {
        if (coolingStopped) {
            return;
        }
        executor.execute(() -> {
            synchronized (CoolingService.this) {
                if (coolingStopped) {
                    return;
                }
                Float temp = readBatteryTempC();
                if (temp != null) {
                    lastTempC = temp;
                }
                applyFromState(false);
                // A cached level is not evidence that the hardware is still running.
                // Keep this check on the worker, even when applyLevel skips a write.
                repairIdlePumpIfNeeded();
            }
        });
    }

    private void repairIdlePumpIfNeeded() {
        // Called only on the cooling worker while holding the service monitor.
        // The same monitor serializes stop/boost/battery changes with this repair.
        int level = AutomationPrefs.get(this).getInt(AutomationPrefs.COOLING_LEVEL, -1);
        if (coolingStopped || Float.isNaN(lastTempC)
                || !IdlePumpRepair.shouldCheck(
                        RedMagicCoolingStatus.enabled(this),
                        AutomationPrefs.enabled(this, AutomationPrefs.ENABLED_COOLING, true),
                        AutomationPrefs.enabled(this, AutomationPrefs.ENABLED_REDMAGIC_IDLE_PUMP, true),
                        lastCharging,
                        System.currentTimeMillis() < boostUntilMs,
                        levelFor(lastTempC, level))) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now < nextPumpCheckElapsedMs) {
            return;
        }
        nextPumpCheckElapsedMs = now + PUMP_CHECK_MIN_INTERVAL_MS;
        int minimumSpeed = RedMagicCoolingStatus.pumpSpeedForAppliedLevel(this, 0);
        if (minimumSpeed <= 0) {
            return; // The preference may have been disabled since the eligibility check.
        }
        RootShell.ShellResult result = RedMagicCoolingStatus.repairIdlePump(this);
        if (result.success && result.output.contains(IdlePumpRepair.SKIPPED)) {
            return;
        }
        if (result.success && (result.output.contains(IdlePumpRepair.OK)
                || result.output.contains(IdlePumpRepair.REPAIRED))) {
            pumpCheckFailureLogged = false;
            if (result.output.contains(IdlePumpRepair.REPAIRED)) {
                AutomationPrefs.log(this,
                        "Idle pump restored; verified enabled at speed >= " + minimumSpeed + ".");
            }
        } else if (!pumpCheckFailureLogged) {
            pumpCheckFailureLogged = true;
            AutomationPrefs.log(this, "Idle pump verification failed: " + result.output);
        }
    }

    private int levelFor(float tempC, int currentLevel) {
        int nominal = nominalLevelFor(tempC);
        if (currentLevel < 0 || nominal > currentLevel) {
            return nominal;
        }
        if (currentLevel == 5 && tempC >= 39.4f) {
            return 5;
        }
        if (currentLevel == 4 && tempC >= 37.4f) {
            return 4;
        }
        if (currentLevel == 3 && tempC >= 35.4f) {
            return 3;
        }
        if (currentLevel == 2 && tempC >= 33.4f) {
            return 2;
        }
        if (currentLevel == 1 && tempC >= 31.4f) {
            return 1;
        }
        return nominal;
    }

    private int nominalLevelFor(float tempC) {
        if (tempC < 32f) {
            return 0;
        }
        if (tempC < 34f) {
            return 1;
        }
        if (tempC < 36f) {
            return 2;
        }
        if (tempC < 38f) {
            return 3;
        }
        if (tempC < 40f) {
            return 4;
        }
        return 5;
    }

    private long nextPollMs() {
        if (lastCharging) {
            return POLL_CHARGING_MS;
        }
        if (Float.isNaN(lastTempC)) {
            return POLL_NORMAL_MS;
        }
        if (lastTempC >= 35f) {
            return POLL_FAST_MS;
        }
        if (lastTempC < 30f) {
            return POLL_COOL_MS;
        }
        return POLL_NORMAL_MS;
    }

    private synchronized void applyLevel(int level, boolean force, String reason) {
        if (coolingStopped) {
            return;
        }
        int current = AutomationPrefs.get(this).getInt(AutomationPrefs.COOLING_LEVEL, -1);
        if (!force && current == level) {
            return;
        }
        String command = RedMagicCoolingStatus.applyLevelCommand(this, level);
        RootShell.ShellResult result = RedMagicCoolingStatus.runCommand(command, 5000);
        if (result.success) {
            AutomationPrefs.get(this).edit().putInt(AutomationPrefs.COOLING_LEVEL, level).apply();
            int pumpSpeed = RedMagicCoolingStatus.pumpSpeedForAppliedLevel(this, level);
            String pump = pumpSpeed > 0 ? ", pump speed " + pumpSpeed : ", pump off";
            AutomationPrefs.log(this, "Cooling level " + level + pump + " applied from " + reason + ".");
            RedMagicCoolingStatus.notifyHiddenIconObservers(
                    this,
                    iconSettingsObserver,
                    "cooling level change"
            );
            RedMagicLightsService.notifyCoolingLevel(this);
        } else {
            AutomationPrefs.log(this, "Cooling level " + level + " failed: " + result.output);
        }
    }

    private synchronized void turnOffCooling() {
        // Prevent an already queued poll from restarting the pump after an explicit stop.
        coolingStopped = true;
        handler.removeCallbacks(pumpRecheckRunnable);
        clearBoostDeadline();
        RootShell.ShellResult result = RedMagicCoolingStatus.runCommand(
                RedMagicCoolingStatus.stopCommand(this),
                5000
        );
        if (result.success) {
            AutomationPrefs.get(this).edit().putInt(AutomationPrefs.COOLING_LEVEL, 0).apply();
            AutomationPrefs.log(this, "Cooling stopped; pump and fan off.");
            RedMagicCoolingStatus.notifyHiddenIconObservers(
                    this,
                    iconSettingsObserver,
                    "cooling stopped"
            );
            RedMagicLightsService.notifyCoolingLevel(this);
        } else {
            AutomationPrefs.log(this, "Cooling stop failed: " + result.output);
        }
    }

    private synchronized void startBoost() {
        boostUntilMs = System.currentTimeMillis() + BOOST_MS;
        AutomationPrefs.get(this).edit()
                .putLong(AutomationPrefs.COOLING_BOOST_UNTIL_MS, boostUntilMs)
                .apply();
        handler.removeCallbacks(clearBoostRunnable);
        handler.postDelayed(clearBoostRunnable, BOOST_MS);
        applyLevel(5, true, "manual boost");
    }

    private synchronized void cancelBoost() {
        boolean wasActive = boostUntilMs > System.currentTimeMillis();
        clearBoostDeadline();
        if (!Float.isNaN(lastTempC)) {
            applyFromState(true);
        }
        if (wasActive) {
            AutomationPrefs.log(this, "Cooling boost cancelled.");
        }
    }

    private synchronized void finishBoost() {
        clearBoostDeadline();
        if (!Float.isNaN(lastTempC)) {
            applyFromState(true);
        }
    }

    private synchronized void restoreBoostDeadline() {
        boostUntilMs = AutomationPrefs.get(this)
                .getLong(AutomationPrefs.COOLING_BOOST_UNTIL_MS, 0L);
        long remainingMs = boostUntilMs - System.currentTimeMillis();
        if (remainingMs > 0L) {
            handler.postDelayed(clearBoostRunnable, remainingMs);
        } else if (boostUntilMs != 0L) {
            clearBoostDeadline();
        }
    }

    private synchronized void clearBoostDeadline() {
        handler.removeCallbacks(clearBoostRunnable);
        boostUntilMs = 0L;
        AutomationPrefs.get(this).edit().remove(AutomationPrefs.COOLING_BOOST_UNTIL_MS).apply();
    }

    private Float readBatteryTempC() {
        Float powerSupply = readTempFile(new File("/sys/class/power_supply/battery/temp"), true);
        if (powerSupply != null) {
            return powerSupply;
        }
        File thermalRoot = new File("/sys/class/thermal");
        File[] zones = thermalRoot.listFiles((dir, name) -> name.startsWith("thermal_zone"));
        if (zones == null) {
            return null;
        }
        for (File zone : zones) {
            String type = readTrimmed(new File(zone, "type"));
            if ("battery".equalsIgnoreCase(type)) {
                Float temp = readTempFile(new File(zone, "temp"), false);
                if (temp != null) {
                    return temp;
                }
            }
        }
        return null;
    }

    private Float readTempFile(File file, boolean tenthsPreferred) {
        String raw = readTrimmed(file);
        if (raw == null || raw.length() == 0) {
            return null;
        }
        try {
            int value = Integer.parseInt(raw);
            if (tenthsPreferred && Math.abs(value) < 1000) {
                return value / 10f;
            }
            return value / 1000f;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String readTrimmed(File file) {
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line = reader.readLine();
            return line == null ? null : line.trim();
        } catch (Exception e) {
            return null;
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.cooling_channel_name),
                NotificationManager.IMPORTANCE_LOW
        );
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.createNotificationChannel(channel);
        }
    }

    private Notification buildNotification() {
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return builder
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(getString(R.string.cooling_notification_title))
                .setContentText(getString(R.string.cooling_notification_text))
                .setOngoing(true)
                .build();
    }
}

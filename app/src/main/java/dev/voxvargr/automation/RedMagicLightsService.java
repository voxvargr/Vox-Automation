package dev.voxvargr.automation;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.telephony.PhoneStateListener;
import android.telephony.TelephonyManager;

import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class RedMagicLightsService extends Service {
    static final String ACTION_START = "dev.voxvargr.automation.redmagic_lights.START";
    static final String ACTION_STOP = "dev.voxvargr.automation.redmagic_lights.STOP";
    static final String ACTION_TEST_CALL = "dev.voxvargr.automation.redmagic_lights.TEST_CALL";
    static final String ACTION_TEST_NOTIFICATION = "dev.voxvargr.automation.redmagic_lights.TEST_NOTIFICATION";
    static final String ACTION_TEST_BREATHE = "dev.voxvargr.automation.redmagic_lights.TEST_BREATHE";
    static final String ACTION_NOTIFICATION_STROBE = "dev.voxvargr.automation.redmagic_lights.NOTIFICATION_STROBE";
    static final String ACTION_COOLING_LEVEL_CHANGED = "dev.voxvargr.automation.redmagic_lights.COOLING_LEVEL_CHANGED";

    private static final String CHANNEL_ID = "redmagic_lights";
    private static final int NOTIFICATION_ID = 42;
    // Stock firmware repeats the effect every ~1.94 seconds. Refresh while it is dark.
    private static final long BREATH_COLOR_MS = 1900L;
    private static final long OVERRIDE_RECHECK_MS = 1000L;
    private static final long NOTIFICATION_STROBE_MS = 2600L;
    private static final long TEST_STROBE_MS = 5000L;
    private static final long TEST_BREATHE_MS = 30000L;
    private static final long ALERT_WAKE_LOCK_GRACE_MS = 2000L;
    private static final long CALL_WAKE_LOCK_MS = 2L * 60L * 1000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Random random = new Random();
    private final Runnable breathOnRunnable = new Runnable() {
        @Override
        public void run() {
            runBreathOn();
        }
    };
    private final Runnable clearOverrideRunnable = () -> finishOverride("override ended");
    private final BroadcastReceiver idleModeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent == null ? null : intent.getAction();
            if (PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED.equals(action)) {
                if (isDeviceIdleMode()) {
                    if (overrideActive() && allowOverrideWhileIdle) {
                        return;
                    }
                    handler.removeCallbacks(clearOverrideRunnable);
                    overrideUntilMs = 0L;
                    allowOverrideWhileIdle = false;
                    enterIdleMode("Doze started");
                    releaseAlertWakeLock();
                } else if (!overrideActive()) {
                    restartBreathing("Doze ended");
                    AutomationPrefs.log(RedMagicLightsService.this,
                            "Doze ended; RedMagic breathing resumed.");
                }
            } else if (Intent.ACTION_SCREEN_ON.equals(action) && !overrideActive()) {
                restartBreathing("screen on");
            }
        }
    };
    @SuppressWarnings("deprecation")
    private final PhoneStateListener phoneStateListener = new PhoneStateListener() {
        @Override
        public void onCallStateChanged(int state, String phoneNumber) {
            if (!RedMagicLedController.enabled(RedMagicLightsService.this)) {
                return;
            }
            if (state == TelephonyManager.CALL_STATE_RINGING) {
                handler.removeCallbacks(clearOverrideRunnable);
                overrideUntilMs = Long.MAX_VALUE;
                allowOverrideWhileIdle = true;
                stopBreathLoop();
                acquireAlertWakeLock(CALL_WAKE_LOCK_MS);
                applyStrobe(RedMagicLedController.COLOR_RED, "incoming call red strobe");
            } else if (overrideUntilMs == Long.MAX_VALUE) {
                finishOverride("call ended");
            }
        }
    };
    private TelephonyManager telephonyManager;
    private boolean phoneListenerRegistered;
    private boolean idleModeReceiverRegistered;
    private long overrideUntilMs;
    private boolean allowOverrideWhileIdle;
    private boolean breathLoopRunning;
    private boolean lightsOffForIdle;
    private int lastLogoColor;
    private int lastTouchColor;
    private int lastFanColor;
    private int lastCoolingLevel = Integer.MIN_VALUE;
    private volatile String activeLogoTriggerConfig;
    private PowerManager powerManager;
    private PowerManager.WakeLock alertWakeLock;

    static void startIfEnabled(Context context) {
        if (!RedMagicLedController.enabled(context)) {
            return;
        }
        start(context, ACTION_START);
    }

    static void notifyCoolingLevel(Context context) {
        if (!RedMagicLedController.enabled(context)) {
            return;
        }
        start(context, ACTION_COOLING_LEVEL_CHANGED);
    }

    static void triggerNotification(Context context) {
        if (!RedMagicLedController.enabled(context)) {
            return;
        }
        start(context, ACTION_NOTIFICATION_STROBE);
    }

    static void start(Context context, String action) {
        Intent intent = new Intent(context, RedMagicLightsService.class).setAction(action);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ACTION_STOP.equals(action)) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (RuntimeException e) {
            AutomationPrefs.log(context, "RedMagic lights service could not start: " + e.getMessage());
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        startForeground(NOTIFICATION_ID, buildNotification());
        initializePowerState();
        registerIdleModeReceiver();
        registerPhoneListener();
        if (!isDeviceIdleMode()) {
            restartBreathing("service started");
        } else {
            enterIdleMode("service started during Doze");
        }
        AutomationPrefs.log(this, "RedMagic lights service started.");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopLights();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!RedMagicLedController.enabled(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        registerPhoneListener();
        if (ACTION_TEST_CALL.equals(action)) {
            timedStrobe(RedMagicLedController.COLOR_RED, TEST_STROBE_MS, "test call red strobe");
        } else if (ACTION_TEST_NOTIFICATION.equals(action) || ACTION_NOTIFICATION_STROBE.equals(action)) {
            timedStrobe(RedMagicLedController.COLOR_GREEN, NOTIFICATION_STROBE_MS,
                    "notification green strobe");
        } else if (ACTION_TEST_BREATHE.equals(action)) {
            timedBreath(RedMagicLedController.COLOR_GREEN, TEST_BREATHE_MS,
                    "fixed green breathing measurement");
        } else if (ACTION_COOLING_LEVEL_CHANGED.equals(action) && !overrideActive()) {
            restartBreathing("cooling level changed");
        } else if (!overrideActive()) {
            startBreathLoopIfNeeded("service command");
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        unregisterIdleModeReceiver();
        unregisterPhoneListener();
        releaseAlertWakeLock();
        executor.shutdownNow();
        AutomationPrefs.log(this, "RedMagic lights service destroyed.");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private boolean overrideActive() {
        return overrideUntilMs > System.currentTimeMillis();
    }

    private void timedStrobe(int color, long durationMs, String reason) {
        overrideUntilMs = System.currentTimeMillis() + durationMs;
        allowOverrideWhileIdle = true;
        stopBreathLoop();
        handler.removeCallbacks(clearOverrideRunnable);
        acquireAlertWakeLock(durationMs + ALERT_WAKE_LOCK_GRACE_MS);
        applyStrobe(color, reason);
        handler.postDelayed(clearOverrideRunnable, durationMs);
    }

    private void timedBreath(int color, long durationMs, String reason) {
        overrideUntilMs = System.currentTimeMillis() + durationMs;
        allowOverrideWhileIdle = false;
        stopBreathLoop();
        handler.removeCallbacks(clearOverrideRunnable);
        String config = RedMagicLedController.logoTriggerConfig(
                RedMagicLedController.EFFECT_BREATHE,
                color
        );
        applyLogoTriggerPreview(true, config, reason);
        handler.postDelayed(clearOverrideRunnable, durationMs);
    }

    private void startBreathLoopIfNeeded(String reason) {
        if (isDeviceIdleMode()) {
            enterIdleMode(reason + " during Doze");
            return;
        }
        if (breathLoopRunning) {
            return;
        }
        restartBreathing(reason);
    }

    private void restartBreathing(String reason) {
        stopBreathLoop();
        if (!RedMagicLedController.enabled(this) || overrideActive()) {
            return;
        }
        if (isDeviceIdleMode()) {
            enterIdleMode(reason + " during Doze");
            return;
        }
        lightsOffForIdle = false;
        breathLoopRunning = true;
        applyFullBreath(reason);
        handler.postDelayed(breathOnRunnable, BREATH_COLOR_MS);
    }

    private void stopBreathLoop() {
        handler.removeCallbacks(breathOnRunnable);
        breathLoopRunning = false;
    }

    private void runBreathOn() {
        if (!RedMagicLedController.enabled(this)) {
            breathLoopRunning = false;
            return;
        }
        if (isDeviceIdleMode()) {
            enterIdleMode("breath cycle during Doze");
            return;
        }
        if (overrideActive()) {
            handler.postDelayed(breathOnRunnable, OVERRIDE_RECHECK_MS);
            return;
        }
        breathLoopRunning = true;
        applyFullBreath("breath cycle");
        handler.postDelayed(breathOnRunnable, BREATH_COLOR_MS);
    }

    private void applyFullBreath(String reason) {
        lightsOffForIdle = false;
        int coolingLevel = AutomationPrefs.get(this).getInt(AutomationPrefs.COOLING_LEVEL, 0);
        lastLogoColor = RedMagicLedController.randomSingleColorExcept(random, lastLogoColor);
        lastFanColor = RedMagicLedController.randomSingleColorExcept(random, lastFanColor);
        lastCoolingLevel = coolingLevel;
        String config = RedMagicLedController.logoTriggerConfig(
                RedMagicLedController.EFFECT_BREATHE,
                lastLogoColor
        );
        applyLogoTriggerPreview(
                true,
                config,
                RedMagicLedController.fanBreatheCommand(lastFanColor),
                reason
        );
    }

    private void applyStrobe(int color, String reason) {
        lightsOffForIdle = false;
        String config = RedMagicLedController.logoTriggerConfig(
                RedMagicLedController.EFFECT_STROBE,
                color
        );
        applyLogoTriggerPreview(
                true,
                config,
                RedMagicLedController.fanStrobeCommand(color),
                reason
        );
    }

    private void applyLogoTriggerPreview(boolean enabled, String config, String reason) {
        applyLogoTriggerPreview(enabled, config, null, reason);
    }

    private void applyLogoTriggerPreview(
            boolean enabled,
            String config,
            String fanCommand,
            String reason
    ) {
        if (config == null) {
            return;
        }
        if (enabled) {
            activeLogoTriggerConfig = config;
        }
        String vendorCommand = RedMagicLedController.vendorPreviewCommand(enabled, config);
        String command = fanCommand == null || fanCommand.isEmpty()
                ? vendorCommand
                : vendorCommand + "; " + fanCommand;
        executor.execute(() -> {
            RootShell.ShellResult result = new RootShell().run(command, 5000);
            if (!RedMagicLedController.vendorPreviewSucceeded(result)) {
                AutomationPrefs.log(this, "RedMagic vendor lights failed from " + reason + ": " + result.output);
            }
        });
    }

    private void stopLights() {
        stopBreathLoop();
        handler.removeCallbacks(clearOverrideRunnable);
        overrideUntilMs = 0L;
        allowOverrideWhileIdle = false;
        releaseAlertWakeLock();
        turnHardwareLightsOff("service stop");
        lightsOffForIdle = true;
    }

    private void enterIdleMode(String reason) {
        stopBreathLoop();
        if (lightsOffForIdle) {
            return;
        }
        turnHardwareLightsOff(reason);
        lightsOffForIdle = true;
        AutomationPrefs.log(this, "RedMagic lights off for " + reason + ".");
    }

    private void turnHardwareLightsOff(String reason) {
        String config = activeLogoTriggerConfig;
        String command = (config == null ? "" : RedMagicLedController.vendorPreviewCommand(false, config) + "; ")
                + RedMagicLedController.allZonesOffCommand();
        RootShell.ShellResult result = new RootShell().run(command, 5000);
        boolean succeeded = config == null
                ? result.success
                : RedMagicLedController.vendorPreviewSucceeded(result);
        if (!succeeded) {
            AutomationPrefs.log(this, "RedMagic vendor lights stop failed from " + reason + ": " + result.output);
        }
        activeLogoTriggerConfig = null;
    }

    private void finishOverride(String reason) {
        overrideUntilMs = 0L;
        allowOverrideWhileIdle = false;
        if (!isDeviceIdleMode()) {
            restartBreathing(reason);
        } else {
            enterIdleMode(reason + " during Doze");
        }
        releaseAlertWakeLock();
    }

    private void initializePowerState() {
        powerManager = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (powerManager == null) {
            return;
        }
        alertWakeLock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                getPackageName() + ":redmagic-alert"
        );
        alertWakeLock.setReferenceCounted(false);
    }

    private boolean isDeviceIdleMode() {
        return powerManager != null && powerManager.isDeviceIdleMode();
    }

    private void acquireAlertWakeLock(long timeoutMs) {
        if (alertWakeLock != null) {
            alertWakeLock.acquire(Math.max(1000L, timeoutMs));
        }
    }

    private void releaseAlertWakeLock() {
        if (alertWakeLock != null && alertWakeLock.isHeld()) {
            alertWakeLock.release();
        }
    }

    private void registerIdleModeReceiver() {
        if (idleModeReceiverRegistered) {
            return;
        }
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(idleModeReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(idleModeReceiver, filter);
        }
        idleModeReceiverRegistered = true;
    }

    private void unregisterIdleModeReceiver() {
        if (!idleModeReceiverRegistered) {
            return;
        }
        unregisterReceiver(idleModeReceiver);
        idleModeReceiverRegistered = false;
    }

    @SuppressWarnings("deprecation")
    private void registerPhoneListener() {
        if (phoneListenerRegistered) {
            return;
        }
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            AutomationPrefs.log(this, "Phone permission is needed for incoming-call LED strobe.");
            return;
        }
        telephonyManager = (TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
        if (telephonyManager == null) {
            return;
        }
        telephonyManager.listen(phoneStateListener, PhoneStateListener.LISTEN_CALL_STATE);
        phoneListenerRegistered = true;
    }

    @SuppressWarnings("deprecation")
    private void unregisterPhoneListener() {
        if (!phoneListenerRegistered || telephonyManager == null) {
            return;
        }
        telephonyManager.listen(phoneStateListener, PhoneStateListener.LISTEN_NONE);
        phoneListenerRegistered = false;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.redmagic_lights_channel_name),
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
                .setContentTitle(getString(R.string.redmagic_lights_notification_title))
                .setContentText(getString(R.string.redmagic_lights_notification_text))
                .setOngoing(true)
                .build();
    }
}

package dev.voxvargr.automation;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.UiModeManager;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;

import java.util.Calendar;
import java.util.List;
import java.util.Locale;

final class AutomationEngine {
    static final String ACTION_GEOFENCE = "dev.voxvargr.automation.ACTION_GEOFENCE";
    static final String ACTION_NIGHT_START = "dev.voxvargr.automation.ACTION_NIGHT_START";
    static final String ACTION_NIGHT_END = "dev.voxvargr.automation.ACTION_NIGHT_END";
    static final String ACTION_BOOT_REPAIR = "dev.voxvargr.automation.ACTION_BOOT_REPAIR";
    static final String ACTION_HEALTH_CHECK = "dev.voxvargr.automation.ACTION_HEALTH_CHECK";

    private static final int REQ_NIGHT_START = 1001;
    private static final int REQ_NIGHT_END = 1002;
    private static final int REQ_BOOT_REPAIR = 1003;
    private static final int REQ_BOOT_MAINTENANCE = 1004;
    private static final int REQ_HEALTH_CHECK = 1005;
    private static final long PLACE_WIFI_MAX_AGE_MS = 5L * 60L * 1000L;
    private static final long HEALTH_INTERVAL_MS = 15L * 60L * 1000L;
    private static final String[] TRUCK_ADDRESSES = {
            "41:42:A9:2B:4F:94",
            "3B:65:77:CB:86:B6"
    };
    private static final String[] TRUCK_NAMES = {
            "Jensen Media Player",
            "A SPEAKER04",
            "Truck"
    };

    void handleBroadcast(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            handleBoot(context);
        } else if (ACTION_NIGHT_START.equals(action)) {
            setNight(context, true);
            scheduleNightAlarms(context);
        } else if (ACTION_NIGHT_END.equals(action)) {
            setNight(context, false);
            scheduleNightAlarms(context);
        } else if (ACTION_GEOFENCE.equals(action)) {
            handleGeofence(context, intent);
        } else if (UiModeManager.ACTION_ENTER_CAR_MODE.equals(action)) {
            handleAndroidAuto(context, true);
        } else if (UiModeManager.ACTION_EXIT_CAR_MODE.equals(action)) {
            handleAndroidAuto(context, false);
        } else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) {
            handleBluetooth(context, intent, true);
        } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
            handleBluetooth(context, intent, false);
        } else if (Intent.ACTION_POWER_CONNECTED.equals(action)
                || Intent.ACTION_POWER_DISCONNECTED.equals(action)) {
            startCoolingIfEnabled(context);
        } else if (Intent.ACTION_BATTERY_LOW.equals(action)
                || Intent.ACTION_BATTERY_OKAY.equals(action)) {
        } else if (ACTION_BOOT_REPAIR.equals(action)) {
            if (AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_BOOT_REPAIR)) {
                runBootRepair(context);
            }
        } else if (ACTION_HEALTH_CHECK.equals(action)) {
            ensureRuntime(context, "health check");
            DashcamModeController.enforceIfEnabled(context, "health check");
        } else if (DashcamReminder.ACTION_REMINDER.equals(action)) {
            DashcamReminder.showIfNeeded(context);
        } else if (DashcamReminder.ACTION_TURN_OFF.equals(action)) {
            DashcamModeController.setEnabled(context, false, "reminder notification");
        }
    }

    void handleBoot(Context context) {
        ensureRuntime(context, "boot");
        DashcamModeController.enforceIfEnabled(context, "boot");
        scheduleBootRepair(context);
        applyContextProfiles(context, "boot");
    }

    void ensureRuntime(Context context, String reason) {
        refreshNightFlagFromClock(context);
        scheduleNightAlarms(context);
        registerPlaces(context, false);
        scheduleHealthChecks(context);
        DashcamReminder.reconcile(context);
        startCoolingIfEnabled(context);
        startRedMagicLightsIfEnabled(context);
        PixelLightRuntime.reconcile(context);
        startVpnPrivateDnsIfEnabled(context);
        PlaceSoundController.reconcile(context);
        if ((workPhonePresenceNeeded(context) || (PlaceSoundController.enabled(context)
                && PlaceStore.hasVibratePlaces(context) && !"health check".equals(reason))) && ("boot".equals(reason)
                || "app launch".equals(reason)
                || "package replaced".equals(reason)
                || "health check".equals(reason))) {
            startWorkLocationRefresh(context, reason);
        }
    }

    void reconcileRuntimeAfterSettingsImport(Context context) {
        SharedPreferences prefs = AutomationPrefs.get(context);
        // Import clears presence, so release the old phone-local sound snapshot first.
        PlaceSoundController.reconcile(context);
        // Truck snapshots can contain the already-applied Work profile, so unwind Truck first
        // and Work second to restore the true pre-profile volumes.
        if (prefs.getBoolean(AutomationPrefs.TRUCK_ACTIVE, false)) {
            restoreTruckState(context);
        }
        if (prefs.getBoolean(AutomationPrefs.WORK_ACTIVE, false)) {
            restoreWorkState(context);
        }
        prefs.edit()
                .putBoolean(AutomationPrefs.TRUCK_ACTIVE, false)
                .putBoolean(AutomationPrefs.WORK_ACTIVE, false)
                .putBoolean(AutomationPrefs.ANDROID_AUTO_ACTIVE, false)
                .remove(AutomationPrefs.TRUCK_PREV_MEDIA)
                .remove(AutomationPrefs.TRUCK_PREV_NOTIFICATION)
                .remove(AutomationPrefs.TRUCK_PREV_TIMEOUT_MS)
                .remove(AutomationPrefs.WORK_PREV_NOTIFICATION)
                .remove(AutomationPrefs.WORK_PREV_RING)
                .apply();
    }

    void scheduleNightAlarms(Context context) {
        scheduleDaily(context, ACTION_NIGHT_START, REQ_NIGHT_START, 19, 30);
        scheduleDaily(context, ACTION_NIGHT_END, REQ_NIGHT_END, 7, 0);
    }

    void refreshNightFlagFromClock(Context context) {
        Calendar now = Calendar.getInstance();
        int minuteOfDay = now.get(Calendar.HOUR_OF_DAY) * 60
                + now.get(Calendar.MINUTE);
        boolean night = minuteOfDay >= (19 * 60 + 30) || minuteOfDay < (7 * 60);
        AutomationPrefs.get(context).edit().putBoolean(AutomationPrefs.NIGHT_MODE, night).apply();
    }

    void registerPlaces(Context context) {
        registerPlaces(context, true);
    }

    private void registerPlaces(Context context, boolean logSuccess) {
        if (!placeTrackingNeeded(context)) {
            return;
        }
        if (!hasFineLocationPermission(context)) {
            AutomationPrefs.log(context,
                    "Precise location permission is needed before saved places can wake the app.");
            return;
        }
        LocationManager manager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        if (manager == null) {
            return;
        }
        List<Place> places = PlaceStore.load(context);
        for (Place place : places) {
            PendingIntent pendingIntent = placeIntent(context, place);
            try {
                manager.removeProximityAlert(pendingIntent);
            } catch (SecurityException e) {
                AutomationPrefs.log(context,
                        "Could not refresh " + place.name + ": " + e.getMessage());
                continue;
            }
            if (!place.enabled) {
                continue;
            }
            try {
                manager.addProximityAlert(
                        place.latitude,
                        place.longitude,
                        place.radiusMeters,
                        -1,
                        pendingIntent
                );
            } catch (SecurityException e) {
                AutomationPrefs.log(context, "Could not register " + place.name + ": " + e.getMessage());
            }
        }
        if (logSuccess) {
            AutomationPrefs.log(context, "Registered " + places.size() + " saved places.");
        }
    }

    void unregisterPlaces(Context context, List<Place> places) {
        if (places == null || places.isEmpty()) {
            return;
        }
        LocationManager manager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        if (manager == null) {
            return;
        }
        for (Place place : places) {
            try {
                manager.removeProximityAlert(placeIntent(context, place));
            } catch (SecurityException e) {
                AutomationPrefs.log(context,
                        "Could not unregister " + place.name + ": " + e.getMessage());
            }
        }
    }

    boolean placeTrackingNeeded(Context context) {
        if (PlaceSoundController.enabled(context) && PlaceStore.hasVibratePlaces(context)) {
            return true;
        }
        if (AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_CONTEXT)) {
            return true;
        }
        return workPhonePresenceNeeded(context);
    }

    private boolean workPhonePresenceNeeded(Context context) {
        if (!AutomationPrefs.enabled(
                context,
                Forwarding.ENABLED,
                false
        )) {
            return false;
        }
        SharedPreferences prefs = AutomationPrefs.get(context);
        if (!"sender".equals(prefs.getString(Forwarding.MODE, ""))) return false;
        return prefs.getBoolean(AutomationPrefs.WORK_FORWARD_RULE_ENABLED, false)
                && "work".equals(prefs.getString(
                AutomationPrefs.WORK_FORWARD_RULE_LOCATION_MODE,
                WorkPhonePolicy.DEFAULT_RULE_LOCATION_MODE
        ));
    }

    void applyContextProfiles(Context context, String reason) {
        boolean ownedSound = PlaceSoundController.ownsSound(context);
        boolean placeSound = PlaceSoundController.reconcile(context) || ownedSound;
        if (!AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_CONTEXT)) {
            return;
        }
        SharedPreferences prefs = AutomationPrefs.get(context);
        if (prefs.getBoolean(AutomationPrefs.TRUCK_ACTIVE, false)) {
            return;
        }
        boolean atHome = PlaceStore.insideAny(context, Place.KIND_HOME);
        boolean atWork = PlaceStore.insideAny(context, Place.KIND_WORK);
        boolean night = prefs.getBoolean(AutomationPrefs.NIGHT_MODE, false);

        if (placeSound) {
            // Keep the existing timeout automation while sound belongs to Places. The last
            // exit restores the original sound settings without overwriting them with a preset.
            if (!atWork) setScreenTimeoutSeconds(context, atHome && night ? 120 : 60);
            return;
        }

        if (atWork) {
            snapshotWorkStateIfNeeded(context);
            setVolumePercent(context, AudioManager.STREAM_NOTIFICATION, 50);
            AutomationPrefs.log(context, "Work profile applied from " + reason + ".");
        } else if (atHome && night) {
            setVolumePercent(context, AudioManager.STREAM_ALARM, 80);
            setVolumePercent(context, AudioManager.STREAM_NOTIFICATION, 45);
            setVolumePercent(context, AudioManager.STREAM_RING, 45);
            setScreenTimeoutSeconds(context, 120);
            AutomationPrefs.log(context, "Night-at-home profile applied from " + reason + ".");
        } else {
            setVolumePercent(context, AudioManager.STREAM_ALARM, 80);
            setVolumePercent(context, AudioManager.STREAM_NOTIFICATION, 90);
            setVolumePercent(context, AudioManager.STREAM_RING, 85);
            setScreenTimeoutSeconds(context, 60);
            AutomationPrefs.log(context, "Default day profile applied from " + reason + ".");
        }
    }

    void refreshLocationState(Context context, Location location, String reason) {
        if (!placeTrackingNeeded(context) || location == null) {
            return;
        }
        boolean presenceKnown = workPresenceResolvedByLocation(context, location);
        boolean wasAtWork = PlaceStore.insideAny(context, Place.KIND_WORK);
        boolean changed = PlaceStore.updateInsideStatesFromLocation(context, location);
        boolean nowAtWork = PlaceStore.insideAny(context, Place.KIND_WORK);
        SharedPreferences.Editor presenceEditor = AutomationPrefs.get(context).edit();
        putWorkPresence(presenceEditor, presenceKnown);
        presenceEditor.apply();
        if (wasAtWork && !nowAtWork) {
            restoreWorkState(context);
        }
        if (changed || PlaceSoundController.ownsSound(context)) {
            applyContextProfiles(context, reason);
        }
        Forwarding.get(context).reconsiderDelivery();
    }

    boolean refreshWifiState(Context context, String reason) {
        return refreshWifiState(context, reason, PLACE_WIFI_MAX_AGE_MS);
    }

    boolean refreshWifiState(Context context, String reason, long maxAgeMs) {
        if (!placeTrackingNeeded(context)) {
            return false;
        }
        List<WifiFingerprint> wifi = WifiFingerprint.visible(context, maxAgeMs);
        WifiFingerprint current = WifiFingerprint.current(context);
        if (current.usable() && !containsWifi(wifi, current)) {
            wifi.add(0, current);
        }
        PlaceStore.WifiUpdate update = PlaceStore.updateInsideStatesFromWifi(context, wifi);
        if (update.matched) {
            SharedPreferences.Editor presenceEditor = AutomationPrefs.get(context).edit();
            putWorkPresence(presenceEditor, update.workPresenceResolved);
            presenceEditor.apply();
        }
        if (update.changed || PlaceSoundController.ownsSound(context)) {
            applyContextProfiles(context, reason);
        }
        if (update.changed || update.matched) {
            Forwarding.get(context).reconsiderDelivery();
        }
        return update.matched
                && (!PlaceSoundController.enabled(context) || update.vibratePresenceResolved)
                && (!workPhonePresenceNeeded(context) || update.workPresenceResolved);
    }

    void runBootRepair(Context context) {
        boolean startAneko = AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_ANEKO, false);
        String selfPackage = context.getPackageName();
        String accessibilityTargets = String.join(":",
                "com.x8bit.bitwarden/.Accessibility.AccessibilityService",
                "org.skvalex.cr/.full.service.MyAccessibilityService",
                "com.artemchep.pocketmode/.services.PocketAccessibilityService",
                "com.carriez.flutter_hbb/.InputService"
        );
        String command = ""
                + "echo '--- Vox Automation boot repair ---'; "
                + "TARGETS=" + RootShell.quote(accessibilityTargets) + "; "
                + "CURRENT=\"$(settings get secure enabled_accessibility_services 2>/dev/null)\"; "
                + "[ \"$CURRENT\" = \"null\" ] && CURRENT=\"\"; "
                + "OLDIFS=\"$IFS\"; IFS=':'; "
                + "for SVC in $TARGETS; do "
                + "case \":$CURRENT:\" in *\":$SVC:\"*) ;; *) CURRENT=\"${CURRENT:+$CURRENT:}$SVC\" ;; esac; "
                + "done; IFS=\"$OLDIFS\"; "
                + "settings put secure enabled_accessibility_services \"$CURRENT\"; "
                + "settings put secure accessibility_enabled 1; "
                + "settings put global animator_duration_scale 0.2; "
                + "settings put global transition_animation_scale 0.2; "
                + "settings put global window_animation_scale 0.2; "
                + "settings put global airplane_mode_on 0; "
                + "am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false >/dev/null 2>&1 || true; "
                + survivalCommand(selfPackage)
                + (startAneko
                ? "am startservice -a org.nqmgaming.aneko.core.service.AnimationService -p org.nqmgaming.aneko >/dev/null 2>&1 || true; "
                : "echo 'Aneko pet disabled'; ")
                + "DSS user disable >/dev/null 2>&1 || true; "
                + "HOME_LIST=\"$(cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null | tr -d '\\r')\"; "
                + "LAWN=\"$(printf '%s\\n' \"$HOME_LIST\" | grep -F 'app.lawnchair/' | head -n 1)\"; "
                + "[ -n \"$LAWN\" ] || LAWN='app.lawnchair/.LawnchairLauncher'; "
                + "STOCK=\"$(printf '%s\\n' \"$HOME_LIST\" | grep '/' | grep -v -F 'app.lawnchair/' | head -n 1)\"; "
                + "if [ -n \"$STOCK\" ]; then "
                + "cmd package set-home-activity \"$STOCK\" >/dev/null 2>&1 || cmd package set-home-activity --user 0 \"$STOCK\" >/dev/null 2>&1 || true; "
                + "sleep 2; "
                + "fi; "
                + "cmd package set-home-activity \"$LAWN\" >/dev/null 2>&1 || cmd package set-home-activity --user 0 \"$LAWN\" >/dev/null 2>&1 || true; "
                + "settings put secure default_home app.lawnchair; "
                + "settings put global default_home app.lawnchair; "
                + "echo \"Accessibility services: $CURRENT\"; "
                + "echo \"Launcher repair stock=$STOCK lawn=$LAWN\"";
        RootShell.ShellResult result = new RootShell().run(command, 20000);
        AutomationPrefs.log(context, "Boot repair exit " + result.exitCode + "\n" + result.output);
    }

    void ensureSelfSurvivalSettings(Context context, String reason) {
        if (!AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_BOOT_REPAIR)) {
            return;
        }
        RootShell.ShellResult result = new RootShell().run(
                survivalCommand(context.getPackageName()) + "echo keepalive-ok",
                7000
        );
        if (!result.success) {
            AutomationPrefs.log(context, "Keepalive settings failed from " + reason + ": " + result.output);
        }
    }

    void startCoolingIfEnabled(Context context) {
        if (!AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_COOLING)) {
            return;
        }
        if (!RedMagicCoolingStatus.enabled(context)) {
            return;
        }
        Intent service = new Intent(context, CoolingService.class).setAction(CoolingService.ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(service);
            } else {
                context.startService(service);
            }
        } catch (RuntimeException e) {
            AutomationPrefs.log(context, "Cooling service could not start: " + e.getMessage());
        }
    }

    void startRedMagicLightsIfEnabled(Context context) {
        RedMagicLightsService.startIfEnabled(context);
    }

    void startVpnPrivateDnsIfEnabled(Context context) {
        if (!AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_VPN_PRIVATE_DNS, false)) {
            return;
        }
        Intent service = new Intent(context, VpnPrivateDnsMonitorService.class)
                .setAction(VpnPrivateDnsMonitorService.ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(service);
            } else {
                context.startService(service);
            }
        } catch (RuntimeException e) {
            AutomationPrefs.log(context, "VPN Private DNS monitor could not start: " + e.getMessage());
        }
    }

    private void handleGeofence(Context context, Intent intent) {
        if (!placeTrackingNeeded(context)) {
            return;
        }
        String id = intent.getStringExtra("place_id");
        String kind = intent.getStringExtra("place_kind");
        boolean entering = intent.getBooleanExtra(LocationManager.KEY_PROXIMITY_ENTERING, false);
        if (id == null || kind == null) {
            return;
        }
        Place eventPlace = currentEnabledPlace(context, id, kind);
        if (eventPlace == null) {
            AutomationPrefs.log(context, "Ignored a stale saved-place event.");
            return;
        }
        boolean wasAtWork = PlaceStore.insideAny(context, Place.KIND_WORK);
        SharedPreferences.Editor presenceEditor = AutomationPrefs.get(context).edit()
                .putBoolean(AutomationPrefs.insideKey(id), entering);
        boolean workPlaceEvent = Place.KIND_WORK.equals(eventPlace.kind);
        boolean presenceResolved = WorkPhonePolicy.placeEventResolvesPresence(
                workPlaceEvent,
                entering,
                !workPlaceEvent && workPresenceResolvedByPlaceEvent(context, eventPlace),
                workPlaceEvent && anotherWorkPlaceIsInside(context, eventPlace.id),
                workPlaceEvent && workExitIsClearlyAwayFromOtherWork(context, eventPlace)
        );
        if (presenceResolved && !Place.KIND_WORK.equals(eventPlace.kind)) {
            clearWorkInsideStates(context, presenceEditor);
        }
        putWorkPresence(presenceEditor, presenceResolved);
        presenceEditor.apply();
        boolean nowAtWork = PlaceStore.insideAny(context, Place.KIND_WORK);
        if (wasAtWork && !nowAtWork) {
            restoreWorkState(context);
        }
        applyContextProfiles(context, (entering ? "entering " : "leaving ") + kind);
        Forwarding.get(context).reconsiderDelivery();
    }

    private void handleAndroidAuto(Context context, boolean active) {
        if (active && AutomationPrefs.get(context)
                .getBoolean(AutomationPrefs.DASHCAM_MODE, false)) {
            AutomationPrefs.get(context).edit()
                    .putBoolean(AutomationPrefs.ANDROID_AUTO_ACTIVE, false)
                    .apply();
            AutomationPrefs.log(context, "Ignored Android Auto start while Dashcam mode is active.");
            return;
        }
        AutomationPrefs.get(context).edit()
                .putBoolean(AutomationPrefs.ANDROID_AUTO_ACTIVE, active)
                .apply();
        if (active) {
            AutomationPrefs.log(context, "Android Auto car mode active.");
        } else {
            AutomationPrefs.log(context, "Android Auto ended; refreshing location while GPS is warm.");
            startPostDriveLocationRefresh(context, "android auto ended");
        }
    }

    private void handleBluetooth(Context context, Intent intent, boolean connected) {
        if (!AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_TRUCK)) {
            return;
        }
        BluetoothDevice device = getBluetoothDevice(intent);
        String address = "";
        String name = "";
        if (device != null && hasBluetoothPermission(context)) {
            try {
                address = device.getAddress();
                name = device.getName();
            } catch (SecurityException ignored) {
            }
        }
        if (!isTruckDevice(address, name)) {
            return;
        }

        SharedPreferences prefs = AutomationPrefs.get(context);
        if (connected) {
            snapshotTruckState(context);
            prefs.edit().putBoolean(AutomationPrefs.TRUCK_ACTIVE, true).apply();
            setVolumePercent(context, AudioManager.STREAM_MUSIC, 100);
            if (!PlaceSoundController.reconcile(context)) {
                setVolumePercent(context, AudioManager.STREAM_NOTIFICATION, 20);
            }
            setScreenTimeoutSeconds(context, 15);
            AutomationPrefs.log(context, "Truck profile applied for " + deviceLabel(address, name) + ".");
        } else {
            prefs.edit().putBoolean(AutomationPrefs.TRUCK_ACTIVE, false).apply();
            restoreTruckState(context);
            applyContextProfiles(context, "truck disconnect");
            AutomationPrefs.log(context, "Truck profile restored after " + deviceLabel(address, name) + ".");
            startPostDriveLocationRefresh(context, "truck disconnect");
        }
    }

    private void startPostDriveLocationRefresh(Context context, String reason) {
        if (!placeTrackingNeeded(context)) {
            return;
        }
        if (!canStartLocationRefresh(context, true)) {
            return;
        }
        clearWorkPresence(context);
        Intent service = new Intent(context, LocationRefreshService.class)
                .setAction(LocationRefreshService.ACTION_POST_DRIVE)
                .putExtra("reason", reason);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(service);
            } else {
                context.startService(service);
            }
        } catch (RuntimeException e) {
            clearWorkPresence(context);
            AutomationPrefs.log(context, "Post-drive location refresh could not start: " + e.getMessage());
        }
    }

    void startWorkLocationRefresh(Context context, String reason) {
        if (!placeTrackingNeeded(context)) {
            return;
        }
        if (!canStartLocationRefresh(context, !(context instanceof Activity))) {
            return;
        }
        // A refresh is authoritative only after it produces current Wi-Fi or location evidence.
        // Clearing first keeps a timeout/provider failure fail-closed instead of reusing an old
        // known-away result.
        clearWorkPresence(context);
        Intent service = new Intent(context, LocationRefreshService.class)
                .setAction(LocationRefreshService.ACTION_WORK_POLICY)
                .putExtra("reason", reason);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(service);
            } else {
                context.startService(service);
            }
        } catch (RuntimeException e) {
            clearWorkPresence(context);
            AutomationPrefs.log(context,
                    "Work location refresh could not start: " + e.getMessage());
        }
    }

    private boolean containsWifi(List<WifiFingerprint> networks, WifiFingerprint target) {
        for (WifiFingerprint wifi : networks) {
            if (wifi.sameNetwork(target)) {
                return true;
            }
        }
        return false;
    }

    private void setNight(Context context, boolean night) {
        AutomationPrefs.get(context).edit().putBoolean(AutomationPrefs.NIGHT_MODE, night).apply();
        applyContextProfiles(context, night ? "night start" : "night end");
    }

    private void scheduleDaily(Context context, String action, int requestCode, int hour, int minute) {
        AlarmManager manager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (manager == null) {
            return;
        }
        PendingIntent intent = actionIntent(context, action, requestCode);
        long triggerAt = nextWallClock(hour, minute);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, intent);
            } else {
                manager.set(AlarmManager.RTC_WAKEUP, triggerAt, intent);
            }
        } catch (SecurityException e) {
            manager.set(AlarmManager.RTC_WAKEUP, triggerAt, intent);
            AutomationPrefs.log(context, "Exact alarm not available; scheduled normal alarm.");
        }
    }

    private void scheduleBootRepair(Context context) {
        if (!AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_BOOT_REPAIR)) {
            return;
        }
        AlarmManager manager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (manager == null) {
            return;
        }
        PendingIntent once = actionIntent(context, ACTION_BOOT_REPAIR, REQ_BOOT_REPAIR);
        manager.set(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 45000L, once);

        PendingIntent maintenance = actionIntent(context, ACTION_BOOT_REPAIR, REQ_BOOT_MAINTENANCE);
        manager.setInexactRepeating(AlarmManager.RTC_WAKEUP,
                System.currentTimeMillis() + 6L * 60L * 60L * 1000L,
                6L * 60L * 60L * 1000L,
                maintenance);
    }

    private void scheduleHealthChecks(Context context) {
        AlarmManager manager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (manager == null) {
            return;
        }
        PendingIntent health = actionIntent(context, ACTION_HEALTH_CHECK, REQ_HEALTH_CHECK);
        manager.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + HEALTH_INTERVAL_MS,
                HEALTH_INTERVAL_MS,
                health);
    }

    private PendingIntent actionIntent(Context context, String action, int requestCode) {
        Intent intent = new Intent(context, AutomationReceiver.class).setAction(action);
        return PendingIntent.getBroadcast(context, requestCode, intent, pendingIntentFlags(false));
    }

    private PendingIntent placeIntent(Context context, Place place) {
        Intent intent = new Intent(context, AutomationReceiver.class)
                .setAction(ACTION_GEOFENCE)
                .setData(Uri.parse("voxautomation://geofence/" + place.id))
                .putExtra("place_id", place.id)
                .putExtra("place_kind", place.kind);
        return PendingIntent.getBroadcast(context, place.id.hashCode(), intent, pendingIntentFlags(true));
    }

    private int pendingIntentFlags(boolean mutable) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags |= mutable ? PendingIntent.FLAG_MUTABLE : PendingIntent.FLAG_IMMUTABLE;
        }
        return flags;
    }

    private long nextWallClock(int hour, int minute) {
        Calendar calendar = Calendar.getInstance();
        calendar.set(Calendar.HOUR_OF_DAY, hour);
        calendar.set(Calendar.MINUTE, minute);
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        if (calendar.getTimeInMillis() <= System.currentTimeMillis()) {
            calendar.add(Calendar.DAY_OF_YEAR, 1);
        }
        return calendar.getTimeInMillis();
    }

    private BluetoothDevice getBluetoothDevice(Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
        }
        return intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
    }

    private boolean isTruckDevice(String address, String name) {
        String normalizedAddress = address == null ? "" : address.toUpperCase(Locale.US);
        for (String candidate : TRUCK_ADDRESSES) {
            if (candidate.equals(normalizedAddress)) {
                return true;
            }
        }
        String safeName = name == null ? "" : name;
        for (String candidate : TRUCK_NAMES) {
            if (candidate.equalsIgnoreCase(safeName)) {
                return true;
            }
        }
        return false;
    }

    private String deviceLabel(String address, String name) {
        if (name != null && name.length() > 0) {
            return name;
        }
        return address == null ? "truck Bluetooth" : address;
    }

    private void snapshotTruckState(Context context) {
        AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audio == null) {
            return;
        }
        int timeoutMs;
        try {
            timeoutMs = Settings.System.getInt(context.getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT);
        } catch (Settings.SettingNotFoundException e) {
            timeoutMs = 60000;
        }
        AutomationPrefs.get(context).edit()
                .putInt(AutomationPrefs.TRUCK_PREV_MEDIA, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
                // Vibrate mode may report zero for a muted stream while retaining its audible
                // index. Never save that transient zero for a later Truck disconnect restore.
                .putInt(AutomationPrefs.TRUCK_PREV_NOTIFICATION, PlaceSoundController.ownsSound(context)
                        ? -1 : audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION))
                .putInt(AutomationPrefs.TRUCK_PREV_TIMEOUT_MS, timeoutMs)
                .apply();
    }

    private void restoreTruckState(Context context) {
        SharedPreferences prefs = AutomationPrefs.get(context);
        AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audio != null) {
            restoreStream(audio, AudioManager.STREAM_MUSIC,
                    prefs.getInt(AutomationPrefs.TRUCK_PREV_MEDIA, -1));
            if (!PlaceSoundController.ownsSound(context)) {
                restoreStream(audio, AudioManager.STREAM_NOTIFICATION,
                        prefs.getInt(AutomationPrefs.TRUCK_PREV_NOTIFICATION, -1));
            }
        }
        int timeoutMs = prefs.getInt(AutomationPrefs.TRUCK_PREV_TIMEOUT_MS, -1);
        if (timeoutMs > 0) {
            setScreenTimeoutMs(context, timeoutMs);
        }
    }

    private void snapshotWorkStateIfNeeded(Context context) {
        SharedPreferences prefs = AutomationPrefs.get(context);
        if (prefs.getBoolean(AutomationPrefs.WORK_ACTIVE, false)) {
            return;
        }
        AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audio == null) {
            return;
        }
        prefs.edit()
                .putBoolean(AutomationPrefs.WORK_ACTIVE, true)
                .putInt(AutomationPrefs.WORK_PREV_NOTIFICATION, audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION))
                .putInt(AutomationPrefs.WORK_PREV_RING, audio.getStreamVolume(AudioManager.STREAM_RING))
                .apply();
    }

    private void restoreWorkState(Context context) {
        SharedPreferences prefs = AutomationPrefs.get(context);
        if (PlaceSoundController.ownsSound(context)) return;
        if (!prefs.getBoolean(AutomationPrefs.WORK_ACTIVE, false)) {
            return;
        }
        AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audio != null) {
            restoreStream(audio, AudioManager.STREAM_NOTIFICATION,
                    prefs.getInt(AutomationPrefs.WORK_PREV_NOTIFICATION, -1));
            restoreStream(audio, AudioManager.STREAM_RING,
                    prefs.getInt(AutomationPrefs.WORK_PREV_RING, -1));
        }
        prefs.edit().putBoolean(AutomationPrefs.WORK_ACTIVE, false).apply();
    }

    private void restoreStream(AudioManager audio, int stream, int value) {
        if (value < 0) {
            return;
        }
        int safe = Math.max(0, Math.min(value, audio.getStreamMaxVolume(stream)));
        audio.setStreamVolume(stream, safe, AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE);
    }

    private void setVolumePercent(Context context, int stream, int percent) {
        AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audio == null) {
            return;
        }
        int max = audio.getStreamMaxVolume(stream);
        int volume = Math.round((max * percent) / 100f);
        volume = Math.max(0, Math.min(max, volume));
        try {
            audio.setStreamVolume(stream, volume, AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE);
        } catch (RuntimeException e) {
            AutomationPrefs.log(context, "Volume change failed: " + e.getMessage());
        }
    }

    private void setScreenTimeoutSeconds(Context context, int seconds) {
        setScreenTimeoutMs(context, seconds * 1000);
    }

    private void setScreenTimeoutMs(Context context, int timeoutMs) {
        String command = "settings put system screen_off_timeout " + timeoutMs;
        RootShell.ShellResult result = new RootShell().run(command, 5000);
        if (!result.success) {
            AutomationPrefs.log(context, "Screen timeout change failed: " + result.output);
        }
    }

    private boolean hasLocationPermission(Context context) {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasFineLocationPermission(Context context) {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean canStartLocationRefresh(Context context, boolean backgroundStart) {
        if (!hasLocationPermission(context)) {
            clearWorkPresence(context);
            AutomationPrefs.log(context, "Location refresh skipped; permission missing.");
            return false;
        }
        if (backgroundStart
                && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                && context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            clearWorkPresence(context);
            AutomationPrefs.log(context,
                    "Background location permission is needed for automatic Work refreshes.");
            return false;
        }
        return true;
    }

    private boolean hasEnabledWorkPlace(Context context) {
        for (Place place : PlaceStore.load(context)) {
            if (place.enabled && Place.KIND_WORK.equals(place.kind)) {
                return true;
            }
        }
        return false;
    }

    private Place currentEnabledPlace(Context context, String id, String kind) {
        for (Place place : PlaceStore.load(context)) {
            if (place.enabled && place.id.equals(id) && place.kind.equals(kind)) {
                return place;
            }
        }
        return null;
    }

    private boolean workPresenceResolvedByPlaceEvent(Context context, Place eventPlace) {
        boolean foundWork = false;
        for (Place work : PlaceStore.load(context)) {
            if (!work.enabled || !Place.KIND_WORK.equals(work.kind)) {
                continue;
            }
            foundWork = true;
            float[] distance = new float[1];
            Location.distanceBetween(
                    eventPlace.latitude,
                    eventPlace.longitude,
                    work.latitude,
                    work.longitude,
                    distance
            );
            if (distance[0] <= eventPlace.radiusMeters + work.radiusMeters + 250f) {
                return false;
            }
        }
        return foundWork;
    }

    private boolean anotherWorkPlaceIsInside(Context context, String eventPlaceId) {
        SharedPreferences prefs = AutomationPrefs.get(context);
        for (Place place : PlaceStore.load(context)) {
            if (place.enabled
                    && Place.KIND_WORK.equals(place.kind)
                    && !place.id.equals(eventPlaceId)
                    && prefs.getBoolean(AutomationPrefs.insideKey(place.id), false)) {
                return true;
            }
        }
        return false;
    }

    private boolean workExitIsClearlyAwayFromOtherWork(Context context, Place exitedWork) {
        for (Place other : PlaceStore.load(context)) {
            if (!other.enabled
                    || !Place.KIND_WORK.equals(other.kind)
                    || other.id.equals(exitedWork.id)) {
                continue;
            }
            float[] distance = new float[1];
            Location.distanceBetween(
                    exitedWork.latitude,
                    exitedWork.longitude,
                    other.latitude,
                    other.longitude,
                    distance
            );
            if (distance[0] <= exitedWork.radiusMeters + other.radiusMeters + 250f) {
                return false;
            }
        }
        return true;
    }

    private void clearWorkInsideStates(
            Context context,
            SharedPreferences.Editor editor
    ) {
        for (Place place : PlaceStore.load(context)) {
            if (place.enabled && Place.KIND_WORK.equals(place.kind)) {
                editor.putBoolean(AutomationPrefs.insideKey(place.id), false);
            }
        }
    }

    private void clearWorkPresence(Context context) {
        SharedPreferences.Editor editor = AutomationPrefs.get(context).edit();
        putWorkPresence(editor, false);
        editor.apply();
    }

    private boolean workPresenceResolvedByLocation(Context context, Location location) {
        if (!location.hasAccuracy()
                || Float.isNaN(location.getAccuracy())
                || Float.isInfinite(location.getAccuracy())
                || location.getAccuracy() < 0f) {
            return false;
        }
        boolean foundWork = false;
        boolean ambiguous = false;
        for (Place place : PlaceStore.load(context)) {
            if (!place.enabled || !Place.KIND_WORK.equals(place.kind)) {
                continue;
            }
            foundWork = true;
            float[] distance = new float[1];
            Location.distanceBetween(
                    location.getLatitude(),
                    location.getLongitude(),
                    place.latitude,
                    place.longitude,
                    distance
            );
            if (distance[0] <= place.radiusMeters) {
                // A point inside Work is conservatively treated as at Work even when its
                // uncertainty also extends beyond the boundary.
                return true;
            }
            if (distance[0] - location.getAccuracy() <= place.radiusMeters) {
                ambiguous = true;
            }
        }
        return foundWork && !ambiguous;
    }

    private void putWorkPresence(SharedPreferences.Editor editor, boolean known) {
        editor.putBoolean(AutomationPrefs.WORK_FORWARD_PRESENCE_KNOWN, known);
        if (known) {
            editor.putLong(
                    AutomationPrefs.WORK_FORWARD_PRESENCE_UPDATED_MS,
                    System.currentTimeMillis()
            );
        } else {
            editor.remove(AutomationPrefs.WORK_FORWARD_PRESENCE_UPDATED_MS);
        }
    }

    private boolean hasBluetoothPermission(Context context) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                || context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    private int currentBatteryPercent(Context context) {
        Intent battery = context.registerReceiver(
                null,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        );
        if (battery == null) {
            return -1;
        }
        int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        if (level < 0 || scale <= 0) {
            return -1;
        }
        return Math.max(0, Math.min(100, Math.round(level * 100f / scale)));
    }

    private String survivalCommand(String packageName) {
        String quotedPackage = RootShell.quote(packageName);
        return "cmd deviceidle whitelist +" + quotedPackage + " >/dev/null 2>&1 || true; "
                + "cmd appops set " + quotedPackage + " RUN_IN_BACKGROUND allow >/dev/null 2>&1 || true; "
                + "cmd appops set " + quotedPackage + " RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1 || true; "
                + "cmd appops set " + quotedPackage + " START_FOREGROUND allow >/dev/null 2>&1 || true; "
                + "cmd appops set " + quotedPackage + " WAKE_LOCK allow >/dev/null 2>&1 || true; ";
    }
}

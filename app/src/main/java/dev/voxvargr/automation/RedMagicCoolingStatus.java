package dev.voxvargr.automation;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

final class RedMagicCoolingStatus {
    private static final String FAN_ICON_SETTING = "game_fan_off_on";
    private static final String PUMP_ICON_SETTING = "liquid_cooling_off_on";
    private static final Object COMMAND_LOCK = new Object();
    private static boolean iconSyncFailureLogged;

    private RedMagicCoolingStatus() {
    }

    static boolean enabled(Context context) {
        return AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_DEVICE_REDMAGIC, false);
    }

    static String applyLevelCommand(Context context, int level) {
        if (!enabled(context)) {
            return "echo redmagic-disabled; ";
        }
        int clampedLevel = Math.max(0, Math.min(5, level));
        int pumpSpeed = pumpSpeedForAppliedLevel(context, clampedLevel);
        int pump = pumpSpeed > 0 ? 1 : 0;
        int fan = clampedLevel > 0 ? 1 : 0;
        String iconSettings = iconSettingsCommand(context, fan, pump);
        String finalIconSettings = finalIconSettingsCommand(context, fan, pump);
        String hardware = hardwareCommand(clampedLevel, fan, pump, pumpSpeed);

        return iconSettings
                + hardware
                + iconSettings
                + hardware
                + finalIconSettings;
    }

    static String stopCommand(Context context) {
        if (!enabled(context)) {
            return "echo redmagic-disabled; ";
        }
        return forceStopCommand(context);
    }

    static String forceStopCommand(Context context) {
        String iconSettings = iconSettingsCommand(context, 0, 0);
        return iconSettings
                + hardwareCommand(0, 0, 0, 0)
                + finalIconSettingsCommand(context, 0, 0);
    }

    static int pumpSpeedForAppliedLevel(Context context, int level) {
        if (!enabled(context)) {
            return 0;
        }
        int clampedLevel = Math.max(0, Math.min(5, level));
        if (clampedLevel == 0
                && AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_REDMAGIC_IDLE_PUMP, true)) {
            return 30;
        }
        return pumpSpeedForLevel(clampedLevel);
    }

    static int pumpSpeedForLevel(int level) {
        switch (Math.max(0, Math.min(5, level))) {
            case 1:
                return 30;
            case 2:
                return 60;
            case 3:
                return 70;
            case 4:
                return 80;
            case 5:
                return 90;
            default:
                return 0;
        }
    }

    static boolean applyIconPreferenceToCurrentHardware(Context context, String reason) {
        if (!enabled(context)) {
            return false;
        }
        String command = ""
                + "if [ ! -e /sys/kernel/fan/fan_enable ] && [ ! -e /proc/driver/micropump/enable ]; then exit 0; fi; "
                + "FAN=\"$(cat /sys/kernel/fan/fan_enable 2>/dev/null)\"; "
                + "FAN_SPEED=\"$(cat /sys/kernel/fan/fan_speed_level 2>/dev/null)\"; "
                + "PUMP=\"$(cat /proc/driver/micropump/enable 2>/dev/null)\"; "
                + "PUMP_SPEED=\"$(cat /proc/driver/micropump/speed 2>/dev/null)\"; "
                + "[ -z \"$FAN\" ] && FAN=0; "
                + "[ -z \"$PUMP\" ] && PUMP=0; "
                + iconSettingsCommand(context, "$FAN", "$PUMP")
                + "[ -n \"$PUMP_SPEED\" ] && [ -e /proc/driver/micropump/speed ] && echo \"$PUMP_SPEED\" > /proc/driver/micropump/speed; "
                + "[ -n \"$FAN_SPEED\" ] && [ -e /sys/kernel/fan/fan_speed_level ] && echo \"$FAN_SPEED\" > /sys/kernel/fan/fan_speed_level; "
                + "[ -n \"$PUMP\" ] && [ -e /proc/driver/micropump/enable ] && echo \"$PUMP\" > /proc/driver/micropump/enable; "
                + "[ -n \"$FAN\" ] && [ -e /sys/kernel/fan/fan_enable ] && echo \"$FAN\" > /sys/kernel/fan/fan_enable; ";
        RootShell.ShellResult result = runCommand(command, 5000);
        handleIconSyncResult(context, reason, result);
        return result.success;
    }

    static void refreshIconPreferenceToCurrentHardware(
            Context context,
            ContentObserver sourceObserver,
            String reason
    ) {
        if (applyIconPreferenceToCurrentHardware(context, reason)) {
            notifyHiddenIconObservers(context, sourceObserver, reason);
        }
    }

    static boolean repairHiddenIconSettings(Context context, String reason) {
        if (!hiddenIconsEnabled(context)) {
            return false;
        }
        String command = ""
                + "FAN_ICON=\"$(settings get global " + FAN_ICON_SETTING + " 2>/dev/null)\"; "
                + "PUMP_ICON=\"$(settings get system " + PUMP_ICON_SETTING + " 2>/dev/null)\"; "
                + "if [ \"$FAN_ICON\" != \"0\" ]; then "
                + "settings put global " + FAN_ICON_SETTING + " 0 || exit 1; fi; "
                + "if [ \"$PUMP_ICON\" != \"0\" ]; then "
                + "settings put system " + PUMP_ICON_SETTING + " 0 || exit 1; fi; ";
        RootShell.ShellResult result = runCommand(command, 5000);
        handleIconSyncResult(context, reason, result);
        return result.success;
    }

    static Uri fanIconUri() {
        return Settings.Global.getUriFor(FAN_ICON_SETTING);
    }

    static Uri pumpIconUri() {
        return Settings.System.getUriFor(PUMP_ICON_SETTING);
    }

    static void notifyHiddenIconObservers(
            Context context,
            ContentObserver sourceObserver,
            String reason
    ) {
        if (!hiddenIconsEnabled(context)) {
            return;
        }
        try {
            ContentResolver resolver = context.getContentResolver();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                resolver.notifyChange(fanIconUri(), sourceObserver, 0);
                resolver.notifyChange(pumpIconUri(), sourceObserver, 0);
            } else {
                resolver.notifyChange(fanIconUri(), sourceObserver, false);
                resolver.notifyChange(pumpIconUri(), sourceObserver, false);
            }
            clearIconSyncFailure();
        } catch (SecurityException | IllegalArgumentException e) {
            logIconSyncFailureOnce(
                    context,
                    reason + " observer refresh",
                    e.getMessage()
            );
        }
    }

    static boolean hiddenIconsEnabled(Context context) {
        return enabled(context)
                && AutomationPrefs.enabled(
                context,
                AutomationPrefs.ENABLED_REDMAGIC_HIDE_COOLING_ICONS,
                true
        );
    }

    static RootShell.ShellResult runCommand(String command, long timeoutMs) {
        synchronized (COMMAND_LOCK) {
            return new RootShell().run(command, timeoutMs);
        }
    }

    static RootShell.ShellResult repairIdlePump(Context context) {
        synchronized (COMMAND_LOCK) {
            // Recheck inside the hardware lock: a UI disable/cleanup may have been
            // queued after the service's initial eligibility check.
            if (!enabled(context)
                    || !AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_COOLING, true)
                    || !AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_REDMAGIC_IDLE_PUMP, true)) {
                return new RootShell.ShellResult(true, 0, IdlePumpRepair.SKIPPED);
            }
            int minimumSpeed = pumpSpeedForAppliedLevel(context, 0);
            if (minimumSpeed <= 0) {
                return new RootShell.ShellResult(true, 0, IdlePumpRepair.SKIPPED);
            }
            return new RootShell().run(IdlePumpRepair.command(minimumSpeed), 3000L);
        }
    }

    private static void handleIconSyncResult(
            Context context,
            String reason,
            RootShell.ShellResult result
    ) {
        if (!result.success) {
            logIconSyncFailureOnce(context, reason, result.output);
        } else {
            clearIconSyncFailure();
        }
    }

    private static void logIconSyncFailureOnce(Context context, String reason, String output) {
        synchronized (COMMAND_LOCK) {
            if (iconSyncFailureLogged) {
                return;
            }
            iconSyncFailureLogged = true;
        }
        AutomationPrefs.log(context, "RedMagic cooling icon sync failed from " + reason + ": " + output);
    }

    private static void clearIconSyncFailure() {
        synchronized (COMMAND_LOCK) {
            iconSyncFailureLogged = false;
        }
    }

    private static String hardwareCommand(int level, int fan, int pump, int pumpSpeed) {
        String pumpCommand = pump > 0
                ? "[ -e /proc/driver/micropump/speed ] && echo " + pumpSpeed + " > /proc/driver/micropump/speed; "
                : "";
        return pumpCommand
                + "[ -e /proc/driver/micropump/enable ] && echo " + pump + " > /proc/driver/micropump/enable; "
                + "[ -e /sys/kernel/fan/fan_enable ] && echo " + fan + " > /sys/kernel/fan/fan_enable; "
                + "[ -e /sys/kernel/fan/fan_speed_level ] && echo " + level + " > /sys/kernel/fan/fan_speed_level; ";
    }

    private static String iconSettingsCommand(Context context, int fan, int pump) {
        return iconSettingsCommand(context, String.valueOf(fan), String.valueOf(pump));
    }

    private static String finalIconSettingsCommand(Context context, int fan, int pump) {
        return finalIconSettingsCommand(context, String.valueOf(fan), String.valueOf(pump));
    }

    private static String iconSettingsCommand(Context context, String fan, String pump) {
        // RedMagic SystemUI draws these as vendor views, separate from normal notification/status slots.
        if (AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_REDMAGIC_HIDE_COOLING_ICONS, true)) {
            return "settings put global " + FAN_ICON_SETTING + " 0; "
                    + "settings put system " + PUMP_ICON_SETTING + " 0; ";
        }
        return "settings put global " + FAN_ICON_SETTING + " " + fan + "; "
                + "settings put system " + PUMP_ICON_SETTING + " " + pump + "; ";
    }

    private static String finalIconSettingsCommand(
            Context context,
            String fan,
            String pump
    ) {
        if (AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_REDMAGIC_HIDE_COOLING_ICONS, true)) {
            return "settings put global " + FAN_ICON_SETTING + " 0 || exit 1; "
                    + "settings put system " + PUMP_ICON_SETTING + " 0 || exit 1; ";
        }
        return iconSettingsCommand(context, fan, pump);
    }
}

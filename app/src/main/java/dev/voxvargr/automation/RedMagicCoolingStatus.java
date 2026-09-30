package dev.voxvargr.automation;

import android.content.Context;

final class RedMagicCoolingStatus {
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

    static void applyIconPreferenceToCurrentHardware(Context context, String reason) {
        if (!enabled(context)) {
            return;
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
        handleIconSyncResult(context, reason, runCommand(command, 5000));
    }

    static void refreshIconPreferenceToCurrentHardware(Context context, String reason) {
        applyIconPreferenceToCurrentHardware(context, reason);
        refreshHiddenIconSettings(context, reason);
    }

    static void refreshHiddenIconSettings(Context context, String reason) {
        if (!hiddenIconsEnabled(context)) {
            return;
        }
        handleIconSyncResult(
                context,
                reason,
                runCommand(finalIconSettingsCommand(context, "0", "0"), 5000)
        );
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
            return "settings put global game_fan_off_on 0; "
                    + "settings put system liquid_cooling_off_on 0; ";
        }
        return "settings put global game_fan_off_on " + fan + "; "
                + "settings put system liquid_cooling_off_on " + pump + "; ";
    }

    private static String finalIconSettingsCommand(
            Context context,
            String fan,
            String pump
    ) {
        if (AutomationPrefs.enabled(context, AutomationPrefs.ENABLED_REDMAGIC_HIDE_COOLING_ICONS, true)) {
            // Recreate the fan key to force a SystemUI observer callback even when its cached view
            // is visible while the stored value is already zero. Only icon settings are touched here.
            return "settings delete global game_fan_off_on || exit 1; "
                    + "settings put global game_fan_off_on 0 || exit 1; "
                    + "PUMP_ICON=\"$(settings get system liquid_cooling_off_on 2>/dev/null)\"; "
                    + "[ \"$PUMP_ICON\" = \"0\" ] || settings put system liquid_cooling_off_on 0 || exit 1; ";
        }
        return iconSettingsCommand(context, fan, pump);
    }
}

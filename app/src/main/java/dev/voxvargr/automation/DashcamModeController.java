package dev.voxvargr.automation;

import android.content.Context;
import android.content.SharedPreferences;

final class DashcamModeController {
    private static final Object LOCK = new Object();

    private DashcamModeController() {
    }

    static Result toggle(Context context, String reason) {
        boolean enabled = AutomationPrefs.get(context)
                .getBoolean(AutomationPrefs.DASHCAM_MODE, false);
        return setEnabled(context, !enabled, reason);
    }

    static Result setEnabled(Context context, boolean enabled, String reason) {
        synchronized (LOCK) {
            return setEnabledLocked(context.getApplicationContext(), enabled, reason, false);
        }
    }

    static void enforceIfEnabled(Context context, String reason) {
        if (!AutomationPrefs.get(context).getBoolean(AutomationPrefs.DASHCAM_MODE, false)) {
            return;
        }
        synchronized (LOCK) {
            setEnabledLocked(context.getApplicationContext(), true, reason, true);
        }
    }

    private static Result setEnabledLocked(
            Context context,
            boolean enabled,
            String reason,
            boolean enforcing
    ) {
        SharedPreferences prefs = AutomationPrefs.get(context);
        boolean current = prefs.getBoolean(AutomationPrefs.DASHCAM_MODE, false);
        if (!enforcing && current == enabled) {
            return new Result(true, enabled, enabled ? "Dashcam mode is already on" : "Dashcam mode is already off");
        }

        prefs.edit().putBoolean(AutomationPrefs.DASHCAM_MODE_SWITCHING, true).apply();
        DashcamModeWidgetProvider.updateAll(context);
        Result result;
        try {
            result = enabled
                    ? enableDashcamMode(context, reason, enforcing)
                    : disableDashcamMode(context, reason);
        } finally {
            prefs.edit().putBoolean(AutomationPrefs.DASHCAM_MODE_SWITCHING, false).apply();
            DashcamModeWidgetProvider.updateAll(context);
        }
        return result;
    }

    private static Result enableDashcamMode(Context context, String reason, boolean enforcing) {
        RootShell rootShell = new RootShell();
        if (!enforcing) {
            AndroidAutoAccessSnapshot.CaptureResult snapshot =
                    AndroidAutoAccessSnapshot.captureIfNeeded(context, rootShell);
            if (!snapshot.success) {
                AutomationPrefs.log(context, snapshot.message);
                return new Result(false, false, "Could not save Android Auto access");
            }
            if (snapshot.captured) {
                AutomationPrefs.log(context, snapshot.message);
            }
        }

        String pkg = RootShell.quote(AndroidAutoAccessSnapshot.PACKAGE_NAME);
        String command = "PKG=" + pkg + "; "
                + "if ! pm path \"$PKG\" >/dev/null 2>&1; then "
                + "echo ANDROID_AUTO_MISSING; exit 12; fi; "
                + "if pm list packages -d --user 0 | grep -Fxq \"package:$PKG\"; then "
                + "echo WAS_ENABLED=0; "
                + "else echo WAS_ENABLED=1; fi; "
                + "am force-stop --user 0 \"$PKG\" >/dev/null 2>&1 || true; "
                + "pm disable-user --user 0 \"$PKG\" >/dev/null; "
                + (enforcing ? "" : "cmd wifi disconnect >/dev/null 2>&1 || true; ")
                + "if pm list packages -d --user 0 | grep -Fxq \"package:$PKG\"; then "
                + "echo DASHCAM_MODE_ACTIVE; else echo ANDROID_AUTO_DISABLE_FAILED; exit 13; fi";
        RootShell.ShellResult shellResult = rootShell.run(command, 10000);
        if (!shellResult.success || !shellResult.output.contains("DASHCAM_MODE_ACTIVE")) {
            String message = shellResult.output.contains("ANDROID_AUTO_MISSING")
                    ? "Android Auto was not found"
                    : "Could not turn on Dashcam mode";
            AutomationPrefs.log(context, message + " from " + reason + ": " + shellResult.output);
            return new Result(false, false, message);
        }

        SharedPreferences prefs = AutomationPrefs.get(context);
        SharedPreferences.Editor editor = prefs.edit()
                .putBoolean(AutomationPrefs.DASHCAM_MODE, true)
                .putBoolean(AutomationPrefs.ANDROID_AUTO_ACTIVE, false);
        if (!enforcing) {
            editor.putBoolean(
                    AutomationPrefs.DASHCAM_ANDROID_AUTO_WAS_ENABLED,
                    shellResult.output.contains("WAS_ENABLED=1")
            );
        }
        editor.apply();
        DashcamReminder.onEnabled(context, !enforcing);
        AutomationPrefs.log(context, "Dashcam mode enabled from " + reason
                + "; Android Auto blocked and normal Wi-Fi left on.");
        return new Result(true, true, "Dashcam mode on - Android Auto blocked");
    }

    private static Result disableDashcamMode(Context context, String reason) {
        SharedPreferences prefs = AutomationPrefs.get(context);
        boolean restoreAndroidAuto = prefs.getBoolean(
                AutomationPrefs.DASHCAM_ANDROID_AUTO_WAS_ENABLED,
                true
        );
        RootShell.ShellResult shellResult;
        AndroidAutoAccessSnapshot.RestoreResult accessResult = null;
        if (restoreAndroidAuto) {
            RootShell rootShell = new RootShell();
            String pkg = RootShell.quote(AndroidAutoAccessSnapshot.PACKAGE_NAME);
            String command = "PKG=" + pkg + "; "
                    + "if pm path \"$PKG\" >/dev/null 2>&1; then "
                    + "pm enable --user 0 \"$PKG\" >/dev/null; "
                    + "if pm list packages -d --user 0 | grep -Fxq \"package:$PKG\"; then "
                    + "echo ANDROID_AUTO_ENABLE_FAILED; exit 14; fi; "
                    + "fi; echo DASHCAM_MODE_INACTIVE";
            shellResult = rootShell.run(command, 10000);
            if (shellResult.success && shellResult.output.contains("DASHCAM_MODE_INACTIVE")) {
                accessResult = AndroidAutoAccessSnapshot.restore(context, rootShell);
            }
        } else {
            shellResult = new RootShell.ShellResult(true, 0, "DASHCAM_MODE_INACTIVE\n");
        }
        if (!shellResult.success || !shellResult.output.contains("DASHCAM_MODE_INACTIVE")) {
            AutomationPrefs.log(context, "Could not disable Dashcam mode from " + reason
                    + ": " + shellResult.output);
            return new Result(false, true, "Could not restore Android Auto");
        }

        prefs.edit()
                .putBoolean(AutomationPrefs.DASHCAM_MODE, false)
                .remove(AutomationPrefs.DASHCAM_ANDROID_AUTO_WAS_ENABLED)
                .apply();
        DashcamReminder.onDisabled(context);
        if (accessResult != null && !accessResult.success) {
            AutomationPrefs.log(context, "Dashcam mode disabled from " + reason
                    + "; Android Auto enabled, but access restore failed: " + accessResult.message);
            return new Result(
                    false,
                    false,
                    "Android Auto enabled; notification access restore failed"
            );
        }
        AutomationPrefs.log(context, restoreAndroidAuto
                ? "Dashcam mode disabled from " + reason + "; Android Auto and saved access restored."
                : "Dashcam mode disabled from " + reason + "; Android Auto remained user-disabled.");
        return new Result(true, false, restoreAndroidAuto
                ? "Dashcam mode off - Android Auto ready"
                : "Dashcam mode off");
    }

    static final class Result {
        final boolean success;
        final boolean enabled;
        final String message;

        Result(boolean success, boolean enabled, String message) {
            this.success = success;
            this.enabled = enabled;
            this.message = message;
        }
    }
}

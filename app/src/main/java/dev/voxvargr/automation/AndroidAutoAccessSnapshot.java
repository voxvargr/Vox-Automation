package dev.voxvargr.automation;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

final class AndroidAutoAccessSnapshot {
    static final String PACKAGE_NAME = "com.google.android.projection.gearhead";

    private static final int SNAPSHOT_VERSION = 1;
    private static final String LISTENERS_BEGIN = "AA_LISTENERS_BEGIN";
    private static final String LISTENERS_END = "AA_LISTENERS_END";
    private static final String PERMISSIONS_BEGIN = "AA_PERMISSIONS_BEGIN";
    private static final String PERMISSIONS_END = "AA_PERMISSIONS_END";

    private AndroidAutoAccessSnapshot() {
    }

    static CaptureResult captureIfNeeded(Context context, RootShell rootShell) {
        SharedPreferences prefs = AutomationPrefs.get(context);
        if (prefs.getBoolean(
                AutomationPrefs.DASHCAM_ANDROID_AUTO_ACCESS_SNAPSHOT_SAVED,
                false
        ) && prefs.getInt(
                AutomationPrefs.DASHCAM_ANDROID_AUTO_ACCESS_SNAPSHOT_VERSION,
                0
        ) == SNAPSHOT_VERSION) {
            return new CaptureResult(true, false, "Android Auto access snapshot already saved");
        }

        String pkg = RootShell.quote(PACKAGE_NAME);
        String command = "PKG=" + pkg + "; "
                + "if ! pm path \"$PKG\" >/dev/null 2>&1; then "
                + "echo ANDROID_AUTO_MISSING; exit 12; fi; "
                + "echo " + LISTENERS_BEGIN + "; "
                + "VALUE=$(settings get secure enabled_notification_listeners 2>/dev/null); "
                + "OLD_IFS=$IFS; IFS=:; "
                + "for ITEM in $VALUE; do case \"$ITEM\" in \"$PKG\"/*) echo \"$ITEM\";; esac; done; "
                + "IFS=$OLD_IFS; echo " + LISTENERS_END + "; "
                + "echo " + PERMISSIONS_BEGIN + "; "
                + "dumpsys package \"$PKG\" | awk '"
                + "/^    User 0:[[:space:]]*$/ { in_user=1; in_runtime=0; next } "
                + "/^    User [0-9][0-9]*:/ { in_user=0; in_runtime=0; next } "
                + "in_user && /runtime permissions:/ { in_runtime=1; next } "
                + "in_user && in_runtime && /granted=true/ { "
                + "line=$0; sub(/^[ \\t]*/, \"\", line); sub(/:.*/, \"\", line); print line }'; "
                + "echo " + PERMISSIONS_END;
        RootShell.ShellResult shellResult = rootShell.run(command, 10000);
        if (!shellResult.success) {
            String message = shellResult.output.contains("ANDROID_AUTO_MISSING")
                    ? "Android Auto was not found"
                    : "Could not save Android Auto access";
            return new CaptureResult(false, false, message + ": " + shellResult.output);
        }
        if (!shellResult.output.contains(LISTENERS_BEGIN)
                || !shellResult.output.contains(LISTENERS_END)
                || !shellResult.output.contains(PERMISSIONS_BEGIN)
                || !shellResult.output.contains(PERMISSIONS_END)) {
            return new CaptureResult(
                    false,
                    false,
                    "Android Auto access snapshot was incomplete"
            );
        }

        List<String> listeners = validListeners(extractBlock(
                shellResult.output,
                LISTENERS_BEGIN,
                LISTENERS_END
        ));
        List<String> permissions = validPermissions(extractBlock(
                shellResult.output,
                PERMISSIONS_BEGIN,
                PERMISSIONS_END
        ));
        boolean saved = prefs.edit()
                .putString(
                        AutomationPrefs.DASHCAM_ANDROID_AUTO_NOTIFICATION_LISTENERS,
                        joinLines(listeners)
                )
                .putString(
                        AutomationPrefs.DASHCAM_ANDROID_AUTO_RUNTIME_PERMISSIONS,
                        joinLines(permissions)
                )
                .putBoolean(
                        AutomationPrefs.DASHCAM_ANDROID_AUTO_ACCESS_SNAPSHOT_SAVED,
                        true
                )
                .putInt(
                        AutomationPrefs.DASHCAM_ANDROID_AUTO_ACCESS_SNAPSHOT_VERSION,
                        SNAPSHOT_VERSION
                )
                .commit();
        if (!saved) {
            return new CaptureResult(false, false, "Could not store Android Auto access snapshot");
        }
        return new CaptureResult(
                true,
                true,
                "Saved Android Auto access: " + listeners.size() + " notification listener(s), "
                        + permissions.size() + " runtime permission(s)"
        );
    }

    static RestoreResult restore(Context context, RootShell rootShell) {
        SharedPreferences prefs = AutomationPrefs.get(context);
        if (!prefs.getBoolean(
                AutomationPrefs.DASHCAM_ANDROID_AUTO_ACCESS_SNAPSHOT_SAVED,
                false
        )) {
            return new RestoreResult(true, "No saved Android Auto access snapshot");
        }

        List<String> listeners = validListeners(prefs.getString(
                AutomationPrefs.DASHCAM_ANDROID_AUTO_NOTIFICATION_LISTENERS,
                ""
        ));
        List<String> permissions = validPermissions(prefs.getString(
                AutomationPrefs.DASHCAM_ANDROID_AUTO_RUNTIME_PERMISSIONS,
                ""
        ));
        String pkg = RootShell.quote(PACKAGE_NAME);
        StringBuilder command = new StringBuilder("PKG=")
                .append(pkg)
                .append("; sleep 1; ");

        for (String permission : permissions) {
            command.append("pm grant --user 0 \"$PKG\" ")
                    .append(RootShell.quote(permission))
                    .append(" >/dev/null 2>&1 || true; ");
        }
        for (String listener : listeners) {
            command.append("cmd notification allow_listener ")
                    .append(RootShell.quote(listener))
                    .append(" 0 >/dev/null 2>&1 || true; ");
        }

        command.append("sleep 2; FAIL=0; "
                + "CURRENT=$(settings get secure enabled_notification_listeners 2>/dev/null); ");
        for (String listener : listeners) {
            command.append("FOUND=0; OLD_IFS=$IFS; IFS=:; for ITEM in $CURRENT; do "
                            + "[ \"$ITEM\" = ")
                    .append(RootShell.quote(listener))
                    .append(" ] && FOUND=1; done; IFS=$OLD_IFS; "
                            + "[ \"$FOUND\" -eq 1 ] || { echo LISTENER_RESTORE_FAILED=")
                    .append(RootShell.quote(listener))
                    .append("; FAIL=1; }; ");
        }
        for (String permission : permissions) {
            String grantedText = permission + ": granted=true";
            command.append("dumpsys package \"$PKG\" | grep -Fq ")
                    .append(RootShell.quote(grantedText))
                    .append(" || { echo PERMISSION_RESTORE_FAILED=")
                    .append(RootShell.quote(permission))
                    .append("; FAIL=1; }; ");
        }
        command.append("if [ \"$FAIL\" -eq 0 ]; then echo ANDROID_AUTO_ACCESS_RESTORED; "
                + "else exit 15; fi");

        RootShell.ShellResult shellResult = rootShell.run(command.toString(), 15000);
        if (!shellResult.success
                || !shellResult.output.contains("ANDROID_AUTO_ACCESS_RESTORED")) {
            return new RestoreResult(false, "Could not fully restore Android Auto access: "
                    + shellResult.output);
        }
        return new RestoreResult(
                true,
                "Restored Android Auto access: " + listeners.size() + " notification listener(s), "
                        + permissions.size() + " runtime permission(s)"
        );
    }

    private static String extractBlock(String output, String begin, String end) {
        int start = output.indexOf(begin);
        if (start < 0) {
            return "";
        }
        start += begin.length();
        int finish = output.indexOf(end, start);
        if (finish < 0) {
            return "";
        }
        return output.substring(start, finish);
    }

    private static List<String> validListeners(String value) {
        List<String> result = new ArrayList<>();
        for (String line : lines(value)) {
            if (line.startsWith(PACKAGE_NAME + "/")
                    && line.matches("[A-Za-z0-9_.$/]+")) {
                result.add(line);
            }
        }
        return result;
    }

    private static List<String> validPermissions(String value) {
        List<String> result = new ArrayList<>();
        for (String line : lines(value)) {
            if (line.matches("[A-Za-z0-9_.]+")) {
                result.add(line);
            }
        }
        return result;
    }

    private static List<String> lines(String value) {
        List<String> result = new ArrayList<>();
        if (value == null || value.length() == 0) {
            return result;
        }
        for (String line : value.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.length() > 0 && !result.contains(trimmed)) {
                result.add(trimmed);
            }
        }
        return result;
    }

    private static String joinLines(List<String> values) {
        StringBuilder result = new StringBuilder();
        for (String value : values) {
            if (result.length() > 0) {
                result.append('\n');
            }
            result.append(value);
        }
        return result.toString();
    }

    static final class CaptureResult {
        final boolean success;
        final boolean captured;
        final String message;

        CaptureResult(boolean success, boolean captured, String message) {
            this.success = success;
            this.captured = captured;
            this.message = message;
        }
    }

    static final class RestoreResult {
        final boolean success;
        final String message;

        RestoreResult(boolean success, String message) {
            this.success = success;
            this.message = message;
        }
    }
}

package dev.voxvargr.automation;

import android.os.SystemClock;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Opt-in logcat metadata only: no preferences, file writes, timers, or notification contents. */
final class BatteryDiagnostics {
    private static final String TAG = "VoxBattery";

    private BatteryDiagnostics() { }

    // Enable with: adb shell setprop log.tag.VoxBattery DEBUG
    // Disable with: adb shell setprop log.tag.VoxBattery INFO
    static void notification(String operation, int id, String tag, String component,
                             String reason, String changed) {
        if (!Log.isLoggable(TAG, Log.DEBUG)) return;
        Log.d(TAG, time() + " operation=" + operation + " id=" + id
                + " tag=" + tagFingerprint(tag) + " component=" + component
                + " reason=" + reason + " changed=" + changed);
    }

    static void event(String component, String reason) {
        if (!Log.isLoggable(TAG, Log.DEBUG)) return;
        Log.d(TAG, time() + " operation=event component=" + component + " reason=" + reason);
    }

    private static String time() {
        return "elapsed_ms=" + SystemClock.elapsedRealtime() + " wall_ms=" + System.currentTimeMillis();
    }

    private static String tagFingerprint(String tag) {
        if (tag == null) return "-";
        // Some tags contain a source URI. Keep correlation without recording private identifiers.
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(tag.getBytes(StandardCharsets.UTF_8));
            char[] hex = "0123456789abcdef".toCharArray();
            StringBuilder fingerprint = new StringBuilder("sha256:");
            for (int i = 0; i < 12; i++) {
                fingerprint.append(hex[(digest[i] & 255) >>> 4]).append(hex[digest[i] & 15]);
            }
            return fingerprint.toString();
        } catch (NoSuchAlgorithmException unavailable) {
            return "redacted";
        }
    }
}

package dev.voxvargr.automation;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Strict stable-release comparison and daily admission; no Android or native initialization. */
final class TailscaleUpdatePolicy {
    static final long DAY_MS = 24L * 60 * 60 * 1000;
    static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final Pattern VERSION = Pattern.compile("v?(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})");

    private TailscaleUpdatePolicy() { }

    static String normalize(String value) {
        if (value == null || !VERSION.matcher(value).matches()) return "";
        return value.startsWith("v") ? value.substring(1) : value;
    }

    static boolean isStable(String value) {
        String normalized = normalize(value);
        return !normalized.isEmpty() && parts(normalized)[1] % 2 == 0;
    }

    static int compare(String left, String right) {
        String a = normalize(left), b = normalize(right);
        if (a.isEmpty() || b.isEmpty()) throw new IllegalArgumentException("Invalid release version");
        int[] first = parts(a), second = parts(b);
        for (int index = 0; index < first.length; index++) {
            int result = Integer.compare(first[index], second[index]);
            if (result != 0) return result;
        }
        return 0;
    }

    static String stableRelease(String json) throws Exception {
        // Version is the upstream core release, not a platform APK/container version.
        Object value = new JSONObject(json).opt("Version");
        if (!(value instanceof String) || !isStable((String) value)) {
            throw new IOException("Stable release metadata unavailable");
        }
        return normalize((String) value);
    }

    static boolean due(long nowMs, long lastAttemptMs) {
        // A backwards clock correction must not suppress checks indefinitely.
        return lastAttemptMs <= 0 || nowMs < lastAttemptMs || nowMs - lastAttemptMs >= DAY_MS;
    }

    static long nextDelay(long nowMs, long lastAttemptMs) {
        return due(nowMs, lastAttemptMs) ? 60_000 : DAY_MS - (nowMs - lastAttemptMs);
    }

    static boolean shouldNotify(String bundled, String latest, String notified) {
        if (normalize(bundled).isEmpty() || !isStable(latest) || compare(latest, bundled) <= 0) return false;
        return normalize(notified).isEmpty() || compare(latest, notified) > 0;
    }

    static String readLimited(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (count > MAX_RESPONSE_BYTES - output.size()) throw new IOException("Release metadata too large");
            output.write(buffer, 0, count);
        }
        return output.toString(StandardCharsets.UTF_8.name());
    }

    private static int[] parts(String value) {
        Matcher match = VERSION.matcher(value);
        if (!match.matches()) throw new IllegalArgumentException("Invalid release version");
        return new int[]{Integer.parseInt(match.group(1)), Integer.parseInt(match.group(2)), Integer.parseInt(match.group(3))};
    }
}

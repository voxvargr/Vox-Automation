package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;

/** Original finite, hardware-sequence compiler. It has no Android or worker-loop dependency. */
final class PixelLightEffects {
    static final String[] IDS = {"solid", "breathe", "pulse", "wave", "comet", "orbit", "beacon",
            "ripple", "sparkle", "rainbow", "flash", "chase", "spin", "echo", "fill", "twinkle",
            "alternate", "strobe", "heartbeat", "radar", "bounce", "converge", "meter", "glitch",
            "gemini_listening", "gemini_thinking", "gemini_replying", "dnd_minus", "dnd_crescent",
            "dnd_sleep", "dnd_snooze", "dnd_glance", "dnd_drift"};

    private PixelLightEffects() { }

    static String[] ids() { return IDS.clone(); }

    static boolean contains(String id) {
        for (String candidate : IDS) if (candidate.equals(id)) return true;
        return false;
    }

    static String label(String id) {
        if ("solid".equals(id)) return "Steady";
        StringBuilder result = new StringBuilder();
        for (String word : id.split("_")) {
            if (result.length() > 0) result.append(' ');
            result.append("dnd".equals(word) ? "DND" : Character.toUpperCase(word.charAt(0)) + word.substring(1));
        }
        return result.toString();
    }

    /** periodMs is the firmware minimum update interval, not the requested animation cycle. */
    static JSONObject compile(String pattern, int color, int brightness, double speed, int ledCount,
                              int periodMs, long maxLifetimeMs, int[] segmentColors) {
        return compile(pattern, color, brightness, speed, ledCount, periodMs, maxLifetimeMs, segmentColors, 0);
    }

    static JSONObject compile(String pattern, int color, int brightness, double speed, int ledCount,
                              int periodMs, long maxLifetimeMs, int[] segmentColors, long heartbeatGapMs) {
        return compile(pattern, color, brightness, speed, ledCount, periodMs, maxLifetimeMs, segmentColors, heartbeatGapMs, false);
    }

    static JSONObject compile(String pattern, int color, int brightness, double speed, int ledCount,
                              int periodMs, long maxLifetimeMs, int[] segmentColors, long heartbeatGapMs,
                              boolean rainbowColors) {
        if (!contains(pattern)) throw new IllegalArgumentException("Unknown light pattern");
        if (ledCount < 1 || ledCount > 32 || periodMs < 1 || periodMs > 3_750
                || brightness < 0 || brightness > 100 || !Double.isFinite(speed) || speed < 0.25 || speed > 4)
            throw new IllegalArgumentException("Unsupported light sequence parameters");
        long lifetime = Math.min(60_000L, maxLifetimeMs);
        long quantum = 8L * periodMs;
        if (heartbeatGapMs < 0 || heartbeatGapMs > 60_000) throw new IllegalArgumentException("Invalid heartbeat interval");
        boolean deferred = heartbeatGapMs > 30_000;
        long wanted = heartbeatGapMs > 0 ? deferred ? 1_000 : heartbeatGapMs : Math.round(basePeriod(pattern) / speed);
        long duration = Math.max(quantum, ((wanted + quantum - 1) / quantum) * quantum);
        duration = Math.min(duration, Math.min(30_000L / quantum, lifetime / quantum) * quantum);
        if (duration < quantum) throw new IllegalArgumentException("Lease is shorter than one safe sequence");
        int iterations = deferred ? 1 : (int) Math.min(Integer.MAX_VALUE, lifetime / duration);
        JSONArray leds = new JSONArray();
        boolean linear = !isStepped(pattern);
        for (int led = 0; led < ledCount; led++) {
            JSONArray times = new JSONArray();
            JSONArray colors = new JSONArray();
            long heartbeatStep = Math.max(periodMs, Math.min(duration / 8, (Math.max(periodMs, 100) / periodMs) * (long) periodMs));
            for (int key = 0; key < 8; key++) {
                times.put(heartbeatGapMs > 0 ? heartbeatStep * key : duration * key / 8);
                double phase = key / 8.0;
                int base = segmentColors != null && segmentColors.length > 0
                        ? segmentColors[led % segmentColors.length] : color;
                boolean rainbow = rainbowColors || "rainbow".equals(pattern) || "gemini_thinking".equals(pattern);
                int rgb = rainbow ? hue((led / (double) ledCount + phase) % 1) : base;
                double level = heartbeatGapMs > 0 ? key == 1 ? 1 : key == 3 ? 0.65 : 0 : intensity(pattern, phase, led, ledCount);
                colors.put(scale(rgb, brightness / 100.0 * level));
            }
            times.put(duration);
            colors.put(0xff000000); // Explicit opaque black matches the native ARGB light-state contract.
            JSONObject entry = new JSONObject();
            put(entry, "times", times); put(entry, "colors", colors);
            leds.put(entry);
        }
        JSONObject result = new JSONObject();
        put(result, "durationMs", duration); put(result, "iterations", iterations);
        put(result, "linear", linear); put(result, "leds", leds);
        if (deferred) put(result, "nextPulseAfterMs", heartbeatGapMs);
        return result;
    }

    /** Explicit bounded baseline; the hardware repeats it until its owner preempts or closes it. */
    static JSONObject compileAmbient(String pattern, int color, int brightness, double speed,
                                     int ledCount, int periodMs, boolean rainbowColors) {
        if (brightness < 0 || brightness > PixelLightConfig.AMBIENT_MAX_BRIGHTNESS)
            throw new IllegalArgumentException("Ambient brightness exceeds the software cap");
        JSONObject result = compile(pattern, color, brightness, speed, ledCount, periodMs, 30_000, null, 0, rainbowColors);
        JSONArray leds = result.optJSONArray("leds");
        try {
            for (int led = 0; led < leds.length(); led++) {
                JSONArray colors = leds.optJSONObject(led).optJSONArray("colors");
                colors.put(colors.length() - 1, colors.getInt(0));
            }
        } catch (Exception invalid) { throw new IllegalArgumentException(invalid); }
        put(result, "kind", "ambient"); put(result, "iterations", 0);
        return result;
    }

    private static long basePeriod(String p) {
        switch (p) {
            case "breathe": case "dnd_sleep": case "dnd_drift": return 3_200;
            case "heartbeat": return 2_400;
            case "strobe": case "flash": return 800;
            default: return 1_600;
        }
    }

    private static boolean isStepped(String p) {
        switch (p) {
            case "solid": case "flash": case "beacon": case "chase": case "fill": case "twinkle":
            case "sparkle": case "alternate": case "strobe": case "meter": case "glitch":
            case "dnd_minus": case "dnd_crescent": case "dnd_sleep": case "dnd_snooze":
            case "dnd_glance": return true;
            default: return false;
        }
    }

    private static double intensity(String p, double t, int i, int n) {
        double x = i / (double) n;
        double distance = Math.abs(x - t); distance = Math.min(distance, 1 - distance);
        int step = (int) (t * 8);
        switch (p) {
            case "solid": case "rainbow": return 1;
            case "breathe": return 0.1 + 0.9 * (1 - Math.cos(t * Math.PI * 2)) / 2;
            case "pulse": return Math.pow(Math.max(0, Math.sin(t * Math.PI)), 2);
            case "flash": return step % 4 < 2 ? 1 : 0;
            case "wave": return 0.1 + 0.9 * (1 + Math.cos((x - t) * Math.PI * 2)) / 2;
            case "comet": return Math.max(0, 1 - ((t - x + 1) % 1) * 3.5);
            case "orbit": case "chase": return distance < 0.75 / n ? 1 : 0;
            case "beacon": return step == 0 || step == 2 ? 1 : 0;
            case "ripple": case "echo": return Math.max(0, 1 - Math.abs(Math.min(x, 1 - x) * 2 - t) * 4);
            case "sparkle": case "twinkle": return noise(i, step, p.hashCode()) < 0.28 ? 1 : 0;
            case "spin": return Math.min(distance, Math.abs(distance - 0.5)) < 0.75 / n ? 1 : 0;
            case "fill": return x <= t ? 1 : 0;
            case "alternate": return (i + step) % 2 == 0 ? 1 : 0;
            case "strobe": return step == 0 || step == 2 || step == 4 ? 1 : 0;
            case "heartbeat": return step == 0 ? 1 : step == 2 ? 0.65 : 0;
            case "radar": return Math.max(0, 1 - ((t - x + 1) % 1) * 2);
            case "bounce": return Math.abs(x - (1 - Math.abs(2 * t - 1))) < 1.1 / n ? 1 : 0;
            case "converge": return Math.abs(Math.min(x, 1 - x) - t / 2) < 1.0 / n ? 1 : 0;
            case "meter": return x < noise(0, step, 421) ? 1 : 0;
            case "glitch": return noise(i, step, 973) < 0.2 ? 0 : 0.7;
            case "gemini_listening": return 0.25 + 0.75 * (1 + Math.cos(t * Math.PI * 4 + x * Math.PI * 2)) / 2;
            case "gemini_thinking": return Math.max(0.15, 1 - distance * 2);
            case "gemini_replying": return 0.25 + 0.75 * (1 + Math.sin(t * Math.PI * 4)) / 2;
            case "dnd_minus": return i == 0 || i == n / 2 ? 1 : 0;
            case "dnd_crescent": return x < 0.5 ? 1 : 0;
            case "dnd_sleep": return (i % 3 == 0 && step < 4) ? 0.6 : 0;
            case "dnd_snooze": return (i == step % n || i == (step + n / 2) % n) ? 0.7 : 0;
            case "dnd_glance": return step == 0 ? 0.65 : 0;
            case "dnd_drift": return 0.12 + Math.max(0, 0.55 - distance);
            default: return 0;
        }
    }

    private static double noise(int led, int step, int seed) {
        int value = seed ^ (led * 0x45d9f3b) ^ (step * 0x119de1f3);
        value ^= value >>> 16; value *= 0x45d9f3b; value ^= value >>> 16;
        return (value & 0xffff) / 65535.0;
    }

    static int scale(int rgb, double level) {
        level = Math.max(0, Math.min(1, level));
        int r = (int) Math.round(((rgb >>> 16) & 255) * level);
        int g = (int) Math.round(((rgb >>> 8) & 255) * level);
        int b = (int) Math.round((rgb & 255) * level);
        return 0xff000000 | (r << 16) | (g << 8) | b;
    }

    static int hue(double hue) {
        double h = (hue - Math.floor(hue)) * 6;
        int part = (int) h; int x = (int) Math.round(255 * (1 - Math.abs(h % 2 - 1)));
        switch (part) {
            case 0: return 0xff0000 | (x << 8);
            case 1: return (x << 16) | 0xff00;
            case 2: return 0xff00 | x;
            case 3: return (x << 8) | 0xff;
            case 4: return (x << 16) | 0xff;
            default: return 0xff0000 | x;
        }
    }

    private static void put(JSONObject object, String key, Object value) {
        try { object.put(key, value); } catch (Exception invalid) { throw new IllegalArgumentException(invalid); }
    }
}

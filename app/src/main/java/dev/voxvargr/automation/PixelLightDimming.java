package dev.voxvargr.automation;

/** Brightness steps based on elapsed time; it does not own a clock, alarm, or hardware output. */
final class PixelLightDimming {
    static final int DEFAULT_BRIGHTNESS = 90;
    static final int MIN_BRIGHTNESS = 25;
    static final long NOTIFICATION_STEP_MS = 10_000L;
    static final long AMBIENT_STEP_MS = 3_600_000L;
    private static final int STEP_PERCENT = 10;

    private PixelLightDimming() { }

    static int notificationBrightness(int start, long elapsedMs) {
        return brightness(start, elapsedMs, NOTIFICATION_STEP_MS);
    }

    static long nextNotificationStepAfterMs(int start, long elapsedMs) {
        return nextStepAfterMs(start, elapsedMs, NOTIFICATION_STEP_MS);
    }

    static int ambientBrightness(int start, long idleElapsedMs) {
        return brightness(start, idleElapsedMs, AMBIENT_STEP_MS);
    }

    static long nextAmbientStepAfterMs(int start, long idleElapsedMs) {
        return nextStepAfterMs(start, idleElapsedMs, AMBIENT_STEP_MS);
    }

    private static int brightness(int requestedStart, long elapsedMs, long intervalMs) {
        int start = Math.max(0, Math.min(100, requestedStart));
        int floor = Math.min(start, MIN_BRIGHTNESS);
        long steps = Math.max(0L, elapsedMs) / intervalMs;
        // Compare before multiplying so arbitrarily large elapsed times cannot overflow.
        int stepsToFloor = (start - floor + STEP_PERCENT - 1) / STEP_PERCENT;
        if (steps >= stepsToFloor) return floor;
        return start - (int) steps * STEP_PERCENT;
    }

    private static long nextStepAfterMs(int requestedStart, long elapsedMs, long intervalMs) {
        int start = Math.max(0, Math.min(100, requestedStart));
        if (brightness(start, elapsedMs, intervalMs) <= Math.min(start, MIN_BRIGHTNESS)) return 0L;
        return intervalMs - Math.max(0L, elapsedMs) % intervalMs;
    }
}

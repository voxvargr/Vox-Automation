package dev.voxvargr.automation;

import java.util.Calendar;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

/** Pure rule decisions; observation eligibility and retry eligibility are deliberately separate. */
final class ForwardRules {
    static boolean inWindow(long observedMs, TimeZone zone, int start, int end,
                            Set<String> days) {
        if (start < 0 || start > 1439 || end < 0 || end > 1439
                || days == null || days.isEmpty()) return false;
        Calendar clock = Calendar.getInstance(zone == null ? TimeZone.getDefault() : zone);
        clock.setTimeInMillis(observedMs);
        int minute = clock.get(Calendar.HOUR_OF_DAY) * 60 + clock.get(Calendar.MINUTE);
        if (start != end) {
            if (start < end && (minute < start || minute >= end)) return false;
            if (start > end) {
                if (minute >= end && minute < start) return false;
                if (minute < end) clock.add(Calendar.DAY_OF_MONTH, -1);
            }
        }
        return days.contains(String.valueOf(clock.get(Calendar.DAY_OF_WEEK)));
    }

    static boolean matches(Set<String> packages, String packageName, String content,
                           String include, String exclude) {
        if (packages == null || !packages.contains(packageName)) return false;
        String text = content == null ? "" : content.toLowerCase(Locale.ROOT);
        String wanted = include == null ? "" : include.trim().toLowerCase(Locale.ROOT);
        String blocked = exclude == null ? "" : exclude.trim().toLowerCase(Locale.ROOT);
        return (wanted.isEmpty() || text.contains(wanted))
                && (blocked.isEmpty() || !text.contains(blocked));
    }

    static boolean deliveryAllowed(boolean capturedEligible, boolean currentlyEnabled,
                                   boolean allowedNow, boolean finishOutside, boolean cleanup) {
        return capturedEligible && currentlyEnabled && (cleanup || finishOutside || allowedNow);
    }

    static long retryDelay(int attempts, double jitter) {
        long exponential = 2_000L * (1L << Math.min(10, Math.max(0, attempts - 1)));
        return Math.min(30L * 60L * 1000L,
                (long) (exponential * (0.8 + Math.max(0, Math.min(1, jitter)) * 0.4)));
    }
}

package dev.voxvargr.automation;

import java.util.Calendar;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

final class WorkPhonePolicy {
    static final String GOOGLE_MESSAGES_PACKAGE = "com.google.android.apps.messaging";

    static final String DAY_EVERY = "every";
    static final String DAY_WEEKDAYS = "weekdays";
    static final String DAY_WEEKENDS = "weekends";

    static final String LOCATION_ANYWHERE = "anywhere";
    static final String LOCATION_WORK = "work";

    static final int DEFAULT_RULE_START_MINUTE = 8 * 60;
    static final int DEFAULT_RULE_END_MINUTE = 17 * 60;
    static final String DEFAULT_RULE_DAY_MODE = DAY_WEEKDAYS;
    static final String DEFAULT_RULE_LOCATION_MODE = LOCATION_WORK;
    static final int DEFAULT_BATTERY_THRESHOLD = 50;
    static final int BATTERY_DROP_STEP_PERCENT = 5;
    static final long BATTERY_REPEAT_MS = 4L * 60L * 60L * 1000L;
    static final long PRESENCE_MAX_AGE_MS = 60L * 60L * 1000L;

    private WorkPhonePolicy() {
    }

    static boolean isExcludedNow(
            long nowMs,
            TimeZone timeZone,
            boolean ruleEnabled,
            String dayMode,
            int startMinute,
            int endMinute,
            String locationMode,
            boolean presenceKnown,
            boolean atWork
    ) {
        Calendar calendar = Calendar.getInstance(
                timeZone == null ? TimeZone.getDefault() : timeZone,
                Locale.US
        );
        calendar.setTimeInMillis(nowMs);
        int minuteOfDay = calendar.get(Calendar.HOUR_OF_DAY) * 60
                + calendar.get(Calendar.MINUTE);
        return isExcluded(
                ruleEnabled,
                dayMode,
                startMinute,
                endMinute,
                locationMode,
                presenceKnown,
                atWork,
                calendar.get(Calendar.DAY_OF_WEEK),
                minuteOfDay
        );
    }

    static boolean isExcluded(
            boolean ruleEnabled,
            String dayMode,
            int startMinute,
            int endMinute,
            String locationMode,
            boolean presenceKnown,
            boolean atWork,
            int dayOfWeek,
            int minuteOfDay
    ) {
        if (!ruleEnabled) {
            return false;
        }

        int safeStart = validMinute(startMinute, DEFAULT_RULE_START_MINUTE);
        int safeEnd = validMinute(endMinute, DEFAULT_RULE_END_MINUTE);
        int safeMinute = validMinute(minuteOfDay, 0);
        int scheduleDay = dayOfWeek;
        boolean timeMatches;

        if (safeStart == safeEnd) {
            timeMatches = true;
        } else if (safeStart < safeEnd) {
            timeMatches = safeMinute >= safeStart && safeMinute < safeEnd;
        } else if (safeMinute >= safeStart) {
            timeMatches = true;
        } else if (safeMinute < safeEnd) {
            timeMatches = true;
            scheduleDay = previousDay(dayOfWeek);
        } else {
            timeMatches = false;
        }

        if (!timeMatches || !dayMatches(dayMode, scheduleDay)) {
            return false;
        }

        String safeLocation = normalized(locationMode, DEFAULT_RULE_LOCATION_MODE);
        if (LOCATION_ANYWHERE.equals(safeLocation)) {
            return true;
        }
        if (LOCATION_WORK.equals(safeLocation)) {
            // A Work-scoped matching rule fails closed until presence is resolved.
            return !presenceKnown || atWork;
        }
        // Unknown persisted values fail closed instead of silently leaking forwarded content.
        return true;
    }

    static boolean notificationPackageAllowed(Set<String> allowedPackages, String packageName) {
        Set<String> safeAllowed = allowedPackages == null
                ? Collections.emptySet()
                : allowedPackages;
        return packageName != null
                && packageName.length() > 0
                && safeAllowed.contains(packageName);
    }

    static boolean shouldForwardGoogleMessagesRcs(
            String packageName,
            boolean categoryMessage,
            boolean sourceEnabled,
            boolean packageInstalled,
            boolean isDefaultSmsApp,
            boolean looksIncoming
    ) {
        return GOOGLE_MESSAGES_PACKAGE.equals(packageName)
                && categoryMessage
                && sourceEnabled
                && packageInstalled
                && isDefaultSmsApp
                && looksIncoming;
    }

    static boolean isPresenceFresh(boolean persistedKnown, long updatedMs, long nowMs) {
        return persistedKnown
                && updatedMs > 0L
                && updatedMs <= nowMs + 60_000L
                && nowMs - updatedMs <= PRESENCE_MAX_AGE_MS;
    }

    static boolean placeEventResolvesPresence(
            boolean workPlaceEvent,
            boolean entering,
            boolean nonWorkClearlyAway,
            boolean anotherWorkInside,
            boolean workExitClearlyAway
    ) {
        if (workPlaceEvent) {
            return entering || anotherWorkInside || workExitClearlyAway;
        }
        return entering && nonWorkClearlyAway;
    }

    static boolean shouldSendBatteryAlert(
            int percent,
            int threshold,
            int lastAlertPercent,
            long nowMs,
            long lastAlertMs,
            boolean presenceKnown,
            boolean atWork
    ) {
        int safeThreshold = Math.max(1, Math.min(100, threshold));
        if (percent < 0 || percent > 100 || percent >= safeThreshold) {
            return false;
        }
        if (!presenceKnown || atWork) {
            return false;
        }
        if (lastAlertPercent < 0 || lastAlertMs <= 0L) {
            return true;
        }
        if (percent <= lastAlertPercent - BATTERY_DROP_STEP_PERCENT) {
            return true;
        }
        return nowMs >= lastAlertMs
                && nowMs - lastAlertMs >= BATTERY_REPEAT_MS;
    }

    private static boolean dayMatches(String dayMode, int dayOfWeek) {
        String safeMode = normalized(dayMode, DEFAULT_RULE_DAY_MODE);
        boolean weekend = dayOfWeek == Calendar.SATURDAY || dayOfWeek == Calendar.SUNDAY;
        if (DAY_WEEKDAYS.equals(safeMode)) {
            return !weekend;
        }
        if (DAY_WEEKENDS.equals(safeMode)) {
            return weekend;
        }
        return true;
    }

    private static int previousDay(int dayOfWeek) {
        return dayOfWeek == Calendar.SUNDAY ? Calendar.SATURDAY : dayOfWeek - 1;
    }

    private static int validMinute(int minute, int fallback) {
        return minute >= 0 && minute < 24 * 60 ? minute : fallback;
    }

    private static String normalized(String value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String normalized = value.trim().toLowerCase(Locale.US);
        return normalized.length() == 0 ? fallback : normalized;
    }
}

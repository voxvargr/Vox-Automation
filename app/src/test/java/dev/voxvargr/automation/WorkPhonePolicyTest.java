package dev.voxvargr.automation;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;

public final class WorkPhonePolicyTest {
    @Test
    public void disabledRuleNeverExcludes() {
        assertFalse(excluded(
                false,
                WorkPhonePolicy.DAY_WEEKDAYS,
                480,
                1020,
                WorkPhonePolicy.LOCATION_WORK,
                false,
                true,
                Calendar.MONDAY,
                600
        ));
    }

    @Test
    public void weekdayWorkRuleCombinesDayTimeAndLocation() {
        assertTrue(weekdayWorkRule(true, true, Calendar.MONDAY, 600));
        assertFalse(weekdayWorkRule(true, false, Calendar.MONDAY, 600));
        assertFalse(weekdayWorkRule(true, true, Calendar.SATURDAY, 600));
        assertFalse(weekdayWorkRule(true, true, Calendar.MONDAY, 1020));
    }

    @Test
    public void workRuleFailsClosedWhenPresenceIsUnknown() {
        assertTrue(weekdayWorkRule(false, false, Calendar.MONDAY, 600));
        assertFalse(weekdayWorkRule(false, false, Calendar.SATURDAY, 600));
        assertFalse(weekdayWorkRule(false, false, Calendar.MONDAY, 1200));
    }

    @Test
    public void anywhereRuleDoesNotNeedPresence() {
        assertTrue(excluded(
                true,
                WorkPhonePolicy.DAY_EVERY,
                480,
                1020,
                WorkPhonePolicy.LOCATION_ANYWHERE,
                false,
                false,
                Calendar.SUNDAY,
                600
        ));
    }

    @Test
    public void overnightRuleUsesTheDayOnWhichTheWindowStarted() {
        assertTrue(excluded(
                true,
                WorkPhonePolicy.DAY_WEEKDAYS,
                22 * 60,
                6 * 60,
                WorkPhonePolicy.LOCATION_ANYWHERE,
                true,
                false,
                Calendar.FRIDAY,
                23 * 60
        ));
        assertTrue(excluded(
                true,
                WorkPhonePolicy.DAY_WEEKDAYS,
                22 * 60,
                6 * 60,
                WorkPhonePolicy.LOCATION_ANYWHERE,
                true,
                false,
                Calendar.SATURDAY,
                2 * 60
        ));
        assertFalse(excluded(
                true,
                WorkPhonePolicy.DAY_WEEKDAYS,
                22 * 60,
                6 * 60,
                WorkPhonePolicy.LOCATION_ANYWHERE,
                true,
                false,
                Calendar.MONDAY,
                2 * 60
        ));
    }

    @Test
    public void equalStartAndEndMeansAllDay() {
        assertTrue(excluded(
                true,
                WorkPhonePolicy.DAY_WEEKENDS,
                480,
                480,
                WorkPhonePolicy.LOCATION_ANYWHERE,
                true,
                false,
                Calendar.SATURDAY,
                1200
        ));
    }

    @Test
    public void missingModesUseWeekdayWorkDefaults() {
        assertTrue(excluded(
                true,
                null,
                480,
                1020,
                null,
                false,
                false,
                Calendar.MONDAY,
                600
        ));
        assertFalse(excluded(
                true,
                null,
                480,
                1020,
                null,
                false,
                false,
                Calendar.SATURDAY,
                600
        ));
    }

    @Test
    public void notificationAllowListDefaultsToNone() {
        assertFalse(WorkPhonePolicy.notificationPackageAllowed(null, "com.example.chat"));
        assertFalse(WorkPhonePolicy.notificationPackageAllowed(
                Collections.emptySet(),
                "com.example.chat"
        ));
        HashSet<String> allowed = new HashSet<>();
        allowed.add("com.example.chat");
        assertTrue(WorkPhonePolicy.notificationPackageAllowed(allowed, "com.example.chat"));
        assertFalse(WorkPhonePolicy.notificationPackageAllowed(allowed, "com.example.mail"));
    }

    @Test
    public void rcsRequiresExactGoogleMessagesDefaultIncomingNotification() {
        assertTrue(rcsEligible(
                WorkPhonePolicy.GOOGLE_MESSAGES_PACKAGE,
                true, true, true, true, true
        ));
        assertFalse(rcsEligible("com.example.chat", true, true, true, true, true));
        assertFalse(rcsEligible(
                WorkPhonePolicy.GOOGLE_MESSAGES_PACKAGE,
                false, true, true, true, true
        ));
        assertFalse(rcsEligible(
                WorkPhonePolicy.GOOGLE_MESSAGES_PACKAGE,
                true, false, true, true, true
        ));
        assertFalse(rcsEligible(
                WorkPhonePolicy.GOOGLE_MESSAGES_PACKAGE,
                true, true, false, true, true
        ));
        assertFalse(rcsEligible(
                WorkPhonePolicy.GOOGLE_MESSAGES_PACKAGE,
                true, true, true, false, true
        ));
        assertFalse(rcsEligible(
                WorkPhonePolicy.GOOGLE_MESSAGES_PACKAGE,
                true, true, true, true, false
        ));
    }

    @Test
    public void workPresenceExpiresAndRejectsInvalidClockValues() {
        long now = 10_000_000L;
        assertTrue(WorkPhonePolicy.isPresenceFresh(true, now - 60_000L, now));
        assertFalse(WorkPhonePolicy.isPresenceFresh(false, now - 60_000L, now));
        assertFalse(WorkPhonePolicy.isPresenceFresh(
                true,
                now - WorkPhonePolicy.PRESENCE_MAX_AGE_MS - 1L,
                now
        ));
        assertFalse(WorkPhonePolicy.isPresenceFresh(true, now + 60_001L, now));
    }

    @Test
    public void onlyEnteringAClearlyAwayNonWorkPlaceResolvesPresence() {
        assertTrue(WorkPhonePolicy.placeEventResolvesPresence(
                false, true, true, false, false
        ));
        assertFalse(WorkPhonePolicy.placeEventResolvesPresence(
                false, false, true, false, false
        ));
        assertFalse(WorkPhonePolicy.placeEventResolvesPresence(
                false, true, false, false, false
        ));
    }

    @Test
    public void workExitNeedsOtherWorkEvidenceOrClearSeparation() {
        assertTrue(WorkPhonePolicy.placeEventResolvesPresence(
                true, true, false, false, false
        ));
        assertTrue(WorkPhonePolicy.placeEventResolvesPresence(
                true, false, false, true, false
        ));
        assertTrue(WorkPhonePolicy.placeEventResolvesPresence(
                true, false, false, false, true
        ));
        assertFalse(WorkPhonePolicy.placeEventResolvesPresence(
                true, false, false, false, false
        ));
    }

    @Test
    public void batteryRequiresBelowThresholdKnownAwayPresence() {
        long now = 10_000_000L;
        assertFalse(battery(50, 50, -1, now, 0L, true, false));
        assertFalse(battery(49, 50, -1, now, 0L, false, false));
        assertFalse(battery(49, 50, -1, now, 0L, true, true));
        assertTrue(battery(49, 50, -1, now, 0L, true, false));
    }

    @Test
    public void batteryRepeatsAfterFivePercentDropOrFourHours() {
        long last = 10_000_000L;
        assertFalse(battery(46, 50, 49, last + 60_000L, last, true, false));
        assertTrue(battery(44, 50, 49, last + 60_000L, last, true, false));
        assertFalse(battery(
                48,
                50,
                49,
                last + WorkPhonePolicy.BATTERY_REPEAT_MS - 1L,
                last,
                true,
                false
        ));
        assertTrue(battery(
                48,
                50,
                49,
                last + WorkPhonePolicy.BATTERY_REPEAT_MS,
                last,
                true,
                false
        ));
    }

    private static boolean weekdayWorkRule(
            boolean presenceKnown,
            boolean atWork,
            int day,
            int minute
    ) {
        return excluded(
                true,
                WorkPhonePolicy.DAY_WEEKDAYS,
                480,
                1020,
                WorkPhonePolicy.LOCATION_WORK,
                presenceKnown,
                atWork,
                day,
                minute
        );
    }

    private static boolean rcsEligible(
            String packageName,
            boolean categoryMessage,
            boolean sourceEnabled,
            boolean packageInstalled,
            boolean defaultSms,
            boolean incoming
    ) {
        return WorkPhonePolicy.shouldForwardGoogleMessagesRcs(
                packageName,
                categoryMessage,
                sourceEnabled,
                packageInstalled,
                defaultSms,
                incoming
        );
    }

    private static boolean excluded(
            boolean enabled,
            String dayMode,
            int start,
            int end,
            String locationMode,
            boolean presenceKnown,
            boolean atWork,
            int day,
            int minute
    ) {
        return WorkPhonePolicy.isExcluded(
                enabled,
                dayMode,
                start,
                end,
                locationMode,
                presenceKnown,
                atWork,
                day,
                minute
        );
    }

    private static boolean battery(
            int percent,
            int threshold,
            int lastPercent,
            long now,
            long lastTime,
            boolean presenceKnown,
            boolean atWork
    ) {
        return WorkPhonePolicy.shouldSendBatteryAlert(
                percent,
                threshold,
                lastPercent,
                now,
                lastTime,
                presenceKnown,
                atWork
        );
    }
}

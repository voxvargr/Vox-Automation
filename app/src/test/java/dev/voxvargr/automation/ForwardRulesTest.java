package dev.voxvargr.automation;

import org.junit.Test;
import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.Calendar;
import java.util.HashSet;
import java.util.Set;
import java.util.TimeZone;

public final class ForwardRulesTest {
    private final TimeZone chicago = TimeZone.getTimeZone("America/Chicago");
    private Set<String> days(String... selected) { return new HashSet<>(Arrays.asList(selected)); }
    private long time(int year, int month, int day, int hour, int minute) {
        Calendar calendar = Calendar.getInstance(chicago);
        calendar.clear(); calendar.set(year, month - 1, day, hour, minute);
        return calendar.getTimeInMillis();
    }

    @Test public void unconfiguredOrUnselectedScheduleFailsClosed() {
        assertFalse(ForwardRules.inWindow(time(2026,10,21,10,0), chicago, -1,-1, days("4")));
        assertFalse(ForwardRules.inWindow(time(2026,10,21,10,0), chicago, 0,0, days()));
    }
    @Test public void scheduleIncludesStartExcludesEnd() {
        assertTrue(ForwardRules.inWindow(time(2026,10,21,8,0), chicago,480,1020,days("4")));
        assertFalse(ForwardRules.inWindow(time(2026,10,21,17,0), chicago,480,1020,days("4")));
    }
    @Test public void overnightBelongsToStartDay() {
        assertTrue(ForwardRules.inWindow(time(2026,10,24,2,0),chicago,1320,360,days("6")));
        assertFalse(ForwardRules.inWindow(time(2026,10,26,2,0),chicago,1320,360,days("2")));
    }
    @Test public void midnightAndAllDayAreUnambiguous() {
        assertTrue(ForwardRules.inWindow(time(2026,10,21,0,0),chicago,0,0,days("4")));
        assertFalse(ForwardRules.inWindow(time(2026,10,21,12,0),chicago,1320,360,days("4")));
    }
    @Test public void springDstUsesActualLocalWallTime() {
        assertTrue(ForwardRules.inWindow(time(2026,3,8,3,15),chicago,60,240,days("1")));
        assertFalse(ForwardRules.inWindow(time(2026,3,8,4,0),chicago,60,240,days("1")));
    }
    @Test public void bothFallDstOccurrencesHaveSameWallTimeEligibility() {
        long second = time(2026,11,1,1,30);
        assertTrue(ForwardRules.inWindow(second,chicago,60,120,days("1")));
        assertTrue(ForwardRules.inWindow(second-3_600_000,chicago,60,120,days("1")));
    }
    @Test public void timezoneChangeReevaluatesCurrentDeliveryWindow() {
        long observed = time(2026,10,21,8,30);
        assertTrue(ForwardRules.inWindow(observed,chicago,480,540,days("4")));
        assertFalse(ForwardRules.inWindow(observed,TimeZone.getTimeZone("America/Los_Angeles"),480,540,days("4")));
    }
    @Test public void explicitAllowlistAndTextFiltersApplyTogether() {
        assertTrue(ForwardRules.matches(days("chat.app"),"chat.app","HELLO friend","hello","blocked"));
        assertFalse(ForwardRules.matches(days("chat.app"),"other.app","hello","hello",""));
        assertFalse(ForwardRules.matches(days("chat.app"),"chat.app","hello blocked","hello","blocked"));
        assertFalse(ForwardRules.matches(null,"chat.app","hello","",""));
    }
    @Test public void retryDoesNotMakeInitiallyIneligibleEventEligible() {
        assertFalse(ForwardRules.deliveryAllowed(false,true,true,true,false));
    }
    @Test public void defaultRetryWaitsAcrossScheduleBoundary() {
        assertTrue(ForwardRules.deliveryAllowed(true,true,true,false,false));
        assertFalse(ForwardRules.deliveryAllowed(true,true,false,false,false));
    }
    @Test public void explicitFinishPolicyAllowsAlreadyEligibleEvent() {
        assertTrue(ForwardRules.deliveryAllowed(true,true,false,true,false));
        assertFalse(ForwardRules.deliveryAllowed(true,false,false,true,false));
    }
    @Test public void cleanupMayLeaveWindowButRevocationWins() {
        assertTrue(ForwardRules.deliveryAllowed(true,true,false,false,true));
        assertFalse(ForwardRules.deliveryAllowed(true,false,true,true,true));
    }
    @Test public void retryIsBoundedAndDoesNotSpin() {
        assertTrue(ForwardRules.retryDelay(1,0) >= 1600);
        assertTrue(ForwardRules.retryDelay(1000,1) <= 30*60_000L);
        assertTrue(ForwardRules.retryDelay(5,0) > ForwardRules.retryDelay(1,1));
    }
}

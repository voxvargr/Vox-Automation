package dev.voxvargr.automation;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class PixelLightDimmingTest {
    @Test public void notificationsStepDownAtEachTenSecondBoundaryAndStopAtTwentyFive() {
        int[] levels = {90, 80, 70, 60, 50, 40, 30, 25};
        for (int step = 0; step < levels.length; step++) {
            long boundary = step * 10_000L;
            assertEquals(levels[step], PixelLightDimming.notificationBrightness(90, boundary));
            if (step > 0) assertEquals(levels[step - 1],
                    PixelLightDimming.notificationBrightness(90, boundary - 1));
        }
        assertEquals(25, PixelLightDimming.notificationBrightness(90, Long.MAX_VALUE));
        assertEquals(0L, PixelLightDimming.nextNotificationStepAfterMs(90, 70_000));
    }

    @Test public void ambientStepsUseWholeIdleHoursAndNeverFallBelowTwentyFive() {
        int[] levels = {90, 80, 70, 60, 50, 40, 30, 25};
        for (int hour = 0; hour < levels.length; hour++) {
            long boundary = hour * 3_600_000L;
            assertEquals(levels[hour], PixelLightDimming.ambientBrightness(90, boundary));
            if (hour > 0) assertEquals(levels[hour - 1],
                    PixelLightDimming.ambientBrightness(90, boundary - 1));
        }
        assertEquals(25, PixelLightDimming.ambientBrightness(90, Long.MAX_VALUE));
        assertEquals(0L, PixelLightDimming.nextAmbientStepAfterMs(90, 7 * 3_600_000L));
    }

    @Test public void remainingIntervalsRetainTheOriginalBoundaryAfterLateCallbacks() {
        assertEquals(10_000L, PixelLightDimming.nextNotificationStepAfterMs(90, 0));
        assertEquals(1L, PixelLightDimming.nextNotificationStepAfterMs(90, 9_999));
        assertEquals(10_000L, PixelLightDimming.nextNotificationStepAfterMs(90, 10_000));
        assertEquals(7_655L, PixelLightDimming.nextNotificationStepAfterMs(90, 32_345));
        assertEquals(1L, PixelLightDimming.nextNotificationStepAfterMs(90, 69_999));
        assertEquals(3_600_000L, PixelLightDimming.nextAmbientStepAfterMs(90, 0));
        assertEquals(1L, PixelLightDimming.nextAmbientStepAfterMs(90, 3_599_999));
        assertEquals(3_600_000L, PixelLightDimming.nextAmbientStepAfterMs(90, 3_600_000));
        assertEquals(3_599_877L, PixelLightDimming.nextAmbientStepAfterMs(90, 4 * 3_600_000L + 123));
        assertEquals(0L, PixelLightDimming.nextNotificationStepAfterMs(90, Long.MAX_VALUE));
        assertEquals(0L, PixelLightDimming.nextAmbientStepAfterMs(90, Long.MAX_VALUE));
    }

    @Test public void lowerChosenBrightnessAndOffAreNeverRaisedToTheFloor() {
        for (int start : new int[]{0, 1, 10, 24, 25}) for (long elapsed : new long[]{0, 10_000, 3_600_000, Long.MAX_VALUE}) {
            assertEquals(start, PixelLightDimming.notificationBrightness(start, elapsed));
            assertEquals(start, PixelLightDimming.ambientBrightness(start, elapsed));
            assertEquals(0L, PixelLightDimming.nextNotificationStepAfterMs(start, elapsed));
            assertEquals(0L, PixelLightDimming.nextAmbientStepAfterMs(start, elapsed));
        }
        assertEquals(25, PixelLightDimming.notificationBrightness(26, 10_000));
        assertEquals(25, PixelLightDimming.ambientBrightness(29, 3_600_000));
    }

    @Test public void invalidRangesClampWithoutOverflowOrPrematureDimming() {
        for (long elapsed : new long[]{Long.MIN_VALUE, -1, 0}) {
            assertEquals(90, PixelLightDimming.notificationBrightness(90, elapsed));
            assertEquals(90, PixelLightDimming.ambientBrightness(90, elapsed));
            assertEquals(10_000L, PixelLightDimming.nextNotificationStepAfterMs(90, elapsed));
            assertEquals(3_600_000L, PixelLightDimming.nextAmbientStepAfterMs(90, elapsed));
        }
        assertEquals(0, PixelLightDimming.notificationBrightness(Integer.MIN_VALUE, 0));
        assertEquals(0, PixelLightDimming.ambientBrightness(Integer.MIN_VALUE, Long.MAX_VALUE));
        assertEquals(100, PixelLightDimming.notificationBrightness(Integer.MAX_VALUE, 0));
        assertEquals(90, PixelLightDimming.ambientBrightness(Integer.MAX_VALUE, 3_600_000));
        assertEquals(25, PixelLightDimming.notificationBrightness(Integer.MAX_VALUE, Long.MAX_VALUE));
    }
}

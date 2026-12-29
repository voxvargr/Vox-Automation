package dev.voxvargr.automation;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class PixelLightBudgetTest {
    @Test public void leaseIsChargedBeforePlaybackAndNoCrashRefundsIt() {
        PixelLightBudget budget = new PixelLightBudget(1_000, null);
        for (int i = 0; i < 5; i++) assertTrue(budget.reserve(1_000, 60_000));
        assertFalse(budget.reserve(1_000, 1));
        PixelLightBudget restored = new PixelLightBudget(2_000, budget.snapshot(1_000));
        assertFalse(restored.reserve(2_000, 1));
        assertEquals(661_000, restored.nextAvailableAt(2_000, 1));
        assertFalse(restored.reserve(660_999, 1)); assertTrue(restored.reserve(661_000, 60_000));
    }

    @Test public void partialWindowDoesNotResetAtAnArbitraryTenMinuteBoundary() {
        PixelLightBudget budget = new PixelLightBudget(590_000, null);
        for (int i = 0; i < 5; i++) assertTrue(budget.reserve(590_000, 60_000));
        assertFalse(budget.reserve(600_000, 60_000));
        assertFalse(budget.reserve(1_249_999, 1)); assertTrue(budget.reserve(1_250_000, 60_000));
    }

    @Test public void corruptStorageAndBackwardsClockFailClosedForAFullWindow() throws Exception {
        PixelLightBudget corrupt = new PixelLightBudget(10_000, new JSONObject());
        assertFalse(corrupt.reserve(10_000, 1)); assertEquals(610_000, corrupt.nextAvailableAt(10_000, 1));
        PixelLightBudget good = new PixelLightBudget(100_000, null);
        JSONObject saved = good.snapshot(100_000);
        PixelLightBudget backwards = new PixelLightBudget(90_000, saved);
        assertFalse(backwards.reserve(90_000, 1)); assertTrue(backwards.reserve(690_000, 1));
        PixelLightBudget live = new PixelLightBudget(10_000, null);
        assertFalse(live.reserve(9_000, 1)); assertEquals(609_000, live.nextAvailableAt(9_000, 1));
    }

    @Test public void invalidLeaseCannotConsumeOrInventCredit() {
        PixelLightBudget budget = new PixelLightBudget(10_000, null);
        assertFalse(budget.reserve(10_000, 0)); assertFalse(budget.reserve(10_000, -1));
        assertFalse(budget.reserve(10_000, 60_001));
        assertEquals(Long.MAX_VALUE, budget.nextAvailableAt(10_000, 60_001));
        for (int i = 0; i < 5; i++) assertTrue(budget.reserve(10_000, 60_000));
    }

    @Test public void remainingBudgetReportsReservationsAndFailClosedRest() {
        PixelLightBudget budget = new PixelLightBudget(10_000, null);
        assertEquals(300_000, budget.remainingMs(10_000));
        assertTrue(budget.reserve(10_000, 60_000)); assertEquals(240_000, budget.remainingMs(10_001));
        assertEquals(300_000, budget.remainingMs(670_000));
        PixelLightBudget corrupt = new PixelLightBudget(10_000, new JSONObject());
        assertEquals(0, corrupt.remainingMs(10_000)); assertEquals(300_000, corrupt.remainingMs(610_000));
    }
}

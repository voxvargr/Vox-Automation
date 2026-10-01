package dev.voxvargr.automation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class WorkPhoneSmsBatchTest {
    private static final String ID = "0123456789abcdef0123456789abcdef";
    private static final String HASH = "abcdef0123456789abcdef01";

    @Test
    public void multipartProgressRoundTripsAndCompletesOutOfOrder() {
        WorkPhoneSmsBatch batch = WorkPhoneSmsBatch.create(
                ID,
                10_000_000L,
                WorkPhoneSmsBatch.KIND_NOTIFICATION,
                3,
                HASH,
                -1
        );
        assertTrue(batch.markPartSucceeded(2));
        assertTrue(batch.markPartSucceeded(0));
        assertFalse(batch.markPartSucceeded(0));
        assertFalse(batch.isComplete());

        WorkPhoneSmsBatch restored = WorkPhoneSmsBatch.parse(batch.encode());
        assertNotNull(restored);
        assertTrue(restored.markPartSucceeded(1));
        assertTrue(restored.isComplete());
        assertEquals(batch.id, restored.id);
        assertEquals(batch.eventHash, restored.eventHash);
    }

    @Test
    public void freshnessRejectsExpiredAndFutureBatches() {
        long now = 10_000_000L;
        WorkPhoneSmsBatch batch = WorkPhoneSmsBatch.create(
                ID,
                now - WorkPhoneSmsBatch.MAX_AGE_MS,
                WorkPhoneSmsBatch.KIND_TEST,
                1,
                "",
                -1
        );
        assertTrue(batch.isFresh(now));
        assertFalse(WorkPhoneSmsBatch.create(
                ID,
                now - WorkPhoneSmsBatch.MAX_AGE_MS - 1L,
                WorkPhoneSmsBatch.KIND_TEST,
                1,
                "",
                -1
        ).isFresh(now));
        assertFalse(WorkPhoneSmsBatch.create(
                ID,
                now + 60_001L,
                WorkPhoneSmsBatch.KIND_TEST,
                1,
                "",
                -1
        ).isFresh(now));
    }

    @Test
    public void encodedStateContainsNoMessageOrDestinationFields() {
        WorkPhoneSmsBatch batch = WorkPhoneSmsBatch.create(
                ID,
                10_000_000L,
                WorkPhoneSmsBatch.KIND_BATTERY,
                2,
                "",
                43
        );
        String encoded = batch.encode();
        assertEquals(8, encoded.split("\\|", -1).length);
        assertFalse(encoded.contains("5551234567"));
        assertFalse(encoded.contains("private message"));
        WorkPhoneSmsBatch restored = WorkPhoneSmsBatch.parse(encoded);
        assertNotNull(restored);
        assertEquals(43, restored.batteryPercent);
        assertTrue(restored.isBattery());
    }

    @Test
    public void malformedOrPrivacyUnsafeStateIsRejected() {
        assertNull(WorkPhoneSmsBatch.parse(""));
        assertNull(WorkPhoneSmsBatch.parse(
                "1|bad|100|n|1||" + HASH + "|-1"
        ));
        assertNull(WorkPhoneSmsBatch.parse(
                "1|" + ID + "|100|n|1|2|" + HASH + "|-1"
        ));
        assertNull(WorkPhoneSmsBatch.parse(
                "1|" + ID + "|100|b|1|||43|extra"
        ));
    }

    @Test
    public void rcsBatchIsAnAutomaticDedupeEvent() {
        WorkPhoneSmsBatch batch = WorkPhoneSmsBatch.create(
                ID,
                10_000_000L,
                WorkPhoneSmsBatch.kindForEventLabel("RCS"),
                1,
                HASH,
                -1
        );
        assertTrue(batch.isAutomatic());
        assertEquals("RCS", batch.eventLabel());
        assertNotNull(WorkPhoneSmsBatch.parse(batch.encode()));
    }
}

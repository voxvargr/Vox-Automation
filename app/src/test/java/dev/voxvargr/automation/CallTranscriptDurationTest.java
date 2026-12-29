package dev.voxvargr.automation;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public final class CallTranscriptDurationTest {
    @Test public void ignoresOnlyDurationsStrictlyBelowFiveSeconds() {
        assertEquals(CallTranscriptDuration.Decision.TOO_SHORT,
                CallTranscriptDuration.classify(0, true));
        assertEquals(CallTranscriptDuration.Decision.TOO_SHORT,
                CallTranscriptDuration.classify(4_999, true));
        assertEquals(CallTranscriptDuration.Decision.KEEP,
                CallTranscriptDuration.classify(5_000, true));
        assertEquals(CallTranscriptDuration.Decision.KEEP,
                CallTranscriptDuration.classify(5_001, true));
    }

    @Test public void unknownDurationDoesNotBypassAnEnabledFilter() {
        assertEquals(CallTranscriptDuration.Decision.UNKNOWN,
                CallTranscriptDuration.classify(-1, true));
        assertEquals(CallTranscriptDuration.Decision.UNKNOWN,
                CallTranscriptDuration.classify(Long.MIN_VALUE, true));
    }

    @Test public void disabledFilterAcceptsShortAndUnknownDurations() {
        assertEquals(CallTranscriptDuration.Decision.KEEP,
                CallTranscriptDuration.classify(0, false));
        assertEquals(CallTranscriptDuration.Decision.KEEP,
                CallTranscriptDuration.classify(4_999, false));
        assertEquals(CallTranscriptDuration.Decision.KEEP,
                CallTranscriptDuration.classify(-1, false));
    }

    @Test public void malformedMissingOrOverflowingMetadataRemainsUnknown() {
        for (String value : new String[] {null, "", "-1", "5.0", " 5000", "5000 ",
                "+5000", "unknown", "9223372036854775808", "99999999999999999999"}) {
            assertEquals("metadata: " + value, CallTranscriptDuration.UNKNOWN_MILLIS,
                    CallTranscriptDuration.parseMillis(value));
        }
    }

    @Test public void validMetadataPreservesBoundaryWithoutRounding() {
        assertEquals(0, CallTranscriptDuration.parseMillis("0"));
        assertEquals(4_999, CallTranscriptDuration.parseMillis("4999"));
        assertEquals(5_000, CallTranscriptDuration.parseMillis("5000"));
        assertEquals(Long.MAX_VALUE,
                CallTranscriptDuration.parseMillis("9223372036854775807"));
    }
}


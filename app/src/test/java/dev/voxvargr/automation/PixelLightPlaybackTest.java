package dev.voxvargr.automation;

import org.junit.Test;

import static org.junit.Assert.*;

public class PixelLightPlaybackTest {
    @Test public void oneHundredUnchangedCallbacksDoNotResubmitOrConsumeAnotherLease() {
        PixelLightPlayback playback = new PixelLightPlayback();
        int submissions = 0;
        for (int callback = 0; callback < 100; callback++) {
            long now = 1_000 + callback * 10;
            if (playback.shouldSubmit("blue:comet:50", now, 10_000)) {
                playback.submitted("blue:comet:50", now, 5_000, 0); submissions++;
            }
        }
        assertEquals(1, submissions); assertEquals(6_000, playback.nextEvaluationAt(1_990, 10_000));
    }

    @Test public void renewalOccursAtExactExpiryRatherThanAnEarlyOverlap() {
        PixelLightPlayback playback = new PixelLightPlayback(); playback.submitted("a", 1_000, 5_000, 0);
        assertFalse(playback.shouldSubmit("a", 5_750, 10_000));
        assertFalse(playback.shouldSubmit("a", 5_999, 10_000)); assertTrue(playback.hasActiveLease(5_999));
        assertEquals(6_000, playback.nextEvaluationAt(5_999, 10_000));
        assertTrue(playback.shouldSubmit("a", 6_000, 10_000)); assertFalse(playback.hasActiveLease(6_000));
    }

    @Test public void newAppearancePreemptsEvenDuringAnExistingOrDeferredLease() {
        PixelLightPlayback playback = new PixelLightPlayback(); playback.submitted("a", 1_000, 1_000, 60_000);
        assertTrue(playback.shouldSubmit("b", 1_001, 100_000));
        playback.submitted("b", 1_001, 5_000, 0);
        assertFalse(playback.shouldSubmit("b", 2_000, 100_000));
        assertEquals(6_001, playback.nextEvaluationAt(2_000, 100_000));
    }

    @Test public void newlyEarlierPolicyBoundaryCanShortenExistingHardwareOutputOnce() {
        PixelLightPlayback playback = new PixelLightPlayback(); playback.submitted("a", 1_000, 10_000, 0);
        assertTrue(playback.shouldSubmit("a", 2_000, 5_000));
        playback.submitted("a", 2_000, 3_000, 0);
        assertFalse(playback.shouldSubmit("a", 2_001, 5_000));
        assertEquals(5_000, playback.nextEvaluationAt(2_001, 5_000));
    }

    @Test public void shortLeaseTailDoesNotCreateTwentyFiveMillisecondRenewalChurn() {
        PixelLightPlayback playback = new PixelLightPlayback(); playback.submitted("a", 1_000, 264, 0);
        for (long now = 1_014; now < 1_264; now += 25) {
            assertFalse(playback.shouldSubmit("a", now, 1_264));
            assertEquals(1_264, playback.nextEvaluationAt(now, 1_264));
        }
        assertTrue(playback.shouldSubmit("a", 1_264, 2_000));
    }

    @Test public void darkClearAndResumeCannotBeHeldByStaleFingerprintOrPulseDelay() {
        PixelLightPlayback playback = new PixelLightPlayback(); playback.submitted("a", 1_000, 1_000, 60_000);
        playback.clear(); assertFalse(playback.hasActiveLease(1_001));
        assertEquals(0, playback.nextEvaluationAt(1_001, 0));
        assertTrue(playback.shouldSubmit("a", 1_002, 0));
        playback.submitted("a", 1_002, 5_000, 0); assertTrue(playback.hasActiveLease(1_003));
    }

    @Test public void deferredHeartbeatWaitsForPulseTimeButStillEvaluatesPolicyBoundary() {
        PixelLightPlayback playback = new PixelLightPlayback(); playback.submitted("a", 1_000, 1_000, 60_000);
        assertFalse(playback.hasActiveLease(3_000));
        assertFalse(playback.shouldSubmit("a", 3_000, 10_000));
        assertEquals(10_000, playback.nextEvaluationAt(3_000, 10_000));
        assertEquals(61_000, playback.nextEvaluationAt(10_000, 100_000));
        assertFalse(playback.shouldSubmit("a", 60_999, 100_000));
        assertTrue(playback.shouldSubmit("a", 61_000, 100_000));
    }

    @Test public void invalidSubmissionDoesNotReplaceTheLastKnownFiniteLease() {
        PixelLightPlayback playback = new PixelLightPlayback(); playback.submitted("a", 1_000, 5_000, 0);
        try { playback.submitted("b", 2_000, 60_001, 0); fail(); } catch (IllegalArgumentException expected) { }
        assertFalse(playback.shouldSubmit("a", 3_000, 10_000));
        assertEquals(6_000, playback.nextEvaluationAt(3_000, 10_000));
    }
}

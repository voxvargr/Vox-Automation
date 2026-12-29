package dev.voxvargr.automation;

import org.junit.Test;

import static org.junit.Assert.*;

public final class CallTranscriptAutoPolicyTest {
    @Test public void completedCallTriggersExactlyOnceDespiteDuplicateBroadcasts() {
        CallTranscriptAutoPolicy.Transition connected = CallTranscriptAutoPolicy.observe(false,
                CallTranscriptAutoPolicy.OFFHOOK, CallTranscriptAutoPolicy.OFFHOOK);
        assertTrue(connected.sawOffhook);
        assertTrue(connected.pause);
        assertFalse(connected.callEnded);
        CallTranscriptAutoPolicy.Transition ended = CallTranscriptAutoPolicy.observe(connected.sawOffhook,
                CallTranscriptAutoPolicy.IDLE, CallTranscriptAutoPolicy.IDLE);
        assertTrue(ended.callEnded);
        assertFalse(ended.sawOffhook);
        assertFalse(CallTranscriptAutoPolicy.observe(ended.sawOffhook,
                CallTranscriptAutoPolicy.IDLE, CallTranscriptAutoPolicy.IDLE).callEnded);
    }

    @Test public void missedCallDoesNotInventARecording() {
        CallTranscriptAutoPolicy.Transition ringing = CallTranscriptAutoPolicy.observe(false,
                CallTranscriptAutoPolicy.RINGING, CallTranscriptAutoPolicy.RINGING);
        assertTrue(ringing.pause);
        assertFalse(ringing.sawOffhook);
        assertFalse(CallTranscriptAutoPolicy.observe(ringing.sawOffhook,
                CallTranscriptAutoPolicy.IDLE, CallTranscriptAutoPolicy.IDLE).callEnded);
    }

    @Test public void anotherSimOrUnknownAggregateCannotEndAnActiveCall() {
        for (int aggregate : new int[] {CallTranscriptAutoPolicy.OFFHOOK,
                CallTranscriptAutoPolicy.RINGING, CallTranscriptAutoPolicy.UNKNOWN}) {
            CallTranscriptAutoPolicy.Transition state = CallTranscriptAutoPolicy.observe(true,
                    CallTranscriptAutoPolicy.IDLE, aggregate);
            assertTrue(state.sawOffhook);
            assertTrue(state.pause);
            assertFalse(state.callEnded);
        }
        assertTrue(CallTranscriptAutoPolicy.observe(true, CallTranscriptAutoPolicy.IDLE,
                CallTranscriptAutoPolicy.IDLE).callEnded);
    }

    @Test public void callWaitingKeepsTheConnectedObservation() {
        CallTranscriptAutoPolicy.Transition waiting = CallTranscriptAutoPolicy.observe(true,
                CallTranscriptAutoPolicy.RINGING, CallTranscriptAutoPolicy.RINGING);
        assertTrue(waiting.sawOffhook);
        assertFalse(waiting.callEnded);
        assertTrue(CallTranscriptAutoPolicy.observe(waiting.sawOffhook,
                CallTranscriptAutoPolicy.IDLE, CallTranscriptAutoPolicy.IDLE).callEnded);
    }

    @Test public void postCallDelayAndBackoffHaveExplicitBounds() {
        assertEquals(5_000L, CallTranscriptAutoPolicy.CALL_END_DELAY_MS);
        assertEquals(30_000L, CallTranscriptAutoPolicy.retryDelay(30, 1));
        assertEquals(30_000L, CallTranscriptAutoPolicy.retryDelay(1, 0));
        assertEquals(60_000L, CallTranscriptAutoPolicy.retryDelay(2, 0));
        assertEquals(120_000L, CallTranscriptAutoPolicy.retryDelay(3, 0));
        assertEquals(900_000L, CallTranscriptAutoPolicy.retryDelay(30, 0));
        assertEquals(30_000L, CallTranscriptAutoPolicy.retryDelay(-10, 0));
    }

    @Test public void restartRetainsDueTimeAndClockCorrectionCannotStarveWork() {
        long now = 1_000_000L;
        assertEquals(5_000L, CallTranscriptAutoPolicy.remainingDelay(now, now + 5_000L));
        assertEquals(0L, CallTranscriptAutoPolicy.remainingDelay(now + 5_000L, now + 5_000L));
        assertEquals(0L, CallTranscriptAutoPolicy.remainingDelay(now + 100_000L, now));
        assertEquals(5_000L, CallTranscriptAutoPolicy.remainingDelay(now,
                now + 2 * CallTranscriptAutoPolicy.MAX_RETRY_MS));
    }

    @Test public void wallClockCorrectionsCannotShortenSameBootPostCallDeadline() {
        long wall = 1_000_000L;
        long elapsed = 100_000L;
        long dueWall = wall + 5_000L;
        long dueElapsed = elapsed + 5_000L;
        // A forward clock jump would make the wall deadline appear already expired.
        assertEquals(4_000L, CallTranscriptAutoPolicy.remainingDelay(
                wall + 60_000L, dueWall, elapsed + 1_000L, dueElapsed, 7, 7));
        // A backwards correction may defer work further, but cannot shorten its minimum.
        assertTrue(CallTranscriptAutoPolicy.remainingDelay(
                wall - 60_000L, dueWall, elapsed + 1_000L, dueElapsed, 7, 7) >= 4_000L);
        assertEquals(0L, CallTranscriptAutoPolicy.remainingDelay(
                wall + 60_000L, dueWall, dueElapsed, dueElapsed, 7, 7));
        // Elapsed time from another boot has no meaning in this boot.
        assertEquals(0L, CallTranscriptAutoPolicy.remainingDelay(
                wall + 60_000L, dueWall, 1_000L, dueElapsed, 8, 7));
        assertEquals(0L, CallTranscriptAutoPolicy.remainingDelay(
                wall + 60_000L, dueWall, 1_000L, dueElapsed, -1, -1));
    }
}

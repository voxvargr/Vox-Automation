package dev.voxvargr.automation;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public final class OngoingStatusPolicyTest {
    @Test public void overnightUnchangedCallbacksNeedOnlyInitialSubmission() {
        OngoingStatusPolicy policy = new OngoingStatusPolicy();
        List<String> status = Arrays.asList("Private connection: Connected", "Pixel lights: ambient");
        int submissions = 0;
        for (int callback = 0; callback < 1801; callback++) {
            if (policy.shouldPublish(status)) { submissions++; policy.published(status); }
        }
        assertEquals(1, submissions);
    }

    @Test public void coalescedTransientChangeBackToPublishedStateNeedsNoPost() {
        OngoingStatusPolicy policy = new OngoingStatusPolicy();
        policy.published(Arrays.asList("Connected"));
        assertTrue(policy.shouldPublish(Arrays.asList("Reconnecting")));
        // The existing 500ms coalescing window observes the latest aggregate.
        assertFalse(policy.shouldPublish(Arrays.asList("Connected")));
        assertTrue(policy.shouldPublish(Arrays.asList("Disconnected")));
    }

    @Test public void ownershipCountAndOrderRemainVisible() {
        OngoingStatusPolicy policy = new OngoingStatusPolicy();
        policy.published(Arrays.asList("Lights", "Lights"));
        assertTrue(policy.shouldPublish(Arrays.asList("Lights")));
        policy.published(Arrays.asList("Connected", "Lights"));
        assertTrue(policy.shouldPublish(Arrays.asList("Lights", "Connected")));
    }

    @Test public void failedSubmissionDoesNotSuppressRetry() {
        OngoingStatusPolicy policy = new OngoingStatusPolicy();
        policy.published(Arrays.asList("Connected"));
        assertTrue(policy.shouldPublish(Arrays.asList("Disconnected")));
        // No published() call when Android throws.
        assertTrue(policy.shouldPublish(Arrays.asList("Disconnected")));
    }

    @Test public void lifecycleAndQueuedJobSnapshotsForceFreshStatus() {
        OngoingStatusPolicy policy = new OngoingStatusPolicy();
        policy.published(Arrays.asList("Connected"));
        policy.invalidate();
        assertTrue(policy.shouldPublish(Arrays.asList("Connected")));
    }

    @Test public void transferActionsAndProgressAlwaysRemainEligible() {
        OngoingStatusPolicy policy = new OngoingStatusPolicy();
        policy.published(null);
        assertTrue(policy.shouldPublish(null));
        assertTrue(policy.shouldPublish(Arrays.asList("Connected")));
        policy.published(Arrays.asList("Connected"));
        assertTrue(policy.shouldPublish(null));
    }

    @Test public void mutableCallerCannotRewritePublishedSnapshot() {
        OngoingStatusPolicy policy = new OngoingStatusPolicy();
        List<String> status = new ArrayList<>(Arrays.asList("Connected"));
        policy.published(status);
        status.set(0, "Disconnected");
        assertTrue(policy.shouldPublish(status));
    }
}

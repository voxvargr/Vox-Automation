package dev.voxvargr.automation;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public final class ForwardTestFeedbackTest {
    private JSONObject saved(String render) throws Exception {
        return new JSONObject().put("kind", "notification_test").put("eventId", "test-event")
                .put("durable", true).put("peerName", "Vox Pixel").put("renderStatus", render);
    }

    private JSONObject receiver(boolean paired, boolean enabled, String issue) throws Exception {
        return new JSONObject().put("kind", "receiver_readiness").put("paired", paired)
                .put("peerName", "Vox Sender").put("forwardingEnabled", enabled)
                .put("notificationError", issue).put("localOnly", true);
    }

    @Test public void savedPendingTestDoesNotShowPairingInstructions() throws Exception {
        String text = ForwardTestFeedback.describe(200, saved("pending_render").toString());
        assertTrue(text.contains("Vox Pixel saved the test notification"));
        assertTrue(text.contains("posting is still pending"));
        assertFalse(text.toLowerCase().contains("pair"));
        assertFalse(text.contains("posted it"));
    }

    @Test public void postedAndBlockedResultsRetainReceiptBoundary() throws Exception {
        String posted = ForwardTestFeedback.describe(200, saved("posted").toString());
        assertTrue(posted.contains("Android reports that Vox posted it"));
        assertTrue(posted.contains("does not confirm that it was seen or heard"));
        String blocked = ForwardTestFeedback.describe(200, saved("blocked").toString());
        assertTrue(blocked.contains("saved the test"));
        assertTrue(blocked.contains("posting is blocked"));
        JSONObject issue = saved("blocked").put("notificationError", "notification_channel_blocked");
        assertTrue(ForwardTestFeedback.describe(200, issue.toString()).contains("category is blocked"));
    }

    @Test public void ambiguousOrMalformedSuccessNeverClaimsReceipt() throws Exception {
        JSONObject missingEvent = saved("posted");
        missingEvent.remove("eventId");
        for (String body : new String[]{"", "not json", "{}", "[]", "null",
                "{\"durable\":true,\"eventId\":\"test-event\"}",
                saved("posted").put("kind", "other").toString(),
                saved("posted").put("durable", false).toString(),
                saved("posted").put("durable", "true").toString(),
                missingEvent.toString(),
                saved("posted").put("eventId", "").toString(),
                saved("posted").put("eventId", 7).toString()}) {
            String text = ForwardTestFeedback.describe(200, body);
            assertTrue(body, text.contains("could not be verified"));
            assertFalse(body, text.contains("saved the test"));
            assertFalse(body, text.contains("posted it"));
        }
        assertTrue(ForwardTestFeedback.describe(202, saved("posted").toString()).contains("could not be verified"));
    }

    @Test public void errorOverridesOtherwiseSuccessfulPayload() throws Exception {
        String text = ForwardTestFeedback.describe(200,
                saved("posted").put("error", "test_ack_event_mismatch").toString());
        assertTrue(text.contains("did not match this test"));
        assertFalse(text.contains("saved the test"));
        assertFalse(ForwardTestFeedback.describe(403, saved("posted").toString()).contains("saved the test"));
    }

    @Test public void receiverCheckStatesItsLocalScopeAndActualDeliveryStep() throws Exception {
        String text = ForwardTestFeedback.describe(200, receiver(true, true, "").toString());
        assertTrue(text.contains("paired with Vox Sender"));
        assertTrue(text.contains("Android allows Vox to post"));
        assertTrue(text.contains("Send a test notification from the Sender"));
        assertTrue(text.contains("only inspects this device"));
        assertFalse(text.contains("saved the test"));
        assertFalse(text.contains("posted it"));
    }

    @Test public void receiverOffMissingAndBlockedHaveSpecificGuidance() throws Exception {
        String missing = ForwardTestFeedback.describe(409, receiver(false, true, "").toString());
        assertTrue(missing.contains("no notification device is paired"));
        String off = ForwardTestFeedback.describe(409, receiver(true, false, "").toString());
        assertTrue(off.contains("forwarding is Off here"));
        String blocked = ForwardTestFeedback.describe(403,
                receiver(true, true, "notification_permission_blocked").toString());
        assertTrue(blocked.contains("notification permission for Vox is blocked"));
        assertTrue(blocked.contains("only inspects this device"));
    }

    @Test public void malformedReadinessCannotClaimReadiness() throws Exception {
        JSONObject value = receiver(true, true, "");
        for (String field : new String[]{"paired", "forwardingEnabled", "localOnly"}) {
            JSONObject invalid = new JSONObject(value.toString()).put(field, "true");
            assertTrue(ForwardTestFeedback.describe(200, invalid.toString()).contains("could not be verified"));
        }
        assertFalse(ForwardTestFeedback.describe(503, value.toString()).contains("Android allows"));
    }

    @Test public void knownFailuresHaveReadableActionsAndUnknownErrorsStayBounded() throws Exception {
        for (String code : new String[]{"notification_pair_missing", "notification_forwarding_disabled",
                "choose_sender_or_receiver", "test_ack_malformed", "test_ack_not_durable",
                "test_ack_event_mismatch", "test_network_or_ack_unavailable", "test_configuration_changed",
                "receiving_disabled", "notification_pair_unauthorized", "notification_pair_not_ready",
                "private_storage_unavailable", "durable_storage_failed", "receiver_storage_limit",
                "notification_service_unavailable", "notification_permission_blocked",
                "notifications_disabled", "notification_channel_blocked", "test_queue_full",
                "test_event_conflict", "test_not_accepted"}) {
            String text = ForwardTestFeedback.describe(409, new JSONObject().put("error", code).toString());
            assertFalse(code, text.contains("_"));
            assertFalse(code, text.contains("Request saved"));
            assertTrue(code, text.length() > 30);
        }
        String privateValue = "unexpected_private_details";
        assertFalse(ForwardTestFeedback.describe(503,
                new JSONObject().put("error", privateValue).toString()).contains(privateValue));
    }

    @Test public void namesCannotInjectExtraLinesOrInvalidTypes() throws Exception {
        assertTrue(ForwardTestFeedback.describe(200,
                saved("posted").put("peerName", "Vox\nPixel\u202e").toString()).startsWith("VoxPixel saved"));
        assertTrue(ForwardTestFeedback.describe(200,
                saved("posted").put("peerName", new JSONObject()).toString()).startsWith("Receiver saved"));
        assertTrue(ForwardTestFeedback.describe(200,
                saved("posted").put("peerName", "").toString()).startsWith("Receiver saved"));
    }
}

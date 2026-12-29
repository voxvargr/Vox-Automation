package dev.voxvargr.automation;

import org.json.JSONObject;

/** Plain-language test results kept separate from pairing-request feedback. */
final class ForwardTestFeedback {
    private ForwardTestFeedback() { }

    static String describe(int status, String body) {
        final JSONObject result;
        try { result = new JSONObject(body == null ? "" : body); }
        catch (Exception invalid) { return unconfirmed(status); }

        if ("receiver_readiness".equals(result.optString("kind"))) {
            return receiver(status, result);
        }
        String error = result.optString("error");
        if (!error.isEmpty()) return error(error, status);
        if (!"notification_test".equals(result.optString("kind")) || status != 200
                || !Boolean.TRUE.equals(result.opt("durable"))
                || !(result.opt("eventId") instanceof String) || result.optString("eventId").isEmpty()) {
            return unconfirmed(status);
        }

        String saved = device(result, "Receiver") + " saved the test notification.";
        String notificationError = result.optString("notificationError");
        if (!notificationError.isEmpty()) return saved + " " + postingIssue(notificationError);
        switch (result.optString("renderStatus")) {
            case "posted":
                return saved + " Android reports that Vox posted it. This does not confirm that it was seen or heard.";
            case "blocked":
                return saved + " Android posting is blocked. Check Vox's notification permission and the Forwarded notifications category on the Receiver.";
            case "pending_render":
            case "received":
                return saved + " Android posting is still pending. Check the Receiver's notification history and alerts.";
            default:
                return saved + " Android posting status is unconfirmed. Check the Receiver's notification history and alerts.";
        }
    }

    private static String receiver(int status, JSONObject result) {
        if ((status != 200 && status != 403 && status != 409)
                || !Boolean.TRUE.equals(result.opt("localOnly"))
                || !(result.opt("paired") instanceof Boolean)
                || !(result.opt("forwardingEnabled") instanceof Boolean)) return unconfirmed(status);
        StringBuilder text = new StringBuilder("Local receiver check: ");
        if (!result.optBoolean("paired")) {
            text.append("no notification device is paired. Choose a Sender and approve the device request.");
        } else {
            text.append("paired with ").append(device(result, "the Sender")).append(". ");
            if (!result.optBoolean("forwardingEnabled")) {
                text.append("Notification forwarding is Off here. Turn it on. ");
            }
            String issue = result.optString("notificationError");
            if (!issue.isEmpty()) text.append(postingIssue(issue));
            else text.append("Android allows Vox to post forwarded notifications.");
        }
        return text + " Send a test notification from the Sender to check delivery. This check only inspects this device.";
    }

    private static String error(String error, int status) {
        switch (error) {
            case "notification_pair_missing":
                return "No notification device is paired. Choose the other Vox device and approve its pairing request first.";
            case "notification_forwarding_disabled":
                return "Notification forwarding is Off on this device. Turn it on, then send the test again.";
            case "choose_sender_or_receiver":
                return "Choose Sender or Receiver before checking notifications.";
            case "test_ack_malformed":
                return "The Receiver's reply could not be read. Test delivery is unconfirmed. Check the notification history on both devices.";
            case "test_ack_not_durable":
                return "The Receiver did not confirm saving the test. Check its connection and available storage.";
            case "test_ack_event_mismatch":
                return "The Receiver's reply did not match this test. Delivery is unconfirmed. Check the notification history on both devices.";
            case "test_network_or_ack_unavailable":
            case "unavailable":
            case "connection_unavailable":
            case "not_connected":
                return "No confirmed test receipt came back. Check that Vox is connected on both devices and the Receiver is running.";
            case "test_configuration_changed":
                return "Notification settings changed during the test. Check the selected device and role, then send a new test.";
            case "test_queue_full":
                return "The local notification queue is full. Review pending items before sending another test.";
            case "test_event_conflict":
                return "Vox could not create this test record. Reopen Vox before sending another test.";
            case "test_not_accepted":
                return "The Receiver did not accept the test. Check its connection, notification history and available storage.";
            case "receiving_disabled":
                return "Notification receiving is Off on the Receiver. Enable notification forwarding there, then send a new test.";
            case "notification_pair_unauthorized":
                return "The Receiver rejected this device's notification authorization. Verify the selected Vox device and pair the two devices again.";
            case "notification_pair_not_ready":
                return "The notification test is not ready. Check the chosen role, completed device approval, and forwarding switches on both devices.";
            case "private_storage_unavailable":
            case "durable_storage_failed":
                return "Vox could not access its private notification storage. Unlock the device and reopen Vox before checking again.";
            case "receiver_storage_limit":
                return "The Receiver's notification storage is full. Review its retained notification history before checking again.";
            case "notification_service_unavailable":
            case "notification_permission_blocked":
            case "notifications_disabled":
            case "notification_channel_blocked":
                return postingIssue(error);
            default:
                return unconfirmed(status);
        }
    }

    private static String postingIssue(String error) {
        switch (error) {
            case "notification_permission_blocked":
                return "Android's notification permission for Vox is blocked. Allow notifications in Vox's Android app settings.";
            case "notifications_disabled":
                return "Android has disabled Vox notifications. Enable them in Vox's Android app settings.";
            case "notification_channel_blocked":
                return "The Forwarded notifications category is blocked. Enable that category in Vox's Android notification settings.";
            case "notification_service_unavailable":
                return "Android's notification service is unavailable. Reopen Vox and check notification settings.";
            default:
                return "Android posting is unavailable. Check Vox's notification permission and the Forwarded notifications category.";
        }
    }

    private static String device(JSONObject result, String fallback) {
        Object value = result.opt("peerName");
        if (!(value instanceof String)) return fallback;
        String name = ((String) value).replaceAll("[\\p{Cc}\\p{Cf}]", "").trim();
        return name.isEmpty() ? fallback : name.substring(0, Math.min(180, name.length()));
    }

    private static String unconfirmed(int status) {
        return status >= 200 && status < 300
                ? "The test result could not be verified. Check the notification history on both devices."
                : "The notification check could not finish (status " + status + "). Check Vox's connection and notification settings on both devices.";
    }
}

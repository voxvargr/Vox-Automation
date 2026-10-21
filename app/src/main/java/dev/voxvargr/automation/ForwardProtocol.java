package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.UUID;

final class ForwardProtocol {
    static final int VERSION = 1;
    static final int MAX_BYTES = 64 * 1024;
    static final long DELIVERY_MS = 24L * 60 * 60 * 1000;
    static final long RINGING_MS = 60_000;
    static final String PREFIX = "/vox/v1/";
    private ForwardProtocol() { }

    static String credential() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        StringBuilder result = new StringBuilder();
        for (byte value : bytes) result.append(String.format(java.util.Locale.ROOT,
                "%02x", value & 255));
        return result.toString();
    }

    static boolean equalSecret(String expected, String actual) {
        if (expected == null || actual == null) return false;
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    static void validate(JSONObject message, long now) throws Exception {
        if (message.toString().getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new IllegalArgumentException("oversized");
        }
        if (message.getInt("version") != VERSION) throw new IllegalArgumentException("unsupported");
        uuid(message.getString("eventId"));
        uuid(message.getString("sourceInstallationId"));
        uuid(message.getString("destinationInstallationId"));
        uuid(message.getString("instanceId"));
        if (message.getLong("revision") <= 0) throw new IllegalArgumentException("revision");
        long observed = message.getLong("observedMs");
        long expires = message.getLong("expiresMs");
        if (observed <= 0 || observed > now + 5 * 60_000L || expires <= observed
                || expires - observed > DELIVERY_MS) throw new IllegalArgumentException("timestamps");
        if (message.optBoolean("transient") && expires - observed > RINGING_MS) {
            throw new IllegalArgumentException("transient_expiry");
        }
        String kind = message.getString("kind");
        if (!"message".equals(kind) && !"state".equals(kind) && !"remove".equals(kind)
                && !"test".equals(kind)) throw new IllegalArgumentException("kind");
        JSONObject content = message.getJSONObject("content");
        if (content.optString("package").length() > 256
                || content.optString("title").length() > 256
                || content.optString("text").length() > 4096
                || content.optString("expandedText").length() > 4096
                || content.optString("appLabel").length() > 180
                || message.optString("sourceName").length() > 180) {
            throw new IllegalArgumentException("fields");
        }
        JSONArray entries = content.optJSONArray("messages");
        if (entries != null) {
            if (entries.length() > ForwardCapture.MAX_MESSAGES) throw new IllegalArgumentException("messages");
            for (int index = 0; index < entries.length(); index++) {
                JSONObject entry = entries.getJSONObject(index);
                if (entry.getString("messageId").length() > 100
                        || entry.optString("sender").length() > 180
                        || entry.getString("text").length() > 2048) {
                    throw new IllegalArgumentException("message_fields");
                }
            }
        }
    }

    private static void uuid(String value) {
        if (!UUID.fromString(value).toString().equals(value)) {
            throw new IllegalArgumentException("identity");
        }
    }
}

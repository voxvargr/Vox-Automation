package dev.voxvargr.automation;

import android.content.Context;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;

/** One explicit desktop selection for chat and call transcripts; no application credential. */
final class DesktopConnection {
    static final class Selection {
        final String peerId, name;
        Selection(String peerId, String name) { this.peerId = peerId; this.name = name; }
    }
    private final SecureVault vault;
    private final String record;

    DesktopConnection(Context context) { this(context, ""); }
    DesktopConnection(Context context, String suffix) {
        if (suffix == null || !suffix.matches("(?:|-[a-z0-9]{1,20})"))
            throw new IllegalArgumentException("Invalid desktop storage suffix");
        vault = new SecureVault(context);
        record = "desktop-connection" + suffix;
    }

    synchronized Selection selected() throws Exception {
        byte[] bytes = vault.read(record);
        if (bytes == null) return null;
        JSONObject value = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        if (value.optInt("schema") != 1 || !"tailnet".equals(value.optString("auth_mode")))
            throw new IllegalStateException("Desktop selection needs recovery");
        String peer = peerId(value.optString("peer_id"));
        String name = value.optString("name", peer);
        return new Selection(peer, name);
    }

    synchronized void select(String peer, String name) throws Exception {
        peerId(peer);
        if (name == null || name.isBlank()) name = peer;
        name = name.replaceAll("\\p{Cntrl}", " ");
        if (name.length() > 200) name = name.substring(0, 200);
        vault.write(record, new JSONObject().put("schema", 1).put("auth_mode", "tailnet")
                .put("peer_id", peer).put("name", name).toString().getBytes(StandardCharsets.UTF_8));
    }

    static String peerId(String peer) {
        if (peer == null || !peer.matches("[A-Za-z0-9_-]{1,128}"))
            throw new IllegalArgumentException("Invalid Tailscale desktop identity");
        return peer;
    }

    void clearForTest() { vault.delete(record); }
}

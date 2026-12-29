package dev.voxvargr.automation;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Encrypted no-backup connection credentials and durable call queue metadata. */
final class CallTranscriptStore {
    private final SecureVault vault;
    private final String connectionRecord;
    private final String journalRecord;
    private final String diagnosticRecord;
    private final DesktopConnection desktop;
    private boolean diagnosticLoaded;
    private JSONObject diagnosticCache;

    CallTranscriptStore(Context context) {
        this(context, "");
    }

    CallTranscriptStore(Context context, String suffix) {
        if (suffix == null || !suffix.matches("(?:|-[a-z0-9]{1,20})")) {
            throw new IllegalArgumentException("Invalid private record suffix");
        }
        vault = new SecureVault(context);
        desktop = new DesktopConnection(context, suffix);
        connectionRecord = "call-worker-connection" + suffix;
        journalRecord = "call-transcript-journal" + suffix;
        diagnosticRecord = "call-model-diagnostic" + suffix;
    }

    synchronized CallTranscriptProtocol.Connection connection() throws Exception {
        DesktopConnection.Selection selected = desktop.selected();
        if (selected != null) return new CallTranscriptProtocol.Connection(selected.peerId, "");
        byte[] encoded = vault.read(connectionRecord);
        if (encoded == null) return null;
        return CallTranscriptProtocol.parseConnection(encoded);
    }

    synchronized void saveConnection(byte[] encoded) throws Exception {
        CallTranscriptProtocol.parseConnection(encoded);
        vault.write(connectionRecord, encoded);
    }

    synchronized void clearConnection() {
        vault.delete(connectionRecord);
    }

    synchronized JSONObject journal() throws Exception {
        byte[] encoded = vault.read(journalRecord);
        if (encoded == null) return new JSONObject().put("schema", 1).put("jobs", new JSONArray());
        JSONObject value = new JSONObject(new String(encoded, StandardCharsets.UTF_8));
        if (value.optInt("schema") != 1 || value.optJSONArray("jobs") == null) {
            throw new IllegalStateException("Call transcript queue needs recovery");
        }
        return value;
    }

    synchronized void saveJournal(JSONObject journal) throws Exception {
        if (journal.optInt("schema") != 1 || journal.optJSONArray("jobs") == null) {
            throw new IllegalArgumentException("Invalid call transcript queue");
        }
        byte[] encoded = journal.toString().getBytes(StandardCharsets.UTF_8);
        if (encoded.length > 15 * 1024 * 1024) {
            throw new IllegalStateException("Call transcript queue is full");
        }
        vault.write(journalRecord, encoded);
    }

    synchronized void clearJournal() {
        vault.delete(journalRecord);
        vault.delete(diagnosticRecord);
        diagnosticLoaded = true;
        diagnosticCache = null;
    }

    synchronized void saveModelDiagnostic(String peer, String tree, JSONObject report) throws Exception {
        JSONObject diagnostic = LmStudioDiagnostics.validated(report);
        if (diagnostic == null) {
            vault.delete(diagnosticRecord); diagnosticCache = null; diagnosticLoaded = true; return;
        }
        JSONObject saved = new JSONObject().put("peer", peer).put("tree", tree).put("diagnostic", diagnostic);
        vault.write(diagnosticRecord, saved.toString().getBytes(StandardCharsets.UTF_8));
        diagnosticCache = saved;
        diagnosticLoaded = true;
    }

    synchronized String modelDiagnostic(String peer, String tree) throws Exception {
        if (!diagnosticLoaded) {
            byte[] encoded = vault.read(diagnosticRecord);
            diagnosticCache = encoded == null || encoded.length > 8192 ? null
                    : new JSONObject(new String(encoded, StandardCharsets.UTF_8));
            diagnosticLoaded = true;
        }
        JSONObject saved = diagnosticCache;
        if (saved == null) return "";
        if (!peer.equals(saved.optString("peer")) || !tree.equals(saved.optString("tree"))) return "";
        return LmStudioDiagnostics.display(saved.optJSONObject("diagnostic"));
    }

    static JSONObject findByUri(JSONObject journal, String uri) {
        JSONArray jobs = journal.optJSONArray("jobs");
        if (jobs == null) return null;
        for (int i = 0; i < jobs.length(); i++) {
            JSONObject row = jobs.optJSONObject(i);
            if (row != null && uri.equals(row.optString("uri"))) return row;
        }
        return null;
    }

    static JSONObject source(JSONObject journal, String uri, String name) throws Exception {
        JSONObject found = findByUri(journal, uri);
        if (found != null) return found;
        JSONArray jobs = journal.getJSONArray("jobs");
        if (jobs.length() >= CallTranscriptProtocol.MAX_DIRECTORY_ENTRIES) {
            throw new IllegalStateException("Call transcript queue reached its safe limit");
        }
        JSONObject row = new JSONObject()
                .put("uri", uri)
                .put("source_id", UUID.randomUUID().toString())
                .put("name", name)
                .put("state", "discovered")
                .put("updated_ms", System.currentTimeMillis());
        jobs.put(row);
        return row;
    }
}

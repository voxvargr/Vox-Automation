package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.UUID;

/** Bounded chat wire values; remote text never selects a peer, profile path or command. */
final class AiChatProtocol {
    static final int PORT = 8767;
    static final int MAX_ATTACHMENTS = 4;
    static final long MAX_FILE = 25L * 1024 * 1024;
    static final long MAX_TOTAL = 50L * 1024 * 1024;
    static final int MAX_MESSAGE = 16_000;
    static final int MAX_SYSTEM_PROMPT = 2_000;
    static final int MAX_JSON = 1024 * 1024;
    static final String BASE = "/voxchat/v1";
    static final String DEFAULT_MODEL = "gpt-oss-20b-64k";

    static final class Connection {
        final String peerId;
        final String token;
        Connection(String peer, String credential) { peerId = peer; token = credential; }
        boolean tailnet() { return token.isEmpty(); }
        String authorization() { return tailnet() ? "" : "Bearer " + token; }
        JSONObject json() throws Exception {
            return new JSONObject().put("kind", "vox-chat").put("schema", 1)
                    .put("peer_id", peerId).put("port", PORT).put("token", token);
        }
    }

    static Connection connection(byte[] bytes) throws Exception {
        if (bytes == null || bytes.length == 0 || bytes.length > 16 * 1024)
            throw new IllegalArgumentException("Connection file exceeds its limit");
        JSONObject json = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        String peer = json.optString("peer_id"), token = json.optString("token");
        if (!"vox-chat".equals(json.optString("kind")) || json.optInt("schema") != 1
                || json.optInt("port") != PORT || !peer.matches("[A-Za-z0-9_-]{1,128}")
                || !token.matches("[A-Za-z0-9_-]{32,256}"))
            throw new IllegalArgumentException("This is not a valid Vox chat connection file");
        return new Connection(peer, token);
    }

    static boolean uuid(String value) {
        if (value == null || !value.matches("[a-f0-9]{8}-[a-f0-9]{4}-[1-8][a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}")) return false;
        try { return UUID.fromString(value).toString().equals(value); }
        catch (IllegalArgumentException failure) { return false; }
    }

    static String id() { return UUID.randomUUID().toString(); }

    static String preset(String value) {
        return "dnd".equals(value) ? value : "general";
    }

    static String editionLabel(String value) {
        return "3.5e".equals(value) ? "D&D 3.5e" : "5e-2014".equals(value) ? "D&D 5e (2014)"
                : "5e-2024".equals(value) ? "Revised D&D 5e (2024)" : "Choose a primary edition in your message";
    }

    static String systemPrompt(String value) {
        if (value == null || value.codePointCount(0, value.length()) > MAX_SYSTEM_PROMPT
                || value.indexOf('\0') >= 0 || value.getBytes(StandardCharsets.UTF_8).length > 8_000)
            throw new IllegalArgumentException("Chat instructions must be at most 2,000 characters and contain no null characters.");
        return value;
    }

    static boolean webAfterPresetSelection(int previous, int selected, boolean current) {
        return previous == selected && current;
    }

    static String preferredModel(String value) {
        return value == null || value.isEmpty() || "gpt-oss-20b".equals(value) ? DEFAULT_MODEL : value;
    }

    static JSONArray publicModels(JSONArray catalog) {
        java.util.Map<String, JSONObject> choices = new java.util.LinkedHashMap<>();
        java.util.Set<String> hidden = java.util.Set.of("reasoning", "reasoning-small", "email", "qwen-local", "vision",
                "qwen3-4b-instruct-2507", "title-generation", "auxiliary", "mnemonic-summary");
        if (catalog != null) for (int i = 0; i < catalog.length(); i++) {
            JSONObject item = catalog.optJSONObject(i);
            if (item == null) continue;
            String id = item.optString("id"), lower = id.toLowerCase(Locale.ROOT);
            if (id.isEmpty() || hidden.contains(id) || lower.contains("embedding") || lower.contains("embed-text")
                    || item.optBoolean("internal") || (item.has("user_visible") && !item.optBoolean("user_visible"))) continue;
            String family = id.replaceFirst("-\\d+[kK]$", "");
            JSONObject previous = choices.get(family);
            if (previous == null || id.equals(family + "-64k")
                    || (id.equals(family) && !previous.optString("id").equals(family + "-64k"))) choices.put(family, item);
        }
        java.util.List<JSONObject> sorted = new java.util.ArrayList<>(choices.values());
        sorted.sort((a, b) -> a.optString("id").equals(DEFAULT_MODEL) ? (b.optString("id").equals(DEFAULT_MODEL) ? 0 : -1)
                : b.optString("id").equals(DEFAULT_MODEL) ? 1 : a.optString("id").compareToIgnoreCase(b.optString("id")));
        JSONArray result = new JSONArray();
        for (JSONObject item : sorted) result.put(item);
        return result;
    }

    /** Lazy settings migration only: never rewrite messages, runs or an immutable retry body. */
    static void normalizeChatSettings(JSONObject state) throws Exception {
        String remembered = preferredModel(state.optString("general_model", state.optString("model", DEFAULT_MODEL)));
        String category = preset(state.optString("preset"));
        state.put("general_model", remembered).put("preset", category).put("chat_settings_schema", 1);
        state.put("model", "dnd".equals(category) ? DEFAULT_MODEL : remembered);
    }

    static void applyChatSelection(JSONObject state, String category, String model) throws Exception {
        String previous = preset(state.optString("preset"));
        normalizeChatSettings(state);
        category = preset(category);
        if (!"dnd".equals(category) && !"dnd".equals(previous))
            state.put("general_model", preferredModel(model));
        state.put("preset", category);
        state.put("model", "dnd".equals(category) ? DEFAULT_MODEL : state.getString("general_model"));
    }

    static void checkAttachmentBudget(int existingCount, long existingBytes, long addedBytes) {
        if (existingCount < 0 || existingCount >= MAX_ATTACHMENTS || existingBytes < 0
                || addedBytes <= 0 || addedBytes > MAX_FILE || existingBytes > MAX_TOTAL - addedBytes)
            throw new IllegalArgumentException("Up to 4 attachments, 25 MiB each and 50 MiB total are allowed");
    }

    /** Enforce unknown/untrusted provider size while reading, before writing the excess. */
    static long copyBounded(InputStream input, OutputStream output, long limit) throws Exception {
        if (limit < 0) throw new IllegalArgumentException("Invalid byte limit");
        byte[] buffer = new byte[32 * 1024];
        long count = 0;
        int got;
        while ((got = input.read(buffer)) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Read cancelled");
            if (got > limit - count) throw new IOException("Attachment exceeds its byte limit");
            output.write(buffer, 0, got);
            count += got;
        }
        return count;
    }

    static String hash(InputStream input) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[32 * 1024];
        int got;
        while ((got = input.read(buffer)) != -1) digest.update(buffer, 0, got);
        StringBuilder result = new StringBuilder();
        for (byte item : digest.digest()) result.append(String.format(Locale.ROOT, "%02x", item & 255));
        return result.toString();
    }

    static boolean terminal(String status) {
        return "completed".equals(status) || "failed".equals(status) || "interrupted".equals(status)
                || "cancelled".equals(status);
    }

    static String modelLabel(JSONArray catalog, String id) {
        if (catalog != null) for (int i = 0; i < catalog.length(); i++) {
            JSONObject item = catalog.optJSONObject(i);
            if (item != null && id.equals(item.optString("id"))) return modelLabel(item);
        }
        return id + " · size unknown";
    }

    static String modelLabel(JSONObject item) {
        Object raw = item.opt("size_bytes");
        long bytes = raw instanceof Long || raw instanceof Integer ? ((Number) raw).longValue() : -1;
        String size = "size unknown";
        if (bytes > 0 && bytes <= 1024L * 1024 * 1024 * 1024) {
            if (bytes >= 1024L * 1024 * 1024) size = String.format(Locale.ROOT, "%.1f GiB download", bytes / (1024d * 1024 * 1024));
            else if (bytes >= 1024L * 1024) size = String.format(Locale.ROOT, "%.1f MiB download", bytes / (1024d * 1024));
            else size = bytes + " bytes download";
        }
        return item.optString("id") + " · " + size;
    }

    static JSONObject snapshot(JSONObject value, String expectedRun, String expectedSession) throws Exception {
        JSONObject run = value.optJSONObject("run");
        if (run == null) run = value;
        String status = run.optString("status");
        if (!uuid(expectedRun) || !expectedRun.equals(run.optString("id"))
                || !expectedSession.equals(run.optString("session_id"))
                || !(terminal(status) || "queued".equals(status) || "running".equals(status) || "stopping".equals(status)
                    || "resource_busy".equals(status))
                || run.optLong("seq", -1) < 0 || run.optString("text").length() > MAX_JSON)
            throw new IOException("Chat response does not match this conversation");
        JSONObject report = LmStudioDiagnostics.validated(run.optJSONObject("diagnostic"));
        if (report == null) run.remove("diagnostic");
        else run.put("diagnostic", report);
        return run;
    }

    interface SnapshotListener { void snapshot(JSONObject value) throws Exception; }

    /** A record may span arbitrary TCP/UTF-8 chunks. Only complete snapshot events are accepted. */
    static void readEvents(InputStream stream, SnapshotListener listener) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
        String event = "", eventId = "";
        StringBuilder data = new StringBuilder();
        long consumed = 0;
        while (true) {
            String line = boundedLine(reader);
            if (line == null) return; // A final incomplete event is not evidence of completion.
            consumed += line.length() + 1L;
            if (consumed > 32L * 1024 * 1024) throw new IOException("Chat event stream reached its limit");
            if (line.isEmpty()) {
                if ("snapshot".equals(event) && data.length() > 0) {
                    JSONObject value = new JSONObject(data.toString());
                    if (!eventId.isEmpty() && !eventId.equals(Long.toString(value.optLong("seq", -1))))
                        throw new IOException("Chat event sequence mismatch");
                    listener.snapshot(value);
                }
                event = ""; eventId = ""; data.setLength(0);
                continue;
            }
            if (line.charAt(0) == ':') continue;
            int colon = line.indexOf(':');
            String field = colon < 0 ? line : line.substring(0, colon);
            String content = colon < 0 ? "" : line.substring(colon + 1);
            if (content.startsWith(" ")) content = content.substring(1);
            if ("event".equals(field)) event = content;
            else if ("id".equals(field)) eventId = content;
            else if ("data".equals(field)) {
                if (data.length() > 0) data.append('\n');
                if (content.length() > MAX_JSON - data.length()) throw new IOException("Chat event exceeds its limit");
                data.append(content);
            }
        }
    }

    private static String boundedLine(BufferedReader input) throws IOException {
        StringBuilder line = new StringBuilder();
        int next;
        while ((next = input.read()) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Subscription cancelled");
            if (next == '\n') return line.length() > 0 && line.charAt(line.length() - 1) == '\r'
                    ? line.substring(0, line.length() - 1) : line.toString();
            if (line.length() >= MAX_JSON) throw new IOException("Chat event line exceeds its limit");
            line.append((char) next);
        }
        return null;
    }

    static JSONArray removeAt(JSONArray values, int index) {
        JSONArray result = new JSONArray();
        for (int i = 0; i < values.length(); i++) if (i != index) result.put(values.opt(i));
        return result;
    }

    private AiChatProtocol() { }
}

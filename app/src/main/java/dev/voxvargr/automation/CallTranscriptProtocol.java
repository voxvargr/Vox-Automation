package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** Pure validation and naming rules shared by the UI, queue, and tests. */
final class CallTranscriptProtocol {
    static final int PORT = 8766;
    static final long MAX_AUDIO_BYTES = 512L * 1024L * 1024L;
    static final long MAX_RESULT_BYTES = 16L * 1024L * 1024L;
    static final int MAX_DIRECTORY_ENTRIES = 5000;
    static final int SCHEMA = 1;
    static final String CONNECTION_KIND = "vox-call-worker-connection";
    static final String RESULT_KIND = "vox-call-transcript";
    static final String FAILURE_KIND = "vox-call-transcript-failure";
    static final int MAX_PROCESSING_ATTEMPTS = 3;
    private static final Set<String> AUDIO_EXTENSIONS = new HashSet<>(Arrays.asList(
            "wav", "flac", "m4a", "mp3", "ogg", "oga", "opus", "aac", "amr", "mp4"
    ));

    enum AudioEligibility {
        UNSUPPORTED,
        SIZE_UNAVAILABLE,
        EMPTY,
        TOO_LARGE,
        ELIGIBLE
    }

    static final class Connection {
        final String peerId;
        final String token;

        Connection(String peerId, String token) {
            this.peerId = peerId;
            this.token = token;
        }
        boolean tailnet() { return token.isEmpty(); }
        String authorization() { return tailnet() ? "" : "Bearer " + token; }
    }

    private CallTranscriptProtocol() { }

    static boolean belongsToDesktop(JSONObject row, String peer) {
        String owner = row.optString("worker_peer_id");
        return owner.isEmpty() || owner.equals(peer);
    }

    static Connection parseConnection(byte[] encoded) throws Exception {
        if (encoded == null || encoded.length == 0 || encoded.length > 64 * 1024) {
            throw new IllegalArgumentException("Desktop connection file is empty or too large");
        }
        String decoded = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(encoded)).toString();
        JSONObject value = new JSONObject(decoded);
        Set<String> allowed = new HashSet<>(Arrays.asList("kind", "schema", "peer_id", "port", "token"));
        java.util.Iterator<String> keys = value.keys();
        while (keys.hasNext()) {
            if (!allowed.contains(keys.next())) {
                throw new IllegalArgumentException("Desktop connection file contains an unsupported field");
            }
        }
        if (!CONNECTION_KIND.equals(value.optString("kind")) || value.optInt("schema") != SCHEMA
                || value.optInt("port") != PORT) {
            throw new IllegalArgumentException("This is not a supported Vox call worker connection file");
        }
        String peer = value.optString("peer_id");
        String token = value.optString("token");
        if (!peer.matches("[A-Za-z0-9_-]{3,256}") || containsControl(peer)
                || !token.matches("[A-Za-z0-9._~-]{24,512}")) {
            throw new IllegalArgumentException("Desktop connection identity or token is invalid");
        }
        return new Connection(peer, token);
    }

    static boolean isAudio(String name) {
        if (name == null) return false;
        int dot = name.lastIndexOf('.');
        return dot > 0 && dot + 1 < name.length()
                && AUDIO_EXTENSIONS.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    static AudioEligibility audioEligibility(String name, long size) {
        if (!isAudio(name)) return AudioEligibility.UNSUPPORTED;
        if (size < 0) return AudioEligibility.SIZE_UNAVAILABLE;
        if (size == 0) return AudioEligibility.EMPTY;
        if (size > MAX_AUDIO_BYTES) return AudioEligibility.TOO_LARGE;
        return AudioEligibility.ELIGIBLE;
    }

    static String stem(String name) {
        if (!isAudio(name)) throw new IllegalArgumentException("Unsupported recording name");
        return name.substring(0, name.lastIndexOf('.'));
    }

    static String normalizedName(String name) {
        return Normalizer.normalize(name == null ? "" : name, Normalizer.Form.NFC)
                .toLowerCase(Locale.ROOT);
    }

    static String jobId(String sourceId, String audioSha256) throws Exception {
        UUID.fromString(sourceId);
        requireHash(audioSha256);
        return hex(MessageDigest.getInstance("SHA-256").digest(
                (sourceId + "\n" + audioSha256).getBytes(StandardCharsets.UTF_8)));
    }

    static JSONObject uploadMetadata(JSONObject row) throws Exception {
        String sourceId = row.getString("source_id");
        String hash = row.getString("audio_sha256");
        String expected = jobId(sourceId, hash);
        if (!expected.equals(row.getString("job_id"))) {
            throw new IllegalArgumentException("Call job identity is inconsistent");
        }
        return new JSONObject()
                .put("schema", SCHEMA)
                .put("job_id", expected)
                .put("source_id", sourceId)
                .put("original_name", safeOriginalName(row.getString("name")))
                .put("audio_sha256", hash)
                .put("size", row.getLong("size"))
                .put("language", "en");
    }

    static void validateResult(JSONObject result, JSONObject row) throws Exception {
        if (!RESULT_KIND.equals(result.optString("kind")) || result.optInt("schema") != SCHEMA
                || !row.getString("job_id").equals(result.optString("job_id"))
                || !row.getString("source_id").equals(result.optString("source_id"))
                || !row.getString("audio_sha256").equals(result.optString("audio_sha256"))
                || !row.getString("name").equals(result.optString("original_name"))
                || !"en".equals(result.optString("language"))) {
            throw new IllegalArgumentException("Returned transcript identity does not match the recording");
        }
        String summary = result.optString("summary");
        if (summary.length() > 1_000_000 || containsNul(summary)) {
            throw new IllegalArgumentException("Returned summary is invalid");
        }
        JSONArray segments = result.optJSONArray("segments");
        if (segments == null || segments.length() > 100_000) {
            throw new IllegalArgumentException("Returned transcript segments are invalid");
        }
        long previousStart = -1;
        for (int i = 0; i < segments.length(); i++) {
            JSONObject segment = segments.optJSONObject(i);
            if (segment == null) throw new IllegalArgumentException("Returned transcript segment is invalid");
            long start = segment.optLong("start_ms", -1);
            long end = segment.optLong("end_ms", -1);
            String speaker = segment.optString("speaker");
            String text = segment.optString("text");
            if (start < 0 || end < start || start < previousStart || speaker.isEmpty()
                    || speaker.length() > 100 || text.isEmpty() || text.length() > 1_000_000
                    || containsNul(speaker) || containsNul(text)) {
                throw new IllegalArgumentException("Returned transcript segment is invalid");
            }
            previousStart = start;
        }
        boundedStringArray(result.optJSONArray("warnings"), 1000, 10_000);
        JSONObject models = result.optJSONObject("models");
        if (models != null && models.toString().length() > 256 * 1024) {
            throw new IllegalArgumentException("Returned model provenance is too large");
        }
    }

    static boolean isTerminalFailure(JSONObject job) {
        if (job == null || !"failed".equals(job.optString("state"))
                || !Boolean.TRUE.equals(job.opt("terminal"))
                || !isExactInteger(job.opt("max_attempts"), MAX_PROCESSING_ATTEMPTS)) return false;
        Object attemptsValue = job.opt("attempts");
        if (!(attemptsValue instanceof Number)) return false;
        Number attemptsNumber = (Number) attemptsValue;
        int attempts = attemptsNumber.intValue();
        return attemptsNumber.doubleValue() == attempts
                && attempts >= 0 && attempts <= MAX_PROCESSING_ATTEMPTS;
    }

    static boolean processingRetriesExhausted(JSONObject job) {
        return isTerminalFailure(job)
                && job.optInt("attempts", -1) >= MAX_PROCESSING_ATTEMPTS;
    }

    static JSONObject failureMarker(JSONObject row, JSONObject job, long failedAtMs) throws Exception {
        if (!isTerminalFailure(job)
                || job.optInt("schema") != SCHEMA
                || !"vox-call-job".equals(job.optString("kind"))
                || !row.getString("job_id").equals(job.optString("job_id"))
                || !row.getString("source_id").equals(job.optString("source_id"))
                || !row.getString("audio_sha256").equals(job.optString("audio_sha256"))
                || !row.getString("name").equals(job.optString("original_name"))
                || failedAtMs <= 0) {
            throw new IllegalArgumentException("Desktop failure identity or retry count is invalid");
        }
        String error = job.optString("error", "processing_failed");
        if (!error.matches("[a-z][a-z0-9_]{0,63}")) error = "processing_failed";
        JSONObject marker = new JSONObject()
                .put("kind", FAILURE_KIND)
                .put("schema", SCHEMA)
                .put("job_id", row.getString("job_id"))
                .put("source_id", row.getString("source_id"))
                .put("original_name", safeOriginalName(row.getString("name")))
                .put("audio_sha256", requireHash(row.getString("audio_sha256")))
                .put("attempts", job.getInt("attempts"))
                .put("max_attempts", job.getInt("max_attempts"))
                .put("error", error)
                .put("failed_at_ms", failedAtMs);
        JSONObject diagnostic = LmStudioDiagnostics.validated(job.optJSONObject("diagnostic"));
        if (diagnostic != null) marker.put("diagnostic", diagnostic);
        return marker;
    }

    static void validateText(byte[] bytes, String originalName) throws Exception {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_RESULT_BYTES) {
            throw new IllegalArgumentException("Returned text transcript is empty or too large");
        }
        java.nio.charset.CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
        String value = decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        if (containsNul(value)) throw new IllegalArgumentException("Returned text transcript is invalid");
        int newline = value.indexOf('\n');
        String first = newline < 0 ? value : value.substring(0, newline);
        if (first.endsWith("\r")) first = first.substring(0, first.length() - 1);
        if (!safeOriginalName(originalName).equals(first)) {
            throw new IllegalArgumentException("Returned text transcript is missing the recording filename heading");
        }
    }

    static String requireHash(String hash) {
        if (hash == null || !hash.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("Invalid SHA-256 value");
        }
        return hash;
    }

    static String safeOriginalName(String name) {
        if (name == null || name.isEmpty()
                || name.getBytes(StandardCharsets.UTF_8).length > 255 || containsControl(name)
                || name.contains("/") || name.contains("\\") || ".".equals(name) || "..".equals(name)) {
            throw new IllegalArgumentException("Invalid recording filename");
        }
        return name;
    }

    static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) out.append(String.format(Locale.ROOT, "%02x", value & 255));
        return out.toString();
    }

    private static boolean isExactInteger(Object value, int expected) {
        if (!(value instanceof Number)) return false;
        Number number = (Number) value;
        return number.intValue() == expected && number.doubleValue() == expected;
    }

    private static boolean containsControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7f) return true;
        }
        return false;
    }

    private static boolean containsNul(String value) {
        return value.indexOf('\0') >= 0;
    }

    private static void boundedStringArray(JSONArray values, int count, int each) {
        if (values == null) return;
        if (values.length() > count) throw new IllegalArgumentException("Returned warnings are too large");
        for (int i = 0; i < values.length(); i++) {
            Object value = values.opt(i);
            if (!(value instanceof String) || ((String) value).length() > each
                    || containsNul((String) value)) {
                throw new IllegalArgumentException("Returned warning is invalid");
            }
        }
    }
}

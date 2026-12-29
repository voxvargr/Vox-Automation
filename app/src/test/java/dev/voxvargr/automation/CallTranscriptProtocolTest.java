package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class CallTranscriptProtocolTest {
    private static final String SOURCE = "123e4567-e89b-12d3-a456-426614174000";
    private static final String HASH = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

    @Test public void selectingAnotherDesktopLeavesQueuedOwnershipIntact() throws Exception {
        JSONObject row = new JSONObject().put("worker_peer_id", "n-original-desktop")
                .put("state", "saved_ack_pending").put("job_id", HASH);
        String before = row.toString();
        assertFalse(CallTranscriptProtocol.belongsToDesktop(row, "n-other-desktop"));
        assertEquals(before, row.toString());
        assertTrue(CallTranscriptProtocol.belongsToDesktop(row, "n-original-desktop"));
        assertTrue(CallTranscriptProtocol.belongsToDesktop(new JSONObject(), "n-original-desktop"));
        CallTranscriptProtocol.Connection selected = new CallTranscriptProtocol.Connection("n-original-desktop", "");
        assertTrue(selected.tailnet()); assertEquals("", selected.authorization());
    }

    @Test public void recognizesOnlyBoundedRecordingExtensions() {
        assertTrue(CallTranscriptProtocol.isAudio("Call 01.M4A"));
        assertTrue(CallTranscriptProtocol.isAudio("call.ogg"));
        assertTrue(CallTranscriptProtocol.isAudio("call.oga"));
        assertTrue(CallTranscriptProtocol.isAudio("call.opus"));
        assertFalse(CallTranscriptProtocol.isAudio("call.txt"));
        assertFalse(CallTranscriptProtocol.isAudio(".wav"));
        assertEquals("Call 01", CallTranscriptProtocol.stem("Call 01.M4A"));
        assertEquals("call", CallTranscriptProtocol.stem("call.ogg"));
        assertEquals("call", CallTranscriptProtocol.stem("call.oga"));
        assertEquals("call", CallTranscriptProtocol.stem("call.opus"));
    }

    @Test public void classifiesAudioSizeWithoutTreatingUnknownAsSafe() {
        assertEquals(CallTranscriptProtocol.AudioEligibility.UNSUPPORTED,
                CallTranscriptProtocol.audioEligibility("call.json", 1024));
        assertEquals(CallTranscriptProtocol.AudioEligibility.SIZE_UNAVAILABLE,
                CallTranscriptProtocol.audioEligibility("call.oga", -1));
        assertEquals(CallTranscriptProtocol.AudioEligibility.EMPTY,
                CallTranscriptProtocol.audioEligibility("call.opus", 0));
        assertEquals(CallTranscriptProtocol.AudioEligibility.ELIGIBLE,
                CallTranscriptProtocol.audioEligibility("call.ogg", 1));
        assertEquals(CallTranscriptProtocol.AudioEligibility.ELIGIBLE,
                CallTranscriptProtocol.audioEligibility(
                        "call.oga", CallTranscriptProtocol.MAX_AUDIO_BYTES));
        assertEquals(CallTranscriptProtocol.AudioEligibility.TOO_LARGE,
                CallTranscriptProtocol.audioEligibility(
                        "call.opus", CallTranscriptProtocol.MAX_AUDIO_BYTES + 1));
    }

    @Test public void deterministicJobIdMatchesFrozenContract() throws Exception {
        assertEquals("3f8dd542d88ec7ea71989076ba52786a9c1d3f5537eb56d69fc09d1db6be866f",
                CallTranscriptProtocol.jobId(SOURCE, HASH));
    }

    @Test public void connectionImportAcceptsOnlyExactPinnedShape() throws Exception {
        String token = "abcdefghijklmnopqrstuvwxyzABCDEF0123456789-_";
        JSONObject encoded = new JSONObject().put("kind", "vox-call-worker-connection")
                .put("schema", 1).put("peer_id", "n1234567890abc")
                .put("port", 8766).put("token", token);
        CallTranscriptProtocol.Connection parsed = CallTranscriptProtocol.parseConnection(
                encoded.toString().getBytes(StandardCharsets.UTF_8));
        assertEquals("n1234567890abc", parsed.peerId);
        assertEquals(token, parsed.token);

        encoded.put("port", 443);
        assertThrows(IllegalArgumentException.class, () -> CallTranscriptProtocol.parseConnection(
                encoded.toString().getBytes(StandardCharsets.UTF_8)));
        encoded.put("port", 8766).put("target", "arbitrary.example");
        assertThrows(IllegalArgumentException.class, () -> CallTranscriptProtocol.parseConnection(
                encoded.toString().getBytes(StandardCharsets.UTF_8)));
    }

    @Test public void resultIdentityAndSegmentsAreStrict() throws Exception {
        String job = CallTranscriptProtocol.jobId(SOURCE, HASH);
        JSONObject row = new JSONObject().put("job_id", job).put("source_id", SOURCE)
                .put("audio_sha256", HASH).put("name", "call.m4a");
        JSONObject result = new JSONObject().put("kind", "vox-call-transcript")
                .put("schema", 1).put("job_id", job).put("source_id", SOURCE)
                .put("audio_sha256", HASH).put("original_name", "call.m4a")
                .put("language", "en").put("summary", "A useful summary")
                .put("segments", new JSONArray().put(new JSONObject()
                        .put("start_ms", 0).put("end_ms", 1200)
                        .put("speaker", "Unknown speaker").put("text", "Hello")))
                .put("warnings", new JSONArray()).put("models", new JSONObject());
        CallTranscriptProtocol.validateResult(result, row);
        result.getJSONArray("segments").getJSONObject(0).put("start_ms", -1);
        assertThrows(IllegalArgumentException.class,
                () -> CallTranscriptProtocol.validateResult(result, row));
    }

    @Test public void textRequiresExactFilenameHeadingAndUtf8() throws Exception {
        CallTranscriptProtocol.validateText(
                "call.m4a\n\nDetailed call summary\n".getBytes(StandardCharsets.UTF_8), "call.m4a");
        assertThrows(IllegalArgumentException.class, () -> CallTranscriptProtocol.validateText(
                "other.m4a\nsummary".getBytes(StandardCharsets.UTF_8), "call.m4a"));
        assertThrows(Exception.class, () -> CallTranscriptProtocol.validateText(
                new byte[] {(byte) 0xc3, (byte) 0x28}, "call.m4a"));
    }

    @Test public void uploadMetadataBindsEveryIdentityField() throws Exception {
        String job = CallTranscriptProtocol.jobId(SOURCE, HASH);
        JSONObject row = new JSONObject().put("job_id", job).put("source_id", SOURCE)
                .put("audio_sha256", HASH).put("name", "call.m4a").put("size", 1234);
        JSONObject metadata = CallTranscriptProtocol.uploadMetadata(row);
        assertEquals(job, metadata.getString("job_id"));
        assertEquals(1234, metadata.getLong("size"));
        row.put("job_id", HASH);
        assertThrows(IllegalArgumentException.class,
                () -> CallTranscriptProtocol.uploadMetadata(row));
    }

    @Test public void terminalFailureRequiresExplicitFlagAndWritesOnlyGenericError() throws Exception {
        String jobId = CallTranscriptProtocol.jobId(SOURCE, HASH);
        JSONObject row = new JSONObject().put("job_id", jobId).put("source_id", SOURCE)
                .put("audio_sha256", HASH).put("name", "call.oga");
        JSONObject job = new JSONObject().put("kind", "vox-call-job").put("schema", 1)
                .put("job_id", jobId).put("source_id", SOURCE).put("audio_sha256", HASH)
                .put("original_name", "call.oga").put("state", "failed")
                .put("attempts", 2).put("max_attempts", 3).put("terminal", false)
                .put("error", "transcription_failed");
        assertFalse(CallTranscriptProtocol.isTerminalFailure(job));
        assertThrows(IllegalArgumentException.class,
                () -> CallTranscriptProtocol.failureMarker(row, job, 1234));

        job.put("terminal", true);
        assertTrue(CallTranscriptProtocol.isTerminalFailure(job));
        assertFalse(CallTranscriptProtocol.processingRetriesExhausted(job));
        JSONObject integrityMarker = CallTranscriptProtocol.failureMarker(row, job, 1234);
        assertEquals(2, integrityMarker.getInt("attempts"));

        job.put("attempts", 3);
        assertTrue(CallTranscriptProtocol.isTerminalFailure(job));
        assertTrue(CallTranscriptProtocol.processingRetriesExhausted(job));
        JSONObject marker = CallTranscriptProtocol.failureMarker(row, job, 1234);
        assertEquals("vox-call-transcript-failure", marker.getString("kind"));
        assertEquals(3, marker.getInt("attempts"));
        assertEquals(3, marker.getInt("max_attempts"));
        assertEquals("transcription_failed", marker.getString("error"));
        assertEquals("call.oga", marker.getString("original_name"));

        job.put("diagnostic", LmStudioDiagnosticsTest.report().put("raw_log", "not exported"));
        JSONObject diagnostic = CallTranscriptProtocol.failureMarker(row, job, 1234).getJSONObject("diagnostic");
        assertEquals("model_load_failed", diagnostic.getString("code"));
        assertFalse(diagnostic.has("raw_log"));
        job.getJSONObject("diagnostic").put("message", "invalid\nlog");
        assertFalse(CallTranscriptProtocol.failureMarker(row, job, 1234).has("diagnostic"));

        job.put("error", "private path C:\\Users\\name\\recording.oga");
        assertEquals("processing_failed",
                CallTranscriptProtocol.failureMarker(row, job, 1234).getString("error"));
        job.remove("max_attempts");
        assertFalse(CallTranscriptProtocol.isTerminalFailure(job));
    }

    @Test public void filenameLimitMatchesWorkerUtf8Boundary() {
        CallTranscriptProtocol.safeOriginalName("a".repeat(251) + ".wav");
        assertThrows(IllegalArgumentException.class,
                () -> CallTranscriptProtocol.safeOriginalName("é".repeat(126) + ".wav"));
    }
}

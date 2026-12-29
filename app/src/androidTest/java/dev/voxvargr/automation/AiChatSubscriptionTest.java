package dev.voxvargr.automation;

import android.content.Context;
import android.os.ParcelFileDescriptor;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/** Real descriptor pipes and manager threads reproduce EOF after a complete server snapshot. */
@RunWith(AndroidJUnit4.class)
public final class AiChatSubscriptionTest {
    @Test public void completedSnapshotSurvivesNormalPipeEof() throws Exception {
        exercise("-chatsseeof", true, false);
    }

    @Test public void completedSnapshotSurvivesPipeCloseErrorAndFailedNativeEnvelope() throws Exception {
        exercise("-chatsseerror", true, true);
    }

    @Test public void nonterminalSnapshotStillReportsUnexpectedNormalEof() throws Exception {
        exercise("-chatliveeof", false, false);
    }

    @Test public void nonterminalSnapshotStillReportsPipeAndNativeFailure() throws Exception {
        exercise("-chatliveerror", false, true);
    }

    private void exercise(String suffix, boolean terminal, boolean closeError) throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AiChatStore store = new AiChatStore(context, suffix); store.clearForTest();
        StreamTransport transport = new StreamTransport(terminal, closeError);
        AiChatManager manager = new AiChatManager(context, store, transport);
        List<String> statuses = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch ready = new CountDownLatch(1);
        AiChatManager.Listener listener = (state, status) -> {
            statuses.add(status);
            if (status.startsWith("Connected")) ready.countDown();
        };
        try {
            store.saveConnection(new JSONObject().put("kind", "vox-chat").put("schema", 1).put("peer_id", "n-test-pc")
                    .put("port", 8767).put("token", "t".repeat(43)).toString().getBytes(StandardCharsets.UTF_8));
            manager.foreground(listener); assertTrue("initial connection", ready.await(10, TimeUnit.SECONDS));
            manager.draft("synthetic stream fixture", "general", "fixture-model", "fixture-vision", false);
            manager.send(); assertTrue("event stream started", transport.eventsStarted.await(10, TimeUnit.SECONDS));
            manager.awaitSubscriptionsForTest();
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            JSONObject saved = store.state(); JSONObject run = saved.getJSONObject("run");
            assertEquals(terminal ? "completed" : "running", run.getString("status"));
            assertEquals(terminal ? "Fixture answer 雪" : "Partial answer 雪", run.getString("text"));
            String last = statuses.get(statuses.size() - 1);
            if (terminal) {
                assertEquals("completed · done", last);
                for (String status : statuses) assertFalse("false stream warning: " + status, status.startsWith("Live updates"));
                assertNull(saved.optJSONObject("submission"));
                JSONArray history = saved.getJSONArray("messages");
                assertEquals("Fixture answer 雪", history.getJSONObject(history.length() - 1).getString("content"));
            } else {
                assertTrue("live interruption was hidden: " + last, last.startsWith("Live updates"));
                assertTrue(saved.optBoolean("submission_accepted"));
            }
        } finally { manager.closeForTest(); store.clearForTest(); }
    }

    private static final class StreamTransport implements AiChatManager.Transport {
        final boolean terminal, closeError;
        final CountDownLatch eventsStarted = new CountDownLatch(1);
        JSONObject queued;
        StreamTransport(boolean terminal, boolean closeError) { this.terminal = terminal; this.closeError = closeError; }
        public boolean ready() { return true; }
        public void acquire(String lease) { }
        public void release(String lease) { }
        public void cancel(String id) { }
        public String request(String encoded, int fd) throws Exception {
            JSONObject request = new JSONObject(encoded); String path = request.getString("path");
            if (path.endsWith("/health")) return envelope(true, 200, new JSONObject().put("kind", "vox-chat").put("schema", 1));
            if (path.endsWith("/models")) return envelope(true, 200, new JSONObject().put("models", new JSONArray()));
            if (path.endsWith("/sessions") && "GET".equals(request.getString("method"))) return envelope(true, 200, new JSONObject().put("sessions", new JSONArray()));
            if (path.endsWith("/sessions")) return envelope(true, 200, new JSONObject().put("session", new JSONObject(request.getString("body"))));
            if (path.contains("/sessions/")) return envelope(true, 404, new JSONObject());
            if (path.endsWith("/runs")) {
                JSONObject body = new JSONObject(request.getString("body"));
                queued = new JSONObject().put("id", body.getString("id")).put("session_id", body.getString("session_id"))
                        .put("status", "queued").put("phase", "waiting").put("text", "").put("seq", 0).put("sources", new JSONArray());
                return envelope(true, 200, new JSONObject().put("run", queued));
            }
            if (path.contains("/events?")) {
                eventsStarted.countDown();
                JSONObject snapshot = new JSONObject(queued.toString()).put("status", terminal ? "completed" : "running")
                        .put("phase", terminal ? "done" : "inference").put("text", terminal ? "Fixture answer 雪" : "Partial answer 雪").put("seq", 1);
                byte[] event = ("event: snapshot\nid: 1\ndata: " + snapshot + "\n\n").getBytes(StandardCharsets.UTF_8);
                ParcelFileDescriptor writer = ParcelFileDescriptor.adoptFd(fd);
                OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(writer);
                try {
                    for (byte value : event) output.write(value);
                    output.flush();
                    if (closeError) writer.closeWithError("fixture cancellation after snapshot");
                } finally {
                    try { output.close(); } catch (java.io.IOException ignored) { /* deliberately closed with error above */ }
                }
                return envelope(!closeError, closeError ? 0 : 200, new JSONObject());
            }
            if (fd >= 0) ParcelFileDescriptor.adoptFd(fd).close();
            throw new IllegalStateException("Unexpected fixture route " + path);
        }
        private static String envelope(boolean ok, int status, JSONObject body) throws Exception {
            return new JSONObject().put("ok", ok).put("status", status).put("body", body.toString()).toString();
        }
    }
}

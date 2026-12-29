package dev.voxvargr.automation;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.ParcelFileDescriptor;
import android.util.Base64;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.OutputStream;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class AiChatManagerTest {
    @Test public void legacyStateKeepsPerPresetInstructionsAcrossSessionsAndRecreation() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AiChatStore store = new AiChatStore(context, "-chatpromptpersist"); store.clearForTest();
        AiChatManager manager = null;
        String original = AiChatProtocol.id(), other = AiChatProtocol.id();
        BlockingQueue<JSONObject> updates = new LinkedBlockingQueue<>();
        AiChatManager.Listener listener = (state, message) -> updates.add(state);
        try {
            store.saveConnection(connection("n-test-pc"));
            // A real schema-1 state saved before prompt support has neither new key.
            store.saveState(new JSONObject().put("schema", 1).put("session_id", original)
                    .put("draft", "Legacy draft remains").put("preset", "general"));
            manager = new AiChatManager(context, store, new FakeTransport(false));
            manager.foreground(listener);
            JSONObject loaded = awaitState(updates, state -> state.optJSONObject("preset_defaults") != null);
            assertEquals(1, loaded.getInt("schema")); assertEquals("Legacy draft remains", loaded.getString("draft"));
            assertEquals(0, loaded.getJSONObject("custom_prompts").length());
            assertEquals("PC General instructions", loaded.getJSONObject("preset_defaults").getString("general"));
            assertEquals("PC Research instructions", loaded.getJSONObject("preset_defaults").getString("research"));
            assertFalse(loaded.getJSONObject("preset_defaults").has("unknown-preset"));

            manager.prompt("general", "Phone General instructions");
            manager.prompt("research", "Phone Research instructions");
            manager.prompt("photo", "");
            awaitState(updates, state -> state.optJSONObject("custom_prompts") != null
                    && state.optJSONObject("custom_prompts").has("photo"));
            manager.chooseSession(other);
            JSONObject switched = awaitState(updates, state -> other.equals(state.optString("session_id")));
            assertPromptOverrides(switched);
            assertEquals("", switched.getString("draft"));
            manager.draft("Other conversation draft", "research", "fixture-model", "fixture-vision", true);
            manager.chooseSession(original);
            JSONObject restored = awaitState(updates, state -> original.equals(state.optString("session_id")));
            assertEquals("Legacy draft remains", restored.getString("draft"));
            assertEquals("general", restored.getString("preset")); assertPromptOverrides(restored);
            assertFalse(restored.getJSONObject("drafts").getJSONObject(other).has("custom_prompts"));

            manager.closeForTest(); manager = null;
            BlockingQueue<JSONObject> recreatedUpdates = new LinkedBlockingQueue<>();
            manager = new AiChatManager(context, new AiChatStore(context, "-chatpromptpersist"), new FakeTransport(false));
            manager.foreground((state, message) -> recreatedUpdates.add(state));
            JSONObject reopened = awaitState(recreatedUpdates, state -> state.optJSONObject("custom_prompts") != null
                    && state.optJSONObject("custom_prompts").has("photo"));
            assertPromptOverrides(reopened); assertEquals(original, reopened.getString("session_id"));
            assertEquals("Legacy draft remains", reopened.getString("draft"));
        } finally { if (manager != null) manager.closeForTest(); store.clearForTest(); }
    }

    @Test public void resetUsesPcDefaultAndForgetClearsEveryPrivatePrompt() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AiChatStore store = new AiChatStore(context, "-chatpromptreset"); store.clearForTest();
        AiChatManager manager = new AiChatManager(context, store, new FakeTransport(false));
        BlockingQueue<JSONObject> updates = new LinkedBlockingQueue<>();
        AiChatManager.Listener listener = (state, message) -> updates.add(state);
        try {
            store.saveConnection(connection("n-test-pc"));
            store.saveState(new JSONObject().put("schema", 1).put("custom_prompts", new JSONObject()
                    .put("general", "Phone General instructions").put("research", "Phone Research instructions")));
            manager.foreground(listener);
            awaitState(updates, state -> state.optJSONObject("preset_defaults") != null);
            manager.prompt("general", null);
            JSONObject reset = awaitState(updates, state -> state.optJSONObject("custom_prompts") != null
                    && !state.optJSONObject("custom_prompts").has("general"));
            assertEquals("Phone Research instructions", reset.getJSONObject("custom_prompts").getString("research"));
            assertEquals("PC General instructions", reset.getJSONObject("preset_defaults").getString("general"));
            manager.prompt("research", "");
            JSONObject empty = awaitState(updates, state -> state.optJSONObject("custom_prompts") != null
                    && state.optJSONObject("custom_prompts").has("research")
                    && state.optJSONObject("custom_prompts").optString("research").isEmpty());
            assertTrue(empty.getJSONObject("custom_prompts").has("research"));
            manager.forget();
            JSONObject forgotten = awaitState(updates, state -> state.optString("peer").isEmpty());
            assertEquals(0, forgotten.getJSONObject("custom_prompts").length());
            assertFalse(forgotten.has("preset_defaults")); assertNull(store.connection());
            JSONObject saved = new AiChatStore(context, "-chatpromptreset").state();
            assertFalse(saved.has("custom_prompts")); assertFalse(saved.has("preset_defaults"));
        } finally { manager.closeForTest(); store.clearForTest(); }
    }

    private static JSONObject awaitState(BlockingQueue<JSONObject> updates, Predicate<JSONObject> matches) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new AssertionError("Timed out waiting for chat state");
            JSONObject state = updates.poll(remaining, TimeUnit.NANOSECONDS);
            if (state == null) throw new AssertionError("Timed out waiting for chat state");
            if (matches.test(state)) return state;
        }
    }

    private static void assertPromptOverrides(JSONObject state) throws Exception {
        JSONObject custom = state.getJSONObject("custom_prompts");
        assertEquals("Phone General instructions", custom.getString("general"));
        assertEquals("Phone Research instructions", custom.getString("research"));
        assertTrue(custom.has("photo")); assertEquals("", custom.getString("photo"));
        assertFalse(custom.has("code"));
    }

    @Test public void durablePcHistoryRemainsReadableWhenModelCatalogIsUnavailable() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AiChatStore store = new AiChatStore(context, "-chathistorytest"); store.clearForTest();
        FakeTransport transport = new FakeTransport(false); transport.catalogUnavailable = true; transport.durableHistory = true;
        AiChatManager manager = new AiChatManager(context, store, transport);
        CountDownLatch ready = new CountDownLatch(1);
        AiChatManager.Listener listener = (state, message) -> { if (message.contains("cached choices remain")) ready.countDown(); };
        try {
            store.saveConnection(connection("n-test-pc")); manager.foreground(listener);
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            assertEquals("History still available", store.state().getJSONArray("messages").getJSONObject(0).getString("content"));
            assertTrue(transport.runBodies.isEmpty());
        } finally { manager.closeForTest(); store.clearForTest(); }
    }

    @Test public void encryptedImageUploadUsesExactMetadataAndVerifiedDescriptorBytesBeforeRun() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AiChatStore store = new AiChatStore(context, "-chatattachtest"); store.clearForTest();
        AttachmentTransport transport = new AttachmentTransport();
        AiChatManager manager = new AiChatManager(context, store, transport);
        CountDownLatch ready = new CountDownLatch(1), finished = new CountDownLatch(1);
        AiChatManager.Listener listener = (state, message) -> {
            if (message.startsWith("Connected")) ready.countDown();
            JSONObject run = state.optJSONObject("run");
            if (run != null && "completed".equals(run.optString("status"))) finished.countDown();
        };
        Bitmap fixture = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888);
        try {
            store.saveConnection(connection("n-test-pc"));
            ByteArrayOutputStream encoded = new ByteArrayOutputStream();
            assertTrue(fixture.compress(Bitmap.CompressFormat.PNG, 100, encoded));
            String rawId = AiChatProtocol.id();
            store.writeBlob(rawId, new ByteArrayInputStream(encoded.toByteArray()), 1024 * 1024);
            JSONObject image = store.normalizeImage(rawId, "fixture-photo.png", 1024 * 1024).put("uploaded", false);
            store.deleteBlob(rawId);
            assertTrue(image.getBoolean("image")); assertEquals(80, image.getInt("width"));
            store.saveState(new JSONObject().put("schema", 1).put("draft", "Describe this synthetic image")
                    .put("preset", "photo").put("web", false).put("attachments", new JSONArray().put(image)));
            manager.foreground(listener); assertTrue(ready.await(10, TimeUnit.SECONDS));
            manager.send(); assertTrue(finished.await(10, TimeUnit.SECONDS));
            assertTrue(transport.uploadClosed);
            assertNotNull(transport.metadata); assertNotNull(transport.submitted);
            assertEquals(image.getString("id"), transport.metadata.getString("id"));
            assertEquals(image.getString("id"), transport.submitted.getJSONArray("attachments").getString(0));
            assertEquals(transport.metadata.getString("session_id"), transport.submitted.getString("session_id"));
            assertEquals("photo", transport.submitted.getString("preset")); assertFalse(transport.submitted.getBoolean("web"));
            JSONObject saved = store.state(); assertEquals("Uploaded image received", saved.getJSONObject("run").getString("text"));
            JSONArray messages = saved.getJSONArray("messages");
            assertEquals("Uploaded image received", messages.getJSONObject(messages.length() - 1).getString("content"));
            assertEquals(0, saved.getJSONArray("attachments").length());
            store.verify(image);
        } finally { fixture.recycle(); manager.closeForTest(); store.clearForTest(); }
    }

    @Test public void lostSubmitResponseRetriesIdenticalDurableBodyAndRetainsAssistantHistory() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AiChatStore store = new AiChatStore(context, "-chatretrytest"); store.clearForTest();
        FakeTransport transport = new FakeTransport(false);
        AiChatManager manager = new AiChatManager(context, store, transport);
        CountDownLatch ready = new CountDownLatch(1), finished = new CountDownLatch(1);
        AiChatManager.Listener listener = (state, message) -> {
            if (message.startsWith("Connected")) ready.countDown();
            JSONObject run = state.optJSONObject("run");
            if (run != null && "completed".equals(run.optString("status"))) finished.countDown();
        };
        try {
            store.saveConnection(connection("n-test-pc"));
            manager.foreground(listener); assertTrue(ready.await(10, TimeUnit.SECONDS));
            manager.prompt("general", "Use short answers: original instructions");
            manager.draft("fixture question", "general", "fixture-model", "fixture-vision", false);
            manager.send(); assertTrue(transport.firstRun.await(10, TimeUnit.SECONDS));
            manager.prompt("general", "Changed instructions for later requests");
            manager.refresh(); assertTrue(finished.await(10, TimeUnit.SECONDS));
            assertEquals(2, transport.runBodies.size()); assertEquals(transport.runBodies.get(0), transport.runBodies.get(1));
            assertTrue(transport.runBodies.get(0).contains("fixture question"));
            assertEquals("Use short answers: original instructions", new JSONObject(transport.runBodies.get(0)).getString("system_prompt"));
            JSONObject saved = store.state(); assertNull(saved.optJSONObject("submission"));
            assertEquals("Changed instructions for later requests", saved.getJSONObject("custom_prompts").getString("general"));
            JSONArray messages = saved.getJSONArray("messages");
            assertEquals("assistant", messages.getJSONObject(messages.length() - 1).getString("role"));
            assertEquals("Fixture answer", messages.getJSONObject(messages.length() - 1).getString("content"));
            manager.background(listener); assertEquals(0, transport.stopRequests);
        } finally { manager.closeForTest(); store.clearForTest(); }
    }

    @Test public void leavingActiveChatCancelsSubscriptionWithoutSendingStopToPc() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AiChatStore store = new AiChatStore(context, "-chatleasetest"); store.clearForTest();
        FakeTransport transport = new FakeTransport(true);
        AiChatManager manager = new AiChatManager(context, store, transport);
        CountDownLatch ready = new CountDownLatch(1);
        AiChatManager.Listener listener = (state, status) -> { if (status.startsWith("Connected")) ready.countDown(); };
        try {
            store.saveConnection(connection("n-test-pc")); manager.foreground(listener); assertTrue(ready.await(10, TimeUnit.SECONDS));
            manager.draft("background fixture", "research", "fixture-model", "fixture-vision", true);
            manager.send(); assertTrue(transport.eventsStarted.await(10, TimeUnit.SECONDS));
            manager.background(listener);
            assertTrue(transport.cancelled.await(10, TimeUnit.SECONDS)); assertEquals(0, transport.stopRequests);
            assertEquals(1, transport.releaseCount);
            JSONObject state = store.state(); assertTrue(state.optBoolean("submission_accepted"));
            assertEquals("queued", state.getJSONObject("run").getString("status"));
        } finally { manager.closeForTest(); store.clearForTest(); }
    }

    @Test public void switchingDesktopDetachesActiveRunAndRestoresItsExactAcceptedRequest() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        String suffix = "-chatdesktopswitch";
        DesktopConnection desktop = new DesktopConnection(context, suffix);
        AiChatStore store = new AiChatStore(context, suffix);
        desktop.clearForTest(); store.clearForTest();
        FakeTransport transport = new FakeTransport(true);
        transport.allowedPeers.add("n-other-pc");
        AiChatManager manager = new AiChatManager(context, store, transport);
        BlockingQueue<JSONObject> updates = new LinkedBlockingQueue<>();
        AiChatManager.Listener listener = (state, message) -> updates.add(state);
        try {
            store.saveConnection(connection("n-test-pc"));
            manager.foreground(listener);
            awaitState(updates, state -> state.optJSONObject("preset_defaults") != null);
            manager.draft("Keep this accepted request on its PC", "general", "fixture-model", "fixture-vision", false);
            manager.send();
            assertTrue(transport.eventsStarted.await(10, TimeUnit.SECONDS));
            awaitState(updates, state -> state.optJSONObject("run") != null && !state.optBoolean("busy"));
            JSONObject original = store.state();
            String session = original.getString("session_id");
            String raw = original.getJSONObject("submission").toString();

            manager.selectDesktop("n-other-pc", "Other desktop");
            JSONObject other = awaitState(updates, state -> "n-other-pc".equals(state.optString("peer"))
                    && !session.equals(state.optString("session_id")));
            assertFalse(other.has("submission")); assertFalse(other.has("run"));
            assertTrue(transport.cancelled.await(10, TimeUnit.SECONDS));
            assertEquals(raw, store.stateForPeer("n-test-pc").getJSONObject("submission").toString());
            assertEquals(0, transport.stopRequests);

            manager.selectDesktop("n-test-pc", "Original desktop");
            JSONObject restored = awaitState(updates, state -> "n-test-pc".equals(state.optString("peer"))
                    && session.equals(state.optString("session_id")));
            assertEquals(raw, restored.getJSONObject("submission").toString());
            assertTrue(restored.optBoolean("submission_accepted"));
            assertEquals("queued", restored.getJSONObject("run").getString("status"));
            assertEquals(1, transport.runBodies.size());
            assertEquals(0, transport.stopRequests);
            assertTrue(store.connection().tailnet());
        } finally { manager.closeForTest(); desktop.clearForTest(); store.clearForTest(); }
    }

    private static byte[] connection(String peer) throws Exception {
        return new JSONObject().put("kind", "vox-chat").put("schema", 1).put("peer_id", peer).put("port", 8767)
                .put("token", "t".repeat(43)).toString().getBytes(StandardCharsets.UTF_8);
    }

    private static final class AttachmentTransport implements AiChatManager.Transport {
        volatile JSONObject metadata, submitted;
        volatile boolean uploadClosed;
        public boolean ready() { return true; }
        public void acquire(String lease) { }
        public void release(String lease) { }
        public void cancel(String id) { }
        public String request(String encoded, int fd) throws Exception {
            JSONObject request = new JSONObject(encoded); String path = request.getString("path");
            assertEquals("n-test-pc", request.getString("peerID")); assertEquals(8767, request.getInt("port"));
            if (path.endsWith("/health")) return envelope(200, new JSONObject().put("kind", "vox-chat").put("schema", 1));
            if (path.endsWith("/models")) return envelope(200, new JSONObject().put("models", new JSONArray()));
            if (path.endsWith("/presets")) return envelope(200, new JSONObject().put("presets", presetDefaults()));
            if (path.endsWith("/sessions") && "GET".equals(request.getString("method"))) return envelope(200, new JSONObject().put("sessions", new JSONArray()));
            if (path.endsWith("/sessions")) return envelope(200, new JSONObject().put("session", new JSONObject(request.getString("body"))));
            if (path.contains("/sessions/")) return envelope(404, new JSONObject());
            if (path.endsWith("/uploads")) {
                assertTrue(fd >= 0);
                JSONObject value = new JSONObject(new String(Base64.decode(request.getString("metadata"),
                        Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP), StandardCharsets.UTF_8));
                Set<String> exactKeys = new HashSet<>(java.util.Arrays.asList("id", "session_id", "name", "mime", "size", "sha256"));
                byte[] bytes;
                try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.adoptFd(fd));
                     ByteArrayOutputStream contents = new ByteArrayOutputStream()) {
                    Set<String> actualKeys = new HashSet<>(); java.util.Iterator<String> keys = value.keys();
                    while (keys.hasNext()) actualKeys.add(keys.next());
                    assertEquals(exactKeys, actualKeys);
                    byte[] buffer = new byte[257]; int got;
                    while ((got = input.read(buffer)) != -1) contents.write(buffer, 0, got);
                    bytes = contents.toByteArray();
                } finally { uploadClosed = true; }
                assertEquals(value.getLong("size"), bytes.length);
                assertEquals(value.getLong("size"), request.getLong("size"));
                StringBuilder hash = new StringBuilder();
                for (byte item : MessageDigest.getInstance("SHA-256").digest(bytes)) hash.append(String.format(java.util.Locale.ROOT, "%02x", item & 255));
                assertEquals(value.getString("sha256"), hash.toString());
                assertEquals(value.getString("sha256"), request.getString("sha256"));
                assertEquals("image/jpeg", value.getString("mime"));
                assertTrue(bytes.length > 2 && (bytes[0] & 255) == 255 && (bytes[1] & 255) == 216);
                metadata = value;
                return envelope(200, new JSONObject().put("attachment", value));
            }
            if (path.endsWith("/runs")) {
                assertNotNull("run must follow a verified upload receipt", metadata);
                submitted = new JSONObject(request.getString("body"));
                assertEquals(1, submitted.getJSONArray("attachments").length());
                JSONObject run = new JSONObject().put("id", submitted.getString("id")).put("session_id", submitted.getString("session_id"))
                        .put("status", "completed").put("phase", "done").put("text", "Uploaded image received").put("seq", 2).put("sources", new JSONArray());
                return envelope(200, new JSONObject().put("run", run));
            }
            if (fd >= 0) ParcelFileDescriptor.adoptFd(fd).close();
            throw new IllegalStateException("Unexpected attachment fixture route " + path);
        }
        private static String envelope(int status, JSONObject body) throws Exception {
            return new JSONObject().put("ok", true).put("status", status).put("body", body.toString()).toString();
        }
    }

    private static final class FakeTransport implements AiChatManager.Transport {
        final boolean active;
        final Set<String> allowedPeers = Collections.synchronizedSet(new HashSet<>(Set.of("n-test-pc")));
        final List<String> runBodies = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch firstRun = new CountDownLatch(1), eventsStarted = new CountDownLatch(1), cancelled = new CountDownLatch(1);
        volatile int stopRequests, releaseCount;
        volatile boolean catalogUnavailable, durableHistory;
        FakeTransport(boolean active) { this.active = active; }
        public boolean ready() { return true; }
        public void acquire(String lease) { }
        public void release(String lease) { releaseCount++; }
        public void cancel(String id) { cancelled.countDown(); }
        public String request(String encoded, int fd) throws Exception {
            JSONObject request = new JSONObject(encoded); String path = request.getString("path");
            assertTrue(allowedPeers.contains(request.getString("peerID"))); assertEquals(8767, request.getInt("port"));
            if ("tailnet".equals(request.optString("authMode"))) assertEquals("", request.getString("authorization"));
            if (path.endsWith("/health")) return envelope(200, new JSONObject().put("kind", "vox-chat").put("schema", 1));
            if (path.endsWith("/models")) return envelope(catalogUnavailable ? 503 : 200, new JSONObject().put("models", new JSONArray()));
            if (path.endsWith("/presets")) return envelope(200, new JSONObject().put("presets", presetDefaults()));
            if (path.endsWith("/sessions") && "GET".equals(request.getString("method"))) return envelope(200, new JSONObject().put("sessions", new JSONArray()));
            if (path.endsWith("/sessions")) return envelope(200, new JSONObject().put("session", new JSONObject(request.getString("body"))));
            if (path.contains("/sessions/")) {
                if (durableHistory) return envelope(200, new JSONObject().put("session", new JSONObject().put("id", path.substring(path.lastIndexOf('/') + 1)))
                        .put("messages", new JSONArray().put(new JSONObject().put("role", "assistant").put("content", "History still available"))).put("runs", new JSONArray()));
                return envelope(404, new JSONObject());
            }
            if (path.endsWith("/runs")) {
                String body = request.getString("body"); runBodies.add(body); firstRun.countDown();
                if (!active && runBodies.size() == 1) throw new java.io.IOException("fixture lost response after PC acceptance");
                JSONObject submitted = new JSONObject(body);
                JSONObject run = new JSONObject().put("id", submitted.getString("id")).put("session_id", submitted.getString("session_id"))
                        .put("status", active ? "queued" : "completed").put("phase", active ? "resource_busy" : "done")
                        .put("text", active ? "" : "Fixture answer").put("seq", 1).put("sources", new JSONArray());
                return envelope(200, new JSONObject().put("run", run));
            }
            if (path.contains("/events?")) {
                eventsStarted.countDown();
                try (OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.adoptFd(fd))) {
                    cancelled.await(10, TimeUnit.SECONDS);
                }
                return envelope(200, new JSONObject());
            }
            if (path.endsWith("/stop")) stopRequests++;
            throw new IllegalStateException("Unexpected fixture route " + path);
        }
        private static String envelope(int status, JSONObject body) throws Exception {
            return new JSONObject().put("ok", true).put("status", status).put("body", body.toString()).toString();
        }
    }

    private static JSONArray presetDefaults() throws Exception {
        return new JSONArray().put(new JSONObject().put("id", "general").put("system_prompt", "PC General instructions"))
                .put(new JSONObject().put("id", "research").put("system_prompt", "PC Research instructions"))
                .put(new JSONObject().put("id", "code").put("system_prompt", "PC Code instructions"))
                .put(new JSONObject().put("id", "photo").put("system_prompt", "PC Photo instructions"))
                .put(new JSONObject().put("id", "unknown-preset").put("system_prompt", "Must not become General"));
    }
}

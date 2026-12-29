package dev.voxvargr.automation;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class AiChatDndTest {
    @Test public void oneDndConversationChangesPrimaryWithoutChangingSessionOrLosingPrivateOverrides() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AiChatStore store = new AiChatStore(context, "-dndtest"); store.clearForTest();
        AiChatManager manager = null;
        BlockingQueue<JSONObject> updates = new LinkedBlockingQueue<>();
        String sid = AiChatProtocol.id();
        try {
            store.saveConnection(new JSONObject().put("kind", "vox-chat").put("schema", 1).put("port", 8767)
                    .put("peer_id", "n-fixture-pc").put("token", "x".repeat(43)).toString().getBytes(StandardCharsets.UTF_8));
            store.saveState(new JSONObject().put("schema", 1).put("session_id", sid).put("preset", "dnd")
                    .put("custom_prompts", new JSONObject().put("general", "Existing preference")));
            manager = new AiChatManager(context, store, new Fixture());
            manager.foreground((state, message) -> updates.add(state));
            await(updates, s -> s.optJSONObject("preset_defaults") != null);
            manager.draft("Use 3.5 for grapple.", "dnd", "text-model", "vision-model", false);
            manager.send();
            JSONObject first = await(updates, s -> "3.5e".equals(s.optString("primary_edition")) && !s.optBoolean("busy"));
            String originalRun = first.getJSONObject("run").getString("id");
            assertEquals(sid, first.getString("session_id"));
            manager.draft("Use 5e as primary now.", "dnd", "text-model", "vision-model", false);
            manager.send();
            JSONObject second = await(updates, s -> "5e-2014".equals(s.optString("primary_edition")) && !s.optBoolean("busy"));
            assertEquals(sid, second.getString("session_id"));
            assertNotEquals(originalRun, second.getJSONObject("run").getString("id"));
            assertEquals("Existing preference", second.getJSONObject("custom_prompts").getString("general"));
            assertEquals("dnd", new AiChatStore(context, "-dndtest").state().getString("preset"));
            assertEquals("5e-2014", new AiChatStore(context, "-dndtest").state().getString("primary_edition"));
        } finally { if (manager != null) manager.closeForTest(); store.clearForTest(); }
    }

    private static JSONObject await(BlockingQueue<JSONObject> updates, Predicate<JSONObject> predicate) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            JSONObject state = updates.poll(300, TimeUnit.MILLISECONDS);
            if (state != null && predicate.test(state)) return state;
        }
        throw new AssertionError("Timed out waiting for D&D state");
    }

    private static final class Fixture implements AiChatManager.Transport {
        public boolean ready() { return true; }
        public void acquire(String lease) { }
        public void release(String lease) { }
        public void cancel(String id) { }
        public String request(String encoded, int fd) throws Exception {
            JSONObject request = new JSONObject(encoded); String path = request.getString("path");
            JSONObject result = new JSONObject(); int status = 200;
            if (path.endsWith("/health")) result.put("kind", "vox-chat").put("schema", 1);
            else if (path.endsWith("/models")) result.put("models", new JSONArray());
            else if (path.endsWith("/presets")) result.put("presets", new JSONArray()
                    .put(new JSONObject().put("id", "dnd").put("system_prompt", "PC D&D instructions")));
            else if (path.endsWith("/sessions")) result.put("sessions", new JSONArray());
            else if (path.contains("/sessions/")) status = 404;
            else if (path.endsWith("/runs")) {
                JSONObject body = new JSONObject(request.getString("body"));
                assertEquals("dnd", body.getString("preset")); assertFalse(body.getBoolean("web"));
                result.put("run", new JSONObject().put("id", body.getString("id")).put("session_id", body.getString("session_id"))
                        .put("status", "completed").put("phase", "completed").put("seq", 2)
                        .put("text", "Fixture Handbook, printed p. 17.").put("sources", new JSONArray())
                        .put("knowledge", new JSONObject().put("primary_edition", body.getString("message").contains("3.5") ? "3.5e" : "5e-2014")));
            } else throw new IllegalStateException("Unexpected fixture route");
            return new JSONObject().put("ok", true).put("status", status).put("body", result.toString()).toString();
        }
    }
}

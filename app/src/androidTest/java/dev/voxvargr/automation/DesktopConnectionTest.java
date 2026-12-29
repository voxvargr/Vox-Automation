package dev.voxvargr.automation;

import android.content.Context;
import android.net.Uri;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class DesktopConnectionTest {
    private static final String SUFFIX = "-desktoptest";

    @Test public void oneEncryptedSelectionOverridesBothLegacyConnectionsWithoutRemovingThem() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        DesktopConnection desktop = new DesktopConnection(context, SUFFIX);
        AiChatStore chat = new AiChatStore(context, SUFFIX);
        CallTranscriptStore calls = new CallTranscriptStore(context, SUFFIX);
        desktop.clearForTest(); chat.clearForTest(); calls.clearConnection(); calls.clearJournal();
        try {
            chat.saveConnection(legacy("vox-chat", 8767, "n-original-chat"));
            calls.saveConnection(legacy("vox-call-worker-connection", 8766, "n-original-calls"));
            assertFalse(chat.connection().tailnet()); assertFalse(calls.connection().tailnet());
            JSONObject journal = new JSONObject().put("schema", 1).put("jobs", new JSONArray()
                    .put(new JSONObject().put("worker_peer_id", "n-original-calls").put("state", "uploaded")));
            calls.saveJournal(journal);
            desktop.select("n-selected-desktop", "Private desktop");
            assertEquals("n-selected-desktop", chat.connection().peerId);
            assertEquals(chat.connection().peerId, calls.connection().peerId);
            assertTrue(chat.connection().tailnet()); assertTrue(calls.connection().tailnet());
            assertEquals("", chat.connection().authorization()); assertEquals("", calls.connection().authorization());
            assertEquals(journal.toString(), calls.journal().toString());
            byte[] encrypted = Files.readAllBytes(new File(context.getNoBackupFilesDir(),
                    "secure/desktop-connection" + SUFFIX).toPath());
            assertFalse(new String(encrypted, StandardCharsets.ISO_8859_1).contains("n-selected-desktop"));
            desktop.clearForTest();
            assertEquals("n-original-chat", chat.connection().peerId);
            assertEquals("n-original-calls", calls.connection().peerId);
            assertFalse(chat.connection().tailnet()); assertFalse(calls.connection().tailnet());
        } finally { desktop.clearForTest(); chat.clearForTest(); calls.clearConnection(); calls.clearJournal(); }
    }

    @Test public void desktopSwitchAndSamePeerAuthMigrationKeepExactPendingRequestAndPromptChoices() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        DesktopConnection desktop = new DesktopConnection(context, SUFFIX);
        AiChatStore chat = new AiChatStore(context, SUFFIX);
        desktop.clearForTest(); chat.clearForTest();
        try {
            chat.saveConnection(legacy("vox-chat", 8767, "n-original-chat"));
            String raw = "{\"message\":\"exact  spacing 雪\",\"primary_edition\":\"5e-2014\"}";
            JSONObject state = new JSONObject().put("schema", 1).put("connection_peer", "n-original-chat")
                    .put("submission", new JSONObject().put("raw_request", raw)).put("submission_accepted", false)
                    .put("custom_prompts", new JSONObject().put("dnd", "Use my chosen edition"))
                    .put("draft", "Original draft");
            // Populate the actual old record to exercise migration from an installed pre-picker build.
            new SecureVault(context).write("ai-chat-state" + SUFFIX, state.toString().getBytes(StandardCharsets.UTF_8));
            desktop.select("n-original-chat", "Original PC");
            assertTrue(chat.connection().tailnet());
            JSONObject original = chat.state();
            assertEquals(raw, original.getJSONObject("submission").getString("raw_request"));
            assertEquals("Use my chosen edition", original.getJSONObject("custom_prompts").getString("dnd"));
            chat.saveState(original);
            desktop.select("n-another-desktop", "Other PC");
            assertFalse(chat.state().has("submission"));
            chat.saveState(new JSONObject().put("schema", 1).put("draft", "Other desktop draft"));
            desktop.select("n-original-chat", "Original PC");
            assertEquals(original.toString(), chat.state().toString());
            desktop.select("n-another-desktop", "Other PC");
            assertEquals("Other desktop draft", chat.state().getString("draft"));
            assertEquals("n-original-chat", chat.stateForPeer("n-original-chat").getString("connection_peer"));
        } finally { desktop.clearForTest(); chat.clearForTest(); }
    }

    @Test public void invalidSelectionCannotReplaceTheSavedDesktop() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        DesktopConnection desktop = new DesktopConnection(context, SUFFIX);
        desktop.clearForTest();
        try {
            desktop.select("n-selected-desktop", "Desktop");
            for (String bad : new String[]{"", "../private", "peer\r\nInjected", "x".repeat(129)}) {
                try { desktop.select(bad, "Bad"); fail("invalid desktop accepted"); }
                catch (IllegalArgumentException expected) { }
                assertEquals("n-selected-desktop", desktop.selected().peerId);
            }
        } finally { desktop.clearForTest(); }
    }

    @Test public void firstDesktopAdoptsOnlyTheUnboundLocalDraftWithItsPromptsAndEncryptedAttachments() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        DesktopConnection desktop = new DesktopConnection(context, SUFFIX);
        AiChatStore chat = new AiChatStore(context, SUFFIX);
        desktop.clearForTest(); chat.clearForTest();
        try {
            byte[] attachment = "Private pre-connection attachment".getBytes(StandardCharsets.UTF_8);
            JSONObject blob = chat.writeBlob(AiChatProtocol.id(), new ByteArrayInputStream(attachment), attachment.length);
            String session = AiChatProtocol.id();
            JSONObject draft = new JSONObject().put("schema", 1).put("session_id", session)
                    .put("draft", "My draft before choosing any PC").put("preset", "dnd")
                    .put("custom_prompts", new JSONObject().put("dnd", "Keep my chosen style"))
                    .put("attachments", new JSONArray().put(blob))
                    .put("messages", new JSONArray()).put("sessions", new JSONArray())
                    .put("drafts", new JSONObject().put(AiChatProtocol.id(),
                            new JSONObject().put("draft", "Another unsent local draft").put("created", false)));
            chat.saveState(draft);
            byte[] original = new SecureVault(context).read("ai-chat-state" + SUFFIX);
            chat.selectDesktop("n-first-desktop", "First desktop");
            JSONObject claimed = chat.state();
            assertEquals(session, claimed.getString("session_id"));
            assertEquals(draft.getString("draft"), claimed.getString("draft"));
            assertEquals(draft.getJSONObject("custom_prompts").toString(), claimed.getJSONObject("custom_prompts").toString());
            assertEquals(blob.toString(), claimed.getJSONArray("attachments").getJSONObject(0).toString());
            chat.verify(blob);
            try (InputStream input = chat.openBlob(blob.getString("id"))) {
                assertArrayEquals(attachment, AiChatStore.readSmall(input, attachment.length));
            }
            assertArrayEquals(original, new SecureVault(context).read("ai-chat-state" + SUFFIX));
            chat.selectDesktop("n-second-desktop", "Second desktop");
            assertFalse(chat.state().has("draft")); assertFalse(chat.state().has("attachments"));
            chat.selectDesktop("n-first-desktop", "First desktop");
            assertEquals(claimed.toString(), chat.state().toString());
        } finally { desktop.clearForTest(); chat.clearForTest(); }
    }

    @Test public void firstDesktopNeverAdoptsUnknownOwnerRemoteWorkIncludingArchivedSessions() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        DesktopConnection desktop = new DesktopConnection(context, SUFFIX);
        AiChatStore chat = new AiChatStore(context, SUFFIX);
        desktop.clearForTest(); chat.clearForTest();
        try {
            for (String marker : new String[]{"run", "submission", "created", "drafts", "messages", "sessions"}) {
                desktop.clearForTest(); chat.clearForTest();
                JSONObject unknown = new JSONObject().put("schema", 1).put("session_id", AiChatProtocol.id())
                        .put("draft", "Unknown-owner work must stay unbound");
                if (marker.equals("created")) unknown.put(marker, true);
                else if (marker.equals("drafts")) unknown.put(marker, new JSONObject().put(AiChatProtocol.id(),
                        new JSONObject().put("created", true).put("submission", new JSONObject().put("message", "Accepted elsewhere"))));
                else if (marker.equals("messages") || marker.equals("sessions")) unknown.put(marker, new JSONArray().put(new JSONObject().put("id", AiChatProtocol.id())));
                else unknown.put(marker, new JSONObject().put("id", AiChatProtocol.id()));
                chat.saveState(unknown);
                byte[] original = new SecureVault(context).read("ai-chat-state" + SUFFIX);
                chat.selectDesktop("n-first-desktop", "First desktop");
                JSONObject selected = chat.state();
                assertFalse(marker + " was assigned to a new PC", selected.has(marker));
                assertFalse(selected.has("draft")); assertFalse(selected.has("session_id"));
                assertArrayEquals(original, new SecureVault(context).read("ai-chat-state" + SUFFIX));
            }
        } finally { desktop.clearForTest(); chat.clearForTest(); }
    }

    @Test public void pollingAnotherDesktopLeavesTheOriginalPendingAckUntouched() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        Constructor<CallTranscriptManager> constructor = CallTranscriptManager.class.getDeclaredConstructor(Context.class);
        constructor.setAccessible(true);
        CallTranscriptManager manager = constructor.newInstance(context);
        Uri tree = Uri.parse("content://fixture/tree/calls");
        JSONObject journal = new JSONObject().put("schema", 1).put("jobs", new JSONArray()
                .put(new JSONObject().put("worker_peer_id", "n-original-desktop")
                        .put("tree_uri", tree.toString()).put("job_id", "a".repeat(64))
                        .put("state", "saved_ack_pending").put("text_uri", "content://fixture/owned-text")));
        String original = journal.toString();
        Method poll = CallTranscriptManager.class.getDeclaredMethod("pollAndPublish", ForwardRuntime.class,
                CallTranscriptProtocol.Connection.class, Uri.class, JSONObject.class,
                CallTranscriptManager.Listener.class, long.class, boolean.class);
        poll.setAccessible(true);
        // A null transport proves that no status/download/ACK is attempted against the replacement PC.
        assertEquals(0, poll.invoke(manager, null, new CallTranscriptProtocol.Connection("n-other-desktop", ""),
                tree, journal, null, System.currentTimeMillis() + 2000L, true));
        assertEquals(original, journal.toString());
        Method count = CallTranscriptManager.class.getDeclaredMethod("pendingCount", JSONObject.class, Uri.class, String.class);
        count.setAccessible(true);
        assertEquals(0, count.invoke(null, journal, tree, "n-other-desktop"));
        assertEquals(1, count.invoke(null, journal, tree, "n-original-desktop"));
    }

    private static byte[] legacy(String kind, int port, String peer) throws Exception {
        return new JSONObject().put("kind", kind).put("schema", 1).put("port", port).put("peer_id", peer)
                .put("token", "t".repeat(43)).toString().getBytes(StandardCharsets.UTF_8);
    }
}

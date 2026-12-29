package dev.voxvargr.automation;

import org.json.JSONObject;
import org.json.JSONArray;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public final class AiChatProtocolTest {
    @Test public void cachedCatalogAlsoExcludesInternalAndDuplicateChoices() throws Exception {
        JSONArray cached = new JSONArray();
        for (String id : new String[]{"email", "text-embedding-example", "gpt-oss-20b", "gpt-oss-20b-128k", "gpt-oss-20b-64k", "local-coder"})
            cached.put(new JSONObject().put("id", id));
        JSONArray visible = AiChatProtocol.publicModels(cached);
        assertEquals(2, visible.length());
        assertEquals("gpt-oss-20b-64k", visible.getJSONObject(0).getString("id"));
        assertEquals("local-coder", visible.getJSONObject(1).getString("id"));
        assertEquals(6, cached.length());
    }

    @Test public void retiredSettingsMigrationPreservesConversationAndExactRetry() throws Exception {
        for (String old : new String[]{"research", "code", "photo"}) {
            JSONObject retry = new JSONObject().put("preset", old).put("model", "prior-id").put("message", "saved");
            JSONObject state = new JSONObject().put("preset", old).put("model", "chosen-model")
                    .put("messages", new JSONArray().put("history")).put("submission", retry)
                    .put("custom_prompts", new JSONObject().put(old, "saved style"));
            String frozen = retry.toString(), history = state.getJSONArray("messages").toString();
            AiChatProtocol.normalizeChatSettings(state);
            assertEquals("general", state.getString("preset"));
            assertEquals("chosen-model", state.getString("general_model"));
            assertEquals(frozen, state.getJSONObject("submission").toString());
            assertEquals(history, state.getJSONArray("messages").toString());
            assertEquals("saved style", state.getJSONObject("custom_prompts").getString(old));
            String once = state.toString(); AiChatProtocol.normalizeChatSettings(state);
            assertEquals(once, state.toString());
        }
    }

    @Test public void dndFixedModelDoesNotEraseGeneralChoiceAcrossReload() throws Exception {
        JSONObject state = new JSONObject(); AiChatProtocol.normalizeChatSettings(state);
        assertEquals("gpt-oss-20b-64k", state.getString("model"));
        AiChatProtocol.applyChatSelection(state, "general", "qwen3-coder-30b-a3b-instruct-64k");
        AiChatProtocol.applyChatSelection(state, "dnd", "untrusted-choice");
        assertEquals("gpt-oss-20b-64k", state.getString("model"));
        state = new JSONObject(state.toString()); AiChatProtocol.normalizeChatSettings(state);
        AiChatProtocol.applyChatSelection(state, "general", "gpt-oss-20b-64k");
        assertEquals("qwen3-coder-30b-a3b-instruct-64k", state.getString("model"));
        assertFalse(AiChatProtocol.webAfterPresetSelection(0, 1, true));
        assertTrue(AiChatProtocol.webAfterPresetSelection(1, 1, true));
    }

    private static final String RUN = "123e4567-e89b-42d3-a456-426614174000";
    private static final String SESSION = "123e4567-e89b-42d3-a456-426614174001";

    @Test public void selectedDesktopHasNoApplicationCredential() {
        AiChatProtocol.Connection selected = new AiChatProtocol.Connection("n-selected-desktop", "");
        assertTrue(selected.tailnet()); assertEquals("", selected.authorization());
        AiChatProtocol.Connection legacy = new AiChatProtocol.Connection("n-selected-desktop", "t".repeat(43));
        assertFalse(legacy.tailnet()); assertEquals("Bearer " + "t".repeat(43), legacy.authorization());
    }

    @Test public void editablePromptBoundsCountUnicodeAndPermitExplicitEmpty() {
        assertEquals("", AiChatProtocol.systemPrompt(""));
        assertEquals(8_000, AiChatProtocol.systemPrompt("😀".repeat(2_000)).getBytes(StandardCharsets.UTF_8).length);
        assertThrows(IllegalArgumentException.class, () -> AiChatProtocol.systemPrompt("x".repeat(2_001)));
        assertThrows(IllegalArgumentException.class, () -> AiChatProtocol.systemPrompt("bad\0prompt"));
        assertThrows(IllegalArgumentException.class, () -> AiChatProtocol.systemPrompt(null));
    }

    @Test public void connectionIsPrivateFixedKindPortAndBoundedCredential() throws Exception {
        JSONObject value = new JSONObject().put("kind", "vox-chat").put("schema", 1)
                .put("peer_id", "n-test-pc").put("port", 8767).put("token", "a".repeat(43));
        assertEquals("n-test-pc", AiChatProtocol.connection(value.toString().getBytes(StandardCharsets.UTF_8)).peerId);
        value.put("port", 1234);
        assertThrows(IllegalArgumentException.class, () -> AiChatProtocol.connection(value.toString().getBytes(StandardCharsets.UTF_8)));
        value.put("port", 8767).put("token", "Bearer secret\r\nInjected: yes");
        assertThrows(IllegalArgumentException.class, () -> AiChatProtocol.connection(value.toString().getBytes(StandardCharsets.UTF_8)));
    }

    @Test public void unknownProviderSizeStopsBeforeWritingExcess() throws Exception {
        ByteArrayOutputStream target = new ByteArrayOutputStream();
        assertThrows(Exception.class, () -> AiChatProtocol.copyBounded(new ByteArrayInputStream(new byte[9]), target, 8));
        assertEquals(0, target.size());
        assertEquals(8, AiChatProtocol.copyBounded(new ByteArrayInputStream(new byte[8]), target, 8));
    }

    @Test public void attachmentBudgetsHandleOverflowAndExactBoundaries() {
        AiChatProtocol.checkAttachmentBudget(3, AiChatProtocol.MAX_FILE, AiChatProtocol.MAX_FILE);
        assertThrows(IllegalArgumentException.class, () -> AiChatProtocol.checkAttachmentBudget(4, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> AiChatProtocol.checkAttachmentBudget(0, Long.MAX_VALUE, 1));
        assertThrows(IllegalArgumentException.class, () -> AiChatProtocol.checkAttachmentBudget(0, 0, AiChatProtocol.MAX_FILE + 1));
    }

    @Test public void ssePreservesSplitUtf8JsonCrLfAndComments() throws Exception {
        String encoded = ": heartbeat\r\nevent: snapshot\r\nid: 7\r\ndata: {\"seq\":7,\"text\":\"雪 ❄\"}\r\n\r\n";
        byte[] bytes = encoded.getBytes(StandardCharsets.UTF_8);
        InputStream chunks = new ByteArrayInputStream(bytes) {
            @Override public synchronized int read(byte[] b, int off, int len) { return super.read(b, off, Math.min(1, len)); }
        };
        List<JSONObject> values = new ArrayList<>(); AiChatProtocol.readEvents(chunks, values::add);
        assertEquals(1, values.size()); assertEquals("雪 ❄", values.get(0).getString("text"));
    }

    @Test public void sseNeverCommitsTruncatedFinalEventOrUnknownType() throws Exception {
        List<JSONObject> values = new ArrayList<>();
        String encoded = "event: other\ndata: {}\n\nevent: snapshot\ndata: {\"seq\":1}";
        AiChatProtocol.readEvents(new ByteArrayInputStream(encoded.getBytes(StandardCharsets.UTF_8)), values::add);
        assertTrue(values.isEmpty());
    }

    @Test public void sseRejectsContradictorySequenceAndOversizedLine() {
        assertThrows(Exception.class, () -> AiChatProtocol.readEvents(new ByteArrayInputStream(
                "event: snapshot\nid: 2\ndata: {\"seq\":1}\n\n".getBytes(StandardCharsets.UTF_8)), value -> { }));
        assertThrows(Exception.class, () -> AiChatProtocol.readEvents(new ByteArrayInputStream(
                ("data: " + "x".repeat(AiChatProtocol.MAX_JSON) + "\n").getBytes(StandardCharsets.UTF_8)), value -> { }));
    }

    @Test public void snapshotBindsRunAndSessionAndBusyRemainsLive() throws Exception {
        JSONObject value = new JSONObject().put("id", RUN).put("session_id", SESSION).put("status", "resource_busy").put("seq", 0);
        assertEquals(value, AiChatProtocol.snapshot(value, RUN, SESSION));
        assertFalse(AiChatProtocol.terminal("resource_busy")); assertFalse(AiChatProtocol.terminal("stopping"));
        assertTrue(AiChatProtocol.terminal("interrupted"));
        assertThrows(Exception.class, () -> AiChatProtocol.snapshot(value, RUN, RUN));
    }

    @Test public void identifiersDoNotBecomePathsOrAcceptNoncanonicalUuid() {
        assertTrue(AiChatProtocol.uuid(RUN)); assertFalse(AiChatProtocol.uuid("../../capture"));
        assertFalse(AiChatProtocol.uuid("123e4567-e89b-02d3-a456-426614174000"));
        assertFalse(AiChatProtocol.uuid("123e4567-e89b-42d3-0456-426614174000"));
        assertEquals("general", AiChatProtocol.preset("../../reflect"));
    }

    @Test public void restoringPresetPreservesAnExplicitWebOverride() {
        assertFalse(AiChatProtocol.webAfterPresetSelection(0, 1, false)); // General->D&D should NOT enable web search 
        assertTrue(AiChatProtocol.webAfterPresetSelection(1, 1, true)); // D&D->D&D preserves web setting
        assertTrue(AiChatProtocol.webAfterPresetSelection(0, 0, true)); // General->General preserves web setting  
        assertFalse(AiChatProtocol.webAfterPresetSelection(1, 0, false)); // D&D->General should NOT enable web search
    }

    @Test public void dndIsOnePresetWithMutableEditionLabelsAndLocalDefault() {
        assertEquals("dnd", AiChatProtocol.preset("dnd"));
        assertEquals("general", AiChatProtocol.preset("dnd35"));
        assertEquals("D&D 3.5e", AiChatProtocol.editionLabel("3.5e"));
        assertEquals("D&D 5e (2014)", AiChatProtocol.editionLabel("5e-2014"));
        assertEquals("Revised D&D 5e (2024)", AiChatProtocol.editionLabel("5e-2024"));
        assertTrue(AiChatProtocol.editionLabel("").contains("Choose"));
        assertFalse(AiChatProtocol.webAfterPresetSelection(0, 4, true));
        assertTrue(AiChatProtocol.webAfterPresetSelection(4, 4, true));
    }

    @Test public void modelDownloadLabelsPreserveIdsAndRejectInvalidSizes() throws Exception {
        JSONObject model = new JSONObject().put("id", "vendor/model").put("size_bytes", 16L * 1024 * 1024 * 1024);
        assertEquals("vendor/model · 16.0 GiB download", AiChatProtocol.modelLabel(model));
        assertEquals("vendor/model", model.getString("id"));
        assertEquals("vendor/model · 16.0 GiB download", AiChatProtocol.modelLabel(new JSONArray().put(model), "vendor/model"));
        model.put("size_bytes", 1536 * 1024);
        assertEquals("vendor/model · 1.5 MiB download", AiChatProtocol.modelLabel(model));
        for (Object invalid : new Object[]{-1, 0, "1234", 1234.5, true, Long.MAX_VALUE}) {
            model.put("size_bytes", invalid);
            assertEquals("vendor/model · size unknown", AiChatProtocol.modelLabel(model));
        }
        assertEquals("uncached · size unknown", AiChatProtocol.modelLabel(new JSONArray(), "uncached"));
    }

    @Test public void snapshotRetainsVettedDiagnosticsAndIgnoresMalformedOptionalOnes() throws Exception {
        JSONObject value = new JSONObject().put("id", RUN).put("session_id", SESSION)
                .put("status", "failed").put("seq", 2).put("diagnostic", LmStudioDiagnosticsTest.report());
        assertNotNull(AiChatProtocol.snapshot(value, RUN, SESSION).optJSONObject("diagnostic"));
        value.getJSONObject("diagnostic").put("message", "x".repeat(401));
        assertFalse(AiChatProtocol.snapshot(value, RUN, SESSION).has("diagnostic"));
        assertEquals("failed", value.getString("status"));
    }
}

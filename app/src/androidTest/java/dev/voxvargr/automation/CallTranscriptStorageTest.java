package dev.voxvargr.automation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.nio.charset.StandardCharsets;

@RunWith(AndroidJUnit4.class)
public final class CallTranscriptStorageTest {
    @Test public void credentialAndJournalRoundTripThroughEncryptedNoBackupVault() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        CallTranscriptStore store = new CallTranscriptStore(context, "-test");
        store.clearConnection();
        store.clearJournal();
        String token = "abcdefghijklmnopqrstuvwxyzABCDEF0123456789-_";
        byte[] connection = new JSONObject()
                .put("kind", "vox-call-worker-connection")
                .put("schema", 1)
                .put("peer_id", "n-test-phone-worker")
                .put("port", 8766)
                .put("token", token)
                .toString().getBytes(StandardCharsets.UTF_8);
        store.saveConnection(connection);
        assertEquals("n-test-phone-worker", store.connection().peerId);
        assertEquals(token, store.connection().token);

        JSONObject journal = new JSONObject().put("schema", 1).put("jobs", new JSONArray()
                .put(new JSONObject().put("uri", "content://fixture/recording")
                        .put("source_id", "123e4567-e89b-12d3-a456-426614174000")
                        .put("name", "fixture.wav").put("state", "uploaded")));
        store.saveJournal(journal);
        assertEquals("fixture.wav", store.journal().getJSONArray("jobs")
                .getJSONObject(0).getString("name"));
        store.clearConnection();
        store.clearJournal();
        assertNull(store.connection());
    }

    @Test public void modelDiagnosticCacheIsEncryptedAndBoundToDesktopAndFolder() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        CallTranscriptStore store = new CallTranscriptStore(context, "-modeldiag");
        store.clearJournal();
        try {
            JSONObject diagnostic = new JSONObject().put("schema", 1).put("source", "lmstudio")
                    .put("code", "model_load_failed").put("message", "Choose a smaller summary model on the PC.")
                    .put("model", "fixture-model").put("severity", "error").put("runtime_state", "rejected");
            store.saveModelDiagnostic("n-worker", "content://fixture/tree/a", diagnostic);
            CallTranscriptStore reopened = new CallTranscriptStore(context, "-modeldiag");
            org.junit.Assert.assertTrue(reopened.modelDiagnostic("n-worker", "content://fixture/tree/a").contains("smaller summary model"));
            assertEquals("", store.modelDiagnostic("n-other", "content://fixture/tree/a"));
            assertEquals("", store.modelDiagnostic("n-worker", "content://fixture/tree/b"));
            store.saveModelDiagnostic("n-worker", "content://fixture/tree/a", null);
            assertEquals("", store.modelDiagnostic("n-worker", "content://fixture/tree/a"));
        } finally { store.clearJournal(); }
    }
}

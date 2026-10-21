package dev.voxvargr.automation;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import static org.junit.Assert.*;

/** Actual Android SQLite/Keystore recovery tests, with no enrollment or tailnet traffic. */
@RunWith(AndroidJUnit4.class)
public final class FileTransferStorageTest {
    private Context context;
    private File directory;
    private FileTransfers files;

    @Before public void setup() {
        Context base = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String suffix = "file-storage-test-" + UUID.randomUUID();
        directory = new File(base.getNoBackupFilesDir(), suffix); assertTrue(directory.mkdirs());
        context = new ContextWrapper(base) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getNoBackupFilesDir() { return directory; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return base.getSharedPreferences(name + "-" + suffix, mode); }
        };
        files = new FileTransfers(context);
        AutomationPrefs.get(context).edit().putBoolean(FileTransfers.PREF_INBOX, true)
                .putBoolean(FileTransfers.PREF_RECEIVE, true).commit();
    }
    @After public void finish() { if (files != null) files.closeForTests(); }
    private SQLiteDatabase database() { return SQLiteDatabase.openDatabase(new File(directory, "taildrop/transfers.db").getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE); }
    private JSONObject incoming(String id, String state) throws Exception {
        return new JSONObject().put("id", id).put("state", state).put("name", "SYNTHETIC_PRIVATE_FILE.txt")
                .put("size", 4).put("spoolName", id + ".bin").put("peerID", "synthetic-stable-node");
    }
    private JSONObject outgoing(String id, String batch) throws Exception {
        return new JSONObject().put("id", id).put("batch", batch).put("direction", "out").put("state", "sending")
                .put("name", "SYNTHETIC_PRIVATE_FILE.txt").put("size", 4).put("bytes", 0)
                .put("created", System.currentTimeMillis()).put("updated", System.currentTimeMillis());
    }
    private void seed(JSONObject row) throws Exception {
        byte[] encrypted = new SecureVault(context).seal(row.toString().getBytes(StandardCharsets.UTF_8));
        try (SQLiteDatabase database = database()) {
            database.execSQL("INSERT INTO transfers(id,direction,state,updated,payload) VALUES(?,?,?,?,?)",
                    new Object[]{row.getString("id"), row.getString("direction"), row.getString("state"), row.getLong("updated"), encrypted});
        }
    }

    @Test public void incomingAdmissionAckRequiresEncryptedDurableRecord() throws Exception {
        String id = UUID.randomUUID().toString();
        assertTrue(new JSONObject(files.nativeEvent("incoming", incoming(id, "receiving").toString())).getBoolean("ok"));
        assertEquals("receiving", files.find(id).getString("state"));
        try (SQLiteDatabase database = database(); Cursor cursor = database.rawQuery("SELECT payload FROM transfers WHERE id=?", new String[]{id})) {
            assertTrue(cursor.moveToFirst());
            assertFalse(new String(cursor.getBlob(0), StandardCharsets.UTF_8).contains("SYNTHETIC_PRIVATE_FILE"));
        }
        files.closeForTests(); files = new FileTransfers(context);
        assertEquals("interrupted", files.find(id).getString("state"));
        assertEquals("SYNTHETIC_PRIVATE_FILE.txt", files.find(id).getString("name"));
    }

    @Test public void storageFailureNeverReturnsSuccessfulIncomingAck() throws Exception {
        try (SQLiteDatabase database = database()) { database.execSQL("DROP TABLE transfers"); }
        JSONObject reply = new JSONObject(files.nativeEvent("incoming", incoming(UUID.randomUUID().toString(), "receiving").toString()));
        assertFalse(reply.getBoolean("ok"));
    }

    @Test public void admissionOffOrStorageNotReadyDoesNotCreateReceipt() throws Exception {
        String disabled = UUID.randomUUID().toString();
        AutomationPrefs.get(context).edit().putBoolean(FileTransfers.PREF_RECEIVE, false).commit();
        assertFalse(new JSONObject(files.nativeEvent("incoming", incoming(disabled, "receiving").toString())).getBoolean("ok"));
        assertNull(files.find(disabled));
        String unconfigured = UUID.randomUUID().toString();
        AutomationPrefs.get(context).edit().putBoolean(FileTransfers.PREF_RECEIVE, true)
                .putBoolean(FileTransfers.PREF_INBOX, false).putString(FileTransfers.PREF_FOLDER, "").commit();
        assertFalse(new JSONObject(files.nativeEvent("incoming", incoming(unconfigured, "receiving").toString())).getBoolean("ok"));
        assertNull(files.find(unconfigured));
        assertEquals(0, files.history().size());
    }

    @Test public void ambiguousSendingRestartRetainsRetryCopyWithoutInventingAcceptance() throws Exception {
        String id = UUID.randomUUID().toString(); seed(outgoing(id, UUID.randomUUID().toString()));
        File staged = new File(directory, "taildrop/out-" + id + ".file");
        try (FileOutputStream out = new FileOutputStream(staged)) { out.write(new byte[]{1, 2, 3, 4}); out.getFD().sync(); }
        files.closeForTests(); files = new FileTransfers(context);
        assertEquals("uncertain", files.find(id).getString("state"));
        assertTrue(staged.isFile()); assertEquals(4, staged.length());
    }

    @Test public void lateFailureDoesNotUndoAcceptedMemberOrCompleteItsSibling() throws Exception {
        String batch = UUID.randomUUID().toString(), first = UUID.randomUUID().toString(), second = UUID.randomUUID().toString();
        seed(outgoing(first, batch)); seed(outgoing(second, batch));
        assertTrue(new JSONObject(files.nativeEvent("outgoing", new JSONObject().put("id", first).put("state", "accepted").put("bytes", 4).toString())).getBoolean("ok"));
        files.nativeEvent("outgoing", new JSONObject().put("id", first).put("state", "failed").put("errorCategory", "network").toString());
        assertEquals("accepted", files.find(first).getString("state"));
        assertEquals("sending", files.find(second).getString("state"));
    }

    @Test public void corruptEncryptedHistoryBlocksReadinessWithoutDiscardingRows() throws Exception {
        seed(outgoing(UUID.randomUUID().toString(), UUID.randomUUID().toString()));
        try (SQLiteDatabase database = database()) { database.execSQL("UPDATE transfers SET payload=?", new Object[]{new byte[]{1, 2, 3}}); }
        files.closeForTests(); files = new FileTransfers(context);
        assertNotNull(files.storageProblem()); assertFalse(files.storageReady());
        try (SQLiteDatabase database = database(); Cursor cursor = database.rawQuery("SELECT COUNT(*) FROM transfers", null)) {
            assertTrue(cursor.moveToFirst()); assertEquals(1, cursor.getInt(0));
        }
    }
}

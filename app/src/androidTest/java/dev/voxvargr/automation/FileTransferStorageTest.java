package dev.voxvargr.automation;

import android.Manifest;
import android.accessibilityservice.AccessibilityService;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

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

    @Test public void indexedBatchAndRecentHistoryStayCurrentAcrossRestartAndStall() throws Exception {
        String batch = UUID.randomUUID().toString(), id = UUID.randomUUID().toString();
        String other = UUID.randomUUID().toString();
        seed(outgoing(id, batch).put("state", "ready"));
        seed(outgoing(other, UUID.randomUUID().toString()).put("state", "accepted"));
        files.closeForTests(); files = new FileTransfers(context);
        assertEquals(1, files.batch(batch).size());
        assertEquals(id, files.batch(batch).get(0).getString("id"));
        FileTransfers.HistoryPage page = new FileTransfers.HistoryPage();
        assertEquals(2, files.recent(page).size());
        // Simulate a running upload with no additional bytes and an independent UI sample.
        try (SQLiteDatabase database = database()) {
            JSONObject row = files.find(id).put("state", "sending").put("lastProgress", 37L);
            byte[] encrypted = new SecureVault(context).seal(row.toString().getBytes(StandardCharsets.UTF_8));
            database.execSQL("UPDATE transfers SET state=?,payload=? WHERE id=?", new Object[]{"sending", encrypted, id});
        }
        JSONObject event = new JSONObject().put("id", id).put("bytes", 0).put("direction", "outgoing")
                .put("sendMs", 1500).put("bytesPerSecond", 0).put("path", "direct").put("tcpRetransmits", 3);
        assertTrue(new JSONObject(files.nativeEvent("progress", event.toString())).getBoolean("ok"));
        assertEquals(37L, files.find(id).getLong("lastProgress"));
        assertEquals(3, files.batch(batch).get(0).getInt("tcpRetransmits"));
        assertTrue(files.recent(page).stream().anyMatch(row -> row.optString("path").equals("direct")));
        files.nativeEvent("outgoing", event.put("state","accepted").put("bytes",4).put("sendMs",2000).toString());
        files.closeForTests(); files = new FileTransfers(context);
        assertEquals("accepted", files.batch(batch).get(0).getString("state"));
        assertEquals(2000, files.find(id).getLong("sendMs"));
        // Unrelated unreadable history must never be opened by the current batch query.
        try (SQLiteDatabase database = database()) {
            database.execSQL("UPDATE transfers SET payload=? WHERE id=?", new Object[]{new byte[]{1,2,3}, other});
        }
        assertEquals(1, files.batch(batch).size());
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

    @Test public void receivedNotificationsOpenExactFilesEvenWhenReceiptHashesCollide() throws Exception {
        assumeTrue("Notification fixtures require an isolated Android emulator",
                "ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE));
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().getUiAutomation().grantRuntimePermission(
                    context.getPackageName(), Manifest.permission.POST_NOTIFICATIONS);
        }
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        assertTrue("Posting must be enabled on the isolated emulator", manager.areNotificationsEnabled());
        String[] ids = {"Aa", "BB"}; // Different valid IDs deliberately share String.hashCode().
        PendingIntent[] pending = new PendingIntent[ids.length];
        try {
            for (int index = 0; index < ids.length; index++) {
                String id = ids[index];
                manager.cancel("taildrop-" + id, 1);
                assertTrue(new JSONObject(files.nativeEvent("incoming", incoming(id, "receiving").toString())).getBoolean("ok"));
                try (FileOutputStream output = new FileOutputStream(files.receivedFile(id))) {
                    output.write(new byte[]{1, 2, 3, 4});
                    output.getFD().sync();
                }
                assertTrue(new JSONObject(files.nativeEvent("incoming", incoming(id, "received").toString())).getBoolean("ok"));
                Notification notification = awaitReceivedNotification(manager, id);
                assertEquals("saved", files.find(id).getString("state"));
                assertTrue((notification.flags & Notification.FLAG_AUTO_CANCEL) != 0);
                pending[index] = notification.contentIntent;
                assertNotNull(pending[index]);
                assertTrue("A notification tap must directly launch an activity", pending[index].isActivity());
                assertTrue("Another sender must not replace the received file", pending[index].isImmutable());
            }
            assertNotEquals("Equal receipt hashes must not retarget the older notification", pending[0], pending[1]);
            // Send both real framework PendingIntents after the second notice has posted. The
            // completion callback exposes the sent Intent without hidden APIs or test hooks.
            for (int index = 0; index < ids.length; index++) {
                Intent chooser = sendAndCapture(pending[index]);
                assertEquals(Intent.ACTION_CHOOSER, chooser.getAction());
                Intent view = Build.VERSION.SDK_INT >= 33
                        ? chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class)
                        : chooser.getParcelableExtra(Intent.EXTRA_INTENT);
                assertNotNull(view);
                assertEquals(Intent.ACTION_VIEW, view.getAction());
                Uri expected = files.contentUri(ids[index]);
                assertEquals(expected, view.getData());
                assertEquals("text/plain", view.getType());
                assertReadOnlyGrant(view, expected);
                assertReadOnlyGrant(chooser, expected);
                InstrumentationRegistry.getInstrumentation().getUiAutomation()
                        .performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
            }
        } finally {
            for (int index = 0; index < ids.length; index++) {
                manager.cancel("taildrop-" + ids[index], 1);
                if (pending[index] != null) pending[index].cancel();
            }
            InstrumentationRegistry.getInstrumentation().getUiAutomation()
                    .performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
        }
    }

    private static Notification awaitReceivedNotification(NotificationManager manager, String id) {
        long deadline = SystemClock.elapsedRealtime() + 5000;
        do {
            for (StatusBarNotification notice : manager.getActiveNotifications()) {
                if (notice.getId() == 1 && ("taildrop-" + id).equals(notice.getTag())) {
                    assertEquals(R.drawable.ic_stat_vox_transfer, notice.getNotification().getSmallIcon().getResId());
                    return notice.getNotification();
                }
            }
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Completed receipt did not post its notification: " + id);
        return null;
    }

    private Intent sendAndCapture(PendingIntent pending) throws Exception {
        CountDownLatch completed = new CountDownLatch(1);
        AtomicReference<Intent> sent = new AtomicReference<>();
        pending.send(context, 0, null, (sender, intent, code, data, extras) -> {
            sent.set(intent);
            completed.countDown();
        }, new Handler(Looper.getMainLooper()));
        assertTrue("Framework did not finish sending the notification tap", completed.await(5, TimeUnit.SECONDS));
        assertNotNull(sent.get());
        return sent.get();
    }

    private static void assertReadOnlyGrant(Intent intent, Uri expected) {
        assertTrue((intent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
        assertEquals(0, intent.getFlags() & (Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION));
        assertNotNull(intent.getClipData());
        assertEquals(1, intent.getClipData().getItemCount());
        assertEquals(expected, intent.getClipData().getItemAt(0).getUri());
    }
}

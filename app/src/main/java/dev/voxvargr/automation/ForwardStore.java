package dev.voxvargr.automation;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** SQLite transactions define durable receipt. Sensitive records are sealed before insertion. */
final class ForwardStore extends SQLiteOpenHelper {
    static final long HISTORY_MS = 7L * 24 * 60 * 60 * 1000;
    static final int MAX_PENDING = 5000;
    static final long MAX_PENDING_BYTES = 16L * 1024 * 1024;
    private static final long DEDUPE_MS = 8L * 24 * 60 * 60 * 1000;
    private final SecureVault vault;

    interface Transaction<T> { T run() throws Exception; }

    ForwardStore(Context context) {
        super(context.getApplicationContext(), new File(context.getNoBackupFilesDir(),
                "forwarding.sqlite").getAbsolutePath(), null, 2);
        vault = new SecureVault(context);
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onConfigure(SQLiteDatabase database) {
        database.execSQL("PRAGMA synchronous=FULL");
    }

    @Override public void onCreate(SQLiteDatabase database) {
        database.execSQL("CREATE TABLE metadata(k TEXT PRIMARY KEY,v BLOB NOT NULL)");
        database.execSQL("CREATE TABLE capture(k TEXT PRIMARY KEY,v BLOB NOT NULL,updated INTEGER NOT NULL)");
        database.execSQL("CREATE TABLE rendered(k TEXT PRIMARY KEY,v BLOB NOT NULL,updated INTEGER NOT NULL)");
        database.execSQL("CREATE TABLE receipts(id TEXT PRIMARY KEY,peer TEXT NOT NULL,pair_id TEXT NOT NULL,created INTEGER NOT NULL)");
        database.execSQL("CREATE TABLE events(id TEXT PRIMARY KEY,direction TEXT NOT NULL,"
                + "peer TEXT NOT NULL,pair_id TEXT NOT NULL,instance TEXT NOT NULL,"
                + "revision INTEGER NOT NULL,kind TEXT NOT NULL,created INTEGER NOT NULL,"
                + "expires INTEGER NOT NULL,state TEXT NOT NULL,attempts INTEGER NOT NULL DEFAULT 0,"
                + "next_attempt INTEGER NOT NULL DEFAULT 0,error TEXT NOT NULL DEFAULT '',"
                + "hidden INTEGER NOT NULL DEFAULT 0,transient INTEGER NOT NULL DEFAULT 0,payload BLOB NOT NULL)");
        database.execSQL("CREATE INDEX event_work ON events(direction,state,next_attempt)");
    }

    @Override public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
        if(oldVersion==1 && newVersion==2) {
            addColumn(database,"events","hidden","INTEGER NOT NULL DEFAULT 0");
            addColumn(database,"events","transient","INTEGER NOT NULL DEFAULT 0");
            addColumn(database,"capture","updated","INTEGER NOT NULL DEFAULT 0");
            addColumn(database,"rendered","updated","INTEGER NOT NULL DEFAULT 0");
            database.execSQL("CREATE TABLE IF NOT EXISTS receipts(id TEXT PRIMARY KEY,peer TEXT NOT NULL,pair_id TEXT NOT NULL,created INTEGER NOT NULL)");
            database.execSQL("INSERT OR IGNORE INTO receipts(id,peer,pair_id,created) SELECT id,peer,pair_id,created FROM events WHERE direction='in'");
            database.execSQL("UPDATE capture SET updated=? WHERE updated=0",new Object[]{System.currentTimeMillis()});
            database.execSQL("UPDATE rendered SET updated=? WHERE updated=0",new Object[]{System.currentTimeMillis()});
            return;
        }
        throw new IllegalStateException("Unsupported forwarding database migration");
    }

    private void addColumn(SQLiteDatabase database,String table,String column,String type) {
        try(Cursor fields=database.rawQuery("PRAGMA table_info("+table+")",null)) {
            while(fields.moveToNext())if(column.equals(fields.getString(fields.getColumnIndexOrThrow("name"))))return;
        }
        database.execSQL("ALTER TABLE "+table+" ADD COLUMN "+column+" "+type);
    }

    synchronized <T> T transaction(Transaction<T> work) throws Exception {
        SQLiteDatabase database = getWritableDatabase();
        database.beginTransaction();
        try {
            T result = work.run();
            database.setTransactionSuccessful();
            return result;
        } finally {
            database.endTransaction();
        }
    }

    synchronized JSONObject meta(String key) throws Exception { return getBlob("metadata", key); }
    synchronized void meta(String key, JSONObject value) throws Exception {
        putBlob("metadata", key, value);
    }
    synchronized JSONObject capture(String key) throws Exception { return getBlob("capture", key); }
    synchronized void capture(String key, JSONObject value) throws Exception {
        if (value == null) { putBlob("capture",key,null); return; }
        long existing = 0;
        try (Cursor cursor = getReadableDatabase().rawQuery("SELECT length(v) FROM capture WHERE k=?",
                new String[]{key})) { if (cursor.moveToFirst()) existing = cursor.getLong(0); }
        if (existing == 0 && scalar("SELECT COUNT(*) FROM capture") >= 5000
                || scalar("SELECT COALESCE(SUM(length(v)),0) FROM capture") - existing
                + value.toString().length() * 3 > 8L * 1024 * 1024) {
            throw new IllegalStateException("Capture state limit reached");
        }
        putBlob("capture", key, value);
    }
    synchronized JSONObject rendered(String key) throws Exception { return getBlob("rendered", key); }
    synchronized void rendered(String key, JSONObject value) throws Exception {
        putBlob("rendered", key, value);
    }

    private JSONObject getBlob(String table, String key) throws Exception {
        try (Cursor cursor = getReadableDatabase().query(table, new String[]{"v"}, "k=?",
                new String[]{key}, null, null, null)) {
            if (!cursor.moveToFirst()) return null;
            return decode(cursor.getBlob(0));
        }
    }

    private void putBlob(String table, String key, JSONObject value) throws Exception {
        if (value == null) {
            getWritableDatabase().delete(table, "k=?", new String[]{key});
            return;
        }
        ContentValues values = new ContentValues();
        values.put("k", key);
        values.put("v", encode(value));
        if (!"metadata".equals(table)) values.put("updated", System.currentTimeMillis());
        if (getWritableDatabase().insertWithOnConflict(table, null, values,
                SQLiteDatabase.CONFLICT_REPLACE) == -1) throw new IllegalStateException("Private record not saved");
    }

    synchronized boolean insert(JSONObject payload, String direction, String peer,
                                String pair, String state) throws Exception {
        ContentValues values = new ContentValues();
        values.put("id", payload.getString("eventId"));
        values.put("direction", direction);
        values.put("peer", peer);
        values.put("pair_id", pair);
        values.put("instance", payload.getString("instanceId"));
        values.put("revision", payload.getLong("revision"));
        values.put("kind", payload.getString("kind"));
        values.put("created", payload.getLong("observedMs"));
        values.put("expires", payload.getLong("expiresMs"));
        values.put("state", state);
        values.put("transient", payload.optBoolean("transient") ? 1 : 0);
        values.put("payload", encode(payload));
        return getWritableDatabase().insertWithOnConflict("events", null, values,
                SQLiteDatabase.CONFLICT_IGNORE) != -1;
    }

    synchronized Row event(String id) throws Exception {
        try (Cursor cursor = getReadableDatabase().query("events", null, "id=?",
                new String[]{id}, null, null, null)) {
            return cursor.moveToFirst() ? row(cursor) : null;
        }
    }

    synchronized List<Row> rows(String direction, String where, String[] args, int limit)
            throws Exception {
        String selection = "direction=?" + (where.isEmpty() ? "" : " AND (" + where + ")");
        String[] parameters = new String[args.length + 1];
        parameters[0] = direction;
        System.arraycopy(args, 0, parameters, 1, args.length);
        List<Row> result = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("events", null, selection, parameters,
                null, null, where.contains("hidden=0") ? "created DESC" : "created ASC", String.valueOf(limit))) {
            while (cursor.moveToNext()) result.add(row(cursor));
        }
        return result;
    }

    synchronized boolean hasReceipt(String id, String peer, String pair) {
        try (Cursor cursor = getReadableDatabase().rawQuery("SELECT 1 FROM receipts WHERE id=? AND peer=? AND pair_id=?",
                new String[]{id, peer, pair})) { return cursor.moveToFirst(); }
    }

    synchronized void receipt(String id, String peer, String pair, long now) {
        ContentValues values = new ContentValues();
        values.put("id", id); values.put("peer", peer); values.put("pair_id", pair); values.put("created", now);
        getWritableDatabase().insertOrThrow("receipts", null, values);
    }

    synchronized void mark(String id, String state, String error, long next, int attempts) {
        ContentValues values = new ContentValues();
        values.put("state", state);
        values.put("error", error == null ? "" : error);
        values.put("next_attempt", next);
        values.put("attempts", attempts);
        getWritableDatabase().update("events", values, "id=?", new String[]{id});
    }

    synchronized int pendingCount() {
        return (int) scalar("SELECT COUNT(*) FROM events WHERE direction='out' "
                + "AND state IN ('pending','sending','deferred')");
    }

    synchronized void cancelPending(String reason) {
        ContentValues values=new ContentValues();values.put("state","canceled");values.put("error",reason);
        values.put("next_attempt",0);
        getWritableDatabase().update("events",values,"direction='out' AND state IN ('pending','sending','deferred')",null);
    }

    synchronized void expirePending(long now) {
        getWritableDatabase().execSQL("UPDATE events SET state='expired',next_attempt=0,error='delivery_expired' "
                + "WHERE direction='out' AND state IN ('pending','sending','deferred') AND expires<=?",new Object[]{now});
    }

    synchronized boolean hasRoom(int bytes) {
        return pendingCount() < MAX_PENDING && scalar("SELECT COALESCE(SUM(length(payload)),0) "
                + "FROM events WHERE direction='out' AND state IN ('pending','sending','deferred')")
                + bytes < MAX_PENDING_BYTES;
    }

    synchronized boolean hasInboxRoom(int bytes) {
        return scalar("SELECT COUNT(*) FROM events WHERE direction='in'") < 10000
                && scalar("SELECT COUNT(*) FROM receipts") < 50000
                && scalar("SELECT COALESCE(SUM(length(payload)),0) FROM events") + bytes < 32L * 1024 * 1024;
    }

    synchronized long nextWakeup() {
        long send = scalar("SELECT COALESCE(MIN(CASE WHEN next_attempt<=0 THEN "
                + System.currentTimeMillis() + " ELSE MIN(next_attempt,expires) END),0) FROM events "
                + "WHERE direction='out' AND state IN ('pending','deferred')");
        long removal = scalar("SELECT COALESCE(MIN(expires),0) FROM events WHERE direction='in' "
                + "AND transient=1 AND state IN ('received','posted','blocked')");
        return send == 0 ? removal : removal == 0 ? send : Math.min(send, removal);
    }

    synchronized void recoverInterrupted() {
        getWritableDatabase().execSQL("UPDATE events SET state='pending',next_attempt=0,"
                + "error='interrupted_before_ack' WHERE direction='out' AND state='sending'");
    }

    synchronized void clearTerminal() {
        // Payload history may be cleared; receipt IDs and render tombstones remain independently.
        getWritableDatabase().delete("events", "state NOT IN ('pending','sending','deferred')", null);
    }

    synchronized void prune(long now) {
        getWritableDatabase().execSQL("UPDATE events SET hidden=1 WHERE created<? AND state NOT IN ('pending','sending','deferred')",
                new Object[]{now - HISTORY_MS});
        getWritableDatabase().delete("events", "created<? AND state NOT IN "
                        + "('pending','sending','deferred') AND NOT (direction='in' AND state='received')",
                new String[]{String.valueOf(now - DEDUPE_MS)});
        getWritableDatabase().execSQL("DELETE FROM events WHERE direction='in' AND created<?",
                new Object[]{now - DEDUPE_MS});
        getWritableDatabase().execSQL("DELETE FROM events WHERE id IN (SELECT id FROM events "
                + "WHERE state NOT IN ('pending','sending','deferred') AND NOT (direction='in' AND state='received') "
                + "ORDER BY created DESC LIMIT -1 OFFSET 10000)");
        while (scalar("SELECT COALESCE(SUM(length(payload)),0) FROM events") > 32L * 1024 * 1024) {
            int deleted = getWritableDatabase().delete("events", "id IN (SELECT id FROM events WHERE state NOT IN "
                    + "('pending','sending','deferred') AND NOT (direction='in' AND state='received') ORDER BY created LIMIT 50)", null);
            if (deleted == 0) break;
        }
        getWritableDatabase().delete("receipts", "created<?", new String[]{String.valueOf(now - DEDUPE_MS)});
        getWritableDatabase().delete("rendered", "updated<?", new String[]{String.valueOf(now - DEDUPE_MS)});
        getWritableDatabase().delete("capture", "updated<?", new String[]{String.valueOf(now - DEDUPE_MS)});
    }

    private long scalar(String query) {
        try (Cursor cursor = getReadableDatabase().rawQuery(query, null)) {
            return cursor.moveToFirst() ? cursor.getLong(0) : 0;
        }
    }

    private byte[] encode(JSONObject value) throws Exception {
        return vault.seal(value.toString().getBytes(StandardCharsets.UTF_8));
    }

    private JSONObject decode(byte[] value) throws Exception {
        return new JSONObject(new String(vault.open(value), StandardCharsets.UTF_8));
    }

    private Row row(Cursor cursor) throws Exception {
        return new Row(cursor.getString(cursor.getColumnIndexOrThrow("id")),
                cursor.getString(cursor.getColumnIndexOrThrow("peer")),
                cursor.getString(cursor.getColumnIndexOrThrow("pair_id")),
                cursor.getString(cursor.getColumnIndexOrThrow("state")),
                cursor.getInt(cursor.getColumnIndexOrThrow("attempts")),
                cursor.getLong(cursor.getColumnIndexOrThrow("next_attempt")),
                cursor.getString(cursor.getColumnIndexOrThrow("error")),
                decode(cursor.getBlob(cursor.getColumnIndexOrThrow("payload"))));
    }

    static final class Row {
        final String id, peer, pair, state, error;
        final int attempts;
        final long next;
        final JSONObject payload;
        Row(String id, String peer, String pair, String state, int attempts, long next,
            String error, JSONObject payload) {
            this.id = id; this.peer = peer; this.pair = pair; this.state = state;
            this.attempts = attempts; this.next = next; this.error = error; this.payload = payload;
        }
    }
}

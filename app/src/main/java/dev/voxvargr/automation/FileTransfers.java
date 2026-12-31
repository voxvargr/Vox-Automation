package dev.voxvargr.automation;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Durable Taildrop transfer orchestration. All transport calls run away from Android UI threads. */
final class FileTransfers {
    static final String PREF_RECEIVE = "vox_taildrop_receive";
    static final String PREF_FOLDER = "vox_taildrop_folder";
    static final String PREF_INBOX = "vox_taildrop_private_inbox";
    static final String ACTION_PICK = "dev.voxvargr.automation.PICK_TAILDROP_FILES";
    static final String ACTION_HISTORY = "dev.voxvargr.automation.TAILDROP_HISTORY";
    static final String ACTION_STORAGE = "dev.voxvargr.automation.TAILDROP_STORAGE";
    static final String CHANNEL_TRANSFERS = OngoingNotification.CHANNEL;
    static final String CHANNEL_RECEIVED = "taildrop_received";
    static final String EXTRA_BATCH = "batch";
    private static volatile FileTransfers instance;
    private static final int MAX_RECORDS = 1000;
    private final Context context;
    private final SecureVault vault;
    private final SQLiteDatabase db;
    private final File root;
    final ExecutorService io = Executors.newFixedThreadPool(3);
    private final ExecutorService incoming = Executors.newSingleThreadExecutor();
    private final ConcurrentHashMap<String, CountDownLatch> completions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Boolean> stoppedBatches = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Boolean> runningBatches = new ConcurrentHashMap<>();
    private final Object lock = new Object();
    // Only random IDs live in this index. Preserve encrypted rows and the existing DB schema.
    private final java.util.Map<String, String> batchById = new java.util.LinkedHashMap<>();
    private volatile long revision;
    long revision() { return revision; }
    private volatile String storageFailure;
    private final java.util.concurrent.atomic.AtomicBoolean recovering = new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.Semaphore outgoingPermit = new java.util.concurrent.Semaphore(1, true);
    private final Object sendBoundary = new Object();

    static FileTransfers get(Context context) {
        if (instance == null) synchronized (FileTransfers.class) {
            if (instance == null) instance = new FileTransfers(context.getApplicationContext());
        }
        return instance;
    }

    FileTransfers(Context context) {
        this.context = context;
        this.vault = new SecureVault(context);
        root = new File(context.getNoBackupFilesDir(), "taildrop");
        if (!root.isDirectory() && !root.mkdirs()) throw new IllegalStateException("Private transfer storage unavailable");
        db = SQLiteDatabase.openOrCreateDatabase(new File(root, "transfers.db"), null);
        db.enableWriteAheadLogging();
        db.execSQL("CREATE TABLE IF NOT EXISTS transfers (id TEXT PRIMARY KEY, direction TEXT NOT NULL, state TEXT NOT NULL, updated INTEGER NOT NULL, payload BLOB NOT NULL)");
        // No automatic retransmission of an ambiguous in-flight upload after process death.
        try { synchronized (lock) {
            for (JSONObject row : history()) {
                index(row);
                String state = row.optString("state");
                if (state.equals("sending")) update(row, "uncertain", "Interrupted; recipient may have accepted this file. Check before retrying.");
                else if (state.equals("preparing")) update(row, "failed", "Preparation interrupted; reselect the source if access has expired.");
                else if (state.equals("receiving")) update(row, "interrupted", "Incoming transfer interrupted; the external sender controls retry or resume.");
            }
        } } catch (RuntimeException failure) {
            storageFailure = "Private transfer history is locked or cannot be decrypted. Unlock and reopen Vox; keep existing data for explicit recovery.";
        }
        channels();
        if (storageFailure == null) cleanup();
    }

    boolean receiveEnabled() { return prefs().getBoolean(PREF_RECEIVE, false); }
    boolean privateInbox() { return prefs().getBoolean(PREF_INBOX, false); }
    String storageProblem() { return storageFailure; }
    boolean storageReady() {
        if (Build.VERSION.SDK_INT < 26 || storageFailure != null) return false;
        if (privateInbox()) return root.canWrite() && available() > TransferRules.FREE_RESERVE && used() < TransferRules.MAX_STAGING;
        String folder = prefs().getString(PREF_FOLDER, "");
        if (folder == null || folder.isEmpty()) return false;
        try {
            Uri uri = Uri.parse(folder);
            boolean grant = false;
            for (android.content.UriPermission p : context.getContentResolver().getPersistedUriPermissions()) {
                if (p.getUri().equals(uri) && p.isWritePermission() && p.isReadPermission()) grant = true;
            }
            if (!grant || !DocumentsContract.isTreeUri(uri) || available() <= TransferRules.FREE_RESERVE || used() >= TransferRules.MAX_STAGING) return false;
            Uri document = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri));
            try (Cursor cursor = context.getContentResolver().query(document,
                    new String[]{DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_FLAGS}, null, null, null)) {
                return cursor != null && cursor.moveToFirst() && DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(0))
                        && (cursor.getInt(1) & DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE) != 0;
            }
        } catch (RuntimeException e) { return false; }
    }

    private SharedPreferences prefs() { return AutomationPrefs.get(context); }
    private ForwardRuntime runtime() { return ForwardRuntime.get(context); }

    LinearLayout createPanel(Activity activity) {
        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(24, 18, 24, 18);
        TextView title = new TextView(activity);
        title.setText("Files via Taildrop"); title.setTextColor(0xfff4f7f8); title.setTextSize(19); panel.addView(title);
        Switch enabled = new Switch(activity);
        enabled.setText("Receive files via Taildrop"); enabled.setTextColor(0xfff4f7f8); enabled.setChecked(receiveEnabled()); panel.addView(enabled);
        enabled.setOnCheckedChangeListener((button, on) -> {
            if (on && !storageReady()) {
                button.setChecked(false);
                activity.startActivity(new Intent(activity, TaildropShareActivity.class).setAction(ACTION_STORAGE));
                return;
            }
            prefs().edit().putBoolean(PREF_RECEIVE, on).commit();
            runtime().reconcile();
        });
        TextView summary = new TextView(activity);
        summary.setTextColor(0xffc5d3d8);
        summary.setText(storageFailure != null ? storageFailure : storageReady() ? (privateInbox() ? "Destination: private Vox inbox" : "Destination: selected folder") : "Choose an incoming destination before enabling receiving.");
        panel.addView(summary);
        addButton(panel, activity, "Incoming destination", () -> activity.startActivity(new Intent(activity, TaildropShareActivity.class).setAction(ACTION_STORAGE)));
        addButton(panel, activity, "Send files", () -> activity.startActivity(new Intent(activity, TaildropShareActivity.class).setAction(ACTION_PICK)));
        addButton(panel, activity, "File transfer history", () -> activity.startActivity(new Intent(activity, TaildropShareActivity.class).setAction(ACTION_HISTORY)));
        return panel;
    }

    private static void addButton(LinearLayout panel, Activity activity, String label, Runnable action) {
        Button button = new Button(activity); button.setText(label); button.setOnClickListener(v -> action.run()); panel.addView(button);
    }

    synchronized String createDraft(List<Uri> sources, int grantFlags) throws Exception {
        return createDraft(sources, grantFlags, UUID.randomUUID().toString());
    }

    synchronized String createDraft(List<Uri> sources, int grantFlags, String batch) throws Exception {
        if (!batch(batch).isEmpty()) return batch;
        if (recordCount() > MAX_RECORDS - TransferRules.MAX_FILES) throw new IllegalStateException("File history is full. Clear finished history before selecting more files.");
        List<String> references = new ArrayList<>();
        List<JSONObject> records = new ArrayList<>();
        for (Uri uri : sources) references.add(uri.toString());
        List<String> unique = TransferRules.uniqueReferences(references);
        if (unique.isEmpty() || unique.size() > TransferRules.MAX_FILES) throw new IllegalArgumentException("Choose between 1 and 32 files.");
        for (String reference : unique) {
            Uri uri = Uri.parse(reference);
            if (!"content".equals(uri.getScheme())) throw new IllegalArgumentException("Only readable file content URIs are supported.");
            String name = "shared-file"; long size = -1;
            try (Cursor c = context.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); int s = c.getColumnIndex(OpenableColumns.SIZE);
                    if (n >= 0 && !c.isNull(n)) name = c.getString(n);
                    if (s >= 0 && !c.isNull(s)) size = c.getLong(s);
                }
            }
            boolean persistent = (context.getPackageName() + ".received").equals(uri.getAuthority());
            if ((grantFlags & Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0 && (grantFlags & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0) {
                try { context.getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (SecurityException ignored) { }
            }
            for (android.content.UriPermission p : context.getContentResolver().getPersistedUriPermissions()) {
                if (p.getUri().equals(uri) && p.isReadPermission()) persistent = true;
            }
            try (ParcelFileDescriptor ignored = context.getContentResolver().openFileDescriptor(uri, "r")) {
                if (ignored == null) throw new IllegalArgumentException("A selected file is unreadable.");
            }
            String mime = context.getContentResolver().getType(uri);
            JSONObject row = new JSONObject().put("id", UUID.randomUUID().toString()).put("batch", batch)
                    .put("direction", "out").put("state", "draft").put("source", uri.toString())
                    .put("name", TransferRules.safeName(name)).put("mime", mime == null ? "application/octet-stream" : mime)
                    .put("size", size < 0 ? -1 : size).put("persistent", persistent).put("created", System.currentTimeMillis()).put("bytes", 0);
            records.add(row);
        }
        synchronized (lock) {
            db.beginTransaction();
            try { for (JSONObject record : records) save(record); db.setTransactionSuccessful(); }
            finally { db.endTransaction(); }
            for (JSONObject record : records) index(record);
        }
        return batch;
    }

    JSONArray targets() throws Exception {
        String demand = "file-picker-" + UUID.randomUUID();
        runtime().acquire(demand);
        try {
            JSONObject response = new JSONObject(runtime().command(new JSONObject().put("op", "targets").toString()));
            if (!response.optBoolean("ok", true)) throw new IllegalStateException(response.optString("error", "Sign in to Tailscale to choose a device."));
            JSONArray targets = response.optJSONArray("targets");
            return targets == null ? new JSONArray() : targets;
        } finally { runtime().release(demand); }
    }

    void selectAndSchedule(Activity activity, String batch, String target, String targetName) throws Exception {
        selectAndSchedule(activity, batch, target, targetName, false);
    }

    void selectAndSchedule(Activity activity, String batch, String target, String targetName, boolean rack) throws Exception {
        if (target == null || target.isEmpty()) throw new IllegalArgumentException("Select an eligible device.");
        for (JSONObject row : batch(batch)) {
            if (!row.optString("state").equals("draft")) throw new IllegalStateException("This batch has already been submitted.");
            row.put("target", target).put("targetName", targetName).put("rackTrial", rack);
            update(row, "ready", "");
        }
        stoppedBatches.remove(batch);
        try { schedule(activity, batch); }
        catch (Exception error) {
            for (JSONObject row : batch(batch)) if (row.optString("state").equals("ready")) update(row, "failed", "Android did not schedule the transfer; Retry from history while Vox is visible.");
            throw error;
        }
    }

    void retry(Activity activity, String id) throws Exception {
        JSONObject row = find(id);
        if (row == null || !row.optString("direction").equals("out")) return;
        String state = row.optString("state");
        if (!TransferRules.canRetryOutgoing(state)) throw new IllegalStateException("This item cannot be retried.");
        // A new batch scope prevents re-sending its already-completed siblings.
        String batch = UUID.randomUUID().toString(); row.put("batch", batch);
        TransferTelemetry.reset(row);
        update(row, "ready", "");
        stoppedBatches.remove(batch);
        try { schedule(activity, batch); }
        catch (Exception error) { update(row, "failed", "Android did not schedule the transfer; Retry while Vox is visible."); throw error; }
    }

    private void schedule(Activity activity, String batch) throws Exception {
        if (Build.VERSION.SDK_INT < 26) throw new IllegalStateException("Embedded Taildrop requires Android 8 or newer.");
        if (Build.VERSION.SDK_INT >= 34) TransferJobService.schedule(activity, batch);
        else {
            Intent service = new Intent(activity, TransferSendService.class).putExtra(EXTRA_BATCH, batch)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            service.setClipData(sourceGrants(batch));
            activity.startForegroundService(service);
        }
    }

    ClipData sourceGrants(String batch) {
        ClipData grants = null;
        for (JSONObject row : batch(batch)) {
            if (stagedFile(row).isFile() || row.optBoolean("persistent")) continue;
            Uri uri = Uri.parse(row.optString("source"));
            if (!"content".equals(uri.getScheme())) continue;
            if (grants == null) grants = ClipData.newRawUri("Taildrop source access", uri);
            else grants.addItem(new ClipData.Item(uri));
        }
        return grants;
    }

    void runBatch(String batch, Runnable progress) {
        if (runningBatches.putIfAbsent(batch, true) != null) return;
        String demand = "outgoing-" + batch;
        boolean permit = false;
        try {
            try { outgoingPermit.acquire(); permit = true; }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); cancelBatch(batch); return; }
            runtime().acquire(demand);
            for (JSONObject row : batch(batch)) {
                String id = row.optString("id");
                if (stoppedBatches.containsKey(batch)) { update(row, "canceled", "Canceled by user or Android."); continue; }
                if (!row.optString("state").equals("ready")) continue;
                try {
                    long prepareStart = android.os.SystemClock.elapsedRealtime();
                    update(row, "preparing", ""); progress.run();
                    Uri uri = Uri.parse(row.getString("source"));
                    File staged = stagedFile(row);
                    if (!row.optBoolean("persistent") && !staged.isFile()) {
                        checkSpace(row.optLong("size", -1));
                        File temporary = new File(root, "out-" + id + ".partial");
                        try (InputStream in = context.getContentResolver().openInputStream(uri);
                             FileOutputStream out = new FileOutputStream(temporary)) {
                            if (in == null) throw new IllegalStateException("Source is unavailable; select the file again.");
                            byte[] buffer = new byte[TransferRules.BUFFER_SIZE]; long bytes = 0; int count;
                            while ((count = in.read(buffer)) != -1) {
                                if (stoppedBatches.containsKey(batch)) throw new InterruptedException("Canceled");
                                bytes += count;
                                if (bytes > TransferRules.MAX_STAGING || available() < TransferRules.FREE_RESERVE
                                        || (bytes % (1024 * 1024) < count && used() > TransferRules.MAX_STAGING)) throw new IllegalStateException("Private staging limit reached or storage is full.");
                                out.write(buffer, 0, count);
                                long now = System.currentTimeMillis();
                                if (now - row.optLong("lastProgress", 0) > 500) { row.put("bytes", bytes).put("lastProgress", now); save(row); progress.run(); }
                            }
                            out.getFD().sync(); row.put("size", bytes);
                        }
                        if (!temporary.renameTo(staged)) throw new IllegalStateException("Could not finalize private staging.");
                        row.put("staged", staged.getName()); save(row);
                    }
                    ParcelFileDescriptor descriptor = staged.isFile()
                            ? ParcelFileDescriptor.open(staged, ParcelFileDescriptor.MODE_READ_ONLY)
                            : context.getContentResolver().openFileDescriptor(uri, "r");
                    if (descriptor == null) throw new IllegalStateException("File access expired; select the source again.");
                    if (!staged.isFile() && row.optLong("size", -1) >= 0 && descriptor.getStatSize() >= 0 && row.optLong("size") != descriptor.getStatSize()) {
                        descriptor.close(); throw new IllegalStateException("Source size changed; select the file again before sending.");
                    }
                    CountDownLatch completion = new CountDownLatch(1); completions.put(id, completion);
                    synchronized (sendBoundary) {
                        if (stoppedBatches.containsKey(batch)) { descriptor.close(); throw new InterruptedException("Canceled"); }
                        row.put("prepareMs", android.os.SystemClock.elapsedRealtime() - prepareStart);
                        row.put("bytes", 0).put("lastProgress", System.currentTimeMillis()); update(row, "sending", ""); progress.run();
                        int fd = descriptor.detachFd(); descriptor.close();
                        runtime().sendFile(id, row.getString("target"), row.getString("name"), row.optLong("size", -1), fd, row.optBoolean("rackTrial"));
                    }
                    long started = System.currentTimeMillis();
                    while (!completion.await(1, TimeUnit.SECONDS)) {
                        JSONObject current = find(id);
                        if (stoppedBatches.containsKey(batch)) { runtime().cancel(id); update(current, "canceled", "Canceled; partial data may remain on the recipient."); break; }
                        if (current == null) break;
                        if (System.currentTimeMillis() - current.optLong("lastProgress", started) > 180_000L || System.currentTimeMillis() - started > 6L * 60 * 60 * 1000) {
                            runtime().cancel(id); update(current, "uncertain", "Transfer timed out; check the recipient before retrying."); break;
                        }
                        progress.run();
                    }
                } catch (Exception e) {
                    JSONObject current = find(id);
                    if (current != null && !terminal(current.optString("state"))) update(current,
                            stoppedBatches.containsKey(batch) ? "canceled" : "failed", safeFailure(e));
                } finally { new File(root, "out-" + id + ".partial").delete(); completions.remove(id); progress.run(); }
            }
        } finally {
            runtime().release(demand); runningBatches.remove(batch); stoppedBatches.remove(batch); if (permit) outgoingPermit.release(); cleanup();
        }
    }

    void cancelBatch(String batch) {
        stoppedBatches.put(batch, true);
        synchronized (sendBoundary) { synchronized (lock) {
            for (JSONObject row : batch(batch)) if (!terminal(row.optString("state"))) {
                String id = row.optString("id");
                if (row.optString("state").equals("sending")) runtime().cancel(id);
                update(row, "canceled", "Canceled; a completed recipient receipt cannot be recalled.");
                CountDownLatch latch = completions.get(id); if (latch != null) latch.countDown();
            }
        } }
    }

    String nativeEvent(String kind, String payload) {
        synchronized (lock) {
        try {
            JSONObject event = new JSONObject(payload);
            String id = event.optString("id");
            if (kind.equals("incoming")) {
                String incomingState = event.optString("state");
                if (!id.matches("[A-Za-z0-9_-]{1,100}") || !(incomingState.equals("received") || incomingState.equals("receiving") || incomingState.equals("interrupted"))) return "{\"ok\":false}";
                // Native Begin waits for this ACK before accepting bytes, so recheck current Android
                // storage access here as well as at node configuration time. Completed receipts
                // remain durable and may finish saving after the receive switch turns off.
                if (incomingState.equals("receiving") && (!receiveEnabled() || !storageReady()))
                    return "{\"ok\":false,\"error\":\"Receiving is disabled or incoming storage is not ready\"}";
                JSONObject row = find(id);
                if (row == null) {
                    if (recordCount() >= MAX_RECORDS) return "{\"ok\":false,\"error\":\"Transfer history is full\"}";
                    row = new JSONObject().put("id", id).put("direction", "in").put("state", incomingState)
                            .put("created", System.currentTimeMillis()).put("name", TransferRules.safeName(event.optString("name")))
                            .put("spoolName", event.optString("spoolName", event.optString("name"))).put("size", event.optLong("size", -1))
                            .put("peerID", event.optString("peerID")).put("inbox", privateInbox())
                            .put("folder", prefs().getString(PREF_FOLDER, "")).put("exportGeneration", UUID.randomUUID().toString());
                    save(row); // Returning success means the receipt record is durable.
                } else if (!row.optString("state").equals("saved") && !row.has("local")) {
                    row.put("size", event.optLong("size", row.optLong("size", -1)));
                    update(row, incomingState, incomingState.equals("interrupted") ? "Incoming transfer interrupted; the external sender controls retry or resume." : "");
                }
                if (incomingState.equals("received")) { final String transferId = id; incoming.execute(() -> materializeAndSave(transferId)); }
            } else if (kind.equals("progress")) {
                JSONObject row = find(id);
                if (row != null && !terminal(row.optString("state"))) {
                    long now = System.currentTimeMillis();
                    long bytes = event.optLong("bytes");
                    if ("out".equals(row.optString("direction"))) {
                        if (!"sending".equals(row.optString("state"))) return "{\"ok\":true}";
                        // A new diagnostic sample is not evidence of forward movement.
                        if (bytes > row.optLong("bytes")) row.put("bytes", bytes).put("lastProgress", now);
                        TransferTelemetry.sample(row, event, now);
                        save(row);
                    } else if (now - row.optLong("lastProgress", 0) >= 500 || bytes == event.optLong("total", -1)) {
                        row.put("bytes", bytes).put("lastProgress", now); save(row);
                    }
                }
            } else if (kind.equals("sent") || kind.equals("failed") || kind.equals("outgoing")) {
                JSONObject row = find(id);
                if (row != null && row.optString("state").equals("sending")) {
                    String outcome = event.optString("state");
                    TransferTelemetry.sample(row, event, System.currentTimeMillis());
                    if (event.has("bytes")) row.put("bytes", Math.max(row.optLong("bytes"), event.optLong("bytes")));
                    if (kind.equals("sent") || outcome.equals("accepted")) {
                        if (row.optLong("size", -1) >= 0) row.put("bytes", row.optLong("size"));
                        update(row, "accepted", "Recipient accepted the file; this does not confirm its final save or opening.");
                        stagedFile(row).delete();
                    } else update(row, outcome.equals("canceled") ? "canceled" : (event.optBoolean("uncertain") || outcome.equals("uncertain")) ? "uncertain" : "failed",
                            safeCategory(event.optString("errorCategory", event.optString("error"))));
                }
                CountDownLatch latch = completions.get(id); if (latch != null) latch.countDown();
            } else if (kind.equals("filesWaiting")) recoverIncoming();
            return "{\"ok\":true}";
        } catch (Exception e) { return "{\"ok\":false,\"error\":\"Private receipt storage unavailable\"}"; }
        }
    }

    void recoverIncoming() {
        if (!recovering.compareAndSet(false, true)) return;
        incoming.execute(() -> {
            try {
                JSONObject result = new JSONObject(runtime().command("{\"op\":\"waiting\"}"));
                JSONArray files = result.optJSONArray("files");
                if (files != null) for (int i = 0; i < files.length(); i++) {
                    JSONObject file = files.getJSONObject(i); file.put("state", "received"); nativeEvent("incoming", file.toString());
                }
                for (JSONObject row : history()) if (row.optString("direction").equals("in") && TransferRules.canSaveIncoming(row.optString("state"))) materializeAndSave(row.optString("id"));
            } catch (Exception ignored) { /* The next real connection event or user retry reconsiders. */ }
            finally { recovering.set(false); }
        });
    }

    private void materializeAndSave(String id) {
        JSONObject row = find(id); if (row == null || row.optString("state").equals("saved")) return;
        String demand = "incoming-save-" + id;
        boolean acquired = false;
        try {
            File local = receivedFile(id);
            if (!local.isFile()) {
                runtime().acquire(demand); acquired = true;
                runtime().command("{\"op\":\"status\"}");
                checkSpace(row.optLong("size", -1));
                File partial = new File(root, "in-" + id + ".partial");
                ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(partial, ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE | ParcelFileDescriptor.MODE_WRITE_ONLY);
                int fd = descriptor.detachFd(); descriptor.close();
                JSONObject result = new JSONObject(runtime().receiveFile(row.getString("spoolName"), fd));
                if (!result.optBoolean("ok")) throw new IllegalStateException("Receive spool is not available yet.");
                if (result.optLong("bytes", -1) != partial.length() || row.optLong("size", -1) >= 0 && row.optLong("size") != partial.length())
                    throw new IllegalStateException("Completed receive copy length did not match; retained native spool needs Retry save.");
                try (FileOutputStream out = new FileOutputStream(partial, true)) { out.getFD().sync(); }
                if (!partial.renameTo(local)) throw new IllegalStateException("Could not finalize received file.");
                row.put("local", local.getName()).put("size", local.length()); update(row, "waiting_save", "");
                runtime().command(new JSONObject().put("op", "deleteFile").put("name", row.getString("spoolName")).toString());
            }
            if (!row.has("local")) { row.put("local", local.getName()).put("size", local.length()); save(row); }
            if (row.optBoolean("inbox")) { update(row, "saved", "Saved in private Vox inbox."); receivedNotification(row); return; }
            String folder = row.optString("folder");
            if (folder.isEmpty()) throw new IllegalStateException("Choose a destination with Save elsewhere.");
            Uri tree = Uri.parse(folder);
            Uri document;
            if (row.has("document")) document = Uri.parse(row.getString("document"));
            else {
                // A provider create and our DB commit cannot be atomic. Never adopt/overwrite an unrelated
                // same-named document after an ambiguous create; preserve the spool for Save elsewhere.
                if (row.has("plannedName")) throw new IllegalStateException("Interrupted destination creation; check that folder for an incomplete copy, then use Save elsewhere.");
                String planned = TransferRules.exportName(row.getString("name"), row.getString("exportGeneration"));
                row.put("plannedName", planned); update(row, "saving", "");
                document = DocumentsContract.createDocument(context.getContentResolver(),
                        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)), mimeType(row), planned);
                if (document == null) throw new IllegalStateException("Destination provider could not create the document.");
                row.put("document", document.toString()); save(row);
            }
            try (FileInputStream in = new FileInputStream(local);
                 ParcelFileDescriptor descriptor = context.getContentResolver().openFileDescriptor(document, "rwt")) {
                if (descriptor == null) throw new IllegalStateException("Destination permission is unavailable.");
                try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(descriptor.getFileDescriptor()))) {
                    byte[] buffer = new byte[TransferRules.BUFFER_SIZE]; int count;
                    while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                    out.flush();
                }
                descriptor.checkError();
            }
            update(row, "saved", "Saved to the selected folder.");
            // The durable row names the completed user document before releasing its private duplicate.
            local.delete();
            receivedNotification(row);
        } catch (Exception e) { update(row, "waiting_save", safeFailure(e)); }
        finally { if (acquired) runtime().release(demand); }
    }

    void retrySave(String id) { incoming.execute(() -> materializeAndSave(id)); }
    void saveElsewhere(String id, Uri tree) throws Exception {
        JSONObject row = find(id); if (row == null || !row.optString("direction").equals("in")) return;
        // A saved exported item can be copied again only from its existing user document.
        if (!receivedFile(id).isFile() && row.optString("state").equals("saved")) throw new IllegalStateException("Already saved. Use the destination's file manager to copy this file.");
        row.put("folder", tree.toString()).put("inbox", false).put("exportGeneration", UUID.randomUUID().toString());
        row.remove("document"); row.remove("plannedName"); update(row, "waiting_save", ""); retrySave(id);
    }

    File receivedFile(String id) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,100}")) throw new IllegalArgumentException("Invalid transfer identifier");
        return new File(root, "in-" + id + ".file");
    }
    Uri contentUri(String id) { return new Uri.Builder().scheme("content").authority(context.getPackageName() + ".received").appendPath(id).build(); }
    private Uri readableUri(JSONObject row) {
        return receivedFile(row.optString("id")).isFile() ? contentUri(row.optString("id")) : Uri.parse(row.optString("document"));
    }
    static String mimeType(JSONObject row) {
        if (!row.optString("mime").isEmpty()) return row.optString("mime");
        String name = row.optString("name"); int dot = name.lastIndexOf('.');
        String type = dot >= 0 ? android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT)) : null;
        return type == null ? "application/octet-stream" : type;
    }
    private Intent fileChooser(JSONObject row, boolean share) {
        Uri uri = readableUri(row);
        Intent intent = new Intent(share ? Intent.ACTION_SEND : Intent.ACTION_VIEW);
        if (share) intent.setType(mimeType(row)).putExtra(Intent.EXTRA_STREAM, uri);
        else intent.setDataAndType(uri, mimeType(row));
        intent.setClipData(ClipData.newRawUri("Received file", uri));
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return Intent.createChooser(intent, share ? "Share received file" : "Open received file");
    }
    void open(Activity activity, JSONObject row, boolean share) {
        try {
            activity.startActivity(fileChooser(row, share));
        } catch (Exception e) { new AlertDialog.Builder(activity).setMessage("The file is unavailable or no compatible app is installed.").setPositiveButton("OK", null).show(); }
    }

    void sendOnward(Activity activity, JSONObject row) {
        Intent intent = new Intent(activity, TaildropShareActivity.class).setAction(Intent.ACTION_SEND).setType(mimeType(row))
                .putExtra(Intent.EXTRA_STREAM, readableUri(row)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        activity.startActivity(intent);
    }

    private long recordCount() {
        return android.database.DatabaseUtils.queryNumEntries(db, "transfers");
    }
    List<JSONObject> history() { return historyBefore(null); }
    private List<JSONObject> historyBefore(Long cutoff) {
        synchronized (lock) {
            List<JSONObject> rows = new ArrayList<>();
            try (Cursor cursor = db.rawQuery(cutoff == null
                    ? "SELECT payload FROM transfers ORDER BY updated DESC"
                    : "SELECT payload FROM transfers WHERE updated < ? ORDER BY updated DESC",
                    cutoff == null ? null : new String[]{Long.toString(cutoff)})) {
                while (cursor.moveToNext()) rows.add(new JSONObject(new String(vault.open(cursor.getBlob(0)), StandardCharsets.UTF_8)));
            } catch (Exception e) { storageFailure = "Private transfer history is locked or unavailable. Unlock and reopen Vox; existing data is preserved."; throw new IllegalStateException(storageFailure, e); }
            return rows;
        }
    }
    private void index(JSONObject row) {
        String id = row.optString("id"), batch = row.optString("batch");
        if (!batch.isEmpty() && "out".equals(row.optString("direction"))) batchById.put(id, batch);
        else batchById.remove(id);
    }

    List<JSONObject> batch(String batch) {
        List<JSONObject> out = new ArrayList<>();
        if (batch == null || batch.isEmpty()) return out;
        synchronized (lock) {
            if (storageFailure != null) throw new IllegalStateException(storageFailure);
            for (java.util.Map.Entry<String, String> entry : batchById.entrySet()) {
                if (!batch.equals(entry.getValue())) continue;
                JSONObject row = find(entry.getKey());
                if (row != null && batch.equals(row.optString("batch"))) out.add(row);
            }
        }
        return out;
    }

    // Screen-scoped, never used as the source of a retry, save or receipt decision.
    static final class HistoryPage {
        private final java.util.Map<String, byte[]> encrypted = new java.util.HashMap<>();
        private final java.util.Map<String, JSONObject> rows = new java.util.HashMap<>();
    }

    List<JSONObject> recent(HistoryPage page) {
        List<JSONObject> result = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        synchronized (lock) {
            try (Cursor cursor = db.rawQuery("SELECT id,payload FROM transfers ORDER BY updated DESC LIMIT 101", null)) {
                while (cursor.moveToNext()) {
                    String id = cursor.getString(0);
                    byte[] payload = cursor.getBlob(1);
                    if (!java.util.Arrays.equals(page.encrypted.get(id), payload)) {
                        JSONObject row = new JSONObject(new String(vault.open(payload), StandardCharsets.UTF_8));
                        page.rows.put(id, row);
                        page.encrypted.put(id, payload);
                    }
                    seen.add(id);
                    result.add(page.rows.get(id));
                }
                page.encrypted.keySet().retainAll(seen);
                page.rows.keySet().retainAll(seen);
            } catch (Exception e) { throw new IllegalStateException("Private transfer history is unavailable.", e); }
        }
        return result;
    }
    JSONObject find(String id) {
        synchronized (lock) {
            try (Cursor cursor = db.rawQuery("SELECT payload FROM transfers WHERE id=?", new String[]{id})) {
                return cursor.moveToFirst() ? new JSONObject(new String(vault.open(cursor.getBlob(0)), StandardCharsets.UTF_8)) : null;
            } catch (Exception e) { throw new IllegalStateException("Private transfer record is unavailable.", e); }
        }
    }
    private void save(JSONObject row) throws Exception {
        synchronized (lock) {
            long now = System.currentTimeMillis(); row.put("updated", now);
            byte[] payload = vault.seal(row.toString().getBytes(StandardCharsets.UTF_8));
            db.execSQL("INSERT OR REPLACE INTO transfers(id,direction,state,updated,payload) VALUES(?,?,?,?,?)",
                    new Object[]{row.getString("id"), row.getString("direction"), row.getString("state"), now, payload});
            if (!db.inTransaction()) index(row);
            revision++;
        }
    }
    private void update(JSONObject row, String state, String detail) {
        if (row == null) return;
        try { row.put("state", state).put("detail", detail); save(row); }
        catch (Exception e) { throw new IllegalStateException("Private transfer record could not be saved.", e); }
    }
    private static boolean terminal(String state) { return state.equals("accepted") || state.equals("canceled") || state.equals("failed") || state.equals("uncertain") || state.equals("saved"); }
    private File stagedFile(JSONObject row) { return new File(root, "out-" + row.optString("id") + ".file"); }
    private long available() { return root.getUsableSpace(); }
    private long used() {
        File nativeRoot = new File(context.getNoBackupFilesDir(), "embedded-tailscale");
        return directoryBytes(root) + directoryBytes(new File(nativeRoot, "node/files")) + directoryBytes(new File(nativeRoot, "taildrop-native-inbox"));
    }
    private static long directoryBytes(File root) {
        long size = 0; File[] files = root.listFiles();
        if (files != null) for (File file : files) size += file.isDirectory() ? directoryBytes(file) : file.length();
        return size;
    }
    private void checkSpace(long size) {
        if (available() < TransferRules.FREE_RESERVE || used() >= TransferRules.MAX_STAGING || (size > 0 && (size > TransferRules.MAX_STAGING - used() || size > available() - TransferRules.FREE_RESERVE)))
            throw new IllegalStateException("Not enough private staging space (2 GiB combined budget and 256 MiB free reserve).");
    }
    private void deleteRecord(String id) {
        db.delete("transfers", "id=?", new String[]{id});
        batchById.remove(id);
        revision++;
    }

    private void cleanup() {
        long cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(7);
        long historyCutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(30);
        File[] files = root.listFiles(); if (files == null) return;
        for (File file : files) if (file.getName().endsWith(".partial") && file.lastModified() < cutoff) file.delete();
        for (JSONObject row : historyBefore(cutoff)) {
            if (row.optLong("updated") < cutoff && (row.optString("state").equals("failed") || row.optString("state").equals("canceled"))) stagedFile(row).delete();
            if (row.optLong("updated") < historyCutoff && (row.optString("direction").equals("out") && terminal(row.optString("state"))
                    || row.optString("direction").equals("in") && row.optString("state").equals("saved") && !receivedFile(row.optString("id")).isFile())) {
                synchronized (lock) { deleteRecord(row.optString("id")); }
            }
        }
    }
    void clearFinishedHistory() {
        synchronized (lock) {
            for (JSONObject row : history()) {
                String state = row.optString("state");
                // Private completed files and incomplete exports keep their actionable record.
                if (row.optString("direction").equals("out") && terminal(state)
                        || row.optString("direction").equals("in") && state.equals("saved") && !receivedFile(row.optString("id")).isFile()) {
                    stagedFile(row).delete(); deleteRecord(row.optString("id"));
                }
            }
        }
        runtime().reconcile();
        recoverIncoming();
    }
    private static String safeFailure(Exception e) {
        if (e instanceof SecurityException) return "File permission expired or was revoked. Reselect the source or choose Save elsewhere.";
        if (e instanceof InterruptedException) return "Transfer canceled.";
        if (e instanceof java.io.FileNotFoundException) return "File or destination is unavailable. Reselect the source or choose Save elsewhere.";
        if (e instanceof IllegalStateException || e instanceof IllegalArgumentException) {
            String message = e.getMessage();
            if (message != null && !message.contains("content:") && !message.contains("/") && !message.contains("\\")) return message;
        }
        return "File read, storage, or transfer operation failed. Check access and available space, then retry.";
    }
    private static String safeCategory(String error) {
        String value = error.toLowerCase(java.util.Locale.ROOT);
        if (value.contains("cancel")) return "Transfer canceled.";
        if (value.contains("timeout") || value.contains("deadline")) return "Transfer timed out; check recipient state before retrying.";
        if (value.contains("permission") || value.contains("denied") || value.contains("forbidden")) return "Recipient or tailnet policy rejected the transfer.";
        return "Taildrop transfer failed. Check recipient availability, enrollment, eligibility, and storage.";
    }
    private void channels() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        OngoingNotification.ensureChannel(context);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL_RECEIVED, "Taildrop received files", NotificationManager.IMPORTANCE_DEFAULT));
    }
    Notification progressNotification(String batch) {
        Intent open = new Intent(context, TaildropShareActivity.class).setAction(ACTION_HISTORY);
        PendingIntent pending = PendingIntent.getActivity(context, 7270, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent cancel = new Intent(context, TransferSendService.class).setAction("cancel").putExtra(EXTRA_BATCH, batch);
        PendingIntent cancelPending = PendingIntent.getService(context, batch.hashCode(), cancel, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(context, CHANNEL_TRANSFERS) : new Notification.Builder(context);
        NotificationIcons.apply(builder, true).setContentTitle("Vox — sending files via Taildrop")
                .setContentText("Open Vox for progress and per-file results.").setOngoing(true).setContentIntent(pending)
                .addAction(new Notification.Action.Builder(null, "Cancel", cancelPending).build());
        long bytes = 0, total = 0; boolean known = true;
        for (JSONObject row : batch(batch)) { bytes += row.optLong("bytes"); long size = row.optLong("size", -1); if (size < 0) known = false; else total += size; }
        builder.setProgress(1000, total > 0 ? (int)Math.min(1000, bytes * 1000 / total) : 0, !known || total == 0);
        return builder.build();
    }
    private void receivedNotification(JSONObject row) {
        try {
            // Launch the Android chooser directly; each receipt keeps its own file even
            // when transfer IDs have the same hash (chooser extras do not identify an intent).
            Intent intent = fileChooser(row, false).setIdentifier("taildrop-received-" + row.optString("id"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent open = PendingIntent.getActivity(context, row.optString("id").hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(context, CHANNEL_RECEIVED) : new Notification.Builder(context);
            context.getSystemService(NotificationManager.class).notify("taildrop-" + row.optString("id"), 1,
                    NotificationIcons.apply(builder, true).setContentTitle("Vox received a file")
                            .setContentText("Tap to choose an app to open the file.").setAutoCancel(true).setContentIntent(open).build());
            BatteryDiagnostics.notification("notify", 1, "taildrop-" + row.optString("id"),
                    "FileTransfers", "received_file_saved", "unknown");
        } catch (SecurityException ignored) { /* Receipt remains durable when posting is blocked. */ }
    }
    void closeForTests() {
        io.shutdownNow(); incoming.shutdownNow();
        try { io.awaitTermination(2, TimeUnit.SECONDS); incoming.awaitTermination(2, TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        db.close();
    }
}

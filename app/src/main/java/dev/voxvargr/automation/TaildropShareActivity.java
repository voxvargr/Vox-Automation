package dev.voxvargr.automation;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** A real review screen shared by Android Sharesheet and the in-app document picker. */
public final class TaildropShareActivity extends Activity {
    private static final int PICK_FILES = 410;
    private static final int PICK_FOLDER = 411;
    private static final int SAVE_ELSEWHERE = 412;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private FileTransfers transfers;
    private LinearLayout content;
    private String batch;
    private String destination;
    private String destinationName;
    private String saveItem;
    private String screen;
    private boolean loading;
    private boolean resumed;
    private boolean rackTrial;
    private long renderedRevision = -1;
    private final FileTransfers.HistoryPage recent = new FileTransfers.HistoryPage();
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            if (!loading && transfers != null && renderedRevision != transfers.revision()
                    && (FileTransfers.ACTION_HISTORY.equals(screen) || batch != null)) render();
            handler.postDelayed(this, 1200);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        try { transfers = FileTransfers.get(this); }
        catch (RuntimeException e) { error("Private transfer storage is unavailable. Unlock the device and reopen Vox."); return; }
        setTitle("Vox — Send via Taildrop");
        if (state != null) {
            batch = state.getString("batch"); destination = state.getString("destination"); destinationName = state.getString("destinationName");
            saveItem = state.getString("saveItem"); screen = state.getString("screen"); rackTrial = state.getBoolean("rackTrial");
            render();
            if (batch != null && transfers.batch(batch).isEmpty() && (Intent.ACTION_SEND.equals(getIntent().getAction()) || Intent.ACTION_SEND_MULTIPLE.equals(getIntent().getAction()))) importShare(getIntent());
        } else acceptIntent(getIntent());
    }
    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); setIntent(intent); acceptIntent(intent); }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("batch", batch); state.putString("destination", destination); state.putString("destinationName", destinationName);
        state.putString("saveItem", saveItem); state.putString("screen", screen); state.putBoolean("rackTrial", rackTrial); super.onSaveInstanceState(state);
    }
    @Override protected void onResume() { super.onResume(); resumed = true; handler.removeCallbacks(refresh); handler.postDelayed(refresh, 1200); }
    @Override protected void onPause() { resumed = false; handler.removeCallbacks(refresh); super.onPause(); }

    private void acceptIntent(Intent intent) {
        batch = null; destination = null; destinationName = null; loading = false;
        screen = intent.getAction(); rackTrial = false;
        if (FileTransfers.ACTION_HISTORY.equals(screen) || FileTransfers.ACTION_STORAGE.equals(screen)) { render(); return; }
        if (Intent.ACTION_SEND.equals(screen) || Intent.ACTION_SEND_MULTIPLE.equals(screen)) { batch = UUID.randomUUID().toString(); importShare(intent); return; }
        screen = FileTransfers.ACTION_PICK; render(); pickFiles();
    }

    private void importShare(Intent intent) {
        List<Uri> uris = new ArrayList<>();
        try {
            if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
                ArrayList<Uri> streams = Build.VERSION.SDK_INT >= 33 ? intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class) : intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (streams != null) uris.addAll(streams);
            } else {
                Uri stream = Build.VERSION.SDK_INT >= 33 ? intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class) : intent.getParcelableExtra(Intent.EXTRA_STREAM);
                if (stream != null) uris.add(stream);
            }
            ClipData clip = intent.getClipData();
            if (clip != null) for (int i = 0; i < clip.getItemCount(); i++) if (clip.getItemAt(i).getUri() != null) uris.add(clip.getItemAt(i).getUri());
            if (uris.isEmpty()) { render(); error("Share one or more files. Plain text and links are not file transfers."); return; }
            prepare(uris, intent.getFlags());
        } catch (RuntimeException e) { render(); error("This share does not contain supported file references."); }
    }

    private void prepare(List<Uri> uris, int flags) {
        if (batch == null) batch = UUID.randomUUID().toString();
        final String draft = batch;
        loading = true; render();
        transfers.io.execute(() -> {
            try {
                transfers.createDraft(uris, flags, draft);
                runOnUiThread(() -> { if (!isFinishing() && draft.equals(batch)) { loading = false; render(); } });
            } catch (Exception e) { runOnUiThread(() -> { loading = false; render(); error("Could not read the selected files. Choose at most 32 readable files and try again."); }); }
        });
    }

    private void render() {
        if (isFinishing() || transfers == null) return;
        renderedRevision = transfers.revision();
        try {
        ScrollView scroll = new ScrollView(this); content = new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL); content.setPadding(28, 24, 28, 24); scroll.addView(content); setContentView(scroll);
        content.setBackgroundColor(0xff10171c);
        if (transfers.storageProblem() != null) { text(transfers.storageProblem(), 18); return; }
        if (FileTransfers.ACTION_HISTORY.equals(screen)) { history(); return; }
        if (FileTransfers.ACTION_STORAGE.equals(screen)) { storage(); return; }
        text("Vox — Send via Taildrop", 22);
        text("Choose files and an eligible Tailscale device, then Send. Receiving and notification forwarding settings are independent.", 15);
        if (Build.VERSION.SDK_INT < 26) { text("Embedded Taildrop requires Android 8 or newer.", 17); return; }
        if (loading) { text("Reading selected file information…", 17); return; }
        List<JSONObject> files = transfers.batch(batch);
        if (files.isEmpty()) { button("Choose files", this::pickFiles); return; }
        boolean submitted = files.stream().anyMatch(row -> !"draft".equals(row.optString("state")));
        for (JSONObject row : files) text(row.optString("name") + " · " + size(row.optLong("size", -1)) + (submitted ? "\n" + describe(row) : ""), 16);
        if (submitted) {
            text(getString(R.string.taildrop_stats_detail), 14);
            button("Cancel unfinished files", () -> { transfers.cancelBatch(batch); render(); });
            button("File transfer history", () -> { screen = FileTransfers.ACTION_HISTORY; render(); });
        } else {
            text(destination == null ? "No destination selected" : "Destination: " + destinationName, 17);
            button("Choose eligible device", this::pickTarget);
            android.widget.CheckBox trial = new android.widget.CheckBox(this);
            trial.setText(R.string.taildrop_rack_trial);
            trial.setTextColor(0xfff4f7f8);
            trial.setMinHeight(Math.round(48 * getResources().getDisplayMetrics().density));
            trial.setChecked(rackTrial);
            trial.setOnCheckedChangeListener((button, checked) -> rackTrial = checked);
            content.addView(trial);
            text(getString(R.string.taildrop_rack_detail), 14);
            button("Send", () -> {
                if (destination == null) { error("Choose an eligible Taildrop device first."); return; }
                try { transfers.selectAndSchedule(this, batch, destination, destinationName, rackTrial); render(); }
                catch (Exception e) { error("Android could not start this transfer. Keep Vox visible, check sign-in, and try again."); }
            });
            button("Choose different files", () -> { batch = null; rackTrial = false; pickFiles(); });
        }
        button("Tailscale sign-in and connection status", () -> startActivity(new Intent(this, MainActivity.class)));
        } catch (RuntimeException unavailable) {
            if (content != null) { content.removeAllViews(); text("Private transfer records are unavailable. Unlock and reopen Vox; existing data is preserved.", 18); }
        }
    }

    private void pickTarget() {
        loading = true; render();
        transfers.io.execute(() -> {
            try {
                JSONArray targets = transfers.targets();
                runOnUiThread(() -> {
                    loading = false; render();
                    if (targets.length() == 0) { error("No eligible Taildrop devices are available. Sign in with the same personal user on untagged devices and enable Send Files in the tailnet."); return; }
                    String[] labels = new String[targets.length()];
                    for (int i = 0; i < labels.length; i++) {
                        JSONObject peer = targets.optJSONObject(i);
                        labels[i] = peer.optString("name", peer.optString("id")) + (peer.optBoolean("online") ? "" : " · availability unknown");
                    }
                    new AlertDialog.Builder(this).setTitle("Eligible Taildrop devices").setItems(labels, (dialog, which) -> {
                        JSONObject selected = targets.optJSONObject(which); destination = selected.optString("id"); destinationName = selected.optString("name", destination); render();
                    }).setNegativeButton("Cancel", null).show();
                });
            } catch (Exception e) { runOnUiThread(() -> { loading = false; render(); error("Could not load eligible devices. Check Tailscale sign-in and connection status in Vox."); }); }
        });
    }

    private void pickFiles() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(picker, PICK_FILES); } catch (RuntimeException e) { error("No document picker is available."); }
    }
    private void pickFolder(int request) {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(picker, request); } catch (RuntimeException e) { error("No folder picker is available."); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null) return;
        if (request == PICK_FILES) {
            List<Uri> sources = new ArrayList<>();
            if (data.getData() != null) sources.add(data.getData());
            if (data.getClipData() != null) for (int i = 0; i < data.getClipData().getItemCount(); i++) if (data.getClipData().getItemAt(i).getUri() != null) sources.add(data.getClipData().getItemAt(i).getUri());
            batch = UUID.randomUUID().toString(); prepare(sources, data.getFlags()); return;
        }
        if ((request == PICK_FOLDER || request == SAVE_ELSEWHERE) && data.getData() != null) {
            if (Build.VERSION.SDK_INT < 26) { error("Embedded Taildrop requires Android 8 or newer."); return; }
            Uri tree = data.getData();
            try {
                int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                if ((data.getFlags() & Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) == 0 || flags != (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION)) throw new SecurityException();
                getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                if (!DocumentsContract.isTreeUri(tree)) throw new IllegalArgumentException();
                if (request == SAVE_ELSEWHERE) transfers.saveElsewhere(saveItem, tree);
                else {
                    AutomationPrefs.get(this).edit().putString(FileTransfers.PREF_FOLDER, tree.toString()).putBoolean(FileTransfers.PREF_INBOX, false).commit();
                    ForwardRuntime.get(this).reconcile();
                }
                render();
            } catch (Exception e) { error("The selected folder does not provide persistent read/write access. Choose another folder or the private Vox inbox."); }
        }
    }

    private void storage() {
        text("Receive files via Taildrop", 22);
        text("Files first arrive in Vox’s private spool. A sender receipt confirms that private receipt; a separate folder save can still fail. Changing destinations applies to new incoming files.", 15);
        text(transfers.storageReady() ? (transfers.privateInbox() ? "Current destination: private Vox inbox" : "Current destination: selected folder") : "Incoming storage setup required", 17);
        button("Choose destination folder", () -> pickFolder(PICK_FOLDER));
        button("Use private Vox inbox", () -> new AlertDialog.Builder(this).setTitle("Use private Vox inbox?")
                .setMessage("Received files remain inside Vox and can be opened, shared, or saved elsewhere from history. Uninstalling Vox removes its private inbox.")
                .setPositiveButton("Use inbox", (d, w) -> {
                    AutomationPrefs.get(this).edit().putBoolean(FileTransfers.PREF_INBOX, true).putString(FileTransfers.PREF_FOLDER, "").commit();
                    ForwardRuntime.get(this).reconcile(); render();
                }).setNegativeButton("Cancel", null).show());
        button(transfers.receiveEnabled() ? "Turn receiving Off" : "Turn receiving On", () -> {
            if (!transfers.receiveEnabled() && !transfers.storageReady()) { error("Choose a usable folder or the private Vox inbox first."); return; }
            AutomationPrefs.get(this).edit().putBoolean(FileTransfers.PREF_RECEIVE, !transfers.receiveEnabled()).commit();
            ForwardRuntime.get(this).reconcile(); render();
        });
        text("Disabling receiving rejects new and resumed uploads and cancels active reception at a safe boundary. Already received files can finish saving. Outgoing transfers and notification forwarding keep their own settings.", 15);
        button("File transfer history", () -> { screen = FileTransfers.ACTION_HISTORY; render(); });
    }

    private void history() {
        text("File transfer history", 22);
        text("Accepted means the recipient accepted a file, not that it opened or exported it. Uncertain uploads need a recipient check before Retry.", 15);
        button("Send files", () -> { screen = FileTransfers.ACTION_PICK; batch = null; rackTrial = false; render(); pickFiles(); });
        button("Incoming destination", () -> { screen = FileTransfers.ACTION_STORAGE; render(); });
        List<JSONObject> history = transfers.recent(recent);
        if (history.isEmpty()) text("No file transfers yet.", 16);
        int shown = 0;
        for (JSONObject row : history) {
            if (++shown > 100) { text("Showing the 100 most recent records.", 14); break; }
            text((row.optString("direction").equals("in") ? "Received: " : "Sent: ") + row.optString("name"), 18);
            text(describe(row) + "\n" + new java.util.Date(row.optLong("created")), 14);
            String id = row.optString("id"); String state = row.optString("state");
            if (row.optString("direction").equals("in")) {
                if (row.has("local")) {
                    button("Open", () -> transfers.open(this, row, false)); button("Share", () -> transfers.open(this, row, true));
                    button("Send via Taildrop", () -> transfers.sendOnward(this, row));
                }
                if (TransferRules.canSaveIncoming(state)) button("Retry save", () -> { transfers.retrySave(id); render(); });
                if (row.has("local")) button("Save elsewhere", () -> { saveItem = id; pickFolder(SAVE_ELSEWHERE); });
            } else if (TransferRules.canRetryOutgoing(state)) button("Retry this file", () -> {
                Runnable retry = () -> {
                    try { transfers.retry(this, id); render(); } catch (Exception e) { error("Cannot retry this file. Reselect it if source access has expired."); }
                };
                if (state.equals("uncertain")) new AlertDialog.Builder(this).setTitle("Recipient may already have this file")
                        .setMessage("Check the recipient first. Retrying can create another copy.").setPositiveButton("Retry anyway", (d, w) -> retry.run()).setNegativeButton("Cancel", null).show();
                else retry.run();
            });
            else if (state.equals("ready") || state.equals("preparing") || state.equals("sending")) button("Cancel batch", () -> { transfers.cancelBatch(row.optString("batch")); render(); });
        }
        button("Clear finished history", () -> new AlertDialog.Builder(this).setMessage("Clear finished outgoing and exported incoming records and Vox-owned retry copies? Original files, private inbox files, and exported user files are preserved.")
                .setPositiveButton("Clear", (d, w) -> { transfers.clearFinishedHistory(); render(); }).setNegativeButton("Cancel", null).show());
    }

    private static String describe(JSONObject row) {
        String progress = row.optString("state") + " · " + size(row.optLong("bytes", 0)) + " / " + size(row.optLong("size", -1));
        progress += TransferTelemetry.describe(row, System.currentTimeMillis());
        if (!row.optString("targetName").isEmpty()) progress += " · " + row.optString("targetName");
        if (!row.optString("detail").isEmpty()) progress += "\n" + row.optString("detail");
        return progress;
    }
    private static String size(long bytes) { if (bytes < 0) return "unknown size"; if (bytes < 1024) return bytes + " B"; if (bytes < 1024 * 1024) return String.format(java.util.Locale.ROOT, "%.1f KiB", bytes / 1024d); return String.format(java.util.Locale.ROOT, "%.1f MiB", bytes / (1024d * 1024)); }
    private void text(String value, int size) { TextView label = new TextView(this); label.setText(value); label.setTextColor(0xfff4f7f8); label.setTextSize(size); label.setPadding(0, 10, 0, 10); content.addView(label); }
    private void button(String label, Runnable action) { Button button = new Button(this); button.setText(label); button.setOnClickListener(v -> action.run()); content.addView(button); }
    private void error(String message) { if (!isFinishing()) new AlertDialog.Builder(this).setMessage(message).setPositiveButton("OK", null).show(); }
}

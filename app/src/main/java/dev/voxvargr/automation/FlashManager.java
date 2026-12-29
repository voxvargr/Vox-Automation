package dev.voxvargr.automation;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;

import org.json.*;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** One bounded worker shared by the UI, foreground work and scheduled jobs. */
final class FlashManager {
    interface Task {
        String run(FlashArchive.Progress progress) throws Exception;
    }

    private static FlashManager instance;
    final Context context;
    final FlashStore store;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Runnable> listeners = new HashSet<>();
    volatile FlashInventory inventory;
    volatile File imported;
    volatile JSONObject manifest;
    volatile long importRevision;
    volatile String status = "Scan the installed applications and root framework to begin.";
    private volatile boolean busy;
    private Thread active;
    private Task pending;
    private String token;
    private Runnable foregroundUpdate;
    private char[] sensitive;
    private Runnable scheduledComplete;

    static synchronized FlashManager get(Context context) {
        if (instance == null) {
            try {
                instance = new FlashManager(context.getApplicationContext());
            } catch (Exception failed) {
                throw new IllegalStateException(
                        "Flash-a-holic private storage is unavailable", failed);
            }
        }
        return instance;
    }

    private FlashManager(Context context) throws Exception {
        this.context = context;
        store = new FlashStore(context);
        // A prior process cannot still own these app-private workers. Never resume a restore
        // implicitly.
        JSONObject previous = store.read("operation.json");
        if (previous.optBoolean("running")) {
            status =
                    "Previous operation was interrupted. Completed backups are retained; review"
                            + " compatibility and recovery reports.";
            store.write("operation.json", previous.put("running", false).put("status", status));
        }
        File[] abandoned = store.staging.listFiles();
        if (abandoned != null) for (File file : abandoned) FlashArchive.remove(file);
        File[] partials =
                store.backups.listFiles(file -> file.getName().matches("[a-f0-9-]{36}\\.partial"));
        if (partials != null) for (File file : partials) FlashArchive.remove(file);
    }

    synchronized boolean busy() {
        return busy;
    }

    synchronized void listen(Runnable listener) {
        listeners.add(listener);
    }

    synchronized void unlisten(Runnable listener) {
        listeners.remove(listener);
    }

    private void publish() {
        main.post(
                () -> {
                    List<Runnable> copy;
                    synchronized (this) {
                        copy = new ArrayList<>(listeners);
                    }
                    for (Runnable listener : copy) listener.run();
                    if (foregroundUpdate != null) foregroundUpdate.run();
                });
    }

    void progress(String value) throws IOException {
        FlashArchive.cancelled();
        status = value;
        publish();
    }

    synchronized void start(String title, Task task, boolean foreground, char[] password)
            throws Exception {
        start(title, task, foreground, password, null);
    }

    synchronized void start(
            String title, Task task, boolean foreground, char[] password, Runnable finished)
            throws Exception {
        if (busy) {
            if (password != null) Arrays.fill(password, '\0');
            throw new IOException("Another Flash-a-holic operation is active");
        }
        busy = true;
        pending = task;
        sensitive = password;
        status = title;
        token = UUID.randomUUID().toString();
        scheduledComplete = finished;
        try {
            store.write(
                    "operation.json",
                    new JSONObject()
                            .put("running", true)
                            .put("operation", title)
                            .put("started", System.currentTimeMillis()));
            if (foreground)
                context.startForegroundService(
                        new Intent(context, FlashService.class).putExtra("token", token));
            else launch(token, null);
        } catch (Exception e) {
            busy = false;
            pending = null;
            wipe();
            throw e;
        }
        publish();
    }

    synchronized boolean launch(String expected, Runnable complete) {
        if (!busy || pending == null || !Objects.equals(expected, token)) return false;
        Task task = pending;
        pending = null;
        Runnable finished = complete != null ? complete : scheduledComplete;
        active =
                new Thread(
                        () -> {
                            String outcome;
                            try {
                                FlashArchive.cancelled();
                                outcome = task.run(this::progress);
                            } catch (Exception failure) {
                                outcome = FlashEngine.failure(failure);
                            } finally {
                                synchronized (this) {
                                    wipe();
                                }
                            }
                            try {
                                store.write(
                                        "operation.json",
                                        new JSONObject()
                                                .put("running", false)
                                                .put("status", outcome)
                                                .put("finished", System.currentTimeMillis()));
                            } catch (Exception ignored) {
                                outcome += "\nCould not save operation report";
                            }
                            synchronized (this) {
                                status = outcome;
                                busy = false;
                                active = null;
                            }
                            publish();
                            if (finished != null) main.post(finished);
                        },
                        "vox-flash-work");
        active.start();
        return true;
    }

    synchronized void cancel() {
        if (active != null) {
            active.interrupt();
            status = "Cancellation requested; waiting for the current safe boundary";
        } else if (pending != null) {
            pending = null;
            busy = false;
            wipe();
            status = "Cancelled before work started";
        }
        publish();
    }

    synchronized String operationToken() {
        return token;
    }

    synchronized void cancel(String expected) {
        if (Objects.equals(token, expected)) cancel();
    }

    synchronized void setForegroundUpdate(Runnable listener) {
        foregroundUpdate = listener;
    }

    private void wipe() {
        if (sensitive != null) {
            Arrays.fill(sensitive, '\0');
            sensitive = null;
        }
    }

    void scan() throws Exception {
        start(
                "Scanning installed applications and requesting root",
                p -> {
                    inventory = FlashInventory.scan(context, true);
                    store.write(
                            "inventory-report.json",
                            new JSONObject()
                                    .put("device", inventory.device)
                                    .put("issues", inventory.issues));
                    return "Inventory ready. "
                            + inventory.rootDescription
                            + "\n"
                            + "Installed user apps and label-matched ecosystem candidates are"
                            + " listed with their actual packages.";
                },
                false,
                null);
    }

    void importBackup(Uri uri, char[] password) throws Exception {
        start(
                "Importing encrypted backup",
                p -> {
                    File source = new File(store.staging, UUID.randomUUID() + ".incoming");
                    File directory = new File(store.staging, "import-" + UUID.randomUUID());
                    try {
                        try (InputStream in = context.getContentResolver().openInputStream(uri);
                                OutputStream out = new FileOutputStream(source)) {
                            if (in == null) throw new IOException("Backup cannot be opened");
                            FlashArchive.copy(in, out, Long.MAX_VALUE, store.staging);
                        }
                        JSONObject checked = FlashArchive.read(source, directory, password, p);
                        if (imported != null) FlashArchive.remove(imported);
                        imported = directory;
                        manifest = checked;
                        importRevision++;
                        return "Backup authenticated and all contents verified. Select individual"
                                + " components in Restore Backup.";
                    } finally {
                        java.nio.file.Files.deleteIfExists(source.toPath());
                    }
                },
                true,
                password);
    }

    void backup(List<FlashInventory.Item> selected, char[] password, boolean compress)
            throws Exception {
        start(
                "Creating encrypted backup",
                p -> {
                    FlashPreparation.Plan plan = FlashPreparation.modules(context, selected, p);
                    if (inventory != null
                            && inventory.issues.length() > 0
                            && selected.stream()
                                    .anyMatch(
                                            item ->
                                                    item.kind.equals("module_snapshot")
                                                            || item.part.equals(
                                                                    "complete_root_state")))
                        plan.failures.put(
                                new JSONObject()
                                        .put("label", "Module installer inventory")
                                        .put(
                                                "reason",
                                                "Module inventory has unresolved entries; not every"
                                                        + " installer can be confirmed. Review"
                                                        + " inventory-report."));
                    File result =
                            FlashEngine.create(
                                    context, plan.items, password, compress, p, plan.failures);
                    JSONObject metadata = store.read(result.getName() + ".json");
                    return "Backup verified locally: "
                            + result.getName()
                            + "\nCaptured "
                            + metadata.optInt("components")
                            + " components; failures "
                            + metadata.optJSONArray("failures").length()
                            + "; absent/not applicable directories "
                            + metadata.optJSONArray("notApplicable").length()
                            + ". Select a Tailscale destination now. This private copy is removed"
                            + " by uninstall/factory reset; export off-device before flashing.";
                },
                true,
                password);
    }

    synchronized void restore(Set<String> selected) throws Exception {
        restore(selected, importRevision);
    }

    synchronized void restore(Set<String> selected, long expectedRevision) throws Exception {
        if (busy) throw new IOException("Another Flash-a-holic operation is active");
        if (expectedRevision != importRevision)
            throw new IOException(
                    "Imported backup changed; review and select components from the current backup"
                            + " first");
        final File source = imported;
        final JSONObject checked = manifest;
        if (source == null || checked == null)
            throw new IOException("Import and verify a backup first");
        start(
                "Restoring selected components",
                p -> {
                    JSONObject result = FlashRestore.restore(context, source, checked, selected, p);
                    int restored = 0, failed = 0, skipped = 0;
                    JSONArray results = result.getJSONArray("results");
                    for (int i = 0; i < results.length(); i++) {
                        String state = results.getJSONObject(i).getString("status");
                        if (state.equals("restored")) restored++;
                        else if (state.equals("failed")) failed++;
                        else skipped++;
                    }
                    return "Restore report: "
                            + restored
                            + " restored, "
                            + failed
                            + " failed, "
                            + skipped
                            + " skipped. Review Compatibility & Verification and required manual"
                            + " actions.";
                },
                true,
                null);
    }

    synchronized void exportModule(Uri destination, String relative, long expectedRevision)
            throws Exception {
        if (busy
                || expectedRevision != importRevision
                || imported == null
                || manifest == null
                || relative == null
                || !relative.matches("payload/c[0-9]{6}/original\\.zip"))
            throw new IOException(
                    "Verified module source changed; import/review the backup before exporting");
        File source = new File(imported, relative);
        JSONObject current = manifest;
        start(
                "Exporting exact original installer ZIP",
                p -> {
                    String expected = null;
                    JSONArray entries = current.getJSONArray("entries");
                    for (int i = 0; i < entries.length(); i++)
                        if (relative.equals(entries.getJSONObject(i).getString("path")))
                            expected = entries.getJSONObject(i).getString("sha256");
                    if (expected == null)
                        throw new IOException(
                                "Original ZIP is not bound to the authenticated manifest");
                    FlashDocuments.export(context, source, destination, expected);
                    return "Original installer ZIP exported unchanged and destination checksum"
                            + " verified. Choose it in your root manager when ready; no"
                            + " framework identification was needed.";
                },
                true,
                null);
    }
}

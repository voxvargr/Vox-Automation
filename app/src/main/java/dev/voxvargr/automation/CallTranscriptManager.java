package dev.voxvargr.automation;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Recordings/calls scanner and verified manual or automatic call-worker queue. */
final class CallTranscriptManager {
    interface Listener {
        void status(String message);
        void complete(String message);
    }

    private static final String PREFS = "call_transcripts";
    private static final String FOLDER = "recordings_tree";
    private static final String FOLDER_LABEL = "recordings_tree_label";
    private static final String LAST_STATUS = "last_status";
    private static final long RUN_LIMIT_MS = 9L * 60L * 1000L;
    private static final long READY_LIMIT_MS = 60_000L;
    private static final long STABILITY_MS = 1500L;
    private static final long POLL_MS = 10_000L;
    private static final long FREE_RESERVE = 256L * 1024L * 1024L;
    private static final int MAX_DIRECTORY_DEPTH = 32;
    private static final String PARENT_DOCUMENT_ID = "parent_document_id";
    private static final String[] DOCUMENT_PROJECTION = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
    };
    private static volatile CallTranscriptManager instance;

    static CallTranscriptManager get(Context context) {
        if (instance == null) synchronized (CallTranscriptManager.class) {
            if (instance == null) instance = new CallTranscriptManager(context.getApplicationContext());
        }
        return instance;
    }

    private static final class Entry {
        final Uri uri;
        final String parentDocumentId;
        final String name;
        final long size;
        final long modified;

        Entry(Uri uri, String parentDocumentId, String name, long size, long modified) {
            this.uri = uri;
            this.parentDocumentId = parentDocumentId;
            this.name = name;
            this.size = size;
            this.modified = modified;
        }
    }

    private static final class PendingDirectory {
        final String documentId;
        final int depth;

        PendingDirectory(String documentId, int depth) {
            this.documentId = documentId;
            this.depth = depth;
        }
    }

    private static final class TreeScan {
        final List<Entry> files;
        final Set<String> scopedEntryNames;
        final Set<String> scannedDirectoryIds;
        final int directoriesScanned;
        final int recognizedAudioCount;
        final int eligibleAudioCount;
        final int unavailableAudioSizeCount;
        final int emptyAudioCount;
        final int oversizedAudioCount;
        final int unsupportedFileCount;

        TreeScan(List<Entry> files, Set<String> scopedEntryNames,
                 Set<String> scannedDirectoryIds, int directoriesScanned,
                 int recognizedAudioCount, int eligibleAudioCount,
                 int unavailableAudioSizeCount, int emptyAudioCount,
                 int oversizedAudioCount, int unsupportedFileCount) {
            this.files = files;
            this.scopedEntryNames = scopedEntryNames;
            this.scannedDirectoryIds = scannedDirectoryIds;
            this.directoriesScanned = directoriesScanned;
            this.recognizedAudioCount = recognizedAudioCount;
            this.eligibleAudioCount = eligibleAudioCount;
            this.unavailableAudioSizeCount = unavailableAudioSizeCount;
            this.emptyAudioCount = emptyAudioCount;
            this.oversizedAudioCount = oversizedAudioCount;
            this.unsupportedFileCount = unsupportedFileCount;
        }
    }

    private final Context context;
    private final ContentResolver resolver;
    private final CallTranscriptStore store;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r ->
            new Thread(r, "vox-call-transcripts"));
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private volatile String currentRequest = "";
    private volatile String status;
    private volatile boolean automaticRun;
    private volatile boolean automaticPending = true;
    private volatile long runGeneration;
    private volatile long automaticDeadline;

    private CallTranscriptManager(Context context) {
        this.context = context;
        resolver = context.getContentResolver();
        store = new CallTranscriptStore(context);
        status = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(LAST_STATUS, "Choose Recordings/calls and the Tailscale desktop.");
    }

    synchronized void setFolder(Activity activity, Uri tree, int flags) throws Exception {
        if (running.get()) throw new IllegalStateException("Wait for the active recording check to finish");
        if (tree == null) {
            throw new IllegalArgumentException("Choose the Recordings/calls folder itself");
        }
        try {
            DocumentsContract.getTreeDocumentId(tree);
        } catch (IllegalArgumentException invalidTree) {
            throw new IllegalArgumentException("Choose the Recordings/calls folder itself", invalidTree);
        }
        int grant = flags & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if ((grant & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0
                || (grant & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0) {
            throw new SecurityException("The folder needs read and write access");
        }
        activity.getContentResolver().takePersistableUriPermission(tree, grant);
        String folderLabel = verifyRootDirectory(tree);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(FOLDER, tree.toString())
                .putString(FOLDER_LABEL, folderLabel).apply();
        setStatus("Recordings folder selected. Choose the Tailscale desktop, then check recordings.");
    }

    synchronized void selectDesktop(String peer, String name) throws Exception {
        if (running.get()) throw new IllegalStateException("Wait for the active recording check to finish before changing desktops.");
        AiChatManager.get(context).selectDesktop(peer, name);
        setStatus("Desktop selected for chat and transcripts. Existing queued recordings keep their original desktop.");
    }

    synchronized void importConnection(Uri uri) throws Exception {
        if (running.get()) throw new IllegalStateException("Wait for the active recording check to finish");
        byte[] encoded = readUri(uri, 64 * 1024);
        CallTranscriptProtocol.Connection parsed = CallTranscriptProtocol.parseConnection(encoded);
        store.saveConnection(encoded);
        setStatus("Desktop worker configured for " + shortId(parsed.peerId) + ".");
    }

    void clearConnection() {
        CallTranscriptAuto.setEnabled(context, false);
        store.clearConnection();
        setStatus("Desktop connection removed.");
    }

    String recoverInterruptedCreations() throws Exception {
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("Wait for the active recording check to finish");
        }
        try {
            cancelled.set(false);
            Uri tree = folder();
            if (tree == null) throw new IllegalStateException("Choose Recordings/calls first");
            TreeScan scan = scanTree(tree);
            Set<String> names = scan.scopedEntryNames;
            JSONObject journal = store.journal();
            migrateLegacyParentBindings(journal, tree, scan.files);
            String legacyRoot = CallTranscriptFolderRules.requireParentDocumentId(
                    DocumentsContract.getTreeDocumentId(tree));
            JSONArray rows = journal.getJSONArray("jobs");
            int cleared = 0;
            int blocked = 0;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null || !tree.toString().equals(row.optString("tree_uri"))) continue;
                String parentDocumentId = row.optString(PARENT_DOCUMENT_ID);
                String recoveryParent = parentDocumentId.isEmpty() ? legacyRoot : parentDocumentId;
                String stem;
                try { stem = CallTranscriptProtocol.stem(row.getString("name")); }
                catch (Exception invalid) { continue; }
                for (String[] item : new String[][] {
                        {"text_create_started", "text_uri", stem + ".txt"},
                        {"json_create_started", "json_uri", stem + ".transcript.json"},
                        {"failure_create_started", "failure_uri", stem + ".transcript.failed.json"}
                }) {
                    if (!row.optBoolean(item[0])) continue;
                    if (!scan.scannedDirectoryIds.contains(recoveryParent)) {
                        blocked++;
                        mark(row, "conflict", "The recorded parent folder is no longer inside the selected recording tree");
                    } else if (row.has(item[1])) {
                        boolean ownedInParent = false;
                        for (Entry entry : scan.files) {
                            if (recoveryParent.equals(entry.parentDocumentId)
                                    && row.optString(item[1]).equals(entry.uri.toString())
                                    && item[2].equals(entry.name)) {
                                ownedInParent = true;
                                break;
                            }
                        }
                        if (ownedInParent) {
                            row.put(item[0], false);
                            cleared++;
                        } else {
                            blocked++;
                            mark(row, "conflict", "The interrupted sidecar is no longer in its recorded parent folder");
                        }
                    } else if (names.contains(CallTranscriptFolderRules.scopedNameKey(
                            recoveryParent, item[2]))) {
                        blocked++;
                        mark(row, "conflict", "An interrupted sidecar exists; inspect or remove it before recovery: "
                                + item[2]);
                    } else {
                        row.put(item[0], false);
                        mark(row, row.has("job_id") ? "processing" : "discovered",
                                "Interrupted create marker safely cleared after an explicit parent-folder check");
                        cleared++;
                    }
                }
            }
            store.saveJournal(journal);
            String result = "Recovery check cleared " + cleared + " safe marker" + (cleared == 1 ? "" : "s")
                    + "; " + blocked + " existing sidecar" + (blocked == 1 ? " needs" : "s need")
                    + " manual review.";
            setStatus(result);
            return result;
        } finally {
            running.set(false);
        }
    }

    String folderSummary() {
        Uri tree = folder();
        if (tree == null) return "Folder: not selected";
        String label = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(FOLDER_LABEL, "");
        return label == null || label.isEmpty() ? "Folder: selected" : "Folder: " + label;
    }

    String connectionSummary() {
        try {
            CallTranscriptProtocol.Connection connection = store.connection();
            return connection == null ? "Desktop: not configured"
                    : "Desktop: " + shortId(connection.peerId) + " on port " + CallTranscriptProtocol.PORT;
        } catch (Exception failure) {
            return "Desktop selection unavailable; choose the Tailscale desktop again";
        }
    }

    String status() {
        return status;
    }

    String modelDiagnostic() {
        try {
            CallTranscriptProtocol.Connection connection = store.connection();
            Uri tree = folder();
            return connection == null || tree == null ? "" : store.modelDiagnostic(connection.peerId, tree.toString());
        } catch (Exception unavailable) { return ""; }
    }

    boolean isRunning() {
        return running.get();
    }

    void validateReadyForSchedule() throws Exception {
        if (android.os.Build.VERSION.SDK_INT < 26) {
            throw new IllegalStateException("Call transcript transfers require Android 8 or newer");
        }
        Uri tree = folder();
        if (tree == null) throw new IllegalStateException("Choose Recordings/calls first");
        String folderLabel = verifyRootDirectory(tree);
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(FOLDER_LABEL, folderLabel).apply();
        if (store.connection() == null) throw new IllegalStateException("Choose the Tailscale desktop first");
        if (running.get()) throw new IllegalStateException("A recording check is already running");
    }

    boolean start(Listener listener) {
        return start(listener, false);
    }

    boolean startAutomatic(Listener listener) {
        return start(listener, true);
    }

    boolean hasAutomaticPending() { return automaticPending; }

    synchronized void cancelAutomatic() {
        if (running.get() && automaticRun) cancel();
    }

    private synchronized boolean start(Listener listener, boolean automatic) {
        if (TranscriptRetirement.retired()) {
            setStatus("Desktop transcription is retired. Use Phone+ on-device transcription.");
            listener.complete(status);
            return false;
        }
        if (!running.compareAndSet(false, true)) return false;
        automaticRun = automatic;
        runGeneration++;
        automaticDeadline = android.os.SystemClock.elapsedRealtime() + 120_000L;
        automaticPending = true;
        cancelled.set(false);
        io.execute(() -> {
            String result;
            try {
                result = run(listener, automatic);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                result = "Recording check stopped; pending work is safe to retry.";
            } catch (Exception failure) {
                result = "Recording check needs attention: " + safeFailure(failure);
                AutomationPrefs.log(context, result);
            } finally {
                currentRequest = "";
                automaticRun = false;
                running.set(false);
            }
            setStatus(result);
            listener.complete(result);
            if (!automatic) CallTranscriptAuto.afterManualRun(context);
        });
        return true;
    }

    synchronized void cancel() {
        cancelled.set(true);
        long generation = runGeneration;
        Handler main = new Handler(Looper.getMainLooper());
        for (long delay : new long[] {0L, 100L, 500L, 1500L}) {
            main.postDelayed(() -> {
                if (generation != runGeneration || !cancelled.get()) return;
                String request = currentRequest;
                if (!request.isEmpty()) ForwardRuntime.get(context).cancel(request);
            }, delay);
        }
    }

    private String run(Listener listener, boolean automatic) throws Exception {
        final long deadline = System.currentTimeMillis() + (automatic ? 120_000L : RUN_LIMIT_MS);
        Uri tree = folder();
        if (tree == null) throw new IllegalStateException("Choose Recordings/calls first");
        CallTranscriptProtocol.Connection connection = store.connection();
        if (connection == null) throw new IllegalStateException("Choose the Tailscale desktop first");
        cleanupPrivateStages();
        ForwardRuntime runtime = ForwardRuntime.get(context);
        String demand = "call-transcripts";
        runtime.acquire(demand);
        try {
            update(listener, "Connecting to the private Vox network...");
            long readyUntil = System.currentTimeMillis() + (automatic ? 30_000L : READY_LIMIT_MS);
            while (!runtime.ready() && System.currentTimeMillis() < readyUntil) {
                checkCancelled();
                Thread.sleep(500L);
            }
            if (!runtime.ready()) throw new IllegalStateException("Private connection is not ready; open connection status and sign in");
            health(runtime, connection);

            JSONObject journal = store.journal();
            CallTranscriptOptions.initializeOutcomes(store, journal);
            // Retrieve accepted work first so a large upload backlog cannot starve results.
            int completed = automatic
                    ? pollAndPublish(runtime, connection, tree, journal, listener, deadline, true) : 0;
            update(listener, "Scanning the selected recording tree...");
            TreeScan first = scanTree(tree);
            update(listener, "Checking that recording files have finished saving...");
            Thread.sleep(STABILITY_MS);
            TreeScan second = scanTree(tree);
            migrateLegacyParentBindings(journal, tree, second.files);
            store.saveJournal(journal);
            Map<String, Entry> stable = stableAudio(first.files, second.files);
            Set<String> names = scopedNames(second.files);
            Set<String> allNames = second.scopedEntryNames;
            Set<String> duplicateStems = duplicateStems(stable.values());
            int skippedDuplicates = duplicateStems.size();
            int discovered = 0;
            int uploaded = 0;
            int filtered = 0;
            int unknownDuration = 0;
            boolean incomplete = false;

            for (Entry audio : stable.values()) {
                checkCancelled();
                if (System.currentTimeMillis() >= deadline) { incomplete = true; break; }
                String stem = CallTranscriptProtocol.stem(audio.name);
                String scopedStem = CallTranscriptFolderRules.scopedStemKey(
                        audio.parentDocumentId, audio.name);
                if (duplicateStems.contains(scopedStem)) continue;
                JSONObject existing = CallTranscriptStore.findByUri(journal, audio.uri.toString());
                boolean hasText = names.contains(CallTranscriptFolderRules.scopedNameKey(
                        audio.parentDocumentId, stem + ".txt"));
                boolean hasJson = names.contains(CallTranscriptFolderRules.scopedNameKey(
                        audio.parentDocumentId, stem + ".transcript.json"));
                boolean hasFailure = names.contains(CallTranscriptFolderRules.scopedNameKey(
                        audio.parentDocumentId, stem + ".transcript.failed.json"));
                if (hasText && existing == null) continue;
                JSONObject row = CallTranscriptStore.source(journal, audio.uri.toString(), audio.name);
                if (!CallTranscriptProtocol.belongsToDesktop(row, connection.peerId)) continue;
                boolean blockedByDirectoryName = (!hasText && allNames.contains(
                        CallTranscriptFolderRules.scopedNameKey(audio.parentDocumentId, stem + ".txt")))
                        || (!hasJson && allNames.contains(CallTranscriptFolderRules.scopedNameKey(
                        audio.parentDocumentId, stem + ".transcript.json")));
                boolean sameSourceVersion = row.has("job_id")
                        && tree.toString().equals(row.optString("tree_uri"))
                        && audio.parentDocumentId.equals(row.optString(PARENT_DOCUMENT_ID))
                        && row.optLong("size", -1) == audio.size
                        && row.optLong("modified", Long.MIN_VALUE) == audio.modified
                        && audio.name.equals(row.optString("name"));
                if (sameSourceVersion && isFiltered(row.optString("state"))) {
                    if (CallTranscriptOptions.ignoreShort(context)) {
                        if ("duration_unknown".equals(row.optString("state"))) unknownDuration++;
                        else filtered++;
                        continue;
                    }
                    mark(row, "discovered", "Duration filter disabled; checking this source again");
                }
                discovered++;
                if (blockedByDirectoryName) {
                    mark(row, "conflict", "A folder already uses a required sidecar name; Vox will not overwrite it");
                    store.saveJournal(journal);
                    continue;
                }
                if (!sameSourceVersion && (row.optBoolean("text_create_started")
                        || row.optBoolean("json_create_started")
                        || row.optBoolean("failure_create_started"))) {
                    mark(row, "conflict", "The source moved or changed while sidecar creation was interrupted; use the explicit recovery check first");
                    store.saveJournal(journal);
                    continue;
                }
                if ((hasText || hasJson || hasFailure) && !sameSourceVersion) {
                    mark(row, "conflict", "The recording changed while an older sidecar still exists; "
                            + "preserve or remove the stale sidecars explicitly before retrying");
                    store.saveJournal(journal);
                    continue;
                }
                if (hasText && !row.has("text_uri")) {
                    mark(row, "conflict", "A text sidecar exists but was not created by this Vox queue");
                    store.saveJournal(journal);
                    continue;
                }
                if (hasJson && !row.has("json_uri")) {
                    mark(row, "conflict", "A structured sidecar exists but was not created by this Vox queue");
                    store.saveJournal(journal);
                    continue;
                }
                if (hasFailure && !row.has("failure_uri")) {
                    mark(row, "conflict", "A failure sidecar exists but was not created by this Vox queue");
                    store.saveJournal(journal);
                    continue;
                }
                if (sameSourceVersion && hasText && isFinal(row.optString("state"))) continue;
                if (sameSourceVersion && hasFailure && "worker_failed".equals(row.optString("state"))) {
                    if (ownedFailureMarkerMatches(tree, row, stem + ".transcript.failed.json")) continue;
                    mark(row, "conflict", "The Vox-owned failure sidecar moved or changed; no recording was re-uploaded");
                    store.saveJournal(journal);
                    continue;
                }
                if (!sameSourceVersion) resetForNewSource(row);
                if (!hasText) {
                    row.remove("text_uri");
                    row.remove("text_sha256");
                }
                if (!hasJson) {
                    row.remove("json_uri");
                    row.remove("json_sha256");
                }
                if (!hasFailure) {
                    row.remove("failure_uri");
                    row.remove("failure_sha256");
                }
                if (sameSourceVersion && isFinal(row.optString("state"))) {
                    mark(row, "processing", "Previously returned sidecars were removed; retrieving them again");
                }
                row.put("tree_uri", tree.toString())
                        .put(PARENT_DOCUMENT_ID, audio.parentDocumentId).put("name", audio.name)
                        .put("size", audio.size).put("modified", audio.modified);
                String workerPeer = row.optString("worker_peer_id");
                if (!workerPeer.isEmpty() && !workerPeer.equals(connection.peerId)) {
                    continue;
                }
                row.put("worker_peer_id", connection.peerId);
                store.saveJournal(journal);
                String priorState = row.optString("state");
                if (sameSourceVersion && ("uploaded".equals(priorState)
                        || "processing".equals(priorState)
                        || "result_error".equals(priorState)
                        || "returning_json".equals(priorState)
                        || "saved_ack_pending".equals(priorState)
                        || isFinal(priorState))) {
                    continue;
                }
                if (sameSourceVersion && ("staged".equals(priorState)
                        || "retry_upload".equals(priorState))) {
                    try {
                        if (desktopAlreadyHasJob(runtime, connection, row)) {
                            store.saveJournal(journal);
                            continue;
                        }
                    } catch (InterruptedException cancelled) {
                        throw cancelled;
                    } catch (Exception failure) {
                        mark(row, "retry_upload", "Could not safely reconcile the prior upload receipt: "
                                + safeFailure(failure));
                        store.saveJournal(journal);
                        continue;
                    }
                }
                try {
                    update(listener, "Preparing recording " + discovered + " for verified upload...");
                    File stage = stage(audio, row, journal);
                    try {
                        if (CallTranscriptOptions.ignoreShort(context)) {
                            long duration = CallTranscriptDuration.readMillis(stage);
                            row.put("duration_ms", duration);
                            if (CallTranscriptDuration.classify(duration, true)
                                    != CallTranscriptDuration.Decision.KEEP) {
                                mark(row, duration < 0 ? "duration_unknown" : "skipped_short",
                                        duration < 0 ? "Duration unavailable; withheld while the short-recording filter is enabled"
                                                : "Recording is shorter than five seconds; skipped");
                                if (duration < 0) unknownDuration++;
                                else filtered++;
                                store.saveJournal(journal);
                                continue;
                            }
                        }
                        update(listener, "Uploading " + audio.name + " to the desktop worker...");
                        upload(runtime, connection, row, stage);
                        uploaded++;
                        mark(row, "uploaded", "Desktop accepted the complete recording");
                    } finally {
                        if (stage.exists() && !stage.delete()) stage.deleteOnExit();
                    }
                    store.saveJournal(journal);
                } catch (InterruptedException cancelled) {
                    throw cancelled;
                } catch (Exception failure) {
                    mark(row, "retry_upload", "Upload did not complete: " + safeFailure(failure));
                    store.saveJournal(journal);
                }
            }

            completed += pollAndPublish(runtime, connection, tree, journal, listener, deadline, automatic);
            int allPending = pendingCount(journal, tree, "");
            int pending = pendingCount(journal, tree, connection.peerId);
            automaticPending = incomplete || pending > 0;
            CallTranscriptOptions.deliverOutcomes(context, store, journal, tree.toString());
            int failed = failedCount(journal, tree);
            StringBuilder summary = new StringBuilder("Recording check finished: scanned ")
                    .append(second.files.size()).append(" file")
                    .append(second.files.size() == 1 ? "" : "s").append(" in ")
                    .append(second.directoriesScanned).append(" folder")
                    .append(second.directoriesScanned == 1 ? "" : "s").append(", found ")
                    .append(second.eligibleAudioCount).append(" eligible audio file")
                    .append(second.eligibleAudioCount == 1 ? "" : "s")
                    .append("; recognized ").append(second.recognizedAudioCount)
                    .append(" supported audio filename")
                    .append(second.recognizedAudioCount == 1 ? "" : "s")
                    .append(" (").append(second.unavailableAudioSizeCount)
                    .append(" size unavailable, ").append(second.emptyAudioCount)
                    .append(" empty, ").append(second.oversizedAudioCount)
                    .append(" over 512 MiB), ").append(second.unsupportedFileCount)
                    .append(" other/sidecar file")
                    .append(second.unsupportedFileCount == 1 ? "" : "s").append("; ")
                    .append(discovered).append(" missing transcript")
                    .append(discovered == 1 ? "" : "s")
                    .append(", ").append(uploaded).append(" uploaded, ")
                    .append(completed).append(" returned, ").append(failed).append(" failed, ")
                    .append(pending).append(" pending, ").append(filtered)
                    .append(" under five seconds skipped, ").append(unknownDuration)
                    .append(" duration unavailable and withheld");
            if (skippedDuplicates > 0) summary.append(", ").append(skippedDuplicates)
                    .append(" duplicate filename conflict").append(skippedDuplicates == 1 ? "" : "s");
            summary.append('.');
            if (allPending > pending) summary.append(" ").append(allPending - pending)
                    .append(" queued recording(s) wait for their original desktop; select it to resume.");
            if (pending > 0) summary.append(CallTranscriptAuto.enabled(context)
                    ? " Automatic retrieval will continue in background jobs."
                    : " Use Check recordings again later; no audio will be duplicated.");
            return summary.toString();
        } finally {
            try {
                JSONObject outcomes = store.journal();
                CallTranscriptOptions.initializeOutcomes(store, outcomes);
                CallTranscriptOptions.deliverOutcomes(context, store, outcomes, tree.toString());
            } catch (Exception outcomeFailure) {
                AutomationPrefs.log(context, "Call transcript outcome notices need a later check");
            }
            runtime.release(demand);
        }
    }

    private File stage(Entry audio, JSONObject row, JSONObject journal) throws Exception {
        if (audio.size <= 0 || audio.size > CallTranscriptProtocol.MAX_AUDIO_BYTES) {
            throw new IllegalStateException("Recording is empty or exceeds the 512 MiB limit: " + audio.name);
        }
        File directory = privateDirectory();
        StatFs stats = new StatFs(directory.getAbsolutePath());
        if (stats.getAvailableBytes() - audio.size < FREE_RESERVE) {
            throw new IllegalStateException("Not enough private space to stage this recording safely");
        }
        File partial = new File(directory, "stage-" + UUID.randomUUID() + ".partial");
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long count = 0;
        try (InputStream input = resolver.openInputStream(audio.uri);
             FileOutputStream output = new FileOutputStream(partial)) {
            if (input == null) throw new IllegalStateException("Recording provider did not open the file");
            byte[] buffer = new byte[128 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                checkCancelled();
                count += read;
                if (count > CallTranscriptProtocol.MAX_AUDIO_BYTES || count > audio.size) {
                    throw new IllegalStateException("Recording changed while it was being staged");
                }
                digest.update(buffer, 0, read);
                output.write(buffer, 0, read);
            }
            output.getFD().sync();
        } catch (Exception failure) {
            partial.delete();
            throw failure;
        }
        Entry after = boundSourceMetadata(row);
        if (count != audio.size || after == null || after.size != audio.size
                || changedTimestamp(audio.modified, after.modified)) {
            partial.delete();
            throw new IllegalStateException("Recording is still changing; try again after BCR finishes saving it");
        }
        String hash = CallTranscriptProtocol.hex(digest.digest());
        String job = CallTranscriptProtocol.jobId(row.getString("source_id"), hash);
        File complete = new File(directory, job + ".audio");
        if (complete.exists() && !complete.delete()) {
            partial.delete();
            throw new IllegalStateException("A stale private stage could not be replaced");
        }
        if (!partial.renameTo(complete)) {
            partial.delete();
            throw new IllegalStateException("Could not finalize the private recording stage");
        }
        row.put("audio_sha256", hash).put("job_id", job).put("size", count)
                .put("modified", after.modified);
        mark(row, "staged", "Recording staged and hashed");
        store.saveJournal(journal);
        return complete;
    }

    private void upload(ForwardRuntime runtime, CallTranscriptProtocol.Connection connection,
                        JSONObject row, File stage) throws Exception {
        JSONObject metadata = CallTranscriptProtocol.uploadMetadata(row);
        String header = Base64.encodeToString(metadata.toString().getBytes(StandardCharsets.UTF_8),
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        JSONObject request = request(connection, "POST", "/voxcall/v1/jobs")
                .put("metadata", header)
                .put("size", stage.length())
                .put("sha256", row.getString("audio_sha256"))
                .put("timeoutMs", 30L * 60L * 1000L);
        JSONObject response = nativeFileRequest(runtime, request, stage, false);
        requireHttp(response, 200, 202);
        JSONObject body = new JSONObject(response.optString("body", "{}"));
        validateJobStatus(body, row);
        rememberModelDiagnostic(connection, row, body);
    }

    private boolean desktopAlreadyHasJob(ForwardRuntime runtime,
                                         CallTranscriptProtocol.Connection connection,
                                         JSONObject row) throws Exception {
        JSONObject response = nativeMetadataRequest(runtime,
                request(connection, "GET", "/voxcall/v1/jobs/" + row.getString("job_id")));
        if (response.optInt("status") == 404) return false;
        requireHttp(response, 200, 200);
        JSONObject job = new JSONObject(response.optString("body", "{}"));
        validateJobStatus(job, row);
        rememberModelDiagnostic(connection, row, job);
        String remote = job.optString("state");
        if ("failed".equals(remote)) {
            mark(row, "processing", CallTranscriptProtocol.isTerminalFailure(job)
                    ? "Recovered the desktop's terminal failure; creating its verified failure sidecar"
                    : "Desktop failure has not reached the three-attempt limit; waiting for retry");
        } else {
            mark(row, "processing", "Recovered the desktop receipt without re-uploading audio");
        }
        return true;
    }

    private int pollAndPublish(ForwardRuntime runtime, CallTranscriptProtocol.Connection connection,
                               Uri tree, JSONObject journal, Listener listener, long deadline,
                               boolean singlePass) throws Exception {
        int completed = 0;
        boolean first = true;
        while (System.currentTimeMillis() < deadline) {
            checkCancelled();
            boolean waiting = false;
            JSONArray rows = journal.getJSONArray("jobs");
            for (int i = 0; i < rows.length(); i++) {
                checkCancelled();
                JSONObject row = rows.optJSONObject(i);
                if (row == null || !row.has("job_id")) continue;
                if (!tree.toString().equals(row.optString("tree_uri"))) continue;
                if (!CallTranscriptProtocol.belongsToDesktop(row, connection.peerId)) continue;
                if (row.optString(PARENT_DOCUMENT_ID).isEmpty()) {
                    mark(row, "conflict", "The queued recording is no longer a direct child of its historical folder; no sidecar was written");
                    store.saveJournal(journal);
                    continue;
                }
                String state = row.optString("state");
                if ("saved_ack_pending".equals(state)) {
                    String stem = CallTranscriptProtocol.stem(row.getString("name"));
                    if (!sourceStillMatches(row)
                            || !ownedVerifiedSidecarMatches(tree, row, "text_uri", "text_sha256", stem + ".txt")
                            || !ownedVerifiedSidecarMatches(tree, row, "json_uri", "json_sha256", stem + ".transcript.json")) {
                        mark(row, "conflict", "Source or verified sidecars changed before acknowledgement");
                        store.saveJournal(journal);
                        continue;
                    }
                    if (ack(runtime, connection, row)) {
                        mark(row, "saved", "Transcript saved beside the recording");
                        store.saveJournal(journal);
                    }
                    continue;
                }
                if (!("uploaded".equals(state) || "processing".equals(state)
                        || "returning_json".equals(state)
                        || "result_error".equals(state))) continue;
                try {
                    JSONObject statusResponse = nativeMetadataRequest(runtime,
                            request(connection, "GET", "/voxcall/v1/jobs/" + row.getString("job_id")));
                    if (statusResponse.optInt("status") == 404) {
                        mark(row, "retry_upload", "Desktop no longer has this upload; retry is safe");
                        store.saveJournal(journal);
                        continue;
                    }
                    requireHttp(statusResponse, 200, 200);
                    JSONObject job = new JSONObject(statusResponse.optString("body", "{}"));
                    validateJobStatus(job, row);
                    rememberModelDiagnostic(connection, row, job);
                    String remote = job.optString("state");
                    if ("complete".equals(remote)) {
                        if (!sourceStillMatches(row)) {
                            mark(row, "conflict", "The recording changed or disappeared before its result returned; no sidecar was written");
                            store.saveJournal(journal);
                            continue;
                        }
                        update(listener, "Verifying and returning " + row.optString("name") + "...");
                        if (publishResult(runtime, connection, tree, row,
                                job.getJSONObject("result"), journal)) {
                            completed++;
                        }
                    } else if ("failed".equals(remote)) {
                        if (!CallTranscriptProtocol.isTerminalFailure(job)) {
                            waiting = true;
                            mark(row, "processing", "Desktop failure has not reached the three-attempt limit; waiting for retry");
                            store.saveJournal(journal);
                        } else {
                            update(listener, "Recording the terminal desktop transcript failure...");
                            publishFailure(tree, row, job, journal);
                        }
                    } else {
                        waiting = true;
                        mark(row, "processing", "Desktop is " + (remote.isEmpty() ? "processing" : remote));
                        store.saveJournal(journal);
                    }
                } catch (InterruptedException cancelled) {
                    throw cancelled;
                } catch (Exception failure) {
                    waiting = true;
                    mark(row, "result_error", "Result retrieval will retry: " + safeFailure(failure));
                    store.saveJournal(journal);
                }
            }
            if (!waiting || singlePass) break;
            update(listener, "Desktop transcription is still running; waiting briefly for results...");
            if (!first && deadline - System.currentTimeMillis() < POLL_MS) break;
            first = false;
            Thread.sleep(Math.min(POLL_MS, Math.max(1L, deadline - System.currentTimeMillis())));
        }
        return completed;
    }

    private boolean publishFailure(Uri tree, JSONObject row, JSONObject job,
                                   JSONObject journal) throws Exception {
        if (!sourceStillMatches(row)) {
            mark(row, "conflict", "The recording changed or disappeared before its failure marker returned; no sidecar was written");
            store.saveJournal(journal);
            return false;
        }
        if (ownedVerifiedSidecarMatches(tree, row, "text_uri", "text_sha256",
                CallTranscriptProtocol.stem(row.getString("name")) + ".txt")
                || ownedVerifiedSidecarMatches(tree, row, "json_uri", "json_sha256",
                CallTranscriptProtocol.stem(row.getString("name")) + ".transcript.json")) {
            mark(row, "external", "A verified transcript sidecar already exists; no failure marker was written");
            store.saveJournal(journal);
            return false;
        }
        JSONObject marker = CallTranscriptProtocol.failureMarker(row, job, System.currentTimeMillis());
        byte[] encoded = marker.toString().getBytes(StandardCharsets.UTF_8);
        if (encoded.length == 0 || encoded.length > CallTranscriptProtocol.MAX_RESULT_BYTES) {
            throw new IllegalStateException("Failure marker exceeded its safe size");
        }
        File staged = new File(privateDirectory(), row.getString("job_id") + ".failure.partial");
        try {
            try (FileOutputStream output = new FileOutputStream(staged, false)) {
                output.write(encoded);
                output.getFD().sync();
            }
            String markerHash = CallTranscriptProtocol.hex(
                    MessageDigest.getInstance("SHA-256").digest(encoded));
            String stem = CallTranscriptProtocol.stem(row.getString("name"));
            Uri failureUri = ensureOwnedDocument(tree, row, journal,
                    "failure_uri", "failure_create_started",
                    stem + ".transcript.failed.json", "application/json");
            writeAndVerify(failureUri, staged, markerHash);
            row.put("failure_sha256", markerHash)
                    .put("failure_attempts", marker.getInt("attempts"))
                    .put("failure_max_attempts", marker.getInt("max_attempts"))
                    .put("error", marker.getString("error"));
            JSONObject diagnostic = marker.optJSONObject("diagnostic");
            if (diagnostic != null) row.put("diagnostic", diagnostic);
            mark(row, "worker_failed", CallTranscriptProtocol.processingRetriesExhausted(job)
                    ? "Desktop processing failed after three attempts; a verified failure sidecar was saved"
                    : "Desktop reported a terminal integrity failure; a verified failure sidecar was saved");
            store.saveJournal(journal);
            return true;
        } finally {
            staged.delete();
        }
    }

    private void rememberModelDiagnostic(CallTranscriptProtocol.Connection connection,
                                         JSONObject row, JSONObject job) throws Exception {
        JSONObject diagnostic = LmStudioDiagnostics.validated(job.optJSONObject("diagnostic"));
        if (diagnostic != null) {
            row.put("diagnostic", diagnostic);
            store.saveModelDiagnostic(connection.peerId, row.optString("tree_uri"), diagnostic);
        } else if ("complete".equals(job.optString("state"))) {
            row.remove("diagnostic");
            store.saveModelDiagnostic(connection.peerId, row.optString("tree_uri"), null);
        }
    }

    private boolean ownedFailureMarkerMatches(Uri tree, JSONObject row, String name) {
        return ownedVerifiedSidecarMatches(tree, row, "failure_uri", "failure_sha256", name);
    }

    private boolean ownedVerifiedSidecarMatches(Uri tree, JSONObject row, String uriKey,
                                                String hashKey, String name) {
        try {
            if (!tree.toString().equals(row.optString("tree_uri"))
                    || !row.has(uriKey) || !row.has(hashKey)) return false;
            String expectedUri = row.getString(uriKey);
            String expectedHash = CallTranscriptProtocol.requireHash(row.getString(hashKey));
            String parentDocumentId = CallTranscriptFolderRules.requireParentDocumentId(
                    row.optString(PARENT_DOCUMENT_ID));
            Uri matched = null;
            for (Entry entry : listDirectoryEntries(tree, parentDocumentId)) {
                if (expectedUri.equals(entry.uri.toString()) && name.equals(entry.name)) {
                    matched = entry.uri;
                    break;
                }
            }
            if (matched == null) return false;
            try (InputStream input = resolver.openInputStream(matched)) {
                return input != null && expectedHash.equals(hash(input,
                        CallTranscriptProtocol.MAX_RESULT_BYTES));
            }
        } catch (Exception invalid) {
            return false;
        }
    }

    private boolean publishResult(ForwardRuntime runtime, CallTranscriptProtocol.Connection connection,
                                  Uri tree, JSONObject row, JSONObject result, JSONObject journal) throws Exception {
        String textHash = CallTranscriptProtocol.requireHash(result.getString("text_sha256"));
        String jsonHash = CallTranscriptProtocol.requireHash(result.getString("json_sha256"));
        long textBytes = result.getLong("text_bytes");
        long jsonBytes = result.getLong("json_bytes");
        if (textBytes <= 0 || jsonBytes <= 0 || textBytes > CallTranscriptProtocol.MAX_RESULT_BYTES
                || jsonBytes > CallTranscriptProtocol.MAX_RESULT_BYTES) {
            throw new IllegalArgumentException("Desktop result size is invalid");
        }
        File directory = privateDirectory();
        File text = new File(directory, row.getString("job_id") + ".txt.partial");
        File json = new File(directory, row.getString("job_id") + ".json.partial");
        try {
            download(runtime, connection, row, "text", text, textBytes, textHash);
            download(runtime, connection, row, "json", json, jsonBytes, jsonHash);
            byte[] textValue = readFile(text, CallTranscriptProtocol.MAX_RESULT_BYTES);
            byte[] jsonValue = readFile(json, CallTranscriptProtocol.MAX_RESULT_BYTES);
            CallTranscriptProtocol.validateText(textValue, row.getString("name"));
            JSONObject transcript = new JSONObject(new String(jsonValue, StandardCharsets.UTF_8));
            CallTranscriptProtocol.validateResult(transcript, row);
            if (boundSourceMetadata(row) == null) {
                mark(row, "conflict", "The recording moved or changed before sidecar publication; no sidecar was written");
                store.saveJournal(journal);
                return false;
            }
            String stem = CallTranscriptProtocol.stem(row.getString("name"));
            Uri textUri = ensureOwnedDocument(tree, row, journal, "text_uri", "text_create_started",
                    stem + ".txt", "text/plain");
            writeAndVerify(textUri, text, textHash);
            row.put("text_sha256", textHash);
            mark(row, "returning_json", "Verified text sidecar; returning structured transcript");
            store.saveJournal(journal);
            if (boundSourceMetadata(row) == null) {
                mark(row, "conflict", "The recording moved or changed after text return; structured sidecar was not written");
                store.saveJournal(journal);
                return false;
            }
            Uri jsonUri = ensureOwnedDocument(tree, row, journal, "json_uri", "json_create_started",
                    stem + ".transcript.json", "application/json");
            writeAndVerify(jsonUri, json, jsonHash);
            row.put("json_sha256", jsonHash);
            mark(row, "saved_ack_pending", "Both sidecars were hash-verified in Recordings/calls");
            store.saveJournal(journal);
            if (ack(runtime, connection, row)) {
                mark(row, "saved", "Transcript saved beside the recording");
                store.saveJournal(journal);
            }
            return true;
        } finally {
            text.delete();
            json.delete();
        }
    }

    private Uri ensureOwnedDocument(Uri tree, JSONObject row, JSONObject journal, String uriKey,
                                    String createKey, String name, String mime) throws Exception {
        if (!tree.toString().equals(row.optString("tree_uri"))) {
            throw new IllegalStateException("Queued source belongs to a different recording tree");
        }
        String parentDocumentId = CallTranscriptFolderRules.requireParentDocumentId(
                row.optString(PARENT_DOCUMENT_ID));
        List<Entry> siblings = listDirectoryEntries(tree, parentDocumentId);
        if (row.has(uriKey)) {
            String ownedUri = row.getString(uriKey);
            for (Entry entry : siblings) {
                if (ownedUri.equals(entry.uri.toString()) && name.equals(entry.name)) return entry.uri;
            }
            throw new IllegalStateException("The Vox-owned sidecar moved or changed; no result was published");
        }
        if (row.optBoolean(createKey)) {
            throw new IllegalStateException("A prior sidecar creation was interrupted. Check the folder for an incomplete "
                    + name + " before retrying.");
        }
        for (Entry entry : siblings) {
            if (CallTranscriptProtocol.normalizedName(name)
                    .equals(CallTranscriptProtocol.normalizedName(entry.name))) {
                throw new IllegalStateException("Sidecar already exists and Vox will not overwrite it: " + name);
            }
        }
        row.put(createKey, true);
        store.saveJournal(journal);
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentDocumentId);
        Uri created = DocumentsContract.createDocument(resolver, parent, mime, name);
        if (created == null) throw new IllegalStateException("The folder provider could not create " + name);
        String actual = displayName(created);
        if (!name.equals(actual)) {
            try { DocumentsContract.deleteDocument(resolver, created); } catch (Exception ignored) { }
            throw new IllegalStateException("The folder provider renamed the sidecar; no result was published");
        }
        boolean createdInParent = false;
        for (Entry entry : listDirectoryEntries(tree, parentDocumentId)) {
            if (created.toString().equals(entry.uri.toString()) && name.equals(entry.name)) {
                createdInParent = true;
                break;
            }
        }
        if (!createdInParent) {
            try { DocumentsContract.deleteDocument(resolver, created); } catch (Exception ignored) { }
            throw new IllegalStateException("The folder provider did not create the sidecar beside its recording");
        }
        row.put(uriKey, created.toString()).put(createKey, false);
        store.saveJournal(journal);
        return created;
    }

    private void writeAndVerify(Uri destination, File source, String expectedHash) throws Exception {
        try (InputStream input = new FileInputStream(source);
             ParcelFileDescriptor descriptor = resolver.openFileDescriptor(destination, "rwt")) {
            if (descriptor == null) throw new IllegalStateException("Sidecar destination is unavailable");
            try (OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(
                    ParcelFileDescriptor.dup(descriptor.getFileDescriptor()))) {
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                output.flush();
            }
            descriptor.checkError();
        }
        String actual;
        try (InputStream input = resolver.openInputStream(destination)) {
            if (input == null) throw new IllegalStateException("Sidecar readback is unavailable");
            actual = hash(input, CallTranscriptProtocol.MAX_RESULT_BYTES);
        }
        if (!expectedHash.equals(actual)) {
            throw new IllegalStateException("Sidecar readback hash did not match; desktop result was not acknowledged");
        }
    }

    private boolean ack(ForwardRuntime runtime, CallTranscriptProtocol.Connection connection,
                        JSONObject row) {
        try {
            JSONObject body = new JSONObject()
                    .put("text_sha256", CallTranscriptProtocol.requireHash(row.getString("text_sha256")))
                    .put("json_sha256", CallTranscriptProtocol.requireHash(row.getString("json_sha256")));
            JSONObject response = nativeMetadataRequest(runtime,
                    request(connection, "POST", "/voxcall/v1/jobs/" + row.getString("job_id") + "/ack")
                            .put("body", body.toString()));
            requireHttp(response, 200, 204);
            return true;
        } catch (Exception failure) {
            putUnchecked(row, "error", "Results are saved; desktop acknowledgement will retry: "
                    + safeFailure(failure));
            return false;
        }
    }

    private void download(ForwardRuntime runtime, CallTranscriptProtocol.Connection connection,
                          JSONObject row, String type, File destination, long bytes, String hash) throws Exception {
        if (destination.exists() && !destination.delete()) {
            throw new IllegalStateException("Could not replace a private partial result");
        }
        JSONObject request = request(connection, "GET", "/voxcall/v1/jobs/"
                + row.getString("job_id") + "/" + type)
                .put("maxBytes", CallTranscriptProtocol.MAX_RESULT_BYTES)
                .put("sha256", hash)
                .put("timeoutMs", 120_000);
        JSONObject response = nativeFileRequest(runtime, request, destination, true);
        requireHttp(response, 200, 200);
        if (response.optLong("bytes", -1) != bytes || destination.length() != bytes
                || !hash.equals(response.optString("sha256"))) {
            throw new IllegalStateException("Downloaded " + type + " result did not match desktop metadata");
        }
    }

    private void health(ForwardRuntime runtime, CallTranscriptProtocol.Connection connection) throws Exception {
        JSONObject response = nativeMetadataRequest(runtime,
                request(connection, "GET", "/voxcall/v1/health").put("timeoutMs", 30_000));
        requireHttp(response, 200, 200);
        JSONObject body = new JSONObject(response.optString("body", "{}"));
        if (!"vox-call-worker".equals(body.optString("kind")) || body.optInt("schema") != 1) {
            throw new IllegalStateException("The selected desktop peer is not a compatible Vox call worker");
        }
    }

    private JSONObject request(CallTranscriptProtocol.Connection connection, String method, String path)
            throws Exception {
        JSONObject request = new JSONObject()
                .put("id", UUID.randomUUID().toString())
                .put("peerID", connection.peerId)
                .put("port", CallTranscriptProtocol.PORT)
                .put("method", method)
                .put("path", path)
                .put("authorization", connection.authorization());
        if (connection.tailnet()) request.put("authMode", "tailnet");
        return request;
    }

    private JSONObject nativeMetadataRequest(ForwardRuntime runtime, JSONObject request) throws Exception {
        return nativeRequest(runtime, request, -1);
    }

    private JSONObject nativeFileRequest(ForwardRuntime runtime, JSONObject request, File file,
                                         boolean write) throws Exception {
        ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(file, write
                ? ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE | ParcelFileDescriptor.MODE_WRITE_ONLY
                : ParcelFileDescriptor.MODE_READ_ONLY);
        int fd = descriptor.detachFd();
        descriptor.close();
        return nativeRequest(runtime, request, fd);
    }

    private JSONObject nativeRequest(ForwardRuntime runtime, JSONObject request, int ownedFd) throws Exception {
        boolean handedOff = false;
        try {
            checkCancelled();
            if (automaticRun) request.put("timeoutMs", Math.max(1000L, Math.min(60_000L,
                    automaticDeadline - android.os.SystemClock.elapsedRealtime())));
            currentRequest = request.getString("id");
            checkCancelled();
            handedOff = true;
            JSONObject response = new JSONObject(runtime.callRequest(request.toString(), ownedFd));
            checkCancelled();
            if (!response.optBoolean("ok")) {
                throw new IllegalStateException(safeRemote(response.optString("error", "Private request failed")));
            }
            return response;
        } finally {
            if (!handedOff && ownedFd >= 0) {
                ParcelFileDescriptor.adoptFd(ownedFd).close();
            }
            currentRequest = "";
        }
    }

    private static void requireHttp(JSONObject response, int minimum, int maximum) {
        int status = response.optInt("status", 0);
        if (status < minimum || status > maximum) {
            String detail = response.optString("body", "Desktop worker returned HTTP " + status);
            throw new IllegalStateException("Desktop worker rejected the request (HTTP " + status + "): "
                    + safeRemote(detail));
        }
    }

    private static void validateJobStatus(JSONObject job, JSONObject row) {
        if (job.optInt("schema") != 1 || !"vox-call-job".equals(job.optString("kind"))
                || !row.optString("job_id").equals(job.optString("job_id"))
                || !row.optString("audio_sha256").equals(job.optString("audio_sha256"))
                || !row.optString("source_id").equals(job.optString("source_id"))
                || !row.optString("name").equals(job.optString("original_name"))) {
            throw new IllegalArgumentException("Desktop job identity does not match the recording");
        }
    }

    private String verifyRootDirectory(Uri tree) throws Exception {
        String rootDocumentId = CallTranscriptFolderRules.requireParentDocumentId(
                DocumentsContract.getTreeDocumentId(tree));
        Uri root = DocumentsContract.buildDocumentUriUsingTree(tree, rootDocumentId);
        try (Cursor cursor = resolver.query(root, new String[] {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
        }, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()
                    || !rootDocumentId.equals(cursor.getString(0))
                    || !DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(1))) {
                throw new IllegalStateException("The selected recording tree is not an accessible folder");
            }
            String label = cursor.getString(2);
            return label == null || label.isEmpty() ? "selected" : label;
        } catch (SecurityException failure) {
            throw new SecurityException("Recordings folder permission is no longer available", failure);
        }
    }

    private TreeScan scanTree(Uri tree) throws Exception {
        String rootDocumentId = CallTranscriptFolderRules.requireParentDocumentId(
                DocumentsContract.getTreeDocumentId(tree));
        Deque<PendingDirectory> pending = new ArrayDeque<>();
        Set<String> seenDocumentIds = new HashSet<>();
        Set<String> scopedEntryNames = new HashSet<>();
        Set<String> scannedDirectoryIds = new HashSet<>();
        List<Entry> files = new ArrayList<>();
        pending.addLast(new PendingDirectory(rootDocumentId, 0));
        seenDocumentIds.add(rootDocumentId);
        int totalEntries = 0;
        int directoriesScanned = 0;
        int recognizedAudioCount = 0;
        int eligibleAudioCount = 0;
        int unavailableAudioSizeCount = 0;
        int emptyAudioCount = 0;
        int oversizedAudioCount = 0;
        int unsupportedFileCount = 0;

        while (!pending.isEmpty()) {
            checkCancelled();
            PendingDirectory directory = pending.removeFirst();
            directoriesScanned++;
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(
                    tree, directory.documentId);
            try (Cursor cursor = resolver.query(children, DOCUMENT_PROJECTION, null, null, null)) {
                if (cursor == null) {
                    throw new IllegalStateException("Folder provider did not return all recording-tree contents");
                }
                while (cursor.moveToNext()) {
                    checkCancelled();
                    totalEntries++;
                    if (totalEntries > CallTranscriptProtocol.MAX_DIRECTORY_ENTRIES) {
                        throw new IllegalStateException("Recording tree exceeds 5,000 files and folders; no partial scan was started");
                    }
                    String documentId = cursor.getString(0);
                    String name = cursor.getString(1);
                    String mime = cursor.getString(2);
                    if (documentId == null || documentId.isEmpty() || name == null || name.isEmpty()
                            || mime == null || mime.isEmpty()) {
                        throw new IllegalStateException("Folder provider returned an entry without a stable identity");
                    }
                    if (!seenDocumentIds.add(documentId)) {
                        throw new IllegalStateException("Folder provider returned a duplicate or cyclic document identity");
                    }
                    scopedEntryNames.add(CallTranscriptFolderRules.scopedNameKey(
                            directory.documentId, name));
                    if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                        String childDirectory = CallTranscriptFolderRules.requireParentDocumentId(documentId);
                        int childDepth = directory.depth + 1;
                        if (childDepth > MAX_DIRECTORY_DEPTH) {
                            throw new IllegalStateException("Recording tree exceeds the 32-folder depth limit; no partial scan was started");
                        }
                        pending.addLast(new PendingDirectory(childDirectory, childDepth));
                        continue;
                    }
                    Uri documentUri = DocumentsContract.buildDocumentUriUsingTree(tree, documentId);
                    long size = cursor.isNull(3) ? -1 : cursor.getLong(3);
                    if (CallTranscriptProtocol.isAudio(name) && size <= 0) {
                        size = resolveAudioSize(documentUri, size);
                    }
                    long modified = cursor.isNull(4) ? 0 : cursor.getLong(4);
                    Entry entry = new Entry(documentUri,
                            directory.documentId, name, size, modified);
                    files.add(entry);
                    CallTranscriptProtocol.AudioEligibility eligibility =
                            CallTranscriptProtocol.audioEligibility(name, size);
                    if (eligibility != CallTranscriptProtocol.AudioEligibility.UNSUPPORTED) {
                        recognizedAudioCount++;
                    }
                    switch (eligibility) {
                        case ELIGIBLE -> eligibleAudioCount++;
                        case SIZE_UNAVAILABLE -> unavailableAudioSizeCount++;
                        case EMPTY -> emptyAudioCount++;
                        case TOO_LARGE -> oversizedAudioCount++;
                        case UNSUPPORTED -> unsupportedFileCount++;
                    }
                }
                scannedDirectoryIds.add(directory.documentId);
            } catch (SecurityException failure) {
                throw new SecurityException("Recordings folder permission is no longer available", failure);
            }
        }
        return new TreeScan(files, scopedEntryNames, scannedDirectoryIds,
                directoriesScanned, recognizedAudioCount, eligibleAudioCount,
                unavailableAudioSizeCount, emptyAudioCount, oversizedAudioCount,
                unsupportedFileCount);
    }

    private long resolveAudioSize(Uri uri, long reportedSize) throws InterruptedException {
        if (reportedSize > 0) return reportedSize;
        boolean observedZero = reportedSize == 0;
        checkCancelled();
        try (ParcelFileDescriptor descriptor = resolver.openFileDescriptor(uri, "r")) {
            if (descriptor != null) {
                long statSize = descriptor.getStatSize();
                if (statSize > 0) return statSize;
                observedZero |= statSize == 0;
            }
        } catch (SecurityException failure) {
            throw failure;
        } catch (Exception unavailable) {
            // Some document providers expose readable streams without a stat-able descriptor.
        }
        checkCancelled();
        try (AssetFileDescriptor asset = resolver.openAssetFileDescriptor(uri, "r")) {
            if (asset != null) {
                long assetLength = asset.getLength();
                if (assetLength > 0) return assetLength;
                observedZero |= assetLength == 0;
            }
        } catch (SecurityException failure) {
            throw failure;
        } catch (Exception unavailable) {
            // Unknown length stays ineligible; staging never proceeds without a positive bound.
        }
        return observedZero ? 0 : -1;
    }

    private List<Entry> listDirectoryEntries(Uri tree, String parentDocumentId) throws Exception {
        String parent = CallTranscriptFolderRules.requireParentDocumentId(parentDocumentId);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent);
        List<Entry> entries = new ArrayList<>();
        Set<String> seenDocumentIds = new HashSet<>();
        int totalEntries = 0;
        try (Cursor cursor = resolver.query(children, DOCUMENT_PROJECTION, null, null, null)) {
            if (cursor == null) throw new IllegalStateException("Folder provider did not return sidecar-folder contents");
            while (cursor.moveToNext()) {
                totalEntries++;
                if (totalEntries > CallTranscriptProtocol.MAX_DIRECTORY_ENTRIES) {
                    throw new IllegalStateException("Sidecar folder exceeds 5,000 entries; no result was published");
                }
                String documentId = cursor.getString(0);
                String name = cursor.getString(1);
                String mime = cursor.getString(2);
                if (documentId == null || documentId.isEmpty() || name == null || name.isEmpty()
                        || mime == null || mime.isEmpty() || !seenDocumentIds.add(documentId)) {
                    throw new IllegalStateException("Folder provider returned ambiguous sidecar-folder contents");
                }
                entries.add(new Entry(DocumentsContract.buildDocumentUriUsingTree(tree, documentId),
                        parent, name, cursor.isNull(3) ? -1 : cursor.getLong(3),
                        cursor.isNull(4) ? 0 : cursor.getLong(4)));
            }
        } catch (SecurityException failure) {
            throw new SecurityException("Recordings folder permission is no longer available", failure);
        }
        return entries;
    }

    private int migrateLegacyParentBindings(JSONObject journal, Uri tree, List<Entry> currentFiles)
            throws Exception {
        String rootDocumentId = CallTranscriptFolderRules.requireParentDocumentId(
                DocumentsContract.getTreeDocumentId(tree));
        JSONArray rows = journal.getJSONArray("jobs");
        int migrated = 0;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || !tree.toString().equals(row.optString("tree_uri"))) continue;
            String existingParent = row.optString(PARENT_DOCUMENT_ID);
            if (!existingParent.isEmpty()) {
                CallTranscriptFolderRules.requireParentDocumentId(existingParent);
                continue;
            }
            for (Entry entry : currentFiles) {
                if (!rootDocumentId.equals(entry.parentDocumentId)
                        || !row.optString("uri").equals(entry.uri.toString())
                        || !row.optString("name").equals(entry.name)
                        || (row.has("size") && row.optLong("size", -1) != entry.size)
                        || (row.has("modified")
                        && changedTimestamp(row.optLong("modified"), entry.modified))) {
                    continue;
                }
                row.put(PARENT_DOCUMENT_ID, rootDocumentId);
                migrated++;
                break;
            }
        }
        return migrated;
    }

    private Entry boundSourceMetadata(JSONObject row) throws Exception {
        Uri tree = Uri.parse(row.getString("tree_uri"));
        String parentDocumentId = CallTranscriptFolderRules.requireParentDocumentId(
                row.optString(PARENT_DOCUMENT_ID));
        String sourceUri = row.getString("uri");
        for (Entry entry : scanTree(tree).files) {
            if (sourceUri.equals(entry.uri.toString())
                    && parentDocumentId.equals(entry.parentDocumentId)
                    && row.getString("name").equals(entry.name)
                    && row.getLong("size") == entry.size
                    && !changedTimestamp(row.optLong("modified"), entry.modified)) {
                return entry;
            }
        }
        return null;
    }

    private boolean sourceStillMatches(JSONObject row) throws Exception {
        Entry current = boundSourceMetadata(row);
        if (current == null) return false;
        try (InputStream input = resolver.openInputStream(current.uri)) {
            return input != null && row.getString("audio_sha256")
                    .equals(hash(input, CallTranscriptProtocol.MAX_AUDIO_BYTES));
        }
    }

    private static Map<String, Entry> stableAudio(List<Entry> first, List<Entry> second) {
        Map<String, Entry> before = new HashMap<>();
        for (Entry entry : first) before.put(entry.uri.toString(), entry);
        Map<String, Entry> stable = new HashMap<>();
        for (Entry entry : second) {
            if (CallTranscriptProtocol.audioEligibility(entry.name, entry.size)
                    != CallTranscriptProtocol.AudioEligibility.ELIGIBLE) continue;
            Entry old = before.get(entry.uri.toString());
            if (old != null && old.size == entry.size && !changedTimestamp(old.modified, entry.modified)
                    && old.name.equals(entry.name)
                    && old.parentDocumentId.equals(entry.parentDocumentId)) {
                stable.put(entry.uri.toString(), entry);
            }
        }
        return stable;
    }

    private static boolean changedTimestamp(long first, long second) {
        return first > 0 && second > 0 && first != second;
    }

    private static Set<String> scopedNames(List<Entry> entries) {
        Set<String> result = new HashSet<>();
        for (Entry entry : entries) {
            result.add(CallTranscriptFolderRules.scopedNameKey(entry.parentDocumentId, entry.name));
        }
        return result;
    }

    private static Set<String> duplicateStems(Iterable<Entry> entries) {
        Set<String> seen = new HashSet<>();
        Set<String> duplicates = new HashSet<>();
        for (Entry entry : entries) {
            String stem = CallTranscriptFolderRules.scopedStemKey(
                    entry.parentDocumentId, entry.name);
            if (!seen.add(stem)) duplicates.add(stem);
        }
        return duplicates;
    }

    private Uri folder() {
        String value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(FOLDER, "");
        return value.isEmpty() ? null : Uri.parse(value);
    }

    private File privateDirectory() {
        File directory = new File(context.getNoBackupFilesDir(), "call-transcripts");
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IllegalStateException("Private call staging storage is unavailable");
        }
        return directory;
    }

    private void cleanupPrivateStages() {
        File directory = privateDirectory();
        File[] files = directory.listFiles();
        if (files == null) return;
        for (File file : files) {
            String name = file.getName();
            if (file.isFile() && (name.matches("stage-[0-9a-f-]{36}\\.partial")
                    || name.matches("[a-f0-9]{64}\\.(?:audio|txt\\.partial|json\\.partial|failure\\.partial)"))) {
                if (!file.delete()) {
                    throw new IllegalStateException("A stale private call stage could not be removed");
                }
            }
        }
    }

    private String displayName(Uri uri) throws Exception {
        try (Cursor cursor = resolver.query(uri,
                new String[] { DocumentsContract.Document.COLUMN_DISPLAY_NAME }, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) return "";
            return cursor.getString(0);
        }
    }

    private static byte[] readFile(File file, long maximum) throws Exception {
        try (InputStream input = new FileInputStream(file)) {
            return read(input, maximum);
        }
    }

    private byte[] readUri(Uri uri, long maximum) throws Exception {
        try (InputStream input = resolver.openInputStream(uri)) {
            if (input == null) throw new IllegalStateException("The selected file could not be opened");
            return read(input, maximum);
        }
    }

    private static byte[] read(InputStream input, long maximum) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if ((long) output.size() + count > maximum) throw new IllegalArgumentException("File exceeds its safe limit");
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    private static String hash(InputStream input, long maximum) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long total = 0;
        byte[] buffer = new byte[64 * 1024];
        int count;
        while ((count = input.read(buffer)) != -1) {
            total += count;
            if (total > maximum) throw new IllegalArgumentException("File exceeds its safe limit");
            digest.update(buffer, 0, count);
        }
        return CallTranscriptProtocol.hex(digest.digest());
    }

    private static int pendingCount(JSONObject journal, Uri tree, String peer) {
        int count = 0;
        JSONArray rows = journal.optJSONArray("jobs");
        if (rows == null) return 0;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row != null && tree.toString().equals(row.optString("tree_uri"))
                    && (peer.isEmpty() || CallTranscriptProtocol.belongsToDesktop(row, peer))
                    && !isFinal(row.optString("state"))) count++;
        }
        return count;
    }

    private static int failedCount(JSONObject journal, Uri tree) {
        int count = 0;
        JSONArray rows = journal.optJSONArray("jobs");
        if (rows == null) return 0;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row != null && tree.toString().equals(row.optString("tree_uri"))
                    && "worker_failed".equals(row.optString("state"))) count++;
        }
        return count;
    }

    private static boolean isFinal(String state) {
        return "saved".equals(state) || "external".equals(state) || "worker_failed".equals(state)
                || "conflict".equals(state) || isFiltered(state);
    }

    private static boolean isFiltered(String state) {
        return "skipped_short".equals(state) || "duration_unknown".equals(state);
    }

    private static void resetForNewSource(JSONObject row) {
        for (String key : new String[] {"job_id", "audio_sha256", "text_uri", "json_uri",
                "failure_uri", "text_sha256", "json_sha256", "failure_sha256",
                "text_create_started", "json_create_started", "failure_create_started",
                "failure_attempts", "failure_max_attempts", "detail", "error", "diagnostic",
                "duration_ms", "outcome_consumed"}) {
            row.remove(key);
        }
        putUnchecked(row, "state", "discovered");
    }

    private static void mark(JSONObject row, String state, String detail) {
        putUnchecked(row, "state", state);
        putUnchecked(row, "detail", detail);
        putUnchecked(row, "updated_ms", System.currentTimeMillis());
        if (!state.contains("failed") && !state.equals("conflict")) row.remove("error");
    }

    private static void putUnchecked(JSONObject row, String key, Object value) {
        try {
            row.put(key, value);
        } catch (org.json.JSONException impossible) {
            throw new IllegalStateException("Could not update the call transcript queue", impossible);
        }
    }

    private void checkCancelled() throws InterruptedException {
        if (cancelled.get()) throw new InterruptedException("cancelled");
        if (automaticRun && (!CallTranscriptAuto.enabled(context)
                || android.os.SystemClock.elapsedRealtime() >= automaticDeadline)) {
            throw new InterruptedException("Automatic slice ended");
        }
    }

    private void update(Listener listener, String message) {
        setStatus(message);
        listener.status(message);
    }

    private void setStatus(String value) {
        status = value;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(LAST_STATUS, value).apply();
    }

    private static String shortId(String value) {
        return value.length() <= 16 ? value : value.substring(0, 8) + "..." + value.substring(value.length() - 4);
    }

    private static String safeFailure(Exception failure) {
        String message = failure.getMessage();
        if (message == null || message.trim().isEmpty()) message = failure.getClass().getSimpleName();
        return safeRemote(message);
    }

    private static String safeRemote(String value) {
        if (value == null) return "unknown error";
        value = value.replace('\r', ' ').replace('\n', ' ').replace('\0', ' ').trim();
        if (value.length() > 400) value = value.substring(0, 400);
        return value.isEmpty() ? "unknown error" : value;
    }
}

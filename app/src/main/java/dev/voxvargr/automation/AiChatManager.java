package dev.voxvargr.automation;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Screen-owned subscription to durable PC jobs. Leaving the screen never sends Stop. */
final class AiChatManager {
    interface Listener { void changed(JSONObject state, String status); }
    interface Transport {
        boolean ready();
        String request(String json, int ownedFd) throws Exception;
        void cancel(String id);
        void acquire(String lease);
        void release(String lease);
    }
    private static volatile AiChatManager instance;
    static AiChatManager get(Context context) {
        if (instance == null) synchronized (AiChatManager.class) {
            if (instance == null) {
                Context app = context.getApplicationContext();
                ForwardRuntime runtime = ForwardRuntime.get(app);
                instance = new AiChatManager(app, new AiChatStore(app), new Transport() {
                    public boolean ready() { return runtime.ready(); }
                    public String request(String json, int fd) throws Exception { return runtime.chatRequest(json, fd); }
                    public void cancel(String id) { runtime.cancel(id); }
                    public void acquire(String lease) { runtime.acquire(lease); }
                    public void release(String lease) { runtime.release(lease); }
                });
            }
        }
        return instance;
    }

    private final Context context;
    final AiChatStore store;
    private final Transport transport;
    private final Object lock = new Object();
    private final ExecutorService control = Executors.newSingleThreadExecutor(r -> new Thread(r, "vox-chat-control"));
    private final ExecutorService fileIo = Executors.newSingleThreadExecutor(r -> new Thread(r, "vox-chat-files"));
    private final ExecutorService subscription = Executors.newSingleThreadExecutor(r -> new Thread(r, "vox-chat-subscription"));
    private final ExecutorService eventReader = Executors.newSingleThreadExecutor(r -> new Thread(r, "vox-chat-events"));
    private final ExecutorService uploadWriter = Executors.newSingleThreadExecutor(r -> new Thread(r, "vox-chat-upload"));
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<String> requests = ConcurrentHashMap.newKeySet();
    private final AtomicLong generation = new AtomicLong();
    private final AtomicLong subscriptionRevision = new AtomicLong();
    private JSONObject state;
    private String statePeer = "";
    private volatile Listener listener;
    private volatile boolean foreground;
    private volatile boolean submitting;
    private volatile boolean importing;
    private volatile String status = "Choose a Tailscale desktop on Vox's main screen to begin.";
    private volatile String subscriptionId = "";
    private final String lease = "chat:" + AiChatProtocol.id();

    AiChatManager(Context context, AiChatStore store, Transport transport) {
        this.context = context.getApplicationContext(); this.store = store; this.transport = transport;
    }

    void foreground(Listener value) {
        listener = value; foreground = true; generation.incrementAndGet(); transport.acquire(lease);
        control.execute(() -> {
            try {
                synchronized (lock) {
                    AiChatProtocol.Connection selected = store.connection();
                    String peer = selected == null ? "" : selected.peerId;
                    if (state != null && !peer.equals(statePeer)) state = null;
                    load();
                    JSONObject savedRun = state.optJSONObject("run");
                    if (savedRun != null && AiChatProtocol.terminal(savedRun.optString("status"))) status = runStatus(savedRun);
                }
                publish();
                if (store.connection() != null) refreshInternal(true);
            } catch (Exception failure) { error("Private chat data unavailable. Reopen Vox or restore the original connection."); }
        });
    }
    void background(Listener value) {
        if (listener != value) return;
        foreground = false; listener = null; generation.incrementAndGet();
        for (String id : requests) transport.cancel(id);
        transport.release(lease);
    }

    private void load() throws Exception {
        if (state != null) return;
        AiChatProtocol.Connection selected = store.connection();
        statePeer = selected == null ? "" : selected.peerId;
        state = store.stateForPeer(statePeer);
        if (!AiChatProtocol.uuid(state.optString("session_id"))) state.put("session_id", AiChatProtocol.id());
        if (state.optJSONArray("attachments") == null) state.put("attachments", new JSONArray());
        if (state.optJSONArray("messages") == null) state.put("messages", new JSONArray());
        if (state.optJSONArray("sessions") == null) state.put("sessions", new JSONArray());
        if (state.optJSONObject("drafts") == null) state.put("drafts", new JSONObject());
        if (state.optJSONObject("custom_prompts") == null) state.put("custom_prompts", new JSONObject());
        AiChatProtocol.normalizeChatSettings(state);
        if (!state.has("vision_model")) state.put("vision_model", "qwen3.8-27b");
        save();
    }
    private void save() throws Exception { store.saveStateForPeer(state, statePeer); }

    void selectDesktop(String peer, String name) throws Exception {
        synchronized (lock) {
            if (submitting || importing)
                throw new IllegalStateException("Wait for the chat's local file or Send operation to finish before changing desktops.");
            store.selectDesktop(peer, name);
        }
        generation.incrementAndGet();
        for (String id : requests) transport.cancel(id);
        control.execute(() -> {
            try {
                synchronized (lock) { state = null; load(); }
                status = "Desktop selected. Saved chats and pending requests stay with their original desktop.";
                publish();
                if (foreground) refreshInternal(true);
            } catch (Exception failure) { error("Selected desktop unavailable. Its saved chats and drafts remain on this phone."); }
        });
    }
    private void publish() {
        Listener current = listener;
        if (current == null) return;
        JSONObject copy;
        try {
            synchronized (lock) {
                if (state == null) return;
                copy = new JSONObject(state.toString());
                copy.put("peer", statePeer);
                copy.put("busy", submitting || importing);
            }
        } catch (Exception failure) { return; }
        String message = status;
        main.post(() -> { if (listener == current) current.changed(copy, message); });
    }
    private void error(String message) { status = message; publish(); }

    void draft(String text, String preset, String model, String vision, boolean web) {
        draft(text, preset, model, vision, web, null, null);
    }
    void draft(String text, String preset, String model, String vision, boolean web, String expectedSession, String expectedPeer) {
        control.execute(() -> {
            try {
                synchronized (lock) {
                    load();
                    if (expectedSession != null && (!expectedSession.equals(state.optString("session_id"))
                            || !statePeer.equals(expectedPeer))) return;
                    state.put("draft", text.length() <= AiChatProtocol.MAX_MESSAGE ? text : text.substring(0, AiChatProtocol.MAX_MESSAGE));
                    AiChatProtocol.applyChatSelection(state, preset, model);
                    state.put("vision_model", vision).put("web", web); save();
                }
            } catch (Exception failure) { error("Draft could not be saved in private storage."); }
        });
    }

    void prompt(String preset, String value) {
        control.execute(() -> {
            try {
                if (!AiChatProtocol.preset(preset).equals(preset)) throw new IllegalArgumentException();
                if (value != null) AiChatProtocol.systemPrompt(value);
                synchronized (lock) {
                    load();
                    JSONObject prior = state.getJSONObject("custom_prompts");
                    JSONObject changed = new JSONObject(prior.toString());
                    if (value == null) changed.remove(preset); else changed.put(preset, value);
                    state.put("custom_prompts", changed);
                    try { save(); } catch (Exception failure) { state.put("custom_prompts", prior); throw failure; }
                }
                status = "Chat instructions saved for the next Send. Accepted PC runs keep their original instructions.";
                publish();
            } catch (Exception failure) { error("Chat instructions could not be saved. Keep them under 2,000 characters and try again."); }
        });
    }

    void importConnection(Uri uri) {
        fileIo.execute(() -> {
            try {
                if (uri == null || !"content".equals(uri.getScheme())) throw new IllegalArgumentException("Connection import requires a content URI");
                byte[] bytes;
                try (InputStream input = context.getContentResolver().openInputStream(uri)) {
                    if (input == null) throw new IllegalArgumentException();
                    bytes = AiChatStore.readSmall(input, 16 * 1024);
                }
                AiChatProtocol.Connection next = AiChatProtocol.connection(bytes);
                synchronized (lock) {
                    load();
                    AiChatProtocol.Connection current = store.connection();
                    if (current != null && (!current.peerId.equals(next.peerId) || !current.token.equals(next.token)))
                        throw new IllegalStateException("Forget the current local connection before importing a different PC or credential. Its accepted jobs stay on that PC.");
                    store.saveConnection(bytes);
                    statePeer = next.peerId;
                    state.put("connection_peer", next.peerId); save();
                }
                status = "Connection imported. The token is stored encrypted on this phone."; publish();
                if (foreground) refresh();
            } catch (IllegalStateException failure) { error(failure.getMessage()); }
            catch (Exception failure) { error("Could not import a valid private Vox chat connection file."); }
        });
    }

    void attach(List<Uri> uris, boolean images) {
        if (importing || submitting) return;
        importing = true; status = "Preparing attachments locally…"; publish();
        fileIo.execute(() -> {
            try {
                for (Uri uri : uris) {
                    String session;
                    long total = 0; int count;
                    synchronized (lock) {
                        load(); session = state.getString("session_id");
                        JSONArray attachments = state.getJSONArray("attachments"); count = attachments.length();
                        for (int i = 0; i < count; i++) total += attachments.getJSONObject(i).getLong("size");
                    }
                    AiChatProtocol.checkAttachmentBudget(count, total, 1);
                    JSONObject row = store.importUri(uri, images, AiChatProtocol.MAX_TOTAL - total);
                    synchronized (lock) {
                        if (!session.equals(state.getString("session_id"))) { store.deleteBlob(row.getString("id")); throw new IllegalStateException(); }
                        AiChatProtocol.checkAttachmentBudget(count, total, row.getLong("size"));
                        state.getJSONArray("attachments").put(row); save();
                    }
                }
                status = "Attachments ready. Review them, then tap Send.";
            } catch (Exception failure) { status = "Attachment could not be added. Limits: 4 files, 25 MiB each, 50 MiB total."; }
            finally { importing = false; publish(); }
        });
    }
    void removeAttachment(int index) {
        if (submitting || importing) return;
        control.execute(() -> {
            try { synchronized (lock) {
                JSONArray files = state.getJSONArray("attachments");
                JSONObject row = files.optJSONObject(index);
                state.put("attachments", AiChatProtocol.removeAt(files, index)); save();
                if (row != null) store.deleteBlob(row.optString("id"));
            } publish(); } catch (Exception failure) { error("Attachment could not be removed."); }
        });
    }

    void recoverCamera(boolean cancelled) {
        importing = true; status = cancelled ? "Discarding the temporary photo…" : "Preparing the photo locally…"; publish();
        fileIo.execute(() -> {
            String id = "";
            try {
                id = store.camera(); if (id.isEmpty()) return;
                if (cancelled) { store.cameraFile(id).delete(); store.deleteBlob(id); store.clearCamera(); status = "Photo cancelled."; return; }
                try (InputStream input = new FileInputStream(store.cameraFile(id))) { store.writeBlob(id, input, AiChatProtocol.MAX_FILE); }
                finally { store.cameraFile(id).delete(); }
                JSONObject row = store.normalizeImage(id, "Vox photo.jpg", AiChatProtocol.MAX_FILE);
                synchronized (lock) {
                    load(); JSONArray files = state.getJSONArray("attachments"); long total = 0;
                    for (int i = 0; i < files.length(); i++) total += files.getJSONObject(i).getLong("size");
                    try { AiChatProtocol.checkAttachmentBudget(files.length(), total, row.getLong("size")); files.put(row); save(); }
                    catch (Exception failure) { store.deleteBlob(row.getString("id")); throw failure; }
                }
                store.deleteBlob(id); store.clearCamera(); status = "Photo ready. Review it, then tap Send.";
            } catch (Exception failure) { store.deleteBlob(id); try { if (AiChatProtocol.uuid(id)) store.cameraFile(id).delete(); } catch (Exception ignored) { } store.clearCamera(); status = "Photo was unavailable or exceeded the attachment limit. Take it again."; }
            finally { importing = false; publish(); }
        });
    }

    void newSession() { chooseSession(AiChatProtocol.id()); }
    void forget() {
        if (submitting || importing) { error("Wait for the current local file or Send operation before forgetting data."); return; }
        foreground = false; generation.incrementAndGet();
        for (String id : requests) transport.cancel(id);
        control.execute(() -> {
            try {
                synchronized (lock) { store.clearLocal(); state = null; load(); }
                foreground = listener != null;
                status = "Local chat data forgotten. PC jobs and conversations remain on their original PC."; publish();
            } catch (Exception failure) { error("Local data could not be completely removed."); }
        });
    }
    void chooseSession(String id) {
        if (!AiChatProtocol.uuid(id) || submitting || importing) return;
        generation.incrementAndGet();
        if (!subscriptionId.isEmpty()) transport.cancel(subscriptionId);
        control.execute(() -> {
            try {
                synchronized (lock) {
                    load();
                    JSONObject drafts = state.getJSONObject("drafts");
                    JSONObject current = new JSONObject();
                    for (String field : new String[]{"draft", "attachments", "messages", "run", "submission", "submission_accepted", "created", "preset", "model", "vision_model", "web", "last_accepted", "primary_edition"})
                        if (state.has(field)) current.put(field, state.get(field));
                    drafts.put(state.getString("session_id"), current);
                    JSONObject next = drafts.optJSONObject(id);
                    for (String field : new String[]{"draft", "attachments", "messages", "run", "submission", "submission_accepted", "created", "preset", "model", "vision_model", "web", "last_accepted", "primary_edition"}) state.remove(field);
                    state.put("session_id", id).put("draft", "").put("attachments", new JSONArray()).put("messages", new JSONArray());
                    if (next != null) {
                        java.util.Iterator<String> fields = next.keys();
                        while (fields.hasNext()) { String field = fields.next(); state.put(field, next.get(field)); }
                    } else {
                        JSONArray sessions = state.optJSONArray("sessions");
                        if (sessions != null) for (int i = 0; i < sessions.length(); i++) {
                            JSONObject item = sessions.optJSONObject(i);
                            if (item != null && id.equals(item.optString("id")))
                                state.put("preset", AiChatProtocol.preset(item.optString("preset")));
                        }
                    }
                    AiChatProtocol.normalizeChatSettings(state);
                    save();
                }
                status = "Conversation selected."; publish();
                if (foreground && store.connection() != null) refreshInternal(true);
            } catch (Exception failure) { error("Conversation could not be opened."); }
        });
    }

    void refresh() { control.execute(() -> { try { refreshInternal(true); } catch (Exception failure) { error("PC unavailable. Cached history and drafts remain private on this phone."); } }); }
    private void refreshInternal(boolean resume) throws Exception {
        if (!foreground) return;
        JSONObject health = json("GET", "/health", null);
        if (!"vox-chat".equals(health.optString("kind")) || health.optInt("schema") != 1) throw new IllegalStateException();
        JSONObject models = null;
        try { models = json("GET", "/models", null); }
        catch (Exception unavailableCatalog) { /* Durable PC history does not depend on LM Studio being online. */ }
        JSONObject promptDefaults = null;
        try {
            JSONArray presets = json("GET", "/presets", null).optJSONArray("presets");
            if (presets != null) {
                JSONObject validated = new JSONObject();
                for (int i = 0; i < presets.length(); i++) {
                    JSONObject item = presets.getJSONObject(i);
                    String key = item.getString("id");
                    if (AiChatProtocol.preset(key).equals(key) && item.has("system_prompt"))
                        validated.put(key, AiChatProtocol.systemPrompt(item.getString("system_prompt")));
                }
                promptDefaults = validated;
            }
        } catch (Exception unavailablePresets) { /* Cached defaults remain readable; chat/history stays available. */ }
        JSONObject sessions = json("GET", "/sessions", null);
        synchronized (lock) {
            if (models != null && models.optJSONArray("models") != null) state.put("models", models.getJSONArray("models"));
            if (promptDefaults != null) state.put("preset_defaults", promptDefaults);
            if (sessions.optJSONArray("sessions") != null) state.put("sessions", sessions.getJSONArray("sessions")); save();
        }
        refreshSession();
        synchronized (lock) {
            JSONObject savedRun = state.optJSONObject("run");
            status = savedRun == null ? "Connected to the selected PC through Vox Tailscale." : runStatus(savedRun);
            if (models == null) status += " Model catalog unavailable; cached choices remain. History is available.";
        }
        publish();
        if (resume) {
            JSONObject pending; JSONObject run;
            synchronized (lock) { pending = state.optJSONObject("submission"); run = state.optJSONObject("run"); }
            if (pending != null && !state.optBoolean("submission_accepted")) submitPending();
            else if (run != null && !AiChatProtocol.terminal(run.optString("status"))) subscribe(run);
        }
    }
    private void refreshSession() throws Exception {
        String session;
        synchronized (lock) { session = state.getString("session_id"); }
        JSONObject envelope = exchange("GET", "/sessions/" + session, null, -1, null, 30_000);
        if (envelope.optInt("status") == 404) return;
        JSONObject value = response(envelope);
        if (!session.equals(value.optJSONObject("session") == null ? "" : value.getJSONObject("session").optString("id"))) throw new IllegalStateException();
        synchronized (lock) {
            if (!session.equals(state.getString("session_id"))) return;
            state.put("primary_edition", value.getJSONObject("session").optString("primary_edition", ""));
            if (value.optJSONArray("messages") != null) state.put("messages", value.getJSONArray("messages"));
            JSONArray runs = value.optJSONArray("runs");
            if (runs != null && runs.length() > 0) {
                JSONObject run = runs.getJSONObject(0);
                state.put("run", AiChatProtocol.snapshot(run, run.optString("id"), session));
                rememberPrimary(run);
                JSONObject pending = state.optJSONObject("submission");
                if (pending != null && pending.optString("id").equals(run.optString("id"))) {
                    state.put("submission_accepted", true).put("last_accepted", run.optString("id")).put("draft", "").put("attachments", new JSONArray());
                    if (AiChatProtocol.terminal(run.optString("status"))) { state.remove("submission"); state.remove("submission_accepted"); }
                }
            }
            state.put("created", true); save();
        }
    }

    void send() {
        if (submitting || importing) return;
        submitting = true; publish();
        control.execute(() -> {
            try {
                synchronized (lock) { load(); }
                if (store.connection() == null) throw new IllegalStateException("Choose the Tailscale desktop first.");
                JSONObject existing;
                synchronized (lock) { existing = state.optJSONObject("submission"); }
                if (existing == null) prepareSubmission();
                submitPending();
            } catch (Exception failure) { error("Send not confirmed. The saved submission is retained; Refresh retries that same request safely."); }
            finally { submitting = false; publish(); }
        });
    }
    private void prepareSubmission() throws Exception {
        String session; String message;
        synchronized (lock) {
            AiChatProtocol.normalizeChatSettings(state);
            session = state.getString("session_id"); message = state.optString("draft").trim();
            JSONObject run = state.optJSONObject("run");
            if (run != null && !AiChatProtocol.terminal(run.optString("status"))) throw new IllegalStateException("A run is active in this conversation.");
            if (message.isEmpty() && state.getJSONArray("attachments").length() == 0) throw new IllegalStateException("Enter a message first.");
        }
        if (!state.optBoolean("created")) {
            json("POST", "/sessions", new JSONObject().put("id", session).put("title", message.isEmpty() ? "Photo or file question" : message.substring(0, Math.min(80, message.length()))));
            synchronized (lock) { state.put("created", true); save(); }
        }
        JSONArray uploaded = new JSONArray();
        JSONArray attachments;
        synchronized (lock) { attachments = new JSONArray(state.getJSONArray("attachments").toString()); }
        for (int i = 0; i < attachments.length(); i++) {
            if (!foreground) throw new IllegalStateException();
            JSONObject file = attachments.getJSONObject(i);
            store.verify(file);
            if (!file.optBoolean("uploaded")) upload(file, session);
            uploaded.put(file.getString("id"));
            synchronized (lock) { state.getJSONArray("attachments").getJSONObject(i).put("uploaded", true); save(); }
        }
        synchronized (lock) {
            JSONObject body = new JSONObject().put("id", AiChatProtocol.id()).put("session_id", session).put("message", message)
                    .put("preset", AiChatProtocol.preset(state.optString("preset"))).put("model", state.optString("model", AiChatProtocol.DEFAULT_MODEL))
                    .put("vision_model", state.optString("vision_model", "qwen3.8-27b")).put("web", state.optBoolean("web"))
                    .put("attachments", uploaded);
            String presetKey = body.getString("preset");
            JSONObject prompts = state.getJSONObject("custom_prompts");
            if (prompts.has(presetKey)) body.put("system_prompt", AiChatProtocol.systemPrompt(prompts.getString(presetKey)));
            state.put("submission", body).put("submission_accepted", false); save();
        }
    }
    private void submitPending() throws Exception {
        JSONObject body;
        synchronized (lock) {
            body = state.optJSONObject("submission");
            if (body == null) return;
            body = new JSONObject(body.toString());
        }
        JSONObject value = json("POST", "/runs", body);
        JSONObject run = AiChatProtocol.snapshot(value, body.getString("id"), body.getString("session_id"));
        synchronized (lock) {
            if (!body.getString("session_id").equals(state.getString("session_id"))) return;
            if (!state.optBoolean("submission_accepted")) {
                state.getJSONArray("messages").put(new JSONObject().put("role", "user").put("content", body.getString("message"))
                        .put("attachments", state.getJSONArray("attachments")));
                state.put("draft", "").put("attachments", new JSONArray());
            }
            state.put("submission_accepted", true).put("last_accepted", run.getString("id")).put("run", run);
            rememberPrimary(run); save();
            if (AiChatProtocol.terminal(run.optString("status"))) { rememberTerminal(run); state.remove("submission"); state.remove("submission_accepted"); save(); }
        }
        status = AiChatProtocol.terminal(run.optString("status")) ? runStatus(run)
                : "PC accepted the run. It continues if this screen closes."; publish(); subscribe(run);
    }

    private void upload(JSONObject file, String session) throws Exception {
        JSONObject metadata = new JSONObject().put("id", file.getString("id")).put("session_id", session)
                .put("name", file.getString("name")).put("mime", file.getString("mime"))
                .put("size", file.getLong("size")).put("sha256", file.getString("sha256"));
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createReliablePipe();
        uploadWriter.execute(() -> {
            try (InputStream input = store.openBlob(file.optString("id")); OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                AiChatProtocol.copyBounded(input, output, file.optLong("size"));
            } catch (Exception failure) { try { pipe[1].closeWithError("Private upload source unavailable"); } catch (Exception ignored) { } }
        });
        int fd = pipe[0].detachFd();
        JSONObject result = response(exchange("POST", "/uploads", null, fd, metadata, 120_000));
        JSONObject attachment = result.getJSONObject("attachment");
        if (!file.getString("id").equals(attachment.optString("id")) || !file.getString("sha256").equals(attachment.optString("sha256"))
                || file.getLong("size") != attachment.optLong("size")) throw new IllegalStateException("Upload receipt mismatch");
    }

    private void subscribe(JSONObject run) {
        if (AiChatProtocol.terminal(run.optString("status")) || !foreground) return;
        long epoch = generation.get();
        long revision;
        String runId = run.optString("id"), session = run.optString("session_id");
        String oldSubscription;
        synchronized (lock) {
            revision = subscriptionRevision.incrementAndGet();
            oldSubscription = subscriptionId;
            subscriptionId = "";
        }
        if (!oldSubscription.isEmpty()) transport.cancel(oldSubscription);
        subscription.execute(() -> {
            String op = AiChatProtocol.id();
            synchronized (lock) {
                if (!foreground || generation.get() != epoch || subscriptionRevision.get() != revision) return;
                subscriptionId = op;
            }
            ParcelFileDescriptor[] pipe = null;
            try {
                // Go adopts only the raw writer FD. A reliable pipe's separate Java status
                // channel treats detachFd() as an error on EOF; native's envelope supplies
                // the actual transport outcome, so this bridge uses an ordinary byte pipe.
                pipe = ParcelFileDescriptor.createPipe();
                ParcelFileDescriptor read = pipe[0];
                Future<?> readerTask = eventReader.submit(() -> {
                    try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(read)) {
                        AiChatProtocol.readEvents(input, value -> {
                            JSONObject snapshot = AiChatProtocol.snapshot(value, runId, session);
                            synchronized (lock) {
                                if (!currentSubscription(epoch, op, runId, session)) return;
                                JSONObject previous = state.optJSONObject("run");
                                if (previous != null && (AiChatProtocol.terminal(previous.optString("status"))
                                        || previous.optLong("seq") > snapshot.optLong("seq"))) return;
                                JSONObject before = new JSONObject(state.toString());
                                try {
                                    state.put("run", snapshot);
                                    rememberPrimary(snapshot);
                                    if (AiChatProtocol.terminal(snapshot.optString("status"))) {
                                        rememberTerminal(snapshot); state.remove("submission"); state.remove("submission_accepted");
                                    }
                                    save();
                                } catch (Exception persistenceFailure) {
                                    state = before;
                                    throw persistenceFailure;
                                }
                                status = runStatus(snapshot); publish();
                            }
                        });
                    } catch (Exception failure) {
                        subscriptionEnded(epoch, op, runId, session, "Live updates disconnected. Refresh retrieves the PC's saved result.");
                    }
                });
                JSONObject envelope = exchangeWithId(op, "GET", "/runs/" + runId + "/events?after=" + run.optLong("seq"), null,
                        pipe[1].detachFd(), null, 20 * 60_000);
                readerTask.get(10, TimeUnit.SECONDS);
                subscriptionEnded(epoch, op, runId, session, envelope.optBoolean("ok")
                        ? "Live updates ended before a final result. Refresh retrieves the PC's saved result."
                        : "Live updates disconnected. Refresh retrieves the PC's saved result.");
            } catch (Exception failure) {
                subscriptionEnded(epoch, op, runId, session, "Live updates unavailable. Refresh retrieves the PC's saved result.");
            }
            finally {
                if (subscriptionId.equals(op)) subscriptionId = "";
                if (pipe != null) try { pipe[0].close(); } catch (Exception ignored) { }
            }
        });
    }

    /** Call while holding lock. Every callback belongs to one subscription and one saved run. */
    private boolean currentSubscription(long epoch, String op, String runId, String session) {
        if (!foreground || generation.get() != epoch || !op.equals(subscriptionId) || state == null
                || !session.equals(state.optString("session_id"))) return false;
        JSONObject savedRun = state.optJSONObject("run");
        return savedRun != null && runId.equals(savedRun.optString("id"))
                && session.equals(savedRun.optString("session_id"));
    }

    private void subscriptionEnded(long epoch, String op, String runId, String session, String message) {
        synchronized (lock) {
            if (!currentSubscription(epoch, op, runId, session)
                    || AiChatProtocol.terminal(state.optJSONObject("run").optString("status"))) return;
            status = message; publish();
        }
    }

    private static String runStatus(JSONObject run) {
        String phase = run.optString("phase");
        return run.optString("status") + (phase.isEmpty() ? "" : " · " + phase);
    }

    private void rememberPrimary(JSONObject run) throws Exception {
        JSONObject knowledge = run.optJSONObject("knowledge");
        if (knowledge == null) return;
        String primary = knowledge.optString("primary_edition");
        if ("3.5e".equals(primary) || "5e-2014".equals(primary) || "5e-2024".equals(primary))
            state.put("primary_edition", primary);
    }

    void stop() {
        control.execute(() -> {
            try {
                JSONObject run; synchronized (lock) { run = state.optJSONObject("run"); }
                if (run == null || AiChatProtocol.terminal(run.optString("status"))) return;
                JSONObject next = AiChatProtocol.snapshot(json("POST", "/runs/" + run.getString("id") + "/stop", new JSONObject()), run.getString("id"), run.getString("session_id"));
                synchronized (lock) {
                    state.put("run", next);
                    if (AiChatProtocol.terminal(next.optString("status"))) { rememberTerminal(next); state.remove("submission"); state.remove("submission_accepted"); }
                    save();
                }
                status = "cancelled".equals(next.optString("status")) ? "PC confirmed cancellation." : "Stop requested. Waiting for the PC to confirm its final state."; publish();
                subscribe(next);
            } catch (Exception failure) { error("Stop outcome is unconfirmed. Refresh checks the PC; closing this screen does not stop its run."); }
        });
    }

    private void rememberTerminal(JSONObject run) throws Exception {
        if (run.optString("text").isEmpty()) return;
        JSONArray rows = state.getJSONArray("messages");
        for (int i = 0; i < rows.length(); i++) if (run.optString("id").equals(rows.getJSONObject(i).optString("run_id"))) return;
        JSONObject last = rows.optJSONObject(rows.length() - 1);
        if (last != null && "assistant".equals(last.optString("role")) && run.optString("text").equals(last.optString("content"))) return;
        rows.put(new JSONObject().put("role", "assistant").put("run_id", run.getString("id")).put("content", run.optString("text"))
                .put("sources", run.optJSONArray("sources") == null ? new JSONArray() : run.getJSONArray("sources")));
    }

    private JSONObject json(String method, String path, JSONObject body) throws Exception { return response(exchange(method, path, body, -1, null, 45_000)); }
    private JSONObject response(JSONObject envelope) throws Exception {
        if (!envelope.optBoolean("ok") || envelope.optInt("status") < 200 || envelope.optInt("status") >= 300)
            throw new IllegalStateException("PC request was not confirmed (" + envelope.optInt("status") + ")");
        return new JSONObject(envelope.optString("body", "{}"));
    }
    private JSONObject exchange(String method, String path, JSONObject body, int fd, JSONObject metadata, int timeout) throws Exception {
        return exchangeWithId(AiChatProtocol.id(), method, path, body, fd, metadata, timeout);
    }
    private JSONObject exchangeWithId(String op, String method, String path, JSONObject body, int fd, JSONObject metadata, int timeout) throws Exception {
        boolean adopted = false;
        try {
            if (!foreground) throw new IllegalStateException("Chat screen is not active");
            long until = android.os.SystemClock.elapsedRealtime() + 20_000;
            while (foreground && !transport.ready() && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(100);
            if (!foreground || !transport.ready()) throw new IllegalStateException("Private connection not ready");
            AiChatProtocol.Connection connection = store.connection();
            if (connection == null) throw new IllegalStateException("Choose the Tailscale desktop first");
            synchronized (lock) {
                if (state != null && state.has("connection_peer") && !connection.peerId.equals(state.optString("connection_peer")))
                    throw new IllegalStateException("Saved conversation belongs to a different PC");
            }
            JSONObject request = new JSONObject().put("id", op).put("peerID", connection.peerId).put("port", AiChatProtocol.PORT)
                    .put("method", method).put("path", AiChatProtocol.BASE + path)
                    .put("authorization", connection.authorization()).put("timeoutMs", timeout);
            if (connection.tailnet()) request.put("authMode", "tailnet");
            if (body != null) request.put("body", body.toString());
            if (metadata != null) request.put("metadata", Base64.encodeToString(metadata.toString().getBytes(StandardCharsets.UTF_8), Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP))
                    .put("size", metadata.getLong("size")).put("sha256", metadata.getString("sha256"));
            requests.add(op); adopted = true;
            return new JSONObject(transport.request(request.toString(), fd));
        } finally {
            requests.remove(op);
            if (!adopted && fd >= 0) ParcelFileDescriptor.adoptFd(fd).close();
        }
    }

    void closeForTest() {
        foreground = false;
        for (String id : requests) transport.cancel(id);
        control.shutdownNow(); fileIo.shutdownNow(); subscription.shutdownNow(); eventReader.shutdownNow(); uploadWriter.shutdownNow();
        transport.release(lease);
    }

    void awaitSubscriptionsForTest() throws Exception {
        subscription.submit(() -> { }).get(10, TimeUnit.SECONDS);
    }
}

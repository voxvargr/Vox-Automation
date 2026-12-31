package dev.voxvargr.automation;

import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.os.Build;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** Process-wide owner. Every demand is an idempotent lease; no feature owns the node. */
final class ForwardRuntime implements Forwarding.Transport {
    private static volatile ForwardRuntime instance;
    static ForwardRuntime get(Context c) {
        if (instance == null)
            synchronized (ForwardRuntime.class) {
                if (instance == null)
                    instance = new ForwardRuntime(c.getApplicationContext());
            }
        return instance;
    }
    static void notifyWork(Context c) {
        get(c).wake();
    }
    private final Context context;
    private final ScheduledExecutorService owner =
        Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "vox-node-owner"));
    private final ScheduledExecutorService delivery =
        Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "vox-notifications"));
    private final Set<String> demands = new HashSet<>(); // accessed only on owner
    private volatile NativeTransport node;
    private volatile boolean connected;
    private volatile String status = "Disconnected";
    private volatile String authUrl = "";
    private volatile JSONObject nodeStatus = new JSONObject();
    private ScheduledFuture<?> retry;
    private long setupGeneration;
    private long offlineDelay = 30_000L;
    private boolean startupBlocked;
    private ScheduledFuture<?> startupRetry;
    private long startupBackoff = 30_000L;
    private String lastNotificationConfig = "";
    private ConnectivityManager.NetworkCallback networkCallback;
    private ForwardRuntime(Context c) {
        context = c;
    }
    Forwarding forwarding() {
        return Forwarding.get(context);
    }
    FileTransfers files() {
        return FileTransfers.get(context);
    }
    String status() {
        return Build.VERSION.SDK_INT < 26 ? "Networking requires Android 8 or newer" : status;
    }
    String authUrl() {
        return authUrl;
    }
    JSONObject nodeStatus() {
        return nodeStatus;
    }
    @Override
    public boolean ready() {
        return connected && node != null;
    }

    void acquire(String key) {
        owner.execute(() -> {
            demands.add(key);
            synchronizeNode();
        });
    }
    void release(String key) {
        owner.execute(() -> {
            demands.remove(key);
            synchronizeNode();
        });
    }
    void setup() {
        if (!ForwardConnectionService.start(context)) {
            status = "Connection needs Vox reopened";
            return;
        }
        owner.execute(() -> {
            startupBlocked = false;
            long generation = ++setupGeneration;
            demands.add("setup");
            synchronizeNode();
            owner.schedule(() -> {
                if (generation == setupGeneration) {
                    demands.remove("setup");
                    synchronizeNode();
                }
            }, 10, TimeUnit.MINUTES);
        });
    }
    void endSetup() {
        owner.execute(() -> {
            setupGeneration++;
            demands.remove("setup");
            synchronizeNode();
        });
    }
    void reconcile() {
        if (persistentRequested() && !ForwardConnectionService.start(context)) {
            serviceUnavailable();
            return;
        }
        owner.execute(() -> {
            startupBlocked = false;
            restoreDemands();
        });
    }
    void restore() {
        owner.execute(this::restoreDemands);
    }
    void cancelNotificationRequests() {
        owner.execute(() -> {
            NativeTransport current = node;
            if (current != null)
                current.command("{\"op\":\"cancelNotifications\"}");
        });
    }
    void serviceUnavailable() {
        owner.execute(() -> {
            demands.remove("notifications");
            demands.remove("receiving");
            demands.remove("setup");
            setupGeneration++;
            synchronizeNode();
            if (persistentRequested())
                status = "Background connection stopped; reopen Vox";
        });
    }
    private boolean persistentRequested() {
        return AutomationPrefs.get(context).getBoolean(Forwarding.ENABLED, false)
            || files().receiveEnabled() || forwarding().hasPairingSession();
    }
    private void restoreDemands() {
        boolean notifications = AutomationPrefs.get(context).getBoolean(Forwarding.ENABLED, false);
        String configuration = AutomationPrefs.get(context).getString(Forwarding.MODE, "") + ":"
            + AutomationPrefs.get(context).getString(Forwarding.PEER, "");
        if ((!notifications || !configuration.equals(lastNotificationConfig)) && node != null)
            node.command("{\"op\":\"cancelNotifications\"}");
        lastNotificationConfig = configuration;
        if (notifications)
            demands.add("notifications");
        else
            demands.remove("notifications");
        if (files().receiveEnabled())
            demands.add("receiving");
        else
            demands.remove("receiving");
        forwarding().restorePairingNotification();
        synchronizeNode();
        wake();
    }
    private void synchronizeNode() {
        if (Build.VERSION.SDK_INT < 26)
            return;
        if (forwarding().hasPairingSession())
            demands.add("pairing");
        else
            demands.remove("pairing");
        if (demands.isEmpty()) {
            if (startupRetry != null) {
                startupRetry.cancel(false);
                startupRetry = null;
            }
            NativeTransport old = node;
            node = null;
            connected = false;
            authUrl = "";
            if (old != null)
                old.close();
            unregisterNetwork();
            status = "Disconnected";
            context.stopService(new Intent(context, ForwardConnectionService.class));
            return;
        }
        boolean persistentOnly = true;
        for (String demand : demands)
            if (!demand.equals("notifications") && !demand.equals("receiving")
                && !demand.equals("setup") && !demand.equals("pairing")) {
                persistentOnly = false;
                break;
            }
        if (persistentOnly && !ForwardConnectionService.isRunning()) {
            NativeTransport old = node;
            node = null;
            connected = false;
            authUrl = "";
            if (old != null) old.close();
            unregisterNetwork();
            status = "Starting background connection";
            return;
        }
        if (startupBlocked)
            return;
        try {
            if (node == null) {
                SecureVault vault = new SecureVault(context);
                NativeTransport created = new NativeTransport(context, new NativeTransport.State() {
                    @Override
                    public byte[] read(String key) throws Exception {
                        return vault.read(stateRecord(key));
                    }
                    @Override
                    public void write(String key, byte[] value) throws Exception {
                        if (value == null)
                            vault.delete(stateRecord(key));
                        else
                            vault.write(stateRecord(key), value);
                    }
                }, this::nativeEvent);
                node = created;
                status = "Connecting";
                JSONObject started = new JSONObject(created.start());
                if (!started.optBoolean("ok")) {
                    node = null;
                    created.close();
                    startupBlocked = true;
                    status =
                        "Embedded connection could not start; inspect diagnostics and reopen setup";
                    return;
                }
                registerNetwork();
            }
            JSONObject receive = new JSONObject()
                                     .put("op", "receive")
                                     .put("enabled", files().receiveEnabled())
                                     .put("storageReady", files().storageReady());
            node.command(receive.toString());
            String role = AutomationPrefs.get(context).getString(Forwarding.MODE, "");
            boolean selectedRole = "receiver".equals(role) || "sender".equals(role);
            boolean enabled = AutomationPrefs.get(context).getBoolean(Forwarding.ENABLED, false);
            node.command(new JSONObject()
                             .put("op", "listen")
                             .put("enabled", selectedRole && (enabled || demands.contains("setup")
                                     || demands.contains("pairing")))
                             .toString());
        } catch (Exception | LinkageError error) {
            status = "Connection unavailable (" + error.getClass().getSimpleName() + ")";
            connected = false;
            NativeTransport failed = node;
            node = null;
            if (failed != null)
                failed.close();
            startupBlocked = true;
        }
    }
    private static String stateRecord(String key) throws Exception {
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(
            key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder name = new StringBuilder("tail-");
        for (byte value : digest)
            name.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return name.toString();
    }
    String command(String json) {
        if (Build.VERSION.SDK_INT < 26)
            return "{\"ok\":false,\"error\":\"unsupported_android_version\"}";
        try {
            NativeTransport current = owner
                                          .submit(() -> {
                                              if (node == null && !demands.isEmpty())
                                                  synchronizeNode();
                                              return node;
                                          })
                                          .get(30, TimeUnit.SECONDS);
            if (current == null)
                return "{\"ok\":false,\"error\":\"not_connected\"}";
            return current.command(json);
        } catch (Exception error) {
            return "{\"ok\":false,\"error\":\"connection_unavailable\"}";
        }
    }
    void sendFile(String id, String target, String name, long size, int ownedFd, boolean rack) throws Exception {
        NativeTransport current;
        try {
            current = owner.submit(() -> node).get(30, TimeUnit.SECONDS);
        } catch (Exception failure) {
            android.os.ParcelFileDescriptor.adoptFd(ownedFd).close();
            throw failure;
        }
        if (current == null) {
            android.os.ParcelFileDescriptor.adoptFd(ownedFd).close();
            throw new IllegalStateException("not_connected");
        }
        try {
            current.sendFile(id, target, name, size, ownedFd, rack);
        } catch (RuntimeException | LinkageError failure) {
            android.os.ParcelFileDescriptor.adoptFd(ownedFd).close();
            throw failure;
        }
    }
    String receiveFile(String spoolName, int ownedFd) throws Exception {
        NativeTransport current = node;
        if (current == null) {
            android.os.ParcelFileDescriptor.adoptFd(ownedFd).close();
            throw new IllegalStateException("not_connected");
        }
        try {
            return current.receiveFile(spoolName, ownedFd);
        } catch (RuntimeException | LinkageError failure) {
            android.os.ParcelFileDescriptor.adoptFd(ownedFd).close();
            throw failure;
        }
    }
    String callRequest(String requestJson, int ownedFd) throws Exception {
        NativeTransport current;
        try {
            current = owner.submit(() -> node).get(30, TimeUnit.SECONDS);
        } catch (Exception failure) {
            if (ownedFd >= 0) android.os.ParcelFileDescriptor.adoptFd(ownedFd).close();
            throw failure;
        }
        if (current == null) {
            if (ownedFd >= 0) android.os.ParcelFileDescriptor.adoptFd(ownedFd).close();
            throw new IllegalStateException("not_connected");
        }
        try {
            return current.callRequest(requestJson, ownedFd);
        } catch (RuntimeException | LinkageError failure) {
            if (ownedFd >= 0) android.os.ParcelFileDescriptor.adoptFd(ownedFd).close();
            throw failure;
        }
    }
    String chatRequest(String requestJson, int ownedFd) throws Exception {
        NativeTransport current;
        try {
            current = owner.submit(() -> node).get(30, TimeUnit.SECONDS);
        } catch (Exception failure) {
            if (ownedFd >= 0) android.os.ParcelFileDescriptor.adoptFd(ownedFd).close();
            throw failure;
        }
        if (current == null) {
            if (ownedFd >= 0) android.os.ParcelFileDescriptor.adoptFd(ownedFd).close();
            throw new IllegalStateException("not_connected");
        }
        try {
            return current.chatRequest(requestJson, ownedFd);
        } catch (RuntimeException | LinkageError failure) {
            if (ownedFd >= 0) android.os.ParcelFileDescriptor.adoptFd(ownedFd).close();
            throw failure;
        }
    }
    void cancel(String id) {
        NativeTransport current = node;
        if (current != null)
            current.cancel(id);
    }
    @Override
    public Forwarding.Reply request(
        String peer, String path, String authorization, String body, int timeoutMs) {
        try {
            JSONObject reply = new JSONObject(command(new JSONObject()
                                                          .put("op", "request")
                                                          .put("peerID", peer)
                                                          .put("path", path)
                                                          .put("authorization", authorization)
                                                          .put("body", body)
                                                          .put("timeoutMs", timeoutMs)
                                                          .toString()));
            return new Forwarding.Reply(reply.optInt("status", 503), reply.optString("body", "{}"));
        } catch (Exception e) {
            return new Forwarding.Reply(503, "{\"error\":\"unavailable\"}");
        }
    }
    private String nativeEvent(String kind, String payload) {
        try {
            if ("request".equals(kind)) {
                JSONObject request = new JSONObject(payload);
                Forwarding.Reply reply =
                    forwarding().receive(request.optString("peerID"), request.optString("peerName"), request.optString("path"),
                        request.optString("authorization"), request.optString("body"));
                return new JSONObject()
                    .put("status", reply.status)
                    .put("body", reply.body)
                    .toString();
            }
            if ("status".equals(kind)) {
                JSONObject snapshot = new JSONObject(payload);
                nodeStatus = snapshot;
                String selfId = snapshot.optString("nodeId");
                if (!selfId.isEmpty()) forwarding().onLocalNodeIdentity(selfId);
                boolean wasConnected = connected;
                connected = snapshot.optBoolean("connected", false)
                    || "Running".equals(snapshot.optString("state"));
                status = connected ? "Connected" : humanState(snapshot.optString("state"));
                if (connected) {
                    authUrl = "";
                    owner.execute(() -> startupBackoff = 30_000L);
                    if (!wasConnected) {
                        forwarding().reconsiderDelivery();
                        files().recoverIncoming();
                    }
                }
                if ("Error".equals(snapshot.optString("state"))) {
                    String category = snapshot.optString("errorCategory");
                    owner.execute(() -> {
                        NativeTransport failed = node;
                        node = null;
                        connected = false;
                        if (failed != null)
                            failed.close();
                        boolean retryable =
                            category.equals("network") || category.equals("timeout");
                        startupBlocked = !retryable;
                        status = retryable
                            ? "Connection unavailable; retrying"
                            : "Connection needs attention; reopen setup (" + category + ")";
                        if (retryable && !demands.isEmpty() && startupRetry == null) {
                            startupRetry = owner.schedule(() -> {
                                startupRetry = null;
                                synchronizeNode();
                            }, startupBackoff, TimeUnit.MILLISECONDS);
                            startupBackoff = Math.min(15L * 60_000L, startupBackoff * 2);
                        }
                    });
                }
                ForwardConnectionService.update(context);
            } else if ("auth".equals(kind)) {
                authUrl = new JSONObject(payload).optString("url");
                status = "Sign-in required";
            } else
                return files().nativeEvent(kind, payload);
            return "{\"ok\":true}";
        } catch (Exception e) {
            if ("status".equals(kind)) {
                connected = false;
                status = "Private connection state needs recovery";
            }
            return "{\"ok\":false,\"error\":\"local_persistence_failed\"}";
        }
    }
    private static String humanState(String state) {
        if ("NeedsLogin".equals(state)) return "Sign-in required";
        if ("NeedsMachineAuth".equals(state)) return "Awaiting device authorization";
        if ("Stopped".equals(state)) return "Disconnected";
        if ("Error".equals(state) || "Unavailable".equals(state)) return "Connection needs attention";
        return "Connecting";
    }
    void wake() {
        delivery.execute(() -> {
            if (retry != null)
                retry.cancel(false);
            try {
                if (forwarding().hasPendingPairRequest() && ready()) forwarding().pollPair(this);
                forwarding().restorePairingNotification();
                forwarding().drain(this);
                owner.execute(this::synchronizeNode);
            } catch (Exception e) {
                status = "Notification delivery needs attention";
            }
            long next = forwarding().nextWakeupMs();
            long pairing = forwarding().pairingNextWakeupMs();
            if (pairing > 0) next = next == 0 ? pairing : Math.min(next, pairing);
            if (next > 0 && (ready() || forwarding().pendingCount() == 0)) {
                offlineDelay = 30_000L;
                long delay =
                    Math.max(2000L, Math.min(30L * 60L * 1000L, next - System.currentTimeMillis()));
                retry = delivery.schedule(this::wake, delay, TimeUnit.MILLISECONDS);
            } else if (forwarding().pendingCount() > 0 && node != null) {
                retry = delivery.schedule(this::wake, offlineDelay, TimeUnit.MILLISECONDS);
                offlineDelay = Math.min(15 * 60_000L, offlineDelay * 2);
            }
        });
    }
    private void registerNetwork() {
        if (Build.VERSION.SDK_INT < 26)
            return;
        if (networkCallback != null)
            return;
        ConnectivityManager cm =
            (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network n) {
                delivery.execute(() -> forwarding().reconsiderDelivery());
            }
            @Override
            public void onLost(Network n) {
                updateNetwork();
            }
            @Override
            public void onLinkPropertiesChanged(Network n, LinkProperties p) {
                updateNetwork();
            }
            @Override
            public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
                updateNetwork();
            }
        };
        cm.registerDefaultNetworkCallback(networkCallback);
        updateNetwork();
    }
    private void unregisterNetwork() {
        if (networkCallback == null)
            return;
        try {
            ((ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE))
                .unregisterNetworkCallback(networkCallback);
        } catch (RuntimeException ignored) {
        }
        networkCallback = null;
    }
    private void updateNetwork() {
        wake();
    }
}

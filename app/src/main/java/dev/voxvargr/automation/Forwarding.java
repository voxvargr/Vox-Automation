package dev.voxvargr.automation;

import android.content.Context;
import android.content.SharedPreferences;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Notification-only coordinator. All tailnet sockets remain owned by the injected Go transport. */
final class Forwarding {
    static final String ENABLED = "vox_forward_enabled";
    static final String MODE = "vox_forward_mode";
    static final String PACKAGES = "vox_forward_packages";
    static final String PEER = "vox_forward_peer";
    static final String PEER_NAME = "vox_forward_peer_name";
    static final String NODE_NAME = "vox_node_name";
    static final String FINISH_OUTSIDE = "vox_forward_finish_outside";
    static final String ALLOW_START = "vox_forward_allow_start";
    static final String ALLOW_END = "vox_forward_allow_end";
    static final String DAYS = "vox_forward_days";
    static final String RULE_ENABLED = "vox_forward_rule_enabled";
    static final String APP_RULES = "vox_forward_app_rules";
    static final String ZONE = "vox_forward_timezone";
    static final String CAPS = "/vox/v1/capabilities";
    static final String PAIR = "/vox/v1/pair";
    static final String PAIR_STATUS = "/vox/v1/pair/status";
    static final String EVENTS = "/vox/v1/events";
    static final String RECEIPT = "/vox/v1/receipt";
    private static final long PAIRING_LIFETIME_MS = 10 * 60_000L;

    interface Transport {
        boolean ready();
        Reply request(String peerId, String path, String authorization, String body,
                      int timeoutMs) throws Exception;
    }
    static final class Reply {
        final int status;
        final String body;
        Reply(int status, String body) { this.status = status; this.body = body; }
    }

    private static Forwarding instance;
    private final Context context;
    private final SharedPreferences prefs;
    private final ForwardStore store;
    private final ForwardNotifications notifications;
    private final Runnable workSignal;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
    private volatile String failure = "";
    private volatile String installationId = "";
    private volatile boolean ready;
    private long lastPairAttempt;
    private int pairAttempts;
    private volatile boolean baselineRequired = true;
    private final java.util.Map<String, Set<String>> groupChildren = new java.util.HashMap<>();

    static synchronized Forwarding get(Context context) {
        if (instance == null) instance = new Forwarding(context.getApplicationContext());
        return instance;
    }

    private Forwarding(Context context) { this(context, null, null); }

    /** Injection boundary used by device tests without touching the process-wide transport. */
    Forwarding(Context context, ForwardStore injectedStore, Runnable workSignal) {
        this.context = context;
        this.workSignal = workSignal;
        prefs = AutomationPrefs.get(context);
        store = injectedStore == null ? new ForwardStore(context) : injectedStore;
        notifications = new ForwardNotifications(context);
        try {
            ForwardMigration.run(context, store);
            JSONObject identity = store.meta("installation");
            if (identity == null) {
                identity = new JSONObject().put("id", UUID.randomUUID().toString());
                store.meta("installation", identity);
            }
            installationId = identity.getString("id");
            store.recoverInterrupted();
            store.prune(System.currentTimeMillis());
            ready = true;
        } catch (Exception unavailable) {
            failure = "Private forwarding storage is unavailable; unlock the device or use explicit recovery.";
        }
    }

    String status() {
        if (!ready) return failure;
        if (!prefs.getBoolean(ENABLED, false)) return "Notification forwarding is Off";
        if (!"sender".equals(mode()) && !"receiver".equals(mode())) return "Choose Sender or Receiver";
        try {
            JSONObject pair = activePair();
            if (pair == null) {
                JSONObject repair=store.meta("repair_required");
                if(repair!=null)return "local_node_identity_changed".equals(repair.optString("reason"))
                        ? "Vox node identity changed; authorize notification pairing again"
                        : "Notification authorization changed; pair the selected devices again";
                return "Authorize notification pairing";
            }
            if ("sender".equals(mode()) && !notificationAccessGranted()) {
                return "Grant notification access to capture selected apps";
            }
            if ("sender".equals(mode()) && !senderRulesReady()) return "Choose source apps and an allowed schedule";
            JSONObject receipt = store.meta("receiver".equals(mode()) ? "last_in_receipt" : "last_receipt");
            String received = receipt == null ? "" : "; last saved " + new java.text.SimpleDateFormat(
                    "MM-dd HH:mm", java.util.Locale.getDefault()).format(new java.util.Date(receipt.optLong("timeMs")));
            return "receiver".equals(mode()) ? "Ready to save notifications from the authorized Sender" + received
                    : pendingCount() + " waiting; " + (failure.isEmpty() ? "ready" : failure) + received;
        } catch (Exception unavailable) { return "Private forwarding storage is unavailable"; }
    }

    int pendingCount() { return ready ? store.pendingCount() : 0; }
    long nextWakeupMs() { return ready ? store.nextWakeup() : 0; }

    /** Called with the actual local stable node ID from the embedded status callback, off main. */
    void onLocalNodeIdentity(String stableId) throws Exception {
        requireReady();
        if(stableId==null || stableId.isEmpty())return;
        if(stableId.length()>256)throw new IllegalArgumentException("Invalid local node identity");
        final boolean[] changed={false};
        store.transaction(()->{
            JSONObject previous=store.meta("self_stable_id");
            String oldId=previous==null?"":previous.optString("id");
            if(oldId.equals(stableId))return null;
            store.meta("self_stable_id",new JSONObject().put("id",stableId));
            if(!oldId.isEmpty()) {
                store.cancelPending("local_node_identity_changed_repair_required");
                store.meta("pair_sender",null);store.meta("pair_receiver",null);
                store.meta("pair_offer",null);store.meta("pair_pending_sender",null);
                store.meta("pair_pending_receiver",null);
                store.meta("pair_direct_in",null);store.meta("pair_direct_out",null);
                store.meta("repair_required",new JSONObject().put("reason","local_node_identity_changed")
                        .put("timeMs",System.currentTimeMillis()));
                changed[0]=true;
            } else {
                // First observed ID binds any already verified pair; it does not reset configuration.
                for(String role:new String[]{"sender","receiver"}) {
                    JSONObject pair=store.meta("pair_"+role);
                    if(pair!=null && pair.optString("localStableId").isEmpty()) {
                        pair.put("localStableId",stableId);store.meta("pair_"+role,pair);
                    }
                }
            }
            return null;
        });
        if(changed[0]) {
            restorePairingNotification();
            baselineRequired=true;
            failure="Vox node identity changed; pair notifications again";
            if(workSignal==null)ForwardRuntime.get(context).cancelNotificationRequests();
            if(workSignal==null)RedMagicNotificationListener.refreshForwardingBaseline();
            wake();
        }
    }

    JSONObject pairState() {
        try {
            JSONObject pair = activePair();
            if (pair == null) return new JSONObject().put("paired", false);
            JSONObject safe = new JSONObject(pair.toString());
            safe.remove("token");
            return safe.put("paired", true);
        } catch (Exception unavailable) { return new JSONObject(); }
    }

    JSONObject createPairingOffer() throws Exception {
        requireReady();
        if (!"receiver".equals(mode())) throw new IllegalStateException("Choose Receiver mode first");
        JSONObject offer = new JSONObject().put("credential", ForwardProtocol.credential())
                .put("expiresMs", System.currentTimeMillis() + 10 * 60_000L)
                .put("installationId", installationId);
        store.meta("pair_offer", offer);
        store.meta("pair_pending_receiver", null);
        return new JSONObject(offer.toString());
    }

    JSONObject pendingPair() {
        try {
            JSONObject direct = store.meta("pair_direct_in");
            if (direct != null && directValid(direct) && !direct.optBoolean("approved")
                    && !direct.optBoolean("rejected")) return safePending(direct);
            JSONObject pending = store.meta("pair_pending_receiver");
            if (pending == null || pending.optBoolean("approved")
                    || pending.optLong("expiresMs") < System.currentTimeMillis()) return null;
            JSONObject safe = new JSONObject(pending.toString());
            safe.remove("token");
            safe.put("peerName", pending.optString("senderName", pending.optString("peerId")))
                    .put("localRole", "receiver").put("remoteRole", "sender");
            return safe;
        } catch (Exception unavailable) { return null; }
    }

    /** Direct setup never exposes the temporary credential or permanent token to the UI. */
    String pairingStatus() {
        if (!ready) return status();
        try {
            discardInvalidOutgoing();
            JSONObject incoming = pendingPair();
            if (incoming != null) return "Approve pairing from " + incoming.optString("peerName",
                    incoming.optString("peerId"));
            JSONObject outgoing = store.meta("pair_direct_out");
            if (outgoing != null && directValid(outgoing)) return outgoing.optBoolean("submitted")
                    ? "Waiting for approval on " + outgoing.optString("peerName", outgoing.optString("peerId"))
                    : "Sending pairing request to " + outgoing.optString("peerName", outgoing.optString("peerId"));
            JSONObject pair = activePair();
            if (pair != null) return "Paired with " + pair.optString("peerName", pair.optString("peerId"));
            JSONObject result = store.meta("pair_direct_result");
            return result == null ? "Choose a Tailscale device to pair" : result.optString("message");
        } catch (Exception unavailable) { return "Pairing storage is unavailable; unlock and reopen Vox"; }
    }

    boolean hasPendingPairRequest() {
        try {
            discardInvalidOutgoing();
            JSONObject pending = store.meta("pair_direct_out");
            return pending != null && directValid(pending);
        } catch (Exception unavailable) { return false; }
    }

    boolean hasPairingSession() {
        if (hasPendingPairRequest()) return true;
        try {
            JSONObject incoming = store.meta("pair_direct_in");
            return incoming != null && directValid(incoming);
        } catch (Exception unavailable) { return false; }
    }

    long pairingNextWakeupMs() {
        try {
            discardInvalidOutgoing();
            JSONObject pending = store.meta("pair_direct_out");
            if (pending != null) return Math.min(pending.optLong("expiresMs"),
                    System.currentTimeMillis() + 3_000L);
            pending = store.meta("pair_direct_in");
            return pending == null || !directValid(pending)
                    ? 0 : pending.optLong("expiresMs");
        } catch (Exception unavailable) { return 0; }
    }

    void restorePairingNotification() {
        if (workSignal != null) return;
        JSONObject pending = pendingPair();
        if (pending == null) PairingNotifications.clear(context);
        else PairingNotifications.show(context, pending);
    }

    synchronized void cancelPairRequest() throws Exception {
        requireReady();
        store.meta("pair_direct_out", null);
        pairingResult("Pairing request canceled");
        wake();
    }

    /** Save before sending so a lost response retries the same request instead of prompting twice. */
    Reply requestPair(String peerId, String name, Transport transport) throws Exception {
        requireReady();
        String role = mode();
        if (!validRole(role)) return reply(409, "choose_sender_or_receiver");
        if (peerId == null || peerId.isEmpty() || peerId.length() > 256)
            return reply(400, "select_specific_device");
        String self = localStableId();
        if (self.isEmpty() || self.equals(peerId)) return reply(409, "connection_identity_not_ready");
        JSONObject incoming = pendingPair();
        if (incoming != null) return reply(409, "another_pairing_pending");
        String configurationPeer = prefs.getString(PEER, "");
        JSONObject existing = store.meta("pair_direct_out");
        if (existing != null && directValid(existing) && peerId.equals(existing.optString("peerId"))) {
            return pollDirectPair(transport, existing);
        }
        if (existing != null && directValid(existing)) return reply(409, "another_pairing_pending");
        Reply caps = transport.request(peerId, CAPS, "", "{}", 8_000);
        if (caps.status != 200) return reply(409, "selected_device_unavailable_or_not_vox");
        JSONObject capability = new JSONObject(caps.body);
        if (capability.optInt("directPairing") != 2) return reply(409, "update_vox_on_selected_device");
        String remoteRole = capability.optString("role");
        if (!opposite(role).equals(remoteRole)) return reply(409, "choose_opposite_role_on_selected_device");
        String installation = capability.optString("installationId");
        UUID.fromString(installation);
        JSONObject pending;
        synchronized (this) {
            if (!role.equals(mode()) || !self.equals(localStableId())
                    || !configurationPeer.equals(prefs.getString(PEER, ""))) return reply(409, "pairing_configuration_changed");
            if (pendingPair() != null || hasPendingPairRequest()) return reply(409, "another_pairing_pending");
            pending = new JSONObject().put("requestId", UUID.randomUUID().toString())
                .put("peerId", peerId).put("peerName", ForwardCapture.text(name, 180))
                .put("peerInstallationId", installation).put("localRole", role)
                .put("remoteRole", remoteRole).put("localStableId", self)
                .put("configurationPeer", configurationPeer)
                .put("credential", ForwardProtocol.credential()).put("submitted", false)
                .put("expiresMs", System.currentTimeMillis() + PAIRING_LIFETIME_MS);
            store.meta("pair_direct_out", pending);
            store.meta("pair_direct_result", null);
        }
        wake();
        return pollDirectPair(transport, pending);
    }

    synchronized void approvePair(String requestId) throws Exception {
        requireReady();
        JSONObject direct = store.meta("pair_direct_in");
        if (direct == null || !requestId.equals(direct.optString("requestId"))) {
            JSONObject legacy = pendingPair();
            if (legacy == null || !requestId.equals(legacy.optString("requestId")))
                throw new IllegalStateException("Pairing request is no longer waiting");
            approvePair();
            restorePairingNotification();
            return;
        }
        store.transaction(() -> {
            JSONObject pending = store.meta("pair_direct_in");
            if (pending == null || !requestId.equals(pending.optString("requestId"))
                    || !directValid(pending) || pending.optBoolean("rejected") || pending.optBoolean("approved"))
                throw new IllegalStateException("Pairing request expired or changed");
            String token = ForwardProtocol.credential();
            String pairId = UUID.randomUUID().toString();
            activateDirectPair(pending, pairId, token);
            pending.put("approved", true).put("token", token).put("pairId", pairId);
            pending.put("configurationPeer", pending.getString("peerId"));
            store.meta("pair_direct_in", pending);
            store.meta("pair_direct_out", null);
            return null;
        });
        restorePairingNotification();
        pairActivated();
    }

    synchronized void rejectPair(String requestId) throws Exception {
        requireReady();
        JSONObject pending = store.meta("pair_direct_in");
        if (pending != null && requestId.equals(pending.optString("requestId"))
                && directValid(pending) && !pending.optBoolean("approved")) {
            pending.put("rejected", true);
            store.meta("pair_direct_in", pending);
        } else {
            JSONObject legacy = store.meta("pair_pending_receiver");
            if (legacy == null || !requestId.equals(legacy.optString("requestId"))
                    || legacy.optBoolean("approved")) throw new IllegalStateException("Pairing request changed");
            store.meta("pair_pending_receiver", null);
            store.meta("pair_offer", null);
        }
        restorePairingNotification();
        wake();
    }

    private boolean directValid(JSONObject pending) throws Exception {
        return pending.optLong("expiresMs") > System.currentTimeMillis()
                && pending.optString("localRole").equals(mode())
                && !pending.optString("localStableId").isEmpty()
                && pending.optString("localStableId").equals(localStableId())
                && pending.optString("configurationPeer").equals(prefs.getString(PEER, ""));
    }

    private synchronized void discardInvalidOutgoing() throws Exception {
        JSONObject pending = store.meta("pair_direct_out");
        if (pending != null && !directValid(pending)) {
            store.meta("pair_direct_out", null);
            pairingResult("Pairing expired or configuration changed; choose the device again");
        }
    }

    private JSONObject safePending(JSONObject pending) throws Exception {
        JSONObject safe = new JSONObject(pending.toString());
        safe.remove("credential");
        safe.remove("token");
        return safe;
    }

    private static boolean validRole(String role) { return "sender".equals(role) || "receiver".equals(role); }
    private static String opposite(String role) { return "sender".equals(role) ? "receiver" : "sender"; }

    private void pairingResult(String message) throws Exception {
        store.meta("pair_direct_result", new JSONObject().put("message", message));
    }

    private void activateDirectPair(JSONObject pending, String pairId, String token) throws Exception {
        String role = pending.getString("localRole");
        store.cancelPending("notification_pair_replaced");
        if (!prefs.edit().putString(PEER, pending.getString("peerId"))
                .putString(PEER_NAME, pending.optString("peerName", pending.getString("peerId"))).commit())
            throw new IllegalStateException("Pairing destination could not be saved");
        store.meta("pair_" + role, new JSONObject().put("id", pairId)
                .put("peerId", pending.getString("peerId"))
                .put("peerInstallationId", pending.getString("peerInstallationId"))
                .put("peerName", pending.optString("peerName", pending.getString("peerId")))
                .put("localStableId", pending.getString("localStableId"))
                .put("token", token).put("createdMs", System.currentTimeMillis()));
        store.meta("repair_required", null);
        store.meta("pair_direct_result", null);
    }

    private void pairActivated() {
        baselineRequired = true;
        if (workSignal == null) {
            ForwardRuntime.get(context).cancelNotificationRequests();
            RedMagicNotificationListener.refreshForwardingBaseline();
        }
        wake();
    }

    private Reply pollDirectPair(Transport transport, JSONObject pending) throws Exception {
        String requestId = pending.getString("requestId");
        String peer = pending.getString("peerId");
        synchronized (this) {
            JSONObject current = store.meta("pair_direct_out");
            if (current == null || !requestId.equals(current.optString("requestId")))
                return reply(409, "pairing_configuration_changed");
            if (!directValid(pending)) {
                store.meta("pair_direct_out", null);
                pairingResult("Pairing expired or configuration changed; choose the device again");
                return reply(410, "pairing_expired_or_changed");
            }
        }
        boolean submitted = pending.optBoolean("submitted");
        JSONObject body = new JSONObject().put("pairingVersion", 2).put("requestId", requestId)
                .put("installationId", installationId).put("role", pending.getString("localRole"))
                .put("targetInstallationId", pending.getString("peerInstallationId"));
        Reply response = transport.request(peer, submitted ? PAIR_STATUS : PAIR,
                "Direct " + pending.getString("credential"), body.toString(), 8_000);
        synchronized (this) {
        JSONObject current = store.meta("pair_direct_out");
        if (current == null || !requestId.equals(current.optString("requestId"))
                || !directValid(current))
            return reply(409, "pairing_configuration_changed");
        if (response.status == 202) {
            JSONObject result = new JSONObject(response.body);
            if (!requestId.equals(result.optString("requestId"))) return reply(403, "pairing_response_mismatch");
            boolean saved = store.transaction(() -> {
                JSONObject live = store.meta("pair_direct_out");
                if (live == null || !requestId.equals(live.optString("requestId")) || !directValid(live)) return false;
                live.put("submitted", true);
                store.meta("pair_direct_out", live);
                return true;
            });
            if (!saved) return reply(409, "pairing_configuration_changed");
        } else if (response.status == 200) {
            JSONObject result = new JSONObject(response.body);
            if (!requestId.equals(result.optString("requestId"))
                    || !current.getString("peerInstallationId").equals(result.optString("installationId"))
                    || !current.getString("remoteRole").equals(result.optString("role"))
                    || !result.optString("token").matches("[0-9a-f]{64}"))
                return reply(403, "pairing_response_mismatch");
            UUID.fromString(result.getString("pairId"));
            boolean saved = store.transaction(() -> {
                JSONObject live = store.meta("pair_direct_out");
                if (live == null || !requestId.equals(live.optString("requestId")) || !directValid(live)) return false;
                activateDirectPair(live, result.getString("pairId"), result.getString("token"));
                store.meta("pair_direct_out", null);
                return true;
            });
            if (!saved) return reply(409, "pairing_configuration_changed");
            pairActivated();
        } else if (response.status >= 400 && response.status < 500) {
            store.meta("pair_direct_out", null);
            pairingResult(response.status == 403 ? "Pairing declined or no longer authorized"
                    : "Pairing could not finish; check the other device and choose it again");
        }
        return response;
        }
    }

    void approvePair() throws Exception {
        requireReady();
        store.transaction(() -> {
            JSONObject pending = store.meta("pair_pending_receiver");
            JSONObject offer = store.meta("pair_offer");
            if (!"receiver".equals(mode()) || pending == null || offer == null
                    || offer.getLong("expiresMs") < System.currentTimeMillis()) {
                throw new IllegalStateException("Pairing offer expired");
            }
            String token = ForwardProtocol.credential();
            JSONObject pair = new JSONObject().put("id", UUID.randomUUID().toString())
                    .put("peerId", pending.getString("peerId"))
                    .put("peerInstallationId", pending.getString("senderInstallationId"))
                    .put("peerName", pending.optString("senderName", "Vox Sender"))
                    .put("localStableId", localStableId())
                    .put("token", token).put("createdMs", System.currentTimeMillis());
            store.meta("pair_receiver", pair);
            store.meta("repair_required",null);
            pending.put("approved", true).put("token", token).put("pairId", pair.getString("id"));
            store.meta("pair_pending_receiver", pending);
            return null;
        });
        wake();
    }

    void selectPeer(String peerId, String name) throws Exception {
        requireReady();
        if (peerId == null || peerId.isEmpty() || peerId.length() > 256) {
            throw new IllegalArgumentException("Select a specific device");
        }
        if (!peerId.equals(prefs.getString(PEER, ""))) {
            cancelAll("destination_changed");
            store.meta("pair_sender", null);
            store.meta("pair_pending_sender", null);
            store.meta("pair_direct_out", null);
        }
        prefs.edit().putString(PEER, peerId).putString(PEER_NAME,
                ForwardCapture.text(name, 180)).commit();
        onSettingsChanged("destination changed");
    }

    Reply pair(String peerId, String credential, Transport transport) throws Exception {
        requireReady();
        if (!"sender".equals(mode()) || !peerId.equals(prefs.getString(PEER, ""))) {
            return reply(409, "select_sender_destination");
        }
        if (credential == null || !credential.matches("[0-9a-f]{64}")) {
            return reply(400, "invalid_pairing_credential");
        }
        Reply caps = transport.request(peerId, CAPS, "", "{}", 8_000);
        if (caps.status != 200) return caps;
        JSONObject capability = new JSONObject(caps.body);
        if (capability.optInt("version") != ForwardProtocol.VERSION
                || !capability.optBoolean("receiver")) return reply(409, "not_compatible_receiver");
        JSONObject body = new JSONObject().put("version", ForwardProtocol.VERSION)
                .put("senderInstallationId", installationId).put("senderName", nodeName());
        Reply result = transport.request(peerId, PAIR, "Pair " + credential, body.toString(), 8_000);
        if (result.status == 202) {
            JSONObject response = new JSONObject(result.body);
            store.meta("pair_pending_sender", new JSONObject().put("peerId", peerId)
                    .put("credential", credential).put("requestId", response.getString("requestId"))
                    .put("receiverInstallationId", capability.getString("installationId"))
                    .put("expiresMs", System.currentTimeMillis() + 10 * 60_000L));
        }
        return result;
    }

    Reply pollPair(Transport transport) throws Exception {
        requireReady();
        restorePairingNotification();
        JSONObject direct = store.meta("pair_direct_out");
        if (direct != null) return pollDirectPair(transport, direct);
        JSONObject pending = store.meta("pair_pending_sender");
        if (pending == null) return reply(404, "no_pending_pairing");
        if (pending.getLong("expiresMs") < System.currentTimeMillis()) {
            store.meta("pair_pending_sender", null);
            return reply(410, "pairing_expired");
        }
        String peer = pending.getString("peerId");
        if (!"sender".equals(mode()) || !peer.equals(prefs.getString(PEER, ""))) {
            return reply(409, "pairing_configuration_changed");
        }
        Reply response = transport.request(peer, PAIR_STATUS,
                "Pair " + pending.getString("credential"),
                new JSONObject().put("requestId", pending.getString("requestId")).toString(), 8_000);
        if (response.status == 200) {
            JSONObject body = new JSONObject(response.body);
            if (!pending.getString("receiverInstallationId").equals(body.getString("installationId"))
                    || !body.getString("token").matches("[0-9a-f]{64}")) {
                return reply(403, "receiver_identity_changed");
            }
            store.transaction(() -> {
                store.meta("pair_sender", new JSONObject().put("id", body.getString("pairId"))
                        .put("peerId", peer).put("peerInstallationId", body.getString("installationId"))
                        .put("peerName", prefs.getString(PEER_NAME, "Vox Receiver"))
                        .put("localStableId", localStableId())
                        .put("token", body.getString("token")).put("createdMs", System.currentTimeMillis()));
                store.meta("pair_pending_sender", null);
                store.meta("repair_required",null);
                return null;
            });
            baselineRequired = true;
            RedMagicNotificationListener.refreshForwardingBaseline();
            wake();
        }
        return response;
    }

    void revokePair() throws Exception {
        requireReady();
        cancelAll("pairing_revoked");
        store.meta("pair_" + mode(), null);
        store.meta("pair_offer", null);
        store.meta("pair_pending_receiver", null);
        store.meta("pair_pending_sender", null);
        store.meta("pair_direct_in", null);
        store.meta("pair_direct_out", null);
        store.meta("pair_direct_result", null);
        restorePairingNotification();
        wake();
    }

    JSONObject ruleFor(String packageName) throws Exception {
        JSONObject defaults = new JSONObject().put("enabled", prefs.getBoolean(RULE_ENABLED, false))
                .put("start", prefs.getInt(ALLOW_START, -1)).put("end", prefs.getInt(ALLOW_END, -1))
                .put("days", new JSONArray(new ArrayList<>(prefs.getStringSet(DAYS,
                        Collections.emptySet()))))
                .put("include", ForwardCapture.text(prefs.getString("vox_forward_include", ""),256))
                .put("exclude", ForwardCapture.text(prefs.getString("vox_forward_exclude", ""),256))
                .put("finishOutside", prefs.getBoolean(FINISH_OUTSIDE, false));
        JSONObject overrides = new JSONObject(prefs.getString(APP_RULES, "{}"));
        JSONObject selected = overrides.optJSONObject(packageName);
        if (selected == null) return defaults;
        java.util.Iterator<String> keys = selected.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            defaults.put(key, selected.get(key));
        }
        return defaults;
    }

    void saveRule(String packageName, JSONObject rule) throws Exception {
        requireReady();
        if (packageName == null || !packageName.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) {
            throw new IllegalArgumentException("Invalid source app");
        }
        JSONObject overrides = new JSONObject(prefs.getString(APP_RULES, "{}"));
        if (rule == null) overrides.remove(packageName);
        else { validateRule(rule); overrides.put(packageName, rule); }
        if (!prefs.edit().putString(APP_RULES, overrides.toString()).commit()) {
            throw new IllegalStateException("Rule not saved");
        }
        onSettingsChanged("app rule changed");
    }

    private void validateRule(JSONObject rule) throws Exception {
        rule.getBoolean("enabled"); rule.getBoolean("finishOutside");
        int start = rule.getInt("start"), end = rule.getInt("end");
        if (start < 0 || start > 1439 || end < 0 || end > 1439
                || rule.optString("include").length() > 256 || rule.optString("exclude").length() > 256) {
            throw new IllegalArgumentException("Invalid rule");
        }
        JSONArray days = rule.getJSONArray("days");
        if (days.length() < 1 || days.length() > 7) throw new IllegalArgumentException("Choose schedule days");
        for (int index = 0; index < days.length(); index++) {
            int day = Integer.parseInt(days.getString(index));
            if (day < 1 || day > 7) throw new IllegalArgumentException("Invalid weekday");
        }
    }

    void onSettingsChanged(String reason) {
        executor.execute(() -> {
            if (!ready) return;
            try {
                JSONObject previous = store.meta("configuration");
                JSONObject current = new JSONObject().put("mode", mode())
                        .put("peer", prefs.getString(PEER, "")).put("enabled", prefs.getBoolean(ENABLED, false));
                synchronized (this) {
                    for (String key : new String[]{"pair_direct_in", "pair_direct_out"}) {
                        JSONObject direct = store.meta(key);
                        if (direct != null && !directValid(direct)) {
                            store.meta(key, null);
                        }
                    }
                    restorePairingNotification();
                }
                if (!prefs.getBoolean(ENABLED, false)) cancelAll("forwarding_disabled");
                else if (previous != null && (!previous.optString("mode").equals(mode())
                        || !previous.optString("peer").equals(prefs.getString(PEER, "")))) {
                    cancelAll("role_or_destination_changed");
                }
                if (prefs.getBoolean(ENABLED, false) && (previous == null || !previous.optBoolean("enabled")
                        || !previous.optString("mode").equals(mode()))) {
                    baselineRequired = true;
                    RedMagicNotificationListener.refreshForwardingBaseline();
                }
                store.meta("configuration", current);
                for (ForwardStore.Row row : pending()) {
                    String app = row.payload.getJSONObject("content").optString("package");
                    if (!"remove".equals(row.payload.optString("kind"))
                            && (!packages().contains(app) || !ruleFor(app).optBoolean("enabled"))) {
                        store.mark(row.id, "canceled", "rule_disabled_or_app_removed", 0, row.attempts);
                    }
                }
                JSONObject version = store.meta("rule_version");
                store.meta("rule_version", new JSONObject().put("value",
                        version == null ? 1 : version.optLong("value") + 1));
                store.getWritableDatabase().execSQL("UPDATE events SET next_attempt=0 WHERE direction='out' "
                        + "AND state IN ('pending','deferred')");
                reconcileRendering();
                failure = "";
            } catch (Exception unavailable) { storageFailure(); }
            wake();
        });
    }

    void baseline(StatusBarNotification[] notifications) {
        executor.execute(() -> {
            if (!ready || !"sender".equals(mode()) || !prefs.getBoolean(ENABLED, false)) return;
            if (notifications == null) return;
            groupChildren.clear();
            for (int index = 0; index < Math.min(500, notifications.length); index++) {
                observe(notifications[index], System.currentTimeMillis(), true);
            }
            baselineRequired = false;
        });
    }

    void capture(StatusBarNotification sbn, long observedMs) {
        if (sbn == null || context.getPackageName().equals(sbn.getPackageName())) return;
        long delay = sbn.getNotification() != null
                && (sbn.getNotification().flags & android.app.Notification.FLAG_GROUP_SUMMARY) != 0 ? 600 : 0;
        executor.schedule(() -> observe(sbn, observedMs, false), delay, TimeUnit.MILLISECONDS);
    }

    private void observe(StatusBarNotification sbn, long now, boolean baseline) {
        if (!ready || !prefs.getBoolean(ENABLED, false) || sbn == null
                || !packages().contains(sbn.getPackageName()) || context.getPackageName().equals(sbn.getPackageName())
                || sbn.getNotification() == null || !"sender".equals(mode())) return;
        try {
            final boolean seedOnly = baseline || baselineRequired;
            JSONObject snapshot = ForwardCapture.snapshot(context, sbn);
            String key = ForwardCapture.hash(sbn.getKey());
            store.transaction(() -> {
                JSONObject previous = store.capture(key);
                if (previous == null || !previous.optBoolean("active", true)) {
                    previous = new JSONObject().put("instanceId", UUID.randomUUID().toString())
                            .put("revision", 0).put("seen", new JSONObject());
                }
                JSONObject seen = previous.optJSONObject("seen");
                if (seen == null) seen = new JSONObject();
                JSONArray entries = snapshot.getJSONArray("messages");
                JSONArray fresh = new JSONArray();
                JSONArray eligibleSnapshot = new JSONArray();
                boolean eligible = !seedOnly && (entries.length()>0
                        ? eligibleBase(snapshot,now) : eligibleNow(snapshot, now));
                for (int index = 0; index < entries.length(); index++) {
                    JSONObject entry = entries.getJSONObject(index);
                    String id = entry.getString("messageId");
                    if (!seen.has(id)) {
                        boolean entryEligible=eligible && messageTextMatches(snapshot,entry);
                        seen.put(id, entryEligible);
                        if (entryEligible) fresh.put(entry);
                    }
                    if (seen.optBoolean(id, false)) eligibleSnapshot.put(entry);
                }
                // Bound deduplication per active instance, retaining entries present in this snapshot.
                if (seen.length() > 256) {
                    JSONObject limited = new JSONObject();
                    for (int index = 0; index < entries.length(); index++) {
                        String id = entries.getJSONObject(index).getString("messageId");
                        limited.put(id, seen.optBoolean(id));
                    }
                    seen = limited;
                }
                String fingerprint = ForwardCapture.fingerprint(snapshot);
                boolean changed = !fingerprint.equals(previous.optString("fingerprint"));
                Set<String> children = groupChildren.get(snapshot.getString("group"));
                boolean summaryWithChild = snapshot.optBoolean("summary") && children != null && !children.isEmpty();
                String oldGroup=previous.optString("group");
                if (eligible && changed && !summaryWithChild
                        && (entries.length() == 0 || fresh.length() > 0)) {
                    JSONObject pair = activePair();
                    if (pair != null) {
                        long revision = previous.optLong("revision") + 1;
                        previous.put("revision", revision).put("mirrored", true);
                        JSONObject content = new JSONObject(snapshot.toString());
                        // Incremental message events never contain baseline/off-schedule history.
                        content.put("messages", fresh);
                        if (entries.length() > 0) {
                            content.put("text", "").put("expandedText", "").put("lines", new JSONArray());
                        }
                        JSONObject event = envelope(previous.getString("instanceId"), revision,
                                entries.length() > 0 ? "message" : "state", content, pair, now);
                        if (store.hasRoom(event.toString().length() * 3)) {
                            store.insert(event, "out", pair.getString("peerId"), pair.getString("id"), "pending");
                        } else {
                            store.insert(event, "out", pair.getString("peerId"), pair.getString("id"), "failed");
                            store.mark(event.getString("eventId"), "failed", "queue_limit_reached", 0, 0);
                            failure = "Forwarding queue is full; inspect failed history";
                        }
                    }
                }
                previous.put("fingerprint", fingerprint).put("seen", seen).put("active", true)
                        .put("package", snapshot.getString("package"))
                        .put("group", snapshot.getString("group")).put("lastObservedMs", now);
                store.capture(key, previous);
                if (!snapshot.optBoolean("summary")) {
                    if (!oldGroup.equals(snapshot.getString("group"))) {
                        Set<String> oldChildren=groupChildren.get(oldGroup);
                        if(oldChildren!=null)oldChildren.remove(key);
                    }
                    if (children == null) { children = new HashSet<>(); groupChildren.put(snapshot.getString("group"), children); }
                    children.add(key);
                }
                store.prune(System.currentTimeMillis());
                return null;
            });
            if (!baseline) wake();
        } catch (Exception unavailable) { storageFailure(); }
    }

    void remove(StatusBarNotification sbn, long now) {
        if (sbn == null) return;
        executor.execute(() -> {
            if (!ready || !"sender".equals(mode())) return;
            try {
                store.transaction(() -> {
                    String key = ForwardCapture.hash(sbn.getKey());
                    JSONObject previous = store.capture(key);
                    if (previous == null) return null;
                    Set<String> children = groupChildren.get(previous.optString("group"));
                    if (children != null) children.remove(key);
                    previous.put("active", false);
                    if (previous.optBoolean("mirrored") && prefs.getBoolean(ENABLED, false)) {
                        JSONObject pair = activePair();
                        if (pair != null) {
                            long revision = previous.optLong("revision") + 1;
                            previous.put("revision", revision);
                            JSONObject content = new JSONObject().put("package", previous.optString("package"));
                            JSONObject event = envelope(previous.getString("instanceId"), revision,
                                    "remove", content, pair, now);
                            store.insert(event, "out", pair.getString("peerId"), pair.getString("id"), "pending");
                        }
                    }
                    store.capture(key, previous);
                    return null;
                });
                wake();
            } catch (Exception unavailable) { storageFailure(); }
        });
    }

    private JSONObject envelope(String instance, long revision, String kind, JSONObject content,
                                JSONObject pair, long now) throws Exception {
        boolean ringing = android.app.Notification.CATEGORY_CALL.equals(content.optString("category"))
                && content.optBoolean("ongoing");
        JSONObject version = store.meta("rule_version");
        JSONObject capturedRule = ruleFor(content.optString("package"));
        return new JSONObject().put("version", ForwardProtocol.VERSION)
                .put("eventId", UUID.randomUUID().toString()).put("sourceInstallationId", installationId)
                .put("destinationInstallationId", pair.getString("peerInstallationId"))
                .put("sourceName", nodeName()).put("instanceId", instance).put("revision", revision)
                .put("kind", kind).put("observedMs", now)
                .put("expiresMs", now + (ringing ? ForwardProtocol.RINGING_MS : ForwardProtocol.DELIVERY_MS))
                .put("transient", ringing).put("pairId", pair.getString("id"))
                .put("ruleVersion", version == null ? 1 : version.optLong("value", 1))
                .put("ruleId", content.optString("package"))
                .put("capturedEligible", true).put("capturedRule", capturedRule)
                .put("timezone", configuredZone().getID()).put("content", content);
    }

    void drain(Transport transport) {
        try { executor.submit(() -> {
            if (!ready) return;
            try {
                reconcileRendering();
                store.expirePending(System.currentTimeMillis());
                if (transport == null || !transport.ready() || !prefs.getBoolean(ENABLED, false)
                        || !"sender".equals(mode())) return;
                JSONObject pair = activePair();
                if (pair == null) { cancelAll("notification_pair_unavailable"); return; }
                long batchDeadline = System.currentTimeMillis() + 45_000L;
                int sent = 0;
                for (ForwardStore.Row row : store.rows("out","state IN ('pending','deferred') AND next_attempt<=?",
                        new String[]{String.valueOf(System.currentTimeMillis())},16)) {
                    if (sent >= 16 || System.currentTimeMillis() > batchDeadline) break;
                    if (!prefs.getBoolean(ENABLED, false) || !"sender".equals(mode())) break;
                    JSONObject currentPair = activePair();
                    if (currentPair == null || pair == null || !currentPair.optString("id").equals(pair.optString("id"))) break;
                    long now = System.currentTimeMillis();
                    if (row.payload.getLong("expiresMs") <= now) {
                        store.mark(row.id, "expired", "delivery_expired", 0, row.attempts); continue;
                    }
                    if (pair == null || !row.peer.equals(pair.optString("peerId"))
                            || !row.pair.equals(pair.optString("id"))) {
                        store.mark(row.id, "canceled", "pair_or_destination_changed", 0, row.attempts); continue;
                    }
                    String app = row.payload.getJSONObject("content").optString("package");
                    boolean cleanup = "remove".equals(row.payload.getString("kind"));
                    JSONObject rule = ruleFor(app);
                    boolean test = "test".equals(row.payload.optString("kind"));
                    if (!cleanup && !test && (!packages().contains(app) || !rule.optBoolean("enabled"))) {
                        store.mark(row.id, "canceled", "rule_disabled_or_app_removed", 0, row.attempts); continue;
                    }
                    JSONObject capturedRule = row.payload.optJSONObject("capturedRule");
                    boolean finish = rule.optBoolean("finishOutside")
                            && capturedRule != null && capturedRule.optBoolean("finishOutside");
                    if (!ForwardRules.deliveryAllowed(true, prefs.getBoolean(ENABLED, false),
                            inSchedule(rule, now) && !legacyExcluded(now), finish, cleanup || test)) {
                        store.mark(row.id, "deferred", "outside_delivery_schedule", nextAllowed(rule, now), row.attempts);
                        continue;
                    }
                    if (row.next > now) continue;
                    store.mark(row.id, "sending", "", 0, row.attempts + 1);
                    sent++;
                    try {
                        // The transport verifies actual receiver identity before sending this credential/content.
                        Reply result = transport.request(row.peer, EVENTS, "Bearer " + pair.getString("token"),
                                row.payload.toString(), 12_000);
                        JSONObject response = new JSONObject(result.body);
                        if (result.status == 200 && response.optBoolean("durable")
                                && row.id.equals(response.optString("eventId"))) {
                            store.mark(row.id, "received", response.optString("renderStatus"), 0, row.attempts + 1);
                            store.meta("last_receipt", new JSONObject().put("eventId", row.id).put("timeMs", now));
                        } else if (result.status == 400 || result.status == 401 || result.status == 403
                                || result.status == 409 || result.status == 410 || result.status == 413 || result.status == 426) {
                            store.mark(row.id, result.status == 410 ? "expired" : "failed",
                                    "receiver_rejected_" + result.status, 0, row.attempts + 1);
                            if(result.status==401 || result.status==403) {
                                failure="Notification authorization rejected; verify the selected device and pair again";
                                store.meta("repair_required",new JSONObject().put("reason","remote_authorization_rejected")
                                        .put("timeMs",System.currentTimeMillis()));
                            }
                        } else {
                            retry(row, "receiver_unavailable_" + result.status, now);
                        }
                    } catch (Exception unavailable) { retry(row, "network_or_ack_unavailable", now); }
                    if (!prefs.getBoolean(ENABLED, false) || !"sender".equals(mode())) break;
                }
                store.prune(System.currentTimeMillis());
            } catch (Exception unavailable) { storageFailure(); }
        }).get(90, TimeUnit.SECONDS); } catch (Exception unavailable) { failure = "Forwarding work interrupted; durable events remain queued"; }
    }

    Reply test(Transport transport) throws Exception {
        requireReady();
        JSONObject pair = activePair();
        boolean enabled = prefs.getBoolean(ENABLED, false);
        if ("receiver".equals(mode())) {
            String notificationError = notifications.readiness();
            JSONObject result = new JSONObject().put("kind", "receiver_readiness")
                    .put("paired", pair != null).put("peerName", pair == null ? "" : pair.optString("peerName", pair.optString("peerId")))
                    .put("forwardingEnabled", enabled).put("notificationError", notificationError)
                    .put("localOnly", true);
            if (pair == null) result.put("error", "notification_pair_missing");
            else if (!enabled) result.put("error", "notification_forwarding_disabled");
            return new Reply(pair == null || !enabled ? 409 : notificationError.isEmpty() ? 200 : 403, result.toString());
        }
        if (!"sender".equals(mode())) return reply(409, "choose_sender_or_receiver");
        if (pair == null) return reply(409, "notification_pair_missing");
        if (!enabled) return reply(409, "notification_forwarding_disabled");
        String peerName = pair.optString("peerName", pair.getString("peerId"));
        JSONObject event = envelope(UUID.randomUUID().toString(), 1, "test",
                new JSONObject().put("package", context.getPackageName()).put("appLabel", "Vox connection test")
                        .put("title", "Synthetic forwarding test").put("text", "The selected Vox receiver saved this test."),
                pair, System.currentTimeMillis());
        String eventId = event.getString("eventId");
        Reply prepared = store.transaction(() -> {
            if (!testPairCurrent(pair)) return reply(409, "test_configuration_changed");
            if (!store.hasRoom(event.toString().getBytes(StandardCharsets.UTF_8).length)) return reply(503, "test_queue_full");
            // Insert directly as sending: the ordinary delivery worker must not send this explicit test too.
            if (!store.insert(event, "out", pair.getString("peerId"), pair.getString("id"), "sending"))
                return reply(409, "test_event_conflict");
            return null;
        });
        if (prepared != null) return prepared;
        // Test is explicit and bypasses source-app rules, while retaining identity, durable receipt and feature gate.
        try {
            Reply accepted = transport.request(pair.getString("peerId"), EVENTS, "Bearer " + pair.getString("token"),
                    event.toString(), 12_000);
            if (accepted.status != 200) {
                String error = "test_not_accepted";
                try { error = new JSONObject(accepted.body).optString("error", error); }
                catch (Exception malformed) { /* Preserve the unsuccessful status without claiming receipt. */ }
                return failedTest(eventId, pair, accepted.status, error);
            }
            final JSONObject response;
            try { response = new JSONObject(accepted.body); }
            catch (Exception malformed) { return failedTest(eventId, pair, 502, "test_ack_malformed"); }
            if (!eventId.equals(response.optString("eventId")))
                return failedTest(eventId, pair, 502, "test_ack_event_mismatch");
            if (!Boolean.TRUE.equals(response.opt("durable")))
                return failedTest(eventId, pair, 502, "test_ack_not_durable");
            String renderStatus = testRenderStatus(response.optString("renderStatus"));
            String notificationError = "";
            // One status-only request may establish posting state. A lost status response cannot undo the durable ACK.
            try {
                Reply receipt = transport.request(pair.getString("peerId"), RECEIPT, "Bearer " + pair.getString("token"),
                        new JSONObject().put("eventId", eventId).toString(), 3_000);
                JSONObject status = new JSONObject(receipt.body);
                if (receipt.status == 200 && Boolean.TRUE.equals(status.opt("durable"))
                        && eventId.equals(status.optString("eventId"))) {
                    renderStatus = testRenderStatus(status.optString("renderStatus"));
                    if ("blocked".equals(renderStatus)) notificationError = status.optString("notificationError");
                }
            } catch (Exception unavailable) { /* The original event was already durably acknowledged. */ }
            if (!finishTest(eventId, pair, "received", renderStatus, true))
                return reply(409, "test_configuration_changed");
            JSONObject result = new JSONObject().put("kind", "notification_test").put("eventId", eventId)
                    .put("durable", true).put("peerName", peerName).put("renderStatus", renderStatus);
            if (!notificationError.isEmpty()) result.put("notificationError", notificationError);
            return new Reply(200, result.toString());
        } catch (Exception unavailable) {
            return failedTest(eventId, pair, 503, "test_network_or_ack_unavailable");
        }
    }

    private boolean testPairCurrent(JSONObject expected) throws Exception {
        JSONObject actual = activePair();
        return "sender".equals(mode()) && prefs.getBoolean(ENABLED, false) && actual != null
                && expected.getString("id").equals(actual.optString("id"))
                && expected.getString("peerId").equals(actual.optString("peerId"))
                && ForwardProtocol.equalSecret(expected.getString("token"), actual.optString("token"));
    }

    private boolean finishTest(String eventId, JSONObject pair, String state, String error, boolean received) throws Exception {
        return store.transaction(() -> {
            ForwardStore.Row row = store.event(eventId);
            if (row == null || "canceled".equals(row.state)) return false;
            if (!testPairCurrent(pair) || !row.pair.equals(pair.getString("id")) || !"sending".equals(row.state)) {
                if ("pending".equals(row.state) || "sending".equals(row.state) || "deferred".equals(row.state))
                    store.mark(eventId, "canceled", "test_configuration_changed", 0, row.attempts);
                return false;
            }
            store.mark(eventId, state, error, 0, 1);
            if (received) store.meta("last_receipt", new JSONObject().put("eventId", eventId)
                    .put("timeMs", System.currentTimeMillis()));
            return true;
        });
    }

    private Reply failedTest(String eventId, JSONObject pair, int status, String error) throws Exception {
        if (!finishTest(eventId, pair, "failed", error, false)) return reply(409, "test_configuration_changed");
        return new Reply(status >= 400 && status < 600 ? status : 502,
                new JSONObject().put("kind", "notification_test").put("eventId", eventId).put("durable", false)
                        .put("peerName", pair.optString("peerName", pair.optString("peerId"))).put("error", error).toString());
    }

    private static String testRenderStatus(String state) {
        switch (state) {
            case "posted": case "blocked": case "received": case "saved": case "previously_saved":
            case "older_revision_saved": case "pending_render": return state;
            default: return "unknown";
        }
    }

    Reply receive(String peerId, String path, String authorization, String body) {
        return receive(peerId, peerId, path, authorization, body);
    }

    Reply receive(String peerId, String peerName, String path, String authorization, String body) {
        if (!ready) return reply(503, "private_storage_unavailable");
        if (peerId == null || peerId.isEmpty()) return reply(403, "peer_identity_required");
        if (body == null || body.getBytes(StandardCharsets.UTF_8).length > ForwardProtocol.MAX_BYTES) {
            return reply(413, "request_too_large");
        }
        try {
            if (CAPS.equals(path)) return new Reply(200, new JSONObject().put("version", ForwardProtocol.VERSION)
                    .put("receiver", "receiver".equals(mode())).put("receivingEnabled", prefs.getBoolean(ENABLED, false))
                    .put("directPairing", 2).put("role", mode())
                    .put("installationId", installationId).put("name", nodeName()).toString());
            JSONObject input = new JSONObject(body);
            if (PAIR.equals(path) || PAIR_STATUS.equals(path)) {
                if (input.optInt("pairingVersion") == 2)
                    return receiveDirectPair(peerId, peerName, path, authorization, input);
                return receivePair(peerId, path, authorization, input);
            }
            if (!EVENTS.equals(path) && !RECEIPT.equals(path)) return reply(404, "unknown_endpoint");
            JSONObject pair = store.meta("pair_receiver");
            if (!"receiver".equals(mode()) || !prefs.getBoolean(ENABLED, false)) return reply(409, "receiving_disabled");
            if (pair == null || !peerId.equals(pair.getString("peerId"))
                    || !pairMatchesLocal(pair)
                    || !ForwardProtocol.equalSecret("Bearer " + pair.getString("token"), authorization)) {
                return reply(403, "notification_pair_unauthorized");
            }
            if (RECEIPT.equals(path)) {
                ForwardStore.Row row = store.event(input.optString("eventId"));
                if (row == null || !row.peer.equals(peerId) || !row.pair.equals(pair.getString("id")))
                    return reply(404, "receipt_unknown");
                return new Reply(200, new JSONObject(durableReply(row.id, row.state).body)
                        .put("notificationError", "blocked".equals(row.state) ? row.error : "").toString());
            }
            long now = System.currentTimeMillis();
            try { ForwardProtocol.validate(input, now); }
            catch (Exception invalid) { return reply(400, "invalid_notification_event"); }
            if (!installationId.equals(input.getString("destinationInstallationId"))
                    || !pair.getString("peerInstallationId").equals(input.getString("sourceInstallationId"))
                    || !pair.getString("id").equals(input.getString("pairId"))) return reply(403, "wrong_destination_or_pair");
            if (input.getLong("expiresMs") <= now) return reply(410, "event_expired");
            final boolean[] newest = {false};
            Reply accepted = store.transaction(() -> {
                JSONObject currentPair = store.meta("pair_receiver");
                if (!prefs.getBoolean(ENABLED, false) || !"receiver".equals(mode())
                        || currentPair == null || !pairMatchesLocal(currentPair)
                        || !currentPair.optString("id").equals(pair.getString("id"))) {
                    return reply(403, "pair_revoked_before_acceptance");
                }
                ForwardStore.Row existing = store.event(input.getString("eventId"));
                if (existing != null) {
                    if (!existing.peer.equals(peerId) || !existing.pair.equals(pair.getString("id"))) {
                        return reply(409, "event_identity_conflict");
                    }
                    return durableReply(existing.id, existing.state);
                }
                if (store.hasReceipt(input.getString("eventId"), peerId, pair.getString("id"))) {
                    return durableReply(input.getString("eventId"), "previously_saved");
                }
                store.prune(now);
                if (!store.hasInboxRoom(input.toString().length() * 3)) return reply(503,"receiver_storage_limit");
                if (!store.insert(input, "in", peerId, pair.getString("id"), "received")) {
                    throw new IllegalStateException("Receiver event not saved");
                }
                store.receipt(input.getString("eventId"), peerId, pair.getString("id"), now);
                store.meta("last_in_receipt",new JSONObject().put("eventId",input.getString("eventId")).put("timeMs",now));
                String stateKey = input.getString("sourceInstallationId") + ":" + input.getString("instanceId");
                JSONObject rendered = store.rendered(stateKey);
                if (rendered == null || input.getLong("revision") > rendered.optLong("revision")) {
                    rendered = new JSONObject().put("revision", input.getLong("revision"))
                            .put("eventId", input.getString("eventId"))
                            .put("removed", "remove".equals(input.getString("kind")))
                            .put("attempted", false).put("updatedMs", now);
                    store.rendered(stateKey, rendered);
                    newest[0] = true;
                } else {
                    store.mark(input.getString("eventId"), "saved", "older_revision_saved_silently", 0, 0);
                }
                store.prune(now);
                return durableReply(input.getString("eventId"), newest[0] ? "pending_render" : "older_revision_saved");
            });
            if (newest[0]) executor.execute(() -> { try { reconcileRendering(); } catch (Exception unavailable) { storageFailure(); } });
            return accepted;
        } catch (Exception unavailable) { return reply(503, "durable_storage_failed"); }
    }

    private synchronized Reply receiveDirectPair(String peer, String peerName, String path,
                                                 String authorization, JSONObject input) throws Exception {
        long now = System.currentTimeMillis();
        String self = localStableId();
        if (!validRole(mode()) || self.isEmpty() || self.equals(peer))
            return reply(409, "choose_role_and_connect_vox");
        if (input.optInt("version", ForwardProtocol.VERSION) != ForwardProtocol.VERSION)
            return reply(426, "unsupported_version");
        String requestId = input.optString("requestId");
        String remoteInstallation = input.optString("installationId");
        String remoteRole = input.optString("role");
        if (requestId.length() != 36 || remoteInstallation.length() != 36
                || authorization == null || !authorization.matches("Direct [0-9a-f]{64}"))
            return reply(400, "invalid_pairing_request");
        try { UUID.fromString(requestId); UUID.fromString(remoteInstallation); }
        catch (IllegalArgumentException invalid) { return reply(400, "invalid_pairing_request"); }
        if (!installationId.equals(input.optString("targetInstallationId")))
            return reply(403, "target_installation_changed");
        if (!opposite(mode()).equals(remoteRole)) return reply(409, "opposite_role_required");
        JSONObject pending = store.meta("pair_direct_in");
        boolean same = pending != null && requestId.equals(pending.optString("requestId"));
        if (same) {
            if (!peer.equals(pending.optString("peerId"))
                    || !remoteInstallation.equals(pending.optString("peerInstallationId"))
                    || !remoteRole.equals(pending.optString("remoteRole"))
                    || !ForwardProtocol.equalSecret("Direct " + pending.optString("credential"), authorization))
                return reply(403, "pairing_request_mismatch");
            if (!directValid(pending)) {
                restorePairingNotification();
                return reply(410, "pairing_expired_or_changed");
            }
            if (pending.optBoolean("rejected")) return reply(403, "pairing_declined");
            if (pending.optBoolean("approved")) {
                JSONObject active = activePair();
                if (active == null || !active.optString("id").equals(pending.optString("pairId"))
                        || !ForwardProtocol.equalSecret(active.optString("token"), pending.optString("token")))
                    return reply(403, "pairing_revoked_or_replaced");
                return new Reply(200, new JSONObject().put("requestId", requestId)
                        .put("pairId", pending.getString("pairId")).put("installationId", installationId)
                        .put("role", mode()).put("token", pending.getString("token")).toString());
            }
            return new Reply(202, new JSONObject().put("requestId", requestId)
                    .put("state", "device_approval_required").toString());
        }
        if (!PAIR.equals(path)) return reply(404, "pairing_request_unknown");
        if (pending != null && directValid(pending) && !pending.optBoolean("approved")
                && !pending.optBoolean("rejected")) return reply(409, "another_pairing_pending");
        JSONObject outgoing = store.meta("pair_direct_out");
        if (outgoing != null && directValid(outgoing)) return reply(409, "another_pairing_pending");
        if (pendingPair() != null) return reply(409, "another_pairing_pending");
        JSONObject history = store.meta("pair_direct_seen");
        JSONArray seen = history == null ? new JSONArray() : history.optJSONArray("requests");
        if (seen == null) seen = new JSONArray();
        JSONArray retained = new JSONArray();
        for (int index = Math.max(0, seen.length() - 127); index < seen.length(); index++) {
            JSONObject previous = seen.optJSONObject(index);
            if (previous == null || previous.optLong("expiresMs") <= now) continue;
            if (requestId.equals(previous.optString("requestId"))) return reply(409, "pairing_request_already_used");
            retained.put(previous);
        }
        if (now - lastPairAttempt > 60_000L) { pairAttempts = 0; lastPairAttempt = now; }
        if (++pairAttempts > 6) return reply(429, "pairing_rate_limited");
        retained.put(new JSONObject().put("requestId", requestId).put("expiresMs", now + 24 * 60 * 60_000L));
        JSONObject admitted = new JSONObject().put("requestId", requestId).put("peerId", peer)
                .put("peerName", ForwardCapture.text(peerName == null || peerName.isEmpty() ? peer : peerName, 180))
                .put("peerInstallationId", remoteInstallation).put("remoteRole", remoteRole)
                .put("localRole", mode()).put("localStableId", self)
                .put("configurationPeer", prefs.getString(PEER, ""))
                .put("credential", authorization.substring("Direct ".length()))
                .put("expiresMs", now + PAIRING_LIFETIME_MS).put("approved", false).put("rejected", false);
        store.transaction(() -> {
            store.meta("pair_direct_seen", new JSONObject().put("requests", retained));
            store.meta("pair_direct_in", admitted);
            return null;
        });
        restorePairingNotification();
        wake();
        return new Reply(202, new JSONObject().put("requestId", requestId)
                .put("state", "device_approval_required").toString());
    }

    private synchronized Reply receivePair(String peer, String path, String authorization, JSONObject input)
            throws Exception {
        if (!"receiver".equals(mode())) return reply(409, "not_receiver");
        long now = System.currentTimeMillis();
        if (now - lastPairAttempt > 60_000L) { pairAttempts = 0; lastPairAttempt = now; }
        if (++pairAttempts > 30) return reply(429, "pairing_rate_limited");
        JSONObject offer = store.meta("pair_offer");
        if (offer == null || offer.getLong("expiresMs") < now) return reply(410, "pairing_offer_expired");
        if (!ForwardProtocol.equalSecret("Pair " + offer.getString("credential"), authorization)) {
            return reply(403, "pairing_credential_rejected");
        }
        JSONObject pending = store.meta("pair_pending_receiver");
        if (PAIR.equals(path)) {
            if (input.optInt("version") != ForwardProtocol.VERSION) return reply(426, "unsupported_version");
            String sender = input.getString("senderInstallationId");
            UUID.fromString(sender);
            if (pending == null) {
                pending = new JSONObject().put("requestId", UUID.randomUUID().toString())
                        .put("peerId", peer).put("senderInstallationId", sender)
                        .put("senderName", ForwardCapture.text(input.optString("senderName"), 180))
                        .put("expiresMs", offer.getLong("expiresMs")).put("approved", false);
                store.meta("pair_pending_receiver", pending);
            } else if (!peer.equals(pending.getString("peerId"))
                    || !sender.equals(pending.getString("senderInstallationId"))) {
                return reply(409, "another_pairing_pending");
            }
            return new Reply(202, new JSONObject().put("requestId", pending.getString("requestId"))
                    .put("state", "receiver_authorization_required").toString());
        }
        if (pending == null || !peer.equals(pending.getString("peerId"))
                || !pending.getString("requestId").equals(input.optString("requestId"))) {
            return reply(403, "pairing_request_mismatch");
        }
        if (!pending.optBoolean("approved")) return reply(202, "receiver_authorization_required");
        return new Reply(200, new JSONObject().put("pairId", pending.getString("pairId"))
                .put("installationId", installationId).put("token", pending.getString("token")).toString());
    }

    private void reconcileRendering() throws Exception {
        for (ForwardStore.Row row : store.rows("in", "state IN ('received','blocked') OR (state='posted' AND transient=1)",
                new String[0], 10_000)) {
            JSONObject event = row.payload;
            String stateKey = event.getString("sourceInstallationId") + ":" + event.getString("instanceId");
            JSONObject state = store.rendered(stateKey);
            if (state == null || !row.id.equals(state.optString("eventId"))) {
                store.mark(row.id,"saved","superseded_state_saved_silently",0,0);
                continue;
            }
            if ("posted".equals(row.state) && event.getLong("expiresMs") > System.currentTimeMillis()) continue;
            if (state.optBoolean("removed") || event.optBoolean("transient")
                    && event.getLong("expiresMs") <= System.currentTimeMillis()) {
                notifications.remove(event);
                store.mark(row.id, event.optBoolean("transient") ? "expired" : "posted", "removed_or_stale", 0, 0);
                continue;
            }
            boolean firstAttempt = !state.optBoolean("attempted");
            // Reserve the alert attempt before posting: crash recovery remains quiet, never an alert storm.
            state.put("attempted", true);
            store.rendered(stateKey, state);
            boolean alert = firstAttempt && System.currentTimeMillis() - event.getLong("observedMs") < 120_000L;
            String blocked = notifications.post(event, alert);
            store.mark(row.id, blocked.isEmpty() ? "posted" : "blocked", blocked, 0, 0);
        }
    }

    List<JSONObject> history() {
        List<JSONObject> result = new ArrayList<>();
        if (!ready) return result;
        try {
            for (String direction : new String[]{"out", "in"}) {
                for (ForwardStore.Row row : store.rows(direction, "hidden=0", new String[0], 200)) {
                    JSONObject item = new JSONObject().put("eventId", row.id).put("direction", direction)
                            .put("state", row.state).put("error", row.error).put("attempts", row.attempts)
                            .put("observedMs", row.payload.optLong("observedMs"))
                            .put("sourceName", row.payload.optString("sourceName"))
                            .put("appLabel", row.payload.getJSONObject("content").optString("appLabel"))
                            .put("title", row.payload.getJSONObject("content").optString("title"))
                            .put("text", historyText(row.payload.getJSONObject("content")))
                            .put("kind", row.payload.optString("kind"));
                    result.add(item);
                }
            }
            JSONObject legacy = store.meta("legacy_sms_archive");
            if (legacy != null && legacy.getJSONObject("values").length() > 0) {
                result.add(new JSONObject().put("state", "retired").put("kind", "legacy_sms")
                        .put("error", legacy.getString("reason")).put("observedMs", legacy.optLong("retiredMs")));
            }
        } catch (Exception unavailable) { storageFailure(); }
        return result;
    }

    JSONObject record(String eventId) {
        if (!ready) return null;
        try {
            ForwardStore.Row row = store.event(eventId);
            if (row == null) return null;
            JSONObject content = row.payload.getJSONObject("content");
            return new JSONObject().put("eventId", row.id).put("state", row.state).put("error", row.error)
                    .put("attempts", row.attempts).put("observedMs", row.payload.optLong("observedMs"))
                    .put("sourceName", row.payload.optString("sourceName")).put("appLabel", content.optString("appLabel"))
                    .put("title", content.optString("title")).put("text", historyText(content))
                    .put("kind", row.payload.optString("kind"));
        } catch (Exception unavailable) { storageFailure(); return null; }
    }

    void cancelAll(String reason) {
        if (!ready) return;
        if (workSignal == null) ForwardRuntime.get(context).cancelNotificationRequests();
        try {
            store.cancelPending(reason);
        } catch (Exception unavailable) { storageFailure(); }
    }

    void cancel(String eventId) throws Exception {
        ForwardStore.Row row = store.event(eventId);
        if (row != null && ("pending".equals(row.state) || "deferred".equals(row.state))) {
            store.mark(row.id, "canceled", "user_canceled", 0, row.attempts);
        }
    }

    void clearHistory() { if (ready) store.clearTerminal(); }

    void retryEligible() {
        executor.execute(() -> {
            if (!ready) return;
            try {
                for (ForwardStore.Row row : store.rows("out", "state='failed'", new String[0], 1000)) {
                    if (row.payload.getLong("expiresMs") > System.currentTimeMillis()
                            && !row.error.startsWith("receiver_rejected_")
                            && !row.payload.optBoolean("transient")) {
                        store.mark(row.id, "pending", "", 0, row.attempts);
                    }
                }
                wake();
            } catch (Exception unavailable) { storageFailure(); }
        });
    }

    void reconsiderDelivery() {
        executor.execute(() -> {
            if (!ready) return;
            store.getWritableDatabase().execSQL("UPDATE events SET next_attempt=0 WHERE direction='out' "
                    + "AND state IN ('pending','deferred')");
            wake();
        });
    }

    void archiveBeforeImport() throws Exception {
        requireReady();
        ForwardMigration.archive(context, store, "legacy_before_import");
        cancelAll("settings_imported");
    }

    private String historyText(JSONObject content) {
        JSONArray messages = content.optJSONArray("messages");
        if (messages == null || messages.length() == 0) return content.optString("text");
        StringBuilder result = new StringBuilder();
        for (int index = 0; index < messages.length(); index++) {
            JSONObject entry = messages.optJSONObject(index);
            if (entry == null) continue;
            if (result.length() > 0) result.append('\n');
            if (!entry.optString("sender").isEmpty()) result.append(entry.optString("sender")).append(": ");
            result.append(entry.optString("text"));
        }
        return result.toString();
    }

    void closeForTests() throws Exception {
        if (workSignal == null) throw new IllegalStateException("Production singleton cannot be closed by a test");
        executor.shutdown();
        if (!executor.awaitTermination(5, TimeUnit.SECONDS)) executor.shutdownNow();
        store.close();
    }

    private void retry(ForwardStore.Row row, String category, long now) {
        try {
            ForwardStore.Row current = store.event(row.id);
            if (current == null || "canceled".equals(current.state)) return;
            JSONObject pair = activePair();
            if (!prefs.getBoolean(ENABLED, false) || !"sender".equals(mode()) || pair == null
                    || !row.pair.equals(pair.optString("id"))) {
                store.mark(row.id,"canceled","configuration_changed_during_attempt",0,row.attempts+1);
                return;
            }
        } catch (Exception unavailable) { storageFailure(); return; }
        long next = now + ForwardRules.retryDelay(row.attempts + 1, Math.random());
        store.mark(row.id, "pending", category, next, row.attempts + 1);
        failure = "Waiting for receiver; latest attempt was unavailable";
    }

    private List<ForwardStore.Row> pending() throws Exception {
        return store.rows("out", "state IN ('pending','sending','deferred')", new String[0], ForwardStore.MAX_PENDING);
    }

    private boolean eligibleNow(JSONObject snapshot, long observed) throws Exception {
        if(!eligibleBase(snapshot,observed))return false;
        JSONObject rule=ruleFor(snapshot.getString("package"));
        return ForwardRules.matches(packages(),snapshot.getString("package"),ForwardCapture.searchText(snapshot),
                rule.optString("include"),rule.optString("exclude"));
    }

    private boolean messageTextMatches(JSONObject snapshot,JSONObject entry) throws Exception {
        JSONObject rule=ruleFor(snapshot.getString("package"));
        String text=snapshot.optString("title")+"\n"+entry.optString("sender")+"\n"+entry.optString("text");
        return ForwardRules.matches(packages(),snapshot.getString("package"),text,
                rule.optString("include"),rule.optString("exclude"));
    }

    private boolean eligibleBase(JSONObject snapshot,long observed) throws Exception {
        if (!prefs.getBoolean(ENABLED, false) || activePair() == null) return false;
        String app = snapshot.getString("package");
        JSONObject rule = ruleFor(app);
        return packages().contains(app) && rule.optBoolean("enabled")
                && inSchedule(rule, observed) && !legacyExcluded(observed);
    }

    private boolean inSchedule(JSONObject rule, long now) {
        Set<String> days = new HashSet<>();
        JSONArray selected = rule.optJSONArray("days");
        if (selected != null) for (int index = 0; index < selected.length(); index++) days.add(selected.optString(index));
        return ForwardRules.inWindow(now, configuredZone(), rule.optInt("start", -1), rule.optInt("end", -1), days);
    }

    private long nextAllowed(JSONObject rule, long now) {
        // Compute one bounded recovery deadline; no notification polling or periodic exact alarms.
        for (int minute = 1; minute <= 8 * 24 * 60; minute++) {
            long candidate = now + minute * 60_000L;
            if (inSchedule(rule, candidate) && !legacyExcluded(candidate)) return candidate;
        }
        return now + 24 * 60 * 60_000L;
    }

    private boolean legacyExcluded(long now) {
        boolean known = WorkPhonePolicy.isPresenceFresh(prefs.getBoolean(
                        AutomationPrefs.WORK_FORWARD_PRESENCE_KNOWN, false),
                prefs.getLong(AutomationPrefs.WORK_FORWARD_PRESENCE_UPDATED_MS, 0), now);
        return WorkPhonePolicy.isExcludedNow(now, configuredZone(),
                prefs.getBoolean(AutomationPrefs.WORK_FORWARD_RULE_ENABLED, false),
                prefs.getString(AutomationPrefs.WORK_FORWARD_RULE_DAY_MODE, WorkPhonePolicy.DEFAULT_RULE_DAY_MODE),
                prefs.getInt(AutomationPrefs.WORK_FORWARD_RULE_START_MINUTE, WorkPhonePolicy.DEFAULT_RULE_START_MINUTE),
                prefs.getInt(AutomationPrefs.WORK_FORWARD_RULE_END_MINUTE, WorkPhonePolicy.DEFAULT_RULE_END_MINUTE),
                prefs.getString(AutomationPrefs.WORK_FORWARD_RULE_LOCATION_MODE, WorkPhonePolicy.DEFAULT_RULE_LOCATION_MODE),
                known, known && PlaceStore.insideAny(context, Place.KIND_WORK));
    }

    private boolean senderRulesReady() throws Exception {
        for (String app : packages()) {
            JSONObject rule = ruleFor(app);
            if (rule.optBoolean("enabled") && rule.optInt("start", -1) >= 0
                    && rule.optInt("end", -1) >= 0 && rule.getJSONArray("days").length() > 0) return true;
        }
        return false;
    }

    private Set<String> packages() { return new HashSet<>(prefs.getStringSet(PACKAGES, Collections.emptySet())); }
    private boolean notificationAccessGranted() {
        String enabled = android.provider.Settings.Secure.getString(context.getContentResolver(),
                "enabled_notification_listeners");
        if (enabled == null) return false;
        android.content.ComponentName component = new android.content.ComponentName(context,
                RedMagicNotificationListener.class);
        for (String value : enabled.split(":")) {
            if (component.equals(android.content.ComponentName.unflattenFromString(value))) return true;
        }
        return false;
    }
    private String mode() { return prefs.getString(MODE, ""); }
    private String nodeName() { return ForwardCapture.text(prefs.getString(NODE_NAME, "Vox device"), 180); }
    private TimeZone configuredZone() {
        String zone = prefs.getString(ZONE, "");
        return zone.isEmpty() ? TimeZone.getDefault() : TimeZone.getTimeZone(zone);
    }
    private JSONObject activePair() throws Exception {
        JSONObject pair = store.meta("pair_" + mode());
        if(pair!=null && !pairMatchesLocal(pair))return null;
        if ("sender".equals(mode()) && pair != null
                && !pair.optString("peerId").equals(prefs.getString(PEER, ""))) return null;
        return pair;
    }
    private String localStableId() throws Exception {
        JSONObject local=store.meta("self_stable_id");return local==null?"":local.optString("id");
    }
    private boolean pairMatchesLocal(JSONObject pair) throws Exception {
        String actual=localStableId(),bound=pair.optString("localStableId");
        return actual.isEmpty() || bound.isEmpty() || actual.equals(bound);
    }
    private void requireReady() { if (!ready) throw new IllegalStateException(status()); }
    private void storageFailure() { failure = "Private forwarding storage is unavailable; no receipt was claimed"; }
    private void wake() {
        if (workSignal == null) ForwardRuntime.notifyWork(context);
        else workSignal.run();
    }
    private static Reply reply(int status, String error) {
        try { return new Reply(status, new JSONObject().put("error", error).toString()); }
        catch (Exception impossible) { return new Reply(status, "{}"); }
    }
    private static Reply durableReply(String id, String render) throws Exception {
        return new Reply(200, new JSONObject().put("eventId", id).put("durable", true)
                .put("renderStatus", render).toString());
    }
}

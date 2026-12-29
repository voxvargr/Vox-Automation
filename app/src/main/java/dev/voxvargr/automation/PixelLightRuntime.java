package dev.voxvargr.automation;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.AlarmManager;
import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.Person;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.BroadcastReceiver;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.os.Parcelable;
import android.provider.ContactsContract;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Serial event coordinator. Notification data remains in memory and never enters helper IPC. */
final class PixelLightRuntime {
    private static PixelLightRuntime instance;
    private final Context context;
    private final Handler main = new Handler(android.os.Looper.getMainLooper());
    private final Handler worker;
    private final PixelLightPolicy policy;
    private final PixelLightPolicy.Inputs inputs = new PixelLightPolicy.Inputs();
    private final LinkedHashMap<String, JSONObject> observed = new LinkedHashMap<>();
    private final Map<String, String> fingerprints = new HashMap<>();
    private final Map<String, PixelLightPolicy.Event> localEvents = new HashMap<>();
    private final Map<String, Integer> iconColors = new HashMap<>();
    private PixelLightBridge bridge;
    private PixelLightOutput output;
    private final PixelLightPlayback playback = new PixelLightPlayback();
    private Boolean screenOverride;
    private Long elapsedOverride;
    private long idleSinceElapsed = -1;
    private int ambientEffectiveBrightness;
    private long idleElapsedSnapshot;
    private final LinkedHashMap<String, Long> dimmingStarts = new LinkedHashMap<>();
    private String dimmingEventIdentity = "";
    private volatile String diagnosticSnapshot = "{}";
    private long lastApplyAt, lastStopAt, nextEvaluationAt, budgetRestUntil;
    private String lastApplyResult = "never_submitted", lastDecision = "off";
    private boolean ambientActive, ambientFallbackQueued, ambientRecoveryUsed;
    private String ambientSignature = "";
    private long ambientAlarmAt;
    private boolean hardwareStopUncertain;
    private PixelLightsService service;
    private PixelLightBudget budget;
    private JSONObject config;
    private JSONObject lastProbe = new JSONObject();
    private boolean connected, binding, session, watchers, sensors, packageWatcher;
    private boolean inspectOnly, testOnly, awaitingEnable;
    private long generation = 1, bindGeneration;
    private long testUntil, effectUntil, litSince;
    private long nextPulseAt;
    private boolean collecting, exitTest;
    private boolean testSubmitted, expectedHelperExit;
    private String testPattern = "pulse", access = "", lastEffect = "", lastDetectorSelection = "";
    private Activity pendingEnable;
    private final Set<String> rearIds = new HashSet<>(), unavailableRear = new HashSet<>();
    private CameraManager cameraManager;
    private SensorManager sensorManager;
    private boolean rearGuardRegistered;
    private boolean cameraSignalKnown, microphoneSignalKnown, rearGuardKnown;
    private final Set<String> reportedRear = new HashSet<>();
    private final Map<String, String> detectorProblems = new HashMap<>();
    private final Runnable evaluate = this::evaluate;
    private final Runnable bindTimeout = () -> {
        if (binding) { fail("Access helper did not connect. Grant the selected access and try again."); }
    };

    private PixelLightRuntime(Context context) {
        this.context = context.getApplicationContext();
        HandlerThread thread = new HandlerThread("vox-pixel-lights");
        thread.start(); worker = new Handler(thread.getLooper());
        config = PixelLightStore.load(context);
        policy = new PixelLightPolicy(config);
        budget = new PixelLightBudget(System.currentTimeMillis(), PixelLightStore.prefs(context).contains(PixelLightStore.BUDGET)
                ? PixelLightStore.object(context, PixelLightStore.BUDGET) : null);
    }
    private static synchronized PixelLightRuntime get(Context context) {
        if (instance == null) instance = new PixelLightRuntime(context);
        return instance;
    }
    static void reconcile(Context context) {
        if (!PixelLightStore.enabled(context)) {
            synchronized (PixelLightRuntime.class) {
                if (instance != null) instance.worker.post(instance::settingsChanged);
            }
            context.stopService(new Intent(context, PixelLightsService.class));
            return;
        }
        if (Build.VERSION.SDK_INT < 37) {
            PixelLightStore.setStatus(context, "Unavailable: Pixel ring lighting requires Android 17 or newer."); return;
        }
        PixelLightRuntime runtime = get(context);
        runtime.worker.post(runtime::settingsChanged);
        if (runtime.service != null) return;
        try {
            context.startForegroundService(new Intent(context, PixelLightsService.class));
        } catch (RuntimeException denied) {
            PixelLightStore.setStatus(context, "Open Vox to resume Pixel lights. Android blocked background startup.");
        }
    }
    static void attach(PixelLightsService service) {
        PixelLightRuntime r = get(service);
        r.service = service;
        r.worker.post(r::settingsChanged);
    }
    static void detach(PixelLightsService service) {
        PixelLightRuntime r = get(service);
        if (r.service != service) return;
        r.service = null;
        r.worker.post(() -> { if (r.service == null) r.shutdown(false); });
    }
    static void inspect(Context context) {
        PixelLightRuntime r = get(context);
        r.worker.post(() -> { r.ambientRecoveryUsed = false; r.inspectOnly = true; r.connect(); });
    }
    static void debugExitHelper(Context context) {
        PixelLightRuntime r = get(context);
        r.worker.post(() -> { if (r.connected && r.session && r.bridge != null) r.bridge.terminateForTest(r.generation); });
    }
    static void requestAccess(Activity activity, String selected) {
        if (Build.VERSION.SDK_INT < 37) { inspect(activity); return; }
        if ("shizuku".equals(selected)) {
            try {
                if (!rikka.shizuku.Shizuku.pingBinder()) {
                    PixelLightStore.setStatus(activity, "Start Shizuku, then grant Vox permission and check support."); return;
                }
                if (rikka.shizuku.Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED)
                    rikka.shizuku.Shizuku.requestPermission(7081);
                else inspect(activity);
            } catch (RuntimeException denied) { PixelLightStore.setStatus(activity, "Shizuku access is unavailable."); }
        } else inspect(activity); // Explicit user action may display the root manager's authorization.
    }
    static void prepareEnable(Activity activity) {
        PixelLightRuntime r = get(activity);
        r.worker.post(() -> {
            if (Build.VERSION.SDK_INT < 37) { r.status("Unavailable: requires Android 17 and a supported Pixel ring."); return; }
            r.awaitingEnable = true; r.pendingEnable = activity; r.inspectOnly = true; r.connect();
        });
    }
    static void setEnabled(Context context, boolean enabled) {
        try {
            JSONObject config = PixelLightStore.load(context); config.put("enabled", enabled);
            PixelLightStore.save(context, config);
            PixelLightRuntime r = get(context);
            if (!enabled) r.worker.post(() -> r.shutdown(true));
            reconcile(context);
        } catch (Exception bad) { PixelLightStore.setStatus(context, "Could not save the Pixel lights switch."); }
    }
    static void test(Context context, String pattern) {
        PixelLightRuntime r = get(context);
        r.worker.post(() -> {
            if (PixelLightStore.enabled(context)) { r.status("Turn off Pixel lights before running hardware acceptance tests."); return; }
            r.testOnly = true; r.inspectOnly = false; r.testPattern = pattern;
            r.testUntil = 0; r.testSubmitted = false; r.expectedHelperExit = false; r.lastEffect = ""; r.connect();
        });
    }
    static void testHelperExit(Context context) {
        PixelLightRuntime r = get(context);
        r.worker.post(() -> { r.exitTest = true; test(context, "solid"); });
    }
    static void stopTest(Context context) {
        PixelLightRuntime r = get(context);
        r.worker.post(() -> {
            r.testUntil = 0; r.testOnly = false; r.testSubmitted = false; r.exitTest = false; r.expectedHelperExit = false; r.lastEffect = "";
            if (r.session && !r.stopOutput()) return;
            r.effectUntil = 0; r.playback.clear(); r.schedule(0);
            if (PixelLightStore.enabled(r.context)) r.evaluate(); else r.shutdown(false);
        });
    }
    static void restoreStock(Context context) {
        try { JSONObject config = PixelLightStore.load(context); config.put("enabled", false); PixelLightStore.save(context, config); }
        catch (Exception failed) { PixelLightStore.setStatus(context, "Could not disable Pixel lights before restoring."); return; }
        PixelLightRuntime r = get(context);
        r.worker.post(() -> {
            r.shutdown(false); r.inspectOnly = true;
            r.connect(() -> { r.restoreOwnedStock(); r.shutdown(false); });
        });
    }
    static void confirmHardware(Activity activity) {
        JSONObject probe = PixelLightStore.probe(activity);
        if (!probe.optBoolean("ok")) {
            new AlertDialog.Builder(activity).setMessage("Check support using your selected access method first.").setPositiveButton("OK", null).show(); return;
        }
        boolean[] checked = new boolean[3];
        new AlertDialog.Builder(activity).setTitle("Confirm this phone's light tests")
                .setMultiChoiceItems(new String[]{"The finite test ended dark without pressing Stop", "Stopping or killing the helper ended dark within 60 seconds", "LED order is correct with the phone folded and unfolded"}, checked,
                        (dialog, which, value) -> checked[which] = value)
                .setPositiveButton("Record observed checks", (d, w) -> {
                    if (!checked[0] || !checked[1] || !checked[2]) {
                        PixelLightStore.setStatus(activity, "Hardware acceptance incomplete. Finite tests remain available."); return;
                    }
                    String profile = profile(probe, PixelLightStore.load(activity).optString("access", "root"));
                    PixelLightStore.prefs(activity).edit().putString(PixelLightStore.ACCEPTED, profile).apply();
                    PixelLightStore.setStatus(activity, "Observed hardware checks recorded for this build and access method.");
                }).setNegativeButton("Cancel", null).show();
    }
    static JSONArray observed(Context context) {
        PixelLightRuntime r = get(context);
        synchronized (r.observed) { return new JSONArray(new ArrayList<>(r.observed.values())); }
    }
    static JSONObject diagnostics(Context context) {
        synchronized (PixelLightRuntime.class) {
            if (instance != null) try { return new JSONObject(instance.diagnosticSnapshot); }
            catch (Exception ignored) { }
        }
        JSONObject result = new JSONObject();
        try { result.put("updatedAt", System.currentTimeMillis()).put("serviceAttached", false)
                .put("connected", false).put("session", false).put("watchers", false)
                .put("pendingCount", 0).put("lastApplyResult", "runtime_not_started"); }
        catch (Exception ignored) { }
        return result;
    }
    static void posted(Context context, StatusBarNotification sbn, boolean alert, NotificationListenerService.RankingMap ranks) {
        if (!PixelLightStore.enabled(context) || sbn == null || context.getPackageName().equals(sbn.getPackageName())) return;
        PixelLightRuntime r = get(context);
        r.worker.post(() -> r.capture(sbn, alert, ranks));
    }
    static void removed(Context context, StatusBarNotification sbn) {
        if (sbn == null) return;
        synchronized (PixelLightRuntime.class) {
            if (instance == null) return;
            PixelLightRuntime r = instance;
            String id = context.getPackageName().equals(sbn.getPackageName()) && sbn.getTag() != null && sbn.getTag().startsWith("vox:")
                    ? "forward:" + sbn.getTag().substring(4) : "local:" + sbn.getKey();
            r.worker.post(() -> { r.policy.remove(id); r.fingerprints.remove(id); r.localEvents.remove(id); r.evaluate(); });
        }
    }
    static void baseline(Context context, StatusBarNotification[] notifications, NotificationListenerService.RankingMap ranks) {
        if (!PixelLightStore.enabled(context)) return;
        PixelLightRuntime r = get(context);
        r.worker.post(() -> {
            Set<String> present = new HashSet<>();
            r.collecting = true;
            if (notifications != null) for (StatusBarNotification sbn : notifications) {
                if (sbn != null) present.add("local:" + sbn.getKey());
                r.capture(sbn, false, ranks);
            }
            for (String previous : new ArrayList<>(r.localEvents.keySet())) if (!present.contains(previous)) {
                r.policy.remove(previous); r.localEvents.remove(previous); r.fingerprints.remove(previous);
            }
            r.collecting = false;
            r.evaluate();
        });
    }
    static void listenerLost(Context context) {
        synchronized (PixelLightRuntime.class) {
            if (instance == null) return;
            PixelLightRuntime r = instance;
            r.worker.post(() -> {
                for (String id : r.localEvents.keySet()) r.policy.remove(id);
                r.localEvents.clear(); r.fingerprints.clear(); r.evaluate();
            });
        }
    }
    static void forwarded(Context context, JSONObject envelope, boolean alert) {
        if (!PixelLightStore.enabled(context)) return;
        final JSONObject copy;
        try { copy = new JSONObject(envelope.toString()); } catch (Exception bad) { return; }
        PixelLightRuntime r = get(context);
        r.worker.post(() -> {
            String id = forwardedId(copy);
            if (!alert) { r.policy.remove(id); r.evaluate(); return; }
            JSONObject content = copy.optJSONObject("content"); if (content == null) return;
            PixelLightPolicy.Event event = new PixelLightPolicy.Event();
            event.id = id; event.pkg = content.optString("package"); event.userId = android.os.Process.myUid() / 100000;
            event.title = content.optString("title"); event.text = content.optString("expandedText", content.optString("text"));
            event.kind = "notification"; event.callState = ""; event.personKey = ""; event.contactKey = "";
            event.postedAt = copy.optLong("observedMs", System.currentTimeMillis()); event.alert = true; event.allowedByDnd = false;
            event.iconColor = r.iconColor(event.pkg); event.wallpaperColor = r.wallpaperColor();
            r.policy.put(event); r.evaluate();
        });
    }
    static void removeForwarded(Context context, JSONObject event) {
        synchronized (PixelLightRuntime.class) {
            if (instance == null) return;
            PixelLightRuntime r = instance; String id = forwardedId(event);
            r.worker.post(() -> { r.policy.remove(id); r.evaluate(); });
        }
    }
    private static String forwardedId(JSONObject event) {
        return "forward:" + event.optString("sourceInstallationId") + ":" + event.optString("instanceId");
    }

    private void settingsChanged() {
        JSONObject previous = config; config = PixelLightStore.load(context); policy.setConfig(config);
        if (!config.optBoolean("enabled")) { if (!testOnly && !inspectOnly) shutdown(true); return; }
        if (!previous.toString().equals(config.toString())) {
            lastEffect = ""; nextPulseAt = 0;
            if (!previous.optString("cameraMode").equals(config.optString("cameraMode"))) unregisterWatchers();
        }
        if (service != null) { registerWatchers(); connect(); }
    }
    private Runnable afterConnect;
    private void connect(Runnable action) { afterConnect = action; connect(); }
    private void connect() {
        if (Build.VERSION.SDK_INT < 37) { fail("Unavailable: Pixel light effects require Android 17 or newer."); return; }
        config = PixelLightStore.load(context); policy.setConfig(config);
        String desired = config.optString("access", "root");
        if (connected && desired.equals(access)) { ready(); return; }
        if (binding && desired.equals(access)) return;
        disconnect(); access = desired; binding = true; status("Connecting through " + access + "…");
        bridge = new PixelLightBridge(context);
        long attempt = ++bindGeneration;
        worker.postDelayed(bindTimeout, 30000L);
        bridge.bind(access, new PixelLightBridge.Listener() {
            @Override public void onConnected(JSONObject probe) { worker.post(() -> {
                if (attempt != bindGeneration) return;
                binding = false; connected = true; lastProbe = probe;
                try { probe.put("checkedAt", System.currentTimeMillis()); } catch (Exception ignored) { }
                worker.removeCallbacks(bindTimeout); PixelLightStore.put(context, PixelLightStore.PROBE, probe);
                if (!probe.optBoolean("ok")) { fail(probe.optString("status", "Unsupported light interface")); return; }
                ready();
            }); }
            @Override public void onDisconnected(String reason) { worker.post(() -> {
                if (attempt != bindGeneration) return;
                boolean recoverAmbient = (ambientActive || ambientFallbackQueued) && !ambientRecoveryUsed
                        && PixelLightStore.enabled(context) && service != null;
                connected = false; binding = false; session = false; effectUntil = 0; lastEffect = "";
                output = null; playback.clear();
                ambientActive = false; ambientFallbackQueued = false; ambientSignature = "";
                schedule(0); unregisterWatchers();
                if (expectedHelperExit) {
                    expectedHelperExit = false; testOnly = false; testSubmitted = false; exitTest = false;
                    status("Test helper exited. Observe whether the ring ends dark within five seconds of playback; no cleanup command ran.");
                } else status("Pixel lights stopped: " + reason + ". Check support to reconnect.");
                if (recoverAmbient) {
                    ambientRecoveryUsed = true;
                    worker.postDelayed(() -> {
                        if (PixelLightStore.enabled(context) && service != null && !connected && !binding) connect();
                    }, 500L);
                }
            }); }
            @Override public void onSignal(long gen, String kind, String state) { worker.post(() -> {
                if (gen != generation || attempt != bindGeneration) return;
                if ("gemini".equals(kind)) inputs.gemini = state;
                else if ("camera".equals(kind)) { inputs.camera = "active".equals(state); cameraSignalKnown = "active".equals(state) || "idle".equals(state); }
                else if ("microphone".equals(kind)) { inputs.microphone = "active".equals(state); microphoneSignalKnown = "active".equals(state) || "idle".equals(state); }
                if ("unavailable".equals(state)) detectorProblems.put(kind, kind + " detector unavailable"); else detectorProblems.remove(kind);
                try {
                    JSONObject detectors = lastProbe.optJSONObject("detectors");
                    JSONObject detector = detectors == null ? null : detectors.optJSONObject(kind);
                    if (detector != null) {
                        detector.put("state", state);
                        if ("unavailable".equals(state)) detector.put("available", false);
                        else if ("active".equals(state) || "idle".equals(state) || "listening".equals(state) || "thinking".equals(state) || "replying".equals(state)) detector.put("available", true);
                        PixelLightStore.put(context, PixelLightStore.PROBE, lastProbe);
                    }
                } catch (Exception ignored) { }
                if ("helper".equals(kind) && "disconnected".equals(state)) { fail("Android's lights service stopped. Check support to reconnect."); return; }
                evaluate();
            }); }
        });
    }
    private void ready() {
        if (afterConnect != null) { Runnable action = afterConnect; afterConnect = null; action.run(); return; }
        if (awaitingEnable) { offerEnable(); return; }
        if (testOnly || config.optBoolean("enabled") && service != null) {
            if (!testOnly && !accepted()) { fail("Persistent lighting needs the observed hardware checks for this build. Finite tests are available."); return; }
            if (!session) {
                generation++; JSONObject result = bridge.open(generation);
                if (!result.optBoolean("ok")) { fail(result.optString("status", "Could not open the light session")); return; }
                session = true; output = bridge; playback.clear(); lastDetectorSelection = "";
                if (hardwareStopUncertain && !stopOutput()) return;
            }
            if (testOnly && testUntil == 0) testUntil = System.currentTimeMillis() + 5000L;
            if (!testOnly) { registerWatchers(); detectorSettings(); }
            evaluate();
        } else {
            status("Supported ring found through " + access + ". No light was changed by inspection.");
            inspectOnly = false; disconnect();
        }
    }
    private boolean accepted() {
        return profile(lastProbe, access).equals(PixelLightStore.prefs(context).getString(PixelLightStore.ACCEPTED, ""));
    }
    private static String profile(JSONObject probe, String access) {
        return Build.FINGERPRINT + "|" + android.os.Process.myUid() + "|" + access + "|" + probe.optInt("helperUid", -1) + "|" + probe.optJSONArray("lights");
    }
    private void offerEnable() {
        awaitingEnable = false;
        Activity activity = pendingEnable; pendingEnable = null;
        if (!accepted()) {
            status("Run the finite tests and record the observed hardware checks before enabling persistent lighting.");
            if (activity != null) main.post(() -> { if (!activity.isFinishing()) confirmHardware(activity); });
            inspectOnly = false; disconnect(); return;
        }
        JSONObject stock = lastProbe.optJSONObject("stock");
        final JSONObject baseline = stock == null ? new JSONObject() : stock;
        JSONObject priorOwnership = PixelLightStore.object(context, PixelLightStore.STOCK);
        if (priorOwnership.length() > 0) {
            status("Restore the previous Vox-owned Google lighting settings before taking ownership again. Remaining recovery information is preserved.");
            inspectOnly = false; disconnect(); return;
        }
        StringBuilder details = new StringBuilder("Vox will control this ring through ").append(access).append(".\n\n");
        if (baseline.length() == 0) details.append("Stock HiLight settings could not be identified. Turn off conflicting Google lighting and other light-control apps before enabling.\n");
        else {
            details.append("These supported Google HiLight switches will be temporarily turned off:\n");
            java.util.Iterator<String> keys = baseline.keys();
            while (keys.hasNext()) { String key = keys.next(); details.append("• ").append(stockLabel(key)).append(": ").append(baseline.optString(key)).append('\n'); }
            details.append("Vox keeps their prior values and restores only settings it still owns.");
        }
        main.post(() -> {
            if (activity == null || activity.isFinishing()) { worker.post(() -> disconnect()); return; }
            new AlertDialog.Builder(activity).setTitle("Enable Pixel lights?").setMessage(details.toString())
                    .setPositiveButton("Enable", (dialog, which) -> worker.post(() -> {
                        // Re-inspect on a fresh binding so stale settings/authority cannot be applied.
                        inspectOnly = false;
                        JSONObject ownership = PixelLightStore.object(context, PixelLightStore.STOCK);
                        try {
                            if (ownership.length() == 0 && baseline.length() > 0) {
                                ownership.put("profile", profile(lastProbe, access)).put("access", access).put("values", baseline);
                                if (!PixelLightStore.put(context, PixelLightStore.STOCK, ownership)) { fail("Could not save stock-light recovery information."); return; }
                            }
                            if (baseline.length() > 0) {
                                JSONObject result = bridge.stock(baseline, true);
                                if (!result.optBoolean("ok")) { fail("Stock lighting changed or could not be disabled. Inspect again; recovery information was retained."); return; }
                            }
                            setEnabled(context, true);
                        } catch (Exception bad) { fail("Could not enable Pixel lights. Recovery information was retained."); }
                    })).setNegativeButton("Cancel", (dialog, which) -> worker.post(() -> shutdown(false)))
                    .setOnCancelListener(dialog -> worker.post(() -> shutdown(false))).show();
        });
    }
    private static String stockLabel(String key) {
        if (key.endsWith("favorite_calls_enabled")) return "Favourite-call lights";
        if (key.endsWith("favorite_messages_enabled")) return "Favourite-message lights";
        if (key.endsWith("feedback_enabled")) return "Gemini feedback lights";
        return "Google HiLight switch";
    }
    private void restoreOwnedStock() {
        JSONObject ownership = PixelLightStore.object(context, PixelLightStore.STOCK);
        if (ownership.length() == 0) { status("No Vox-owned stock-light settings need restoring."); return; }
        if (!ownership.optString("profile").equals(profile(lastProbe, access))) {
            status("Stock restore needs the original Android build, user and access method. Saved recovery information was retained."); return;
        }
        JSONObject result = bridge.stock(ownership.optJSONObject("values"), false);
        if (result.optBoolean("ok")) {
            PixelLightStore.prefs(context).edit().remove(PixelLightStore.STOCK).commit();
            status("Vox-owned Google HiLight settings restored.");
        } else {
            JSONObject remaining = result.optJSONObject("remaining");
            if (remaining != null) try { ownership.put("values", remaining); PixelLightStore.put(context, PixelLightStore.STOCK, ownership); } catch (Exception ignored) { }
            status("Stock restore is incomplete or a setting changed outside Vox. Remaining recovery information was retained.");
        }
    }
    private void detectorSettings() {
        String selection = config.optString("cameraMode") + ":" + config.optBoolean("microphone") + ":" + config.optBoolean("gemini");
        if (selection.equals(lastDetectorSelection)) return;
        cameraSignalKnown = false; microphoneSignalKnown = false;
        detectorProblems.clear();
        inputs.camera = false; inputs.microphone = false; inputs.gemini = "idle";
        bridge.detectors(generation, "indicator".equals(config.optString("cameraMode")) || "suppress_all".equals(config.optString("cameraMode")), config.optBoolean("microphone"), config.optBoolean("gemini"));
        lastDetectorSelection = selection;
    }
    private void evaluate() {
        if (collecting) return;
        worker.removeCallbacks(evaluate);
        if (!session || !connected) return;
        long now = System.currentTimeMillis();
        if (testOnly && now >= testUntil) {
            testOnly = false; testSubmitted = false; testUntil = 0; effectUntil = 0; lastEffect = ""; exitTest = false;
            status("Expected finite expiry reached. Observe whether the ring is dark; cleanup runs in 30 seconds.");
            long observedGeneration = generation;
            worker.postDelayed(() -> { if (generation == observedGeneration && !testOnly && !PixelLightStore.enabled(context)) shutdown(false); }, 30000L);
            return;
        }
        if (testOnly && testSubmitted) { schedule(testUntil); return; }
        if (!testOnly && (!PixelLightStore.enabled(context) || service == null)) { shutdown(false); return; }
        updateInputs();
        long elapsed = nowElapsed();
        updateIdleDimmingState(elapsed);
        updateSensors(false);
        PixelLightPolicy.Decision ambient = adjustedAmbient(policy.ambientDecision(now, inputs), now, elapsed);
        armAmbientDeadline(config.optJSONObject("ambient").optBoolean("enabled") ? ambient.nextAt : 0);
        if (!testOnly && ("suppress_rear".equals(config.optString("cameraMode")) && !rearGuardKnown
                || "suppress_all".equals(config.optString("cameraMode")) && !cameraSignalKnown)) {
            armAmbientDeadline(0);
            if ((effectUntil > 0 || ambientActive || ambientFallbackQueued) && !stopOutput()) return;
            effectUntil = 0; playback.clear(); lastEffect = ""; ambientActive = false; ambientFallbackQueued = false;
            status("Waiting for a usable camera guard. Choose another camera mode if this build cannot provide it."); return;
        }
        inputs.normalBudgetBlocked = budgetRestUntil > now;
        PixelLightPolicy.Decision decision = policy.decide(now, inputs);
        if (decision.ambient) decision = adjustedAmbient(decision, now, elapsed);
        lastDecision = decision.reason;
        String pattern = testOnly ? testPattern : decision.pattern;
        long next = testOnly ? testUntil : decision.nextAt;
        if (budgetRestUntil > now) next = minDeadline(next, budgetRestUntil);
        int period = lastProbe.optInt("periodMs", 0);
        if (!testOnly && decision.ambient) {
            clearIndicatorDimming();
            try {
                String signature = ambientIdentity(decision);
                if (!ambientActive || !signature.equals(ambientSignature)) {
                    JSONObject effect = ambientEffect(decision, period);
                    ambientActive = true; // A lost response may still have installed the native loop.
                    JSONObject result = output.applyAmbient(generation, effect);
                    lastApplyResult = result.optString("status", "ambient_failed");
                    if (!result.optBoolean("ok")) { fail(lastApplyResult); return; }
                    hardwareStopUncertain = false;
                    lastApplyAt = now; ambientSignature = signature; ambientFallbackQueued = false;
                }
                effectUntil = 0; playback.clear(); litSince = 0;
                status("Pixel lights: ambient lighting"); schedule(next); return;
            } catch (Exception invalid) { fail("Ambient effect could not be compiled for this ring."); return; }
        }
        if (!testOnly && !decision.active) {
            clearIndicatorDimming();
            if ((effectUntil > 0 || ambientActive || ambientFallbackQueued) && !stopOutput()) return;
            effectUntil = 0; playback.clear(); lastEffect = ""; litSince = 0; updateSensors(false);
            status("Pixel lights: " + decisionLabel(decision.reason)); schedule(next); return;
        }
        String dimmingSource = testOnly ? "test:" + testUntil : !decision.sourceEventId.isEmpty()
                ? decision.sourceEventId + ":" + decision.sourcePostedAt : "indicator:" + decision.reason;
        if (!dimmingSource.equals(dimmingEventIdentity)) clearIndicatorDimming();
        if (!dimmingStarts.containsKey(dimmingSource)) {
            if (dimmingStarts.size() >= 512) dimmingStarts.remove(dimmingStarts.keySet().iterator().next());
            long age = !testOnly && decision.sourcePostedAt >= 0 ? Math.max(0, now - decision.sourcePostedAt) : 0;
            dimmingStarts.put(dimmingSource, elapsed - Math.min(age, 7_200_000L));
        }
        dimmingEventIdentity = dimmingSource;
        litSince = dimmingStarts.get(dimmingSource);
        int startingBrightness = testOnly ? config.optInt("brightness", 90) : decision.brightness;
        long litElapsed = Math.max(0, elapsed - litSince);
        int brightness = PixelLightDimming.notificationBrightness(startingBrightness, litElapsed);
        long dimAfter = PixelLightDimming.nextNotificationStepAfterMs(startingBrightness, litElapsed);
        if (dimAfter > 0) next = minDeadline(next, now + dimAfter);
        String identity = pattern + ":" + decision.color + ":" + brightness + ":" + decision.speed + ":" + java.util.Arrays.toString(decision.segmentColors) + ":" + decision.heartbeatGapMs + ":" + decision.rainbowColors
                + ":ambient=" + (ambient.active ? ambientIdentity(ambient) : "off");
        if (!testOnly && !playback.shouldSubmit(identity, now, next)) {
            schedule(playback.nextEvaluationAt(now, next)); return;
        }
        long maximum = Math.min(60000L, testOnly ? testUntil - now : next > now ? next - now : 60000L);
        if (maximum < 1) { schedule(now + 1000L); return; }
        try {
            JSONObject effect = "test_order".equals(pattern) ? orderEffect(period) : PixelLightEffects.compile(pattern,
                    testOnly ? config.optInt("defaultColor", 0x66ccff) : decision.color,
                    brightness, testOnly ? config.optDouble("speed", 1) : decision.speed, 8, period, maximum,
                    testOnly ? null : decision.segmentColors, testOnly ? 0 : decision.heartbeatGapMs,
                    testOnly ? "rainbow".equals(config.optString("defaultColorMode")) : decision.rainbowColors);
            long duration = effect.getLong("durationMs") * effect.getLong("iterations");
            if (!budget.reserve(now, duration)) {
                if (!stopOutput()) return;
                effectUntil = 0; playback.clear(); lastEffect = ""; litSince = 0;
                budgetRestUntil = budget.nextAvailableAt(now, duration);
                status("Pixel lights resting: five-minute lighting budget reached.");
                worker.post(evaluate); return;
            }
            if (!PixelLightStore.put(context, PixelLightStore.BUDGET, budget.snapshot(now))) {
                fail("Could not save the lighting budget. Lights stopped."); return;
            }
            JSONObject result;
            if (!testOnly && ambient.active) {
                JSONObject fallback = ambientEffect(ambient, period);
                result = output.applyWithAmbient(generation, effect, fallback);
                ambientFallbackQueued = result.optBoolean("ok");
                ambientSignature = ambientIdentity(ambient);
            } else {
                result = output.apply(generation, effect);
                ambientFallbackQueued = false; ambientSignature = "";
            }
            ambientActive = false;
            lastApplyResult = result.optString("status", result.optBoolean("ok") ? "submitted" : "failed");
            if (!result.optBoolean("ok")) { fail(result.optString("status", "Light controller rejected the effect")); return; }
            hardwareStopUncertain = false;
            lastApplyAt = now; budgetRestUntil = 0;
            playback.submitted(identity, now, duration, effect.optLong("nextPulseAfterMs", 0));
            lastEffect = identity; effectUntil = now + duration;
            testSubmitted = testOnly;
            nextPulseAt = effect.has("nextPulseAfterMs") ? now + effect.optLong("nextPulseAfterMs") : 0;
            status(testOnly ? "Finite test submitted. Observe the ring; submission does not confirm visible output." : "Pixel lights: " + decision.reason);
            updateSensors(true);
            if (exitTest) {
                exitTest = false;
                long current = generation;
                worker.postDelayed(() -> { if (session && testOnly && generation == current) {
                    expectedHelperExit = true;
                    bridge.terminateForTest(current); testOnly = false; testUntil = 0;
                    status("Helper exit requested during the finite effect. Confirm the ring ends dark within five seconds.");
                } }, 1000L);
            }
            schedule(testOnly ? testUntil : playback.nextEvaluationAt(now, next));
        } catch (Exception invalid) {
            // A sub-period deadline cannot fit an effect. Stop rather than hold old output.
            if (!stopOutput()) return;
            effectUntil = 0; playback.clear(); lastEffect = "";
            if (next > now) { status("Waiting for the next supported animation interval."); schedule(next); }
            else fail("The selected effect cannot be safely compiled for this controller.");
        }
    }
    private static JSONObject orderEffect(int period) throws Exception {
        if (period <= 0 || period > 500) throw new IllegalArgumentException("Unsupported LED test interval");
        int step = ((300 + period - 1) / period) * period;
        int duration = step * 8;
        JSONArray leds = new JSONArray();
        for (int led = 0; led < 8; led++) {
            JSONArray times = new JSONArray(), colors = new JSONArray();
            times.put(0); colors.put(led == 0 ? 0xff4080ff : 0xff000000);
            if (led > 0) { times.put(led * step); colors.put(0xff4080ff); }
            times.put((led + 1) * step); colors.put(0xff000000);
            if ((led + 1) * step < duration) { times.put(duration); colors.put(0xff000000); }
            leds.put(new JSONObject().put("times", times).put("colors", colors));
        }
        return new JSONObject().put("durationMs", duration).put("iterations", 1).put("linear", false).put("leds", leds);
    }
    private static long minDeadline(long first, long second) { return first <= 0 ? second : second <= 0 ? first : Math.min(first, second); }
    private void schedule(long wallDeadline) {
        worker.removeCallbacks(evaluate);
        nextEvaluationAt = wallDeadline;
        if (wallDeadline > 0) worker.postDelayed(evaluate, Math.max(25L, wallDeadline - System.currentTimeMillis()));
        publishDiagnostics();
    }
    private static String ambientIdentity(PixelLightPolicy.Decision decision) {
        return decision.pattern + ":" + decision.color + ":" + decision.brightness + ":" + decision.speed + ":" + decision.rainbowColors;
    }
    private static JSONObject ambientEffect(PixelLightPolicy.Decision decision, int period) {
        return PixelLightEffects.compileAmbient(decision.pattern, decision.color, decision.brightness,
                decision.speed, 8, period, decision.rainbowColors);
    }
    private long nowElapsed() { return elapsedOverride == null ? SystemClock.elapsedRealtime() : elapsedOverride; }
    private void clearIndicatorDimming() {
        if (dimmingEventIdentity.startsWith("indicator:")) dimmingStarts.remove(dimmingEventIdentity);
        dimmingEventIdentity = "";
    }

    /** Keep only continuously observed idle time. A fresh process cannot infer use while absent. */
    private void updateIdleDimmingState(long elapsed) {
        PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        KeyguardManager keyguard = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
        boolean inUse = screenOverride != null ? screenOverride : inputs.screenOn
                && (keyguard == null || !keyguard.isKeyguardLocked()) && (power == null || !power.isDeviceIdleMode());
        if (inUse) idleSinceElapsed = -1;
        else if (idleSinceElapsed < 0 || idleSinceElapsed > elapsed) idleSinceElapsed = elapsed;
        idleElapsedSnapshot = idleElapsedMs(elapsed);
    }
    private long idleElapsedMs(long elapsed) { return idleSinceElapsed < 0 ? 0 : Math.max(0, elapsed - idleSinceElapsed); }
    private PixelLightPolicy.Decision adjustedAmbient(PixelLightPolicy.Decision decision, long wallNow, long elapsed) {
        if (!decision.ambient || !decision.active) return decision;
        int start = decision.brightness;
        long idle = idleElapsedMs(elapsed);
        decision.brightness = PixelLightDimming.ambientBrightness(start, idle);
        ambientEffectiveBrightness = decision.brightness;
        long after = idleSinceElapsed < 0 ? 0 : PixelLightDimming.nextAmbientStepAfterMs(start, idle);
        if (after > 0) decision.nextAt = minDeadline(decision.nextAt, wallNow + after);
        return decision;
    }
    private void armAmbientDeadline(long deadline) {
        if (deadline == ambientAlarmAt) return;
        AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarms == null) return;
        PendingIntent pending = PendingIntent.getBroadcast(context, 7069,
                new Intent(context, PixelLightDeadlineReceiver.class).setAction("dev.voxvargr.automation.PIXEL_AMBIENT_DEADLINE"),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        alarms.cancel(pending); ambientAlarmAt = 0;
        if (deadline <= System.currentTimeMillis()) return;
        try {
            if (alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, pending);
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, pending);
            ambientAlarmAt = deadline;
        } catch (RuntimeException unavailable) {
            detectorProblems.put("ambient_schedule", "ambient schedule unavailable; open Vox at the boundary");
        }
    }
    private void updateInputs() {
        PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        inputs.screenOn = screenOverride != null ? screenOverride : power != null && power.isInteractive();
        inputs.batterySaver = power != null && power.isPowerSaveMode();
        NotificationManager notifications = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        inputs.dnd = notifications != null && notifications.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_ALL;
        inputs.rearCamera = !unavailableRear.isEmpty();
    }
    private void capture(StatusBarNotification sbn, boolean arrival, NotificationListenerService.RankingMap ranks) {
        if (sbn == null || context.getPackageName().equals(sbn.getPackageName())) return;
        Notification n = sbn.getNotification();
        if (n == null || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        Bundle extras = n.extras == null ? Bundle.EMPTY : n.extras;
        String id = "local:" + sbn.getKey();
        PixelLightPolicy.Event event = new PixelLightPolicy.Event();
        event.id = id; event.pkg = sbn.getPackageName(); event.userId = sbn.getUserId();
        event.title = ForwardCapture.text(extras.getCharSequence(Notification.EXTRA_TITLE), 256);
        event.text = ForwardCapture.text(extras.getCharSequence(Notification.EXTRA_BIG_TEXT), 4096);
        if (event.text.isEmpty()) event.text = ForwardCapture.text(extras.getCharSequence(Notification.EXTRA_TEXT), 4096);
        event.personKey = stablePerson(n); event.contactKey = canonicalContact(contactUri(n)); event.favourite = starred(event.contactKey);
        event.savedContact = event.contactKey != null && event.contactKey.startsWith(ContactsContract.Contacts.CONTENT_LOOKUP_URI.toString());
        event.kind = Notification.CATEGORY_MISSED_CALL.equals(n.category) ? "missed_call" : "notification";
        event.callState = "";
        if (Notification.CATEGORY_CALL.equals(n.category) || extras.getInt("android.callType", 0) > 0) {
            int type = extras.getInt("android.callType", 0);
            if (type == 1 || type == 0 && n.fullScreenIntent != null && !extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)) {
                event.kind = "call"; event.callState = "ringing";
            } else { policy.remove(id); fingerprints.remove(id); evaluate(); return; }
        } else if (sbn.isOngoing()) { policy.remove(id); fingerprints.remove(id); localEvents.remove(id); evaluate(); return; }
        NotificationListenerService.Ranking rank = new NotificationListenerService.Ranking();
        event.allowedByDnd = ranks != null && ranks.getRanking(sbn.getKey(), rank) && rank.matchesInterruptionFilter();
        if (Build.VERSION.SDK_INT >= 24 && ranks != null && ranks.getRanking(sbn.getKey(), rank) && rank.getImportance() == NotificationManager.IMPORTANCE_NONE) {
            policy.remove(id); evaluate(); return;
        }
        String fingerprint = event.title + "\u0000" + event.text + "\u0000" + event.kind + "\u0000" + event.personKey;
        PixelLightPolicy.Event previous = localEvents.get(id);
        boolean changed = !fingerprint.equals(fingerprints.get(id));
        event.alert = changed ? arrival : previous != null && previous.alert;
        event.postedAt = sbn.getPostTime(); event.iconColor = iconColor(event.pkg); event.wallpaperColor = wallpaperColor();
        if (!changed && previous != null) event.postedAt = previous.postedAt;
        fingerprints.put(id, fingerprint);
        localEvents.put(id, event);
        if (fingerprints.size() > 512) { String oldest = fingerprints.keySet().iterator().next(); fingerprints.remove(oldest); localEvents.remove(oldest); policy.remove(oldest); }
        if (!event.personKey.isEmpty() || !event.contactKey.isEmpty()) {
            try {
                JSONObject choice = new JSONObject().put("id", id).put("pkg", event.pkg).put("userId", event.userId)
                        .put("identity", event.personKey.isEmpty() ? event.contactKey : event.personKey)
                        .put("contactKey", event.contactKey).put("label", event.title).put("kind", event.personKey.isEmpty() ? "contact" : "person");
                synchronized (observed) {
                    observed.put(event.userId + ":" + event.pkg + ":" + choice.optString("identity"), choice);
                    while (observed.size() > 100) observed.remove(observed.keySet().iterator().next());
                }
            } catch (Exception ignored) { }
        }
        policy.put(event); evaluate();
    }
    private static String stablePerson(Notification n) {
        if (Build.VERSION.SDK_INT >= 26 && n.getShortcutId() != null && !n.getShortcutId().isEmpty()) return "shortcut:" + n.getShortcutId();
        if (Build.VERSION.SDK_INT >= 29 && n.getLocusId() != null) return "locus:" + n.getLocusId().getId();
        Person person = person(n);
        if (person == null) return "";
        if (person.getKey() != null && !person.getKey().isEmpty()) return "person:" + person.getKey();
        String uri = person.getUri();
        return uri == null || uri.isEmpty() ? "" : "uri:" + uri;
    }
    private static String contactUri(Notification n) {
        if (Build.VERSION.SDK_INT < 28) return "";
        Person person = person(n); if (person == null || person.getUri() == null) return "";
        Uri uri = Uri.parse(person.getUri());
        return "content".equals(uri.getScheme()) && ContactsContract.AUTHORITY.equals(uri.getAuthority()) || "tel".equals(uri.getScheme()) ? person.getUri() : "";
    }
    private static Person person(Notification n) {
        if (Build.VERSION.SDK_INT < 28 || n.extras == null) return null;
        try {
            ArrayList<Person> persons = n.extras.getParcelableArrayList(Notification.EXTRA_PEOPLE_LIST);
            if (persons != null && persons.size() == 1) return persons.get(0);
            Parcelable[] messages = n.extras.getParcelableArray(Notification.EXTRA_MESSAGES);
            if (messages != null && messages.length > 0 && messages[messages.length - 1] instanceof Bundle) {
                Object sender = ((Bundle) messages[messages.length - 1]).getParcelable("sender_person");
                if (sender instanceof Person) return (Person) sender;
            }
        } catch (RuntimeException ignored) { }
        return null;
    }
    private boolean starred(String key) {
        if (key == null || key.isEmpty() || context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return false;
        try {
            Uri uri = Uri.parse(key);
            if ("tel".equals(uri.getScheme())) uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(uri.getSchemeSpecificPart()));
            try (Cursor cursor = context.getContentResolver().query(uri, new String[]{ContactsContract.Contacts.STARRED}, null, null, null)) {
                return cursor != null && cursor.getCount() == 1 && cursor.moveToFirst() && cursor.getInt(0) == 1;
            }
        } catch (RuntimeException unavailable) { return false; }
    }
    private String canonicalContact(String key) {
        if (key == null || key.isEmpty() || context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return key;
        try {
            Uri uri = Uri.parse(key);
            if ("tel".equals(uri.getScheme())) uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(uri.getSchemeSpecificPart()));
            try (Cursor cursor = context.getContentResolver().query(uri,
                    new String[]{ContactsContract.Contacts._ID, ContactsContract.Contacts.LOOKUP_KEY}, null, null, null)) {
                if (cursor != null && cursor.getCount() == 1 && cursor.moveToFirst()) {
                    Uri lookup = ContactsContract.Contacts.getLookupUri(cursor.getLong(0), cursor.getString(1));
                    return lookup == null ? key : lookup.toString();
                }
            }
        } catch (RuntimeException ignored) { }
        return key;
    }
    private int iconColor(String pkg) {
        Integer cached = iconColors.get(pkg); if (cached != null) return cached;
        int picked = 0xff66ccff;
        try {
            Drawable drawable = context.getPackageManager().getApplicationIcon(pkg);
            Bitmap bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
            drawable.setBounds(0, 0, 16, 16); drawable.draw(new Canvas(bitmap));
            float[] hsv = new float[3]; float best = -1;
            for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) {
                int color = bitmap.getPixel(x, y); if (Color.alpha(color) < 128) continue;
                Color.colorToHSV(color, hsv); float score = hsv[1] * hsv[2];
                if (score > best) { best = score; picked = color | 0xff000000; }
            }
            bitmap.recycle();
        } catch (Exception ignored) { }
        if (iconColors.size() < 500) iconColors.put(pkg, picked);
        return picked;
    }
    private int wallpaperColor() {
        if (Build.VERSION.SDK_INT >= 27) try {
            android.app.WallpaperColors colors = android.app.WallpaperManager.getInstance(context).getWallpaperColors(android.app.WallpaperManager.FLAG_SYSTEM);
            if (colors != null) return colors.getPrimaryColor().toArgb();
        } catch (RuntimeException ignored) { }
        return 0xff66ccff;
    }
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            if (Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction())) {
                int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                inputs.batteryPercent = Math.max(0, Math.min(100, 100 * intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) / Math.max(1, scale)));
                inputs.charging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            }
            // Conditions and visual identity decide whether a new effect is needed. Battery
            // telemetry must not repeatedly reserve and replace an unchanged native lease.
            updateSensors(false); evaluate();
        }
    };
    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            Uri data = intent.getData(); String pkg = data == null ? "" : data.getSchemeSpecificPart();
            iconColors.remove(pkg);
            if ("com.google.android.googlequicksearchbox".equals(pkg)) {
                inputs.gemini = "idle";
                lastDetectorSelection = "";
                if (session && connected) detectorSettings();
                evaluate();
            }
        }
    };
    private void registerWatchers() {
        if (watchers) { updateSensors(false); return; }
        watchers = true;
        IntentFilter filter = new IntentFilter();
        for (String action : new String[]{Intent.ACTION_BATTERY_CHANGED, Intent.ACTION_SCREEN_ON, Intent.ACTION_SCREEN_OFF,
                Intent.ACTION_USER_PRESENT, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED, PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED,
                NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED}) filter.addAction(action);
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, null, worker, Context.RECEIVER_NOT_EXPORTED);
        else context.registerReceiver(receiver, filter, null, worker);
        IntentFilter packageFilter = new IntentFilter();
        packageFilter.addAction(Intent.ACTION_PACKAGE_ADDED); packageFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_REPLACED); packageFilter.addDataScheme("package");
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(packages, packageFilter, null, worker, Context.RECEIVER_NOT_EXPORTED);
        else context.registerReceiver(packages, packageFilter, null, worker);
        packageWatcher = true;
        cameraManager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        rearGuardKnown = false; reportedRear.clear();
        if (cameraManager != null && "suppress_rear".equals(config.optString("cameraMode"))) try {
            rearIds.clear();
            for (String id : cameraManager.getCameraIdList()) {
                Integer facing = cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) rearIds.add(id);
            }
            cameraManager.registerAvailabilityCallback(cameraCallback, worker); rearGuardRegistered = true;
        } catch (Exception unavailable) { status("Rear-camera guard unavailable on this build."); }
        sensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        updateSensors(false);
        RedMagicNotificationListener.refreshPixelBaseline(context);
    }
    private final CameraManager.AvailabilityCallback cameraCallback = new CameraManager.AvailabilityCallback() {
        @Override public void onCameraAvailable(String id) {
            unavailableRear.remove(id); if (rearIds.contains(id)) reportedRear.add(id);
            rearGuardKnown = !rearIds.isEmpty() && reportedRear.containsAll(rearIds); evaluate();
        }
        @Override public void onCameraUnavailable(String id) {
            if (rearIds.contains(id)) { unavailableRear.add(id); reportedRear.add(id); }
            rearGuardKnown = !rearIds.isEmpty() && reportedRear.containsAll(rearIds); evaluate();
        }
    };
    private final SensorEventListener sensorListener = new SensorEventListener() {
        @Override public void onSensorChanged(SensorEvent event) {
            boolean changed = false;
            if (event.sensor.getType() == Sensor.TYPE_PROXIMITY) {
                boolean near = event.values[0] < event.sensor.getMaximumRange();
                if (inputs.pocket != near) { inputs.pocket = near; changed = true; }
            } else {
                float z = event.values[2];
                boolean down = inputs.faceDown ? z < -5f : z < -7.5f;
                if (down != inputs.faceDown) { inputs.faceDown = down; changed = true; }
            }
            if (changed) evaluate();
        }
        @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }
    };
    private void updateSensors(boolean activeEffect) {
        if (sensorManager == null) return;
        boolean needed = config.optBoolean("faceDownOnly") || config.optBoolean("pocket");
        JSONObject apps = config.optJSONObject("apps");
        JSONArray rules = config.optJSONArray("rules");
        if (rules != null) for (int i = 0; i < rules.length(); i++) { JSONObject rule = rules.optJSONObject(i); if (rule != null) needed |= rule.optBoolean("faceDownOnly"); }
        if (apps != null) for (java.util.Iterator<String> it = apps.keys(); it.hasNext();) {
            JSONObject app = apps.optJSONObject(it.next()); if (app != null) needed |= app.optBoolean("faceDownOnly");
        }
        JSONObject battery = config.optJSONObject("battery"), dnd = config.optJSONObject("dndIndicator");
        boolean ambient = config.optJSONObject("ambient").optBoolean("enabled") && config.optJSONObject("ambient").optInt("brightness") > 0
                || config.optBoolean("gemini") && !"idle".equals(inputs.gemini) && !inputs.gemini.isEmpty()
                || config.optBoolean("microphone") && inputs.microphone
                || "indicator".equals(config.optString("cameraMode")) && inputs.camera
                || battery != null && (!"off".equals(battery.optString("mode")) && inputs.charging
                || battery.optBoolean("lowEnabled") && inputs.batteryPercent <= battery.optInt("lowThreshold", 20))
                || dnd != null && dnd.optBoolean("enabled") && inputs.dnd;
        needed &= policy.hasEvents() || ambient;
        if (needed && !sensors) {
            Sensor gravity = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY);
            if (gravity == null) gravity = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            if (gravity != null) sensorManager.registerListener(sensorListener, gravity, SensorManager.SENSOR_DELAY_NORMAL, 1000000, worker);
            Sensor proximity = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY);
            if (config.optBoolean("pocket") && proximity != null) sensorManager.registerListener(sensorListener, proximity, SensorManager.SENSOR_DELAY_NORMAL, worker);
            sensors = true;
        } else if (!needed && sensors) { sensorManager.unregisterListener(sensorListener); sensors = false; inputs.pocket = false; inputs.faceDown = false; }
    }
    private void unregisterWatchers() {
        if (watchers) { try { context.unregisterReceiver(receiver); } catch (RuntimeException ignored) { } watchers = false; }
        if (packageWatcher) { try { context.unregisterReceiver(packages); } catch (RuntimeException ignored) { } packageWatcher = false; }
        if (cameraManager != null && rearGuardRegistered) { cameraManager.unregisterAvailabilityCallback(cameraCallback); rearGuardRegistered = false; }
        if (sensorManager != null && sensors) { sensorManager.unregisterListener(sensorListener); sensors = false; }
        unavailableRear.clear(); rearIds.clear(); reportedRear.clear(); rearGuardKnown = false;
        inputs.camera = false; inputs.microphone = false; inputs.gemini = "idle";
    }
    private void shutdown(boolean restore) {
        schedule(0); testOnly = false; testSubmitted = false; testUntil = 0; inspectOnly = false; exitTest = false; expectedHelperExit = false;
        armAmbientDeadline(0);
        if (restore || !config.optBoolean("enabled")) {
            idleSinceElapsed = -1; idleElapsedSnapshot = 0;
        }
        awaitingEnable = false; pendingEnable = null;
        unregisterWatchers(); policy.clear(); fingerprints.clear(); localEvents.clear();
        dimmingStarts.clear(); dimmingEventIdentity = ""; litSince = 0;
        synchronized (observed) { observed.clear(); }
        boolean stopped = true;
        if (session && output != null) { stopped = stopOutput(); session = false; }
        if (restore && connected) restoreOwnedStock();
        else if (restore && PixelLightStore.object(context, PixelLightStore.STOCK).length() > 0)
            status("Off. Stock-light recovery is pending; use Restore Google lighting with the original access method.");
        disconnect();
        if (!stopped) status("Pixel lights unavailable: hardware stop is unconfirmed; the connection was closed.");
        if (service != null && !PixelLightStore.enabled(context)) main.post(() -> { if (service != null) service.stopSelf(); });
    }
    private void disconnect() {
        bindGeneration++; worker.removeCallbacks(bindTimeout);
        if (bridge != null) bridge.close();
        bridge = null; connected = false; binding = false; session = false; generation++;
        output = null; playback.clear();
        ambientActive = false; ambientFallbackQueued = false; ambientSignature = "";
        effectUntil = 0; lastEffect = ""; lastDetectorSelection = "";
        nextPulseAt = 0;
    }
    private void fail(String reason) {
        status("Pixel lights unavailable: " + reason);
        awaitingEnable = false; pendingEnable = null; inspectOnly = false; testOnly = false; testSubmitted = false; exitTest = false;
        schedule(0); unregisterWatchers(); disconnect();
        armAmbientDeadline(0);
    }
    private void status(String text) {
        String suffix = detectorProblems.isEmpty() ? "" : " (" + String.join("; ", detectorProblems.values()) + ")";
        PixelLightStore.setStatus(context, text + suffix);
        PixelLightsService current = service;
        if (current != null) OngoingNotification.update(current, text);
        publishDiagnostics();
    }
    private boolean stopOutput() {
        lastStopAt = System.currentTimeMillis();
        JSONObject result = output == null ? new JSONObject() : output.stop(generation);
        if (!result.optBoolean("ok")) {
            hardwareStopUncertain = true;
            fail("Hardware stop is unconfirmed. The connection was closed; check the ring before resuming.");
            return false;
        }
        hardwareStopUncertain = false;
        ambientActive = false; ambientFallbackQueued = false; ambientSignature = "";
        return true;
    }
    private String decisionLabel(String reason) {
        if ("screen_on".equals(reason)) return "screen is on; waiting for screen off";
        if ("idle".equals(reason)) {
            JSONObject apps = config.optJSONObject("apps"); int selected = 0;
            if (apps != null) for (java.util.Iterator<String> it = apps.keys(); it.hasNext();) {
                JSONObject app = apps.optJSONObject(it.next()); if (app != null && app.optBoolean("enabled", true)) selected++;
            }
            return selected == 0 ? "waiting for a configured trigger; no notification apps selected" : "waiting for an eligible alert";
        }
        return reason;
    }
    private void publishDiagnostics() {
        try {
            diagnosticSnapshot = new JSONObject().put("updatedAt", System.currentTimeMillis())
                    .put("serviceAttached", service != null).put("connected", connected).put("session", session)
                    .put("watchers", watchers).put("pendingCount", policy.eventCount()).put("lastDecision", lastDecision)
                    .put("ambientActive", ambientActive).put("ambientFallbackQueued", ambientFallbackQueued)
                    .put("ambientPolicyAlarmAt", ambientAlarmAt)
                    .put("ambientEffectiveBrightness", ambientEffectiveBrightness).put("idleElapsedMs", idleElapsedSnapshot)
                    .put("hardwareStopUncertain", hardwareStopUncertain)
                    .put("lastApplyAt", lastApplyAt).put("lastApplyResult", lastApplyResult).put("lastStopAt", lastStopAt)
                    .put("nextEvaluationAt", nextEvaluationAt).put("budgetRemainingMs", budget.remainingMs(System.currentTimeMillis()))
                    .put("budgetRestUntil", budgetRestUntil).toString();
        } catch (Exception ignored) { }
    }
}

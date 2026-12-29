package dev.voxvargr.automation;

import android.Manifest;
import android.annotation.TargetApi;
import android.app.AppOpsManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Original Vox implementation of a narrow, UID-authenticated lights-service protocol.
 * Android 37 lights classes occur only as reflection strings, preserving older Android loading.
 * Alerts request finite hardware expiry. The explicit low-output ambient protocol is the only
 * continuously looping mode; it relies on owned-session cleanup and a separate physical gate.
 */
@TargetApi(37)
public class PixelLightBackend extends IPixelLightService.Stub {
    static final int LED_COUNT = 8;
    static final int MAX_POINTS = 9;
    static final long MAX_EFFECT_MS = 60_000;
    private static final String APP = "dev.voxvargr.automation";
    private static final String GOOGLE = "com.google.android.googlequicksearchbox";
    private static final String[] STOCK_KEYS = {
            "light_animation_favorite_calls_enabled", "light_animation_feedback_enabled",
            "light_animation_favorite_messages_enabled"};
    private final Context context;
    private final int appUid;
    private final int userId;
    private final HandlerThread events = new HandlerThread("VoxPixelLightSignals");
    private final Handler handler;
    private Object lightsService;
    private Class<?> lightsInterface;
    private List<Object> lights = Collections.emptyList();
    private long periodMs;
    private IBinder serviceBinder;
    private IBinder client;
    private IBinder session;
    private IBinder.DeathRecipient clientDeath;
    private long generation;
    private long highestGeneration;
    private boolean disposed;
    private boolean closeUncertain;
    private IPixelLightSignals signals;
    private long signalGeneration;
    private ActivityWatch activityWatch;
    private GeminiStream geminiStream;

    public PixelLightBackend(Context context) {
        this.context = context;
        if (!APP.equals(context.getPackageName()) || !APP.equals(context.getApplicationInfo().packageName)) {
            throw new SecurityException("Unexpected privileged-service package context");
        }
        appUid = context.getApplicationInfo().uid;
        if (appUid < 10_000) throw new SecurityException("Missing trusted application UID");
        userId = appUid / 100_000;
        events.start();
        handler = new Handler(events.getLooper());
    }

    @Override public boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        if (code >= IBinder.FIRST_CALL_TRANSACTION && code <= IBinder.LAST_CALL_TRANSACTION) {
            int caller = Binder.getCallingUid();
            // Shizuku itself may destroy its service, but cannot issue app commands through this slot.
            boolean managerDestroy = code == IBinder.FIRST_CALL_TRANSACTION + 16777114
                    && (caller == Process.myUid() || caller == 0);
            if (caller != appUid && !managerDestroy) throw new SecurityException("Caller is not Vox");
        }
        long identity = Binder.clearCallingIdentity();
        try { return super.onTransact(code, data, reply, flags); }
        finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public synchronized String probe() {
        if (disposed) return fail("closed");
        JSONObject result = base(false, "unsupported_api");
        try {
            result.put("stock", stockSnapshot());
            result.put("stockUnknown", unknownStockKeys(result.getJSONObject("stock")));
            result.put("detectors", detectorCapabilities());
            result.put("helperUid", Process.myUid());
            result.put("userId", userId);
            if (Build.VERSION.SDK_INT < 37) return result.toString();
            discover(); // Read only: no session, black frame, settings write, or detector process.
            JSONArray entries = new JSONArray();
            for (Object light : lights) {
                Class<?> type = light.getClass();
                entries.put(new JSONObject().put("id", call(type, light, "getId"))
                        .put("name", call(type, light, "getName"))
                        .put("ordinal", call(type, light, "getOrdinal"))
                        .put("rgb", call(type, light, "hasRgbControl"))
                        .put("animation", call(type, light, "hasAnimationControl"))
                        .put("periodMs", call(type, light, "getMinUpdatePeriodMillis")));
            }
            result.put("lights", entries).put("periodMs", periodMs);
            String invalid = capabilityError();
            if (closeUncertain) invalid = "helper_reset_required";
            result.put("ok", invalid == null).put("status", invalid == null ? "ready" : invalid);
        } catch (Throwable error) {
            put(result, "status", "probe_failed_" + errorType(error));
        }
        return result.toString();
    }

    @Override public synchronized String openSession(IBinder owner, long requestedGeneration) {
        if (disposed) return fail("closed");
        if (closeUncertain) return fail("helper_reset_required");
        if (requestedGeneration <= 0 || owner == null || !owner.isBinderAlive()) return fail("invalid_owner");
        if (session != null && generation == requestedGeneration && client == owner) return okay("open");
        if (requestedGeneration <= highestGeneration) return fail("stale_generation");
        try {
            if (Build.VERSION.SDK_INT < 37) return fail("unsupported_api");
            discover();
            String invalid = capabilityError();
            if (invalid != null) return fail(invalid);
            if (!closeInternal()) return fail("previous_session_close_uncertain");
            IBinder token = new Binder();
            // Retain the token even if an uncertain Binder reply follows a successful server open.
            session = token;
            generation = requestedGeneration;
            highestGeneration = requestedGeneration;
            lightsInterface.getMethod("openSession", IBinder.class, int.class)
                    .invoke(lightsService, token, 10);
            client = owner;
            final long opened = requestedGeneration;
            clientDeath = () -> {
                synchronized (PixelLightBackend.this) {
                    if (generation == opened) closeInternal();
                }
            };
            owner.linkToDeath(clientDeath, 0);
            return okay("open");
        } catch (Throwable error) {
            closeInternal();
            return fail("open_failed_" + errorType(error));
        }
    }

    @Override public synchronized String applyEffect(long requestedGeneration, String json) {
        if (!owns(requestedGeneration)) return fail("stale_or_closed_session");
        try {
            EffectSpec effect = EffectSpec.parse(json, LED_COUNT, periodMs);
            // A previous alert may have queued an ambient loop. Replace that single queue slot.
            EffectDispatch.foreground(this::sendEffect, effect, blackEffect());
            return new JSONObject().put("ok", true).put("status", "submitted")
                    .put("durationMs", effect.durationMs).put("iterations", effect.iterations)
                    .put("totalMs", effect.durationMs * effect.iterations).toString();
        } catch (IllegalArgumentException error) {
            return fail("invalid_effect");
        } catch (Throwable error) {
            stopInternal();
            return fail("effect_failed_" + errorType(error));
        }
    }

    @Override public synchronized String applyAmbient(long requestedGeneration, String json) {
        if (!owns(requestedGeneration)) return fail("stale_or_closed_session");
        try {
            EffectSpec effect = EffectSpec.parseAmbient(json, LED_COUNT, periodMs);
            // Replace the pending slot as well as the currently playing effect.
            EffectDispatch.ambient(this::sendEffect, effect);
            return new JSONObject().put("ok", true).put("status", "ambient_submitted")
                    .put("durationMs", effect.durationMs).put("iterations", 0).toString();
        } catch (IllegalArgumentException error) { return fail("invalid_ambient_effect"); }
        catch (Throwable error) {
            stopInternal();
            return fail("ambient_failed_" + errorType(error));
        }
    }

    @Override public synchronized String applyWithAmbient(long requestedGeneration, String foregroundJson, String ambientJson) {
        if (!owns(requestedGeneration)) return fail("stale_or_closed_session");
        try {
            EffectSpec foreground = EffectSpec.parse(foregroundJson, LED_COUNT, periodMs);
            EffectSpec ambient = EffectSpec.parseAmbient(ambientJson, LED_COUNT, periodMs);
            EffectDispatch.withAmbient(this::sendEffect, foreground, ambient);
            return new JSONObject().put("ok", true).put("status", "submitted_with_ambient_fallback")
                    .put("durationMs", foreground.durationMs).put("iterations", foreground.iterations)
                    .put("totalMs", foreground.durationMs * foreground.iterations).put("ambientQueued", true).toString();
        } catch (IllegalArgumentException error) { return fail("invalid_foreground_or_ambient_effect"); }
        catch (Throwable error) {
            stopInternal();
            return fail("ambient_queue_failed_" + errorType(error));
        }
    }

    @Override public synchronized String stop(long requestedGeneration) {
        if (!owns(requestedGeneration)) return fail("stale_or_closed_session");
        return stopInternal() ? okay("black_submitted") : fail("black_submission_failed");
    }

    @Override public synchronized String close(long requestedGeneration) {
        if (session == null && requestedGeneration == highestGeneration) {
            return closeUncertain ? fail("close_uncertain") : okay("closed");
        }
        if (!owns(requestedGeneration)) return fail("stale_or_closed_session");
        return closeInternal() ? okay("closed") : fail("close_uncertain");
    }

    @Override public synchronized String updateStockSettings(String expectedJson, boolean disable) {
        if (disposed) return fail("closed");
        try {
            if (expectedJson == null || expectedJson.length() > 2048) return fail("invalid_stock_snapshot");
            JSONObject expected = new JSONObject(expectedJson);
            if (expected.length() == 0 || expected.length() > STOCK_KEYS.length) return fail("empty_stock_snapshot");
            List<String> keys = new ArrayList<>();
            Iterator<String> iterator = expected.keys();
            while (iterator.hasNext()) {
                String key = iterator.next();
                if (!allowedStockKey(key) || !(expected.get(key) instanceof String)
                        || !booleanSetting(expected.getString(key))) return fail("invalid_stock_snapshot");
                keys.add(key);
            }
            if (!disable) {
                JSONObject remaining = new JSONObject();
                JSONArray conflicts = new JSONArray(), restored = new JSONArray();
                for (String key : keys) {
                    String original = expected.getString(key);
                    String actual = readSetting(key.substring(7));
                    // Already restored includes switches whose original value was itself zero.
                    if (original.equals(actual)) { restored.put(key); continue; }
                    if ("0".equals(actual) && writeSetting(key.substring(7), original)) {
                        restored.put(key);
                    } else {
                        remaining.put(key, original);
                        conflicts.put(key);
                    }
                }
                return new JSONObject().put("ok", remaining.length() == 0)
                        .put("status", remaining.length() == 0 ? "stock_restored" : "stock_restore_partial")
                        .put("remaining", remaining).put("conflicts", conflicts).put("restored", restored)
                        .put("stock", stockSnapshot()).toString();
            }
            // Takeover remains compare-all-before-write. Restore above is intentionally per key.
            for (String key : keys) {
                String actual = readSetting(key.substring(7));
                if (!expected.getString(key).equals(actual)) return fail("stock_changed");
            }
            List<String> written = new ArrayList<>();
            for (String key : keys) {
                String target = "0";
                String required = expected.getString(key);
                if (!required.equals(readSetting(key.substring(7))) || !writeSetting(key.substring(7), target)) {
                    // Roll back only our own still-matching partial writes.
                    for (String done : written) {
                        String attempted = "0";
                        if (attempted.equals(readSetting(done.substring(7)))) {
                            writeSetting(done.substring(7), expected.getString(done));
                        }
                    }
                    return fail("stock_write_failed");
                }
                written.add(key);
            }
            return new JSONObject().put("ok", true).put("status", "stock_disabled")
                    .put("stock", stockSnapshot()).toString();
        } catch (Throwable error) { return fail("stock_failed_" + errorType(error)); }
    }

    @Override public synchronized void detectors(long requestedGeneration, boolean camera,
            boolean microphone, boolean gemini, IPixelLightSignals callback) {
        if (!owns(requestedGeneration)) return;
        stopDetectors();
        signals = callback;
        signalGeneration = requestedGeneration;
        if (callback == null) return;
        if (camera || microphone) {
            activityWatch = new ActivityWatch(camera, microphone, requestedGeneration);
            handler.post(activityWatch::start);
        }
        if (gemini) {
            geminiStream = new GeminiStream(requestedGeneration);
            geminiStream.start();
        }
    }

    @Override public void destroy() { shutdown(); }

    @Override public synchronized void terminateForTest(long requestedGeneration) {
        if (!owns(requestedGeneration)) throw new SecurityException("No owned test session");
        // Deliberately skip shutdown: the explicit acceptance test measures the finite HAL expiry.
        // This protocol has no caller-supplied PID and never targets another process.
        Process.killProcess(Process.myPid());
    }

    /** Also called locally by RootService; no untrusted caller identity is carried to workers. */
    synchronized void shutdown() {
        if (disposed) return;
        closeInternal();
        disposed = true;
        events.quitSafely();
    }

    private boolean owns(long value) { return !disposed && session != null && generation == value; }

    private void discover() throws Exception {
        if (lightsService == null || serviceBinder == null || !serviceBinder.isBinderAlive()) {
            Class<?> manager = Class.forName("android.os.ServiceManager");
            serviceBinder = (IBinder) manager.getMethod("getService", String.class).invoke(null, "lights");
            if (serviceBinder == null) throw new IllegalStateException("No lights service");
            lightsInterface = Class.forName("android.hardware.lights.ILightsManager");
            lightsService = Class.forName("android.hardware.lights.ILightsManager$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, serviceBinder);
            final IBinder observed = serviceBinder;
            serviceBinder.linkToDeath(() -> {
                synchronized (PixelLightBackend.this) {
                    if (serviceBinder != observed) return;
                    long old = generation;
                    emit(old, "helper", "disconnected");
                    session = null;
                    detachClient();
                    lightsService = null;
                    stopDetectors();
                }
            }, 0);
        }
        Object listed = lightsInterface.getMethod("getLights").invoke(lightsService);
        if (!(listed instanceof List<?>)) throw new IllegalStateException("Invalid lights response");
        List<Object> found = new ArrayList<>();
        for (Object light : (List<?>) listed) {
            if (((Number) call(light.getClass(), light, "getType")).intValue() == 10) found.add(light);
        }
        found.sort(Comparator.comparingInt(light -> {
            try { return ((Number) call(light.getClass(), light, "getOrdinal")).intValue(); }
            catch (Exception error) { throw new IllegalStateException(error); }
        }));
        lights = found;
        periodMs = 0;
        for (Object light : lights) periodMs = Math.max(periodMs,
                ((Number) call(light.getClass(), light, "getMinUpdatePeriodMillis")).longValue());
    }

    private String capabilityError() throws Exception {
        if (lights.size() != LED_COUNT) return "unsupported_ring_count";
        Set<Integer> ids = new HashSet<>(), ordinals = new HashSet<>();
        for (Object light : lights) {
            Class<?> type = light.getClass();
            if (!ids.add(((Number) call(type, light, "getId")).intValue())
                    || !ordinals.add(((Number) call(type, light, "getOrdinal")).intValue())) return "ambiguous_ring_order";
            if (!Boolean.TRUE.equals(call(type, light, "hasRgbControl"))
                    || !Boolean.TRUE.equals(call(type, light, "hasAnimationControl"))) return "hardware_effects_unavailable";
            long period = ((Number) call(type, light, "getMinUpdatePeriodMillis")).longValue();
            if (period <= 0 || period > MAX_EFFECT_MS) return "invalid_effect_period";
            if (periodMs % period != 0) return "unsupported_mixed_periods";
        }
        Class<?> effect = Class.forName("android.hardware.lights.MultiLightEffect");
        lightsInterface.getMethod("setLightEffect", IBinder.class, effect);
        return null;
    }

    private void sendEffect(EffectSpec effect) throws Exception {
        sendEffect(effect, true);
    }

    private void sendEffect(EffectSpec effect, boolean preemptive) throws Exception {
        Class<?> lightType = Class.forName("android.hardware.lights.Light");
        Class<?> sequenceType = Class.forName("android.hardware.lights.ColorSequence");
        Class<?> sequenceBuilder = Class.forName("android.hardware.lights.ColorSequence$Builder");
        Class<?> effectType = Class.forName("android.hardware.lights.MultiLightEffect");
        Class<?> effectBuilder = Class.forName("android.hardware.lights.MultiLightEffect$Builder");
        Object builder = effectBuilder.getConstructor().newInstance();
        effectBuilder.getMethod("setIterations", int.class).invoke(builder, effect.iterations);
        effectBuilder.getMethod("setPreemptive", boolean.class).invoke(builder, preemptive);
        int mode = sequenceType.getField(effect.linear ? "INTERPOLATION_MODE_LINEAR" : "INTERPOLATION_MODE_NONE").getInt(null);
        for (int index = 0; index < LED_COUNT; index++) {
            Object sequence = sequenceBuilder.getConstructor().newInstance();
            sequenceBuilder.getMethod("setInterpolationMode", int.class).invoke(sequence, mode);
            long[] absolute = effect.times[index];
            long[] delays = new long[absolute.length];
            for (int point = 1; point < absolute.length; point++) delays[point] = absolute[point] - absolute[point - 1];
            sequenceBuilder.getMethod("addControlPoints", long[].class, int[].class)
                    .invoke(sequence, delays, effect.colors[index]);
            Object built = sequenceBuilder.getMethod("build").invoke(sequence);
            effectBuilder.getMethod("addLightSequence", lightType, sequenceType).invoke(builder, lights.get(index), built);
        }
        Object built = effectBuilder.getMethod("build").invoke(builder);
        lightsInterface.getMethod("setLightEffect", IBinder.class, effectType).invoke(lightsService, session, built);
    }

    private EffectSpec blackEffect() {
        long duration = Math.max(1, periodMs);
        long[][] times = new long[LED_COUNT][];
        int[][] colors = new int[LED_COUNT][];
        for (int index = 0; index < LED_COUNT; index++) {
            times[index] = new long[]{0, duration};
            colors[index] = new int[]{0xff000000, 0xff000000};
        }
        return new EffectSpec(duration, 1, false, times, colors);
    }

    private boolean stopInternal() {
        if (session == null || lightsService == null) return true;
        return EffectDispatch.stop(this::sendEffect, blackEffect());
    }

    private boolean closeInternal() {
        stopDetectors();
        boolean success = stopInternal();
        if (session != null && lightsService != null) {
            try { lightsInterface.getMethod("closeSession", IBinder.class).invoke(lightsService, session); }
            catch (Throwable ignored) { success = false; }
        }
        session = null;
        detachClient();
        closeUncertain |= !success;
        return success;
    }

    private void detachClient() {
        if (client != null && clientDeath != null) {
            try { client.unlinkToDeath(clientDeath, 0); } catch (Throwable ignored) { }
        }
        client = null;
        clientDeath = null;
    }

    private void stopDetectors() {
        if (activityWatch != null) activityWatch.stop();
        activityWatch = null;
        if (geminiStream != null) geminiStream.stop();
        geminiStream = null;
        signals = null;
    }

    private synchronized void emit(long value, String kind, String state) {
        if (disposed || value != generation || value != signalGeneration || signals == null) return;
        try { signals.onSignal(value, kind, state); }
        catch (RemoteException ignored) { closeInternal(); }
    }

    private JSONObject detectorCapabilities() throws Exception {
        boolean watch = privilegedPermission("android.permission.WATCH_APPOPS");
        boolean logs = privilegedPermission(Manifest.permission.READ_LOGS) && googleUid() >= 0;
        return new JSONObject().put("camera", new JSONObject().put("available", watch).put("source", "appops"))
                .put("microphone", new JSONObject().put("available", watch).put("source", "appops"))
                .put("gemini", new JSONObject().put("available", logs).put("source", "uid_logcat"));
    }

    private boolean privilegedPermission(String permission) {
        try { return context.checkPermission(permission, Process.myPid(), Process.myUid()) == PackageManager.PERMISSION_GRANTED; }
        catch (Throwable ignored) { return false; }
    }

    private JSONObject stockSnapshot() throws Exception {
        JSONObject values = new JSONObject();
        for (String key : STOCK_KEYS) {
            String value = readSetting(key);
            if (value != null && booleanSetting(value)) values.put("secure:" + key, value);
        }
        return values;
    }

    private JSONArray unknownStockKeys(JSONObject values) {
        JSONArray result = new JSONArray();
        for (String key : STOCK_KEYS) if (!values.has("secure:" + key)) result.put("secure:" + key);
        return result;
    }

    private static boolean allowedStockKey(String value) {
        for (String key : STOCK_KEYS) if (("secure:" + key).equals(value)) return true;
        return false;
    }

    private static boolean booleanSetting(String value) {
        return "0".equals(value) || "1".equals(value) || "true".equals(value) || "false".equals(value);
    }

    private String readSetting(String key) {
        String value = command(2048, "/system/bin/settings", "--user", Integer.toString(userId), "get", "secure", key);
        return value == null || "null".equals(value) ? null : value;
    }

    private boolean writeSetting(String key, String value) {
        if (!allowedStockKey("secure:" + key) || !booleanSetting(value)) return false;
        return command(2048, "/system/bin/settings", "--user", Integer.toString(userId), "put", "secure", key, value) != null
                && value.equals(readSetting(key));
    }

    private int googleUid() {
        String output = command(4096, "/system/bin/cmd", "package", "list", "packages", "--user",
                Integer.toString(userId), "-U", GOOGLE);
        if (output == null) return -1;
        Matcher match = Pattern.compile("(?m)^package:" + Pattern.quote(GOOGLE) + "\\s+uid:(\\d+)\\s*$").matcher(output);
        if (!match.find()) return -1;
        try {
            int uid = Integer.parseInt(match.group(1));
            return uid / 100_000 == userId ? uid : -1;
        } catch (NumberFormatException ignored) { return -1; }
    }

    private static String command(int limit, String... arguments) {
        java.lang.Process process = null;
        try {
            process = new ProcessBuilder(arguments).redirectErrorStream(true).start();
            if (!process.waitFor(3, TimeUnit.SECONDS) || process.exitValue() != 0) return null;
            byte[] output = process.getInputStream().readNBytes(limit + 1);
            return output.length > limit ? null : new String(output, StandardCharsets.UTF_8).trim();
        } catch (Throwable ignored) { return null; }
        finally {
            if (process != null) {
                process.destroyForcibly();
                try { process.getInputStream().close(); } catch (Exception ignored) { }
                try { process.getOutputStream().close(); } catch (Exception ignored) { }
                try { process.getErrorStream().close(); } catch (Exception ignored) { }
            }
        }
    }

    private static Object call(Class<?> type, Object receiver, String name) throws Exception {
        return type.getMethod(name).invoke(receiver);
    }

    private static JSONObject base(boolean success, String status) {
        JSONObject result = new JSONObject();
        put(result, "ok", success); put(result, "status", status);
        return result;
    }

    private static String okay(String status) { return base(true, status).toString(); }
    private static String fail(String status) { return base(false, status).toString(); }
    private static void put(JSONObject json, String key, Object value) {
        try { json.put(key, value); } catch (Exception ignored) { }
    }
    private static String errorType(Throwable error) {
        while (error.getCause() != null && error.getCause() != error) error = error.getCause();
        return error.getClass().getSimpleName();
    }

    /** Command ordering for the service's single pending slot; this does not assert HAL behavior. */
    static final class EffectDispatch {
        interface Sender { void send(EffectSpec effect, boolean preemptive) throws Exception; }
        static void foreground(Sender sender, EffectSpec effect, EffectSpec black) throws Exception {
            sender.send(black, false); sender.send(effect, true);
        }
        static void ambient(Sender sender, EffectSpec effect) throws Exception {
            sender.send(effect, false); sender.send(effect, true);
        }
        static void withAmbient(Sender sender, EffectSpec foreground, EffectSpec ambient) throws Exception {
            sender.send(foreground, true); sender.send(ambient, false);
        }
        static boolean stop(Sender sender, EffectSpec black) {
            boolean pending = false, current = false;
            try { sender.send(black, false); pending = true; } catch (Throwable ignored) { }
            try { sender.send(black, true); current = true; } catch (Throwable ignored) { }
            return pending && current;
        }
    }

    /** Pure bounded payload validation; it does not load any Android 37 class. */
    static final class EffectSpec {
        final long durationMs;
        final int iterations;
        final boolean linear;
        final long[][] times;
        final int[][] colors;
        EffectSpec(long durationMs, int iterations, boolean linear, long[][] times, int[][] colors) {
            this.durationMs = durationMs; this.iterations = iterations; this.linear = linear;
            this.times = times; this.colors = colors;
        }
        static EffectSpec parse(String raw, int count, long period) {
            return parse(raw, count, period, false);
        }
        static EffectSpec parseAmbient(String raw, int count, long period) {
            return parse(raw, count, period, true);
        }
        private static EffectSpec parse(String raw, int count, long period, boolean ambient) {
            try {
                if (raw == null || raw.length() > 32_768 || count != LED_COUNT || period <= 0) throw new IllegalArgumentException();
                JSONObject json = new JSONObject(raw);
                long duration = integer(json.get("durationMs"));
                long iterations = integer(json.get("iterations"));
                if (duration <= 0 || duration > (ambient ? 30_000 : MAX_EFFECT_MS)
                        || duration % period != 0) throw new IllegalArgumentException();
                if (ambient) {
                    if (iterations != 0 || !"ambient".equals(json.optString("kind"))) throw new IllegalArgumentException();
                } else if (iterations < 1 || iterations > MAX_EFFECT_MS / duration) throw new IllegalArgumentException();
                if (!(json.get("linear") instanceof Boolean)) throw new IllegalArgumentException();
                JSONArray leds = json.getJSONArray("leds");
                if (leds.length() != count) throw new IllegalArgumentException();
                long[][] times = new long[count][];
                int[][] colors = new int[count][];
                for (int led = 0; led < count; led++) {
                    JSONObject item = leds.getJSONObject(led);
                    JSONArray t = item.getJSONArray("times"), c = item.getJSONArray("colors");
                    if (t.length() < 2 || t.length() > MAX_POINTS || c.length() != t.length()) throw new IllegalArgumentException();
                    times[led] = new long[t.length()]; colors[led] = new int[t.length()];
                    for (int point = 0; point < t.length(); point++) {
                        long at = integer(t.get(point)), color = integer(c.get(point));
                        if (at < 0 || at > duration || at % period != 0 || (point == 0 && at != 0)
                                || (point > 0 && at <= times[led][point - 1])
                                || color < Integer.MIN_VALUE || color > 0xffffffffL) throw new IllegalArgumentException();
                        if (ambient && (((color >>> 24) & 255) != 255 || ((color >>> 16) & 255) > 230
                                || ((color >>> 8) & 255) > 230 || (color & 255) > 230)) throw new IllegalArgumentException();
                        times[led][point] = at; colors[led][point] = (int) color;
                    }
                    int last = t.length() - 1;
                    if (times[led][last] != duration) throw new IllegalArgumentException();
                    if (ambient ? (colors[led][last] & 0xffffff) != (colors[led][0] & 0xffffff)
                            : (colors[led][last] & 0xffffff) != 0) throw new IllegalArgumentException();
                }
                return new EffectSpec(duration, (int) iterations, json.getBoolean("linear"), times, colors);
            } catch (Exception error) { throw new IllegalArgumentException(ambient ? "Invalid ambient light effect" : "Invalid finite light effect", error); }
        }
        private static long integer(Object value) {
            if (!(value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)) {
                throw new IllegalArgumentException();
            }
            return ((Number) value).longValue();
        }
    }

    /** AppOps observation executes under the helper UID, never under the ordinary app identity. */
    private final class ActivityWatch {
        private final boolean camera, microphone;
        private final long value;
        private final Set<String> active = new HashSet<>();
        private AppOpsManager manager;
        private volatile boolean stopped;
        private final AppOpsManager.OnOpActiveChangedListener listener = this::activityChanged;
        private void activityChanged(String op, int uid, String pkg, boolean running) {
            if (stopped || uid / 100_000 != userId) return;
            String key = op + ":" + uid + ":" + pkg;
            try {
                // Reconcile the aggregate rather than treating one attribution's stop as all stopped.
                if (manager.isOpActive(op, uid, pkg)) active.add(key); else active.remove(key);
                report();
            } catch (Throwable ignored) {
                if (camera) signal("camera", "unavailable");
                if (microphone) signal("microphone", "unavailable");
                stop();
            }
        }
        ActivityWatch(boolean camera, boolean microphone, long value) {
            this.camera = camera; this.microphone = microphone; this.value = value;
        }
        void start() {
            if (stopped) return;
            try {
                if (!privilegedPermission("android.permission.WATCH_APPOPS")) throw new SecurityException();
                manager = context.getSystemService(AppOpsManager.class);
                List<String> watched = new ArrayList<>();
                if (camera) watched.add(AppOpsManager.OPSTR_CAMERA);
                if (microphone) watched.add(AppOpsManager.OPSTR_RECORD_AUDIO);
                manager.startWatchingActive(watched.toArray(new String[0]), handler::post, listener);
                // Register before the snapshot; queued callbacks then reconcile changes during the read.
                int cameraOp = AppOpsManager.class.getField("OP_CAMERA").getInt(null);
                int microphoneOp = AppOpsManager.class.getField("OP_RECORD_AUDIO").getInt(null);
                int[] operations = camera && microphone ? new int[]{cameraOp, microphoneOp}
                        : new int[]{camera ? cameraOp : microphoneOp};
                Object packages = AppOpsManager.class.getMethod("getPackagesForOps", int[].class).invoke(manager, operations);
                // AppOps returns null for a successful query with no matching history.
                if (packages == null) packages = Collections.emptyList();
                if (!(packages instanceof List<?>)) throw new IllegalStateException();
                if (((List<?>) packages).size() > 4096) throw new IllegalStateException();
                for (Object pkg : (List<?>) packages) {
                    int uid = ((Number) call(pkg.getClass(), pkg, "getUid")).intValue();
                    if (uid / 100_000 != userId) continue;
                    String name = (String) call(pkg.getClass(), pkg, "getPackageName");
                    Object entries = call(pkg.getClass(), pkg, "getOps");
                    if (!(entries instanceof List<?>)) continue;
                    if (((List<?>) entries).size() > 128) throw new IllegalStateException();
                    for (Object entry : (List<?>) entries) {
                        if (!Boolean.TRUE.equals(call(entry.getClass(), entry, "isRunning"))) continue;
                        int op = ((Number) call(entry.getClass(), entry, "getOp")).intValue();
                        if (op == cameraOp && camera) active.add(AppOpsManager.OPSTR_CAMERA + ":" + uid + ":" + name);
                        if (op == microphoneOp && microphone) active.add(AppOpsManager.OPSTR_RECORD_AUDIO + ":" + uid + ":" + name);
                    }
                }
                report();
            } catch (Throwable ignored) {
                if (camera) signal("camera", "unavailable");
                if (microphone) signal("microphone", "unavailable");
                stop();
            }
        }
        private void report() {
            if (stopped) return;
            boolean c = false, m = false;
            for (String key : active) {
                c |= key.startsWith(AppOpsManager.OPSTR_CAMERA + ":");
                m |= key.startsWith(AppOpsManager.OPSTR_RECORD_AUDIO + ":");
            }
            if (camera) signal("camera", c ? "active" : "idle");
            if (microphone) signal("microphone", m ? "active" : "idle");
        }
        private void signal(String kind, String state) {
            synchronized (PixelLightBackend.this) {
                if (!stopped && activityWatch == this) emit(value, kind, state);
            }
        }
        void stop() {
            stopped = true;
            if (manager != null) {
                try { manager.stopWatchingActive(listener); } catch (Throwable ignored) { }
            }
        }
    }

    /** The only subprocess stream allowed here is the selected user's Google-app UID. */
    private final class GeminiStream {
        private final long value;
        private volatile boolean stopped;
        private volatile java.lang.Process process;
        private volatile String state = "idle";
        private volatile int stateSerial;
        GeminiStream(long value) { this.value = value; }
        void start() { new Thread(this::run, "VoxPixelGemini").start(); }
        void run() {
            try {
                int uid = googleUid();
                if (uid < 0 || !privilegedPermission(Manifest.permission.READ_LOGS)) throw new SecurityException();
                double boundary = System.currentTimeMillis() / 1000.0;
                process = new ProcessBuilder("/system/bin/logcat", "-b", "main", "-v", "epoch", "-T", "1", "--uid=" + uid)
                        .redirectErrorStream(true).start();
                if (stopped) return;
                signal("idle");
                try (InputStream input = process.getInputStream()) {
                    String line;
                    while (!stopped && (line = boundedLine(input)) != null) {
                        int separator = line.indexOf(' ');
                        if (separator <= 0) continue;
                        try { if (Double.parseDouble(line.substring(0, separator)) < boundary) continue; }
                        catch (NumberFormatException ignored) { continue; }
                        consume(line);
                    }
                }
            } catch (Throwable ignored) { /* Raw lines and exception messages are never persisted. */ }
            finally {
                java.lang.Process running = process;
                if (running != null) running.destroyForcibly();
                signal("unavailable");
            }
        }
        private void signal(String next) {
            synchronized (PixelLightBackend.this) {
                if (!stopped && geminiStream == this) emit(value, "gemini", next);
            }
        }
        private void consume(String line) {
            synchronized (PixelLightBackend.this) {
                if (stopped || geminiStream != this) return;
                String next = state;
                if (line.contains("TTS finished") || line.contains("Query state updates finished.") || line.contains("UI dismissed")) next = "idle";
                else if (line.contains("startListeningAnimation")) next = "listening";
                else if (state.equals("listening") && (line.contains("stopListeningAnimation") || line.contains("got an SPEECH_END event"))) next = "thinking";
                else if (line.contains("#onStreamingStarted()") || line.contains("TTS starting")) next = "replying";
                if (!next.equals(state)) change(next);
            }
        }
        private void change(String next) {
            synchronized (PixelLightBackend.this) {
                if (stopped || geminiStream != this) return;
                state = next;
                int serial = ++stateSerial;
                signal(next);
                long limit = next.equals("listening") ? 30_000 : next.equals("thinking") ? 60_000
                        : next.equals("replying") ? 300_000 : 0;
                if (limit > 0) handler.postDelayed(() -> {
                    synchronized (PixelLightBackend.this) {
                        if (!stopped && stateSerial == serial) change("idle");
                    }
                }, limit);
            }
        }
        void stop() {
            stopped = true;
            java.lang.Process running = process;
            if (running != null) running.destroyForcibly();
        }
    }

    private static String boundedLine(InputStream input) throws Exception {
        ByteArrayOutputStream line = new ByteArrayOutputStream(256);
        boolean overflow = false;
        int next;
        while ((next = input.read()) != -1 && next != '\n') {
            if (line.size() < 4096) line.write(next); else overflow = true;
        }
        if (next == -1 && line.size() == 0) return null;
        return overflow ? "" : line.toString(StandardCharsets.UTF_8.name()).trim();
    }
}

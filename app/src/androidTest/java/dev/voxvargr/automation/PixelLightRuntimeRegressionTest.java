package dev.voxvargr.automation;

import android.app.Notification;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Process;
import android.service.notification.StatusBarNotification;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Emulator-only regression of normal notification admission and Java output dispatch.
 * It never starts an Android service, binds a privileged provider, posts a real notification,
 * or grants notification/root/Shizuku access. The output endpoint is a validating fake.
 */
@RunWith(AndroidJUnit4.class)
public final class PixelLightRuntimeRegressionTest {
    private static final String SOURCE = "fixture.pixel.chat";
    private static final long SESSION = 91;
    private static final long ELAPSED_BASE = 1_000_000L;
    private static final long HOUR = 3_600_000L;
    private Context context;
    private Map<String, ?> originalPreferences;
    private Object originalRuntime;
    private PixelLightRuntime runtime;
    private Handler worker;
    private PixelLightPolicy policy;
    private JSONObject config;
    private FakeOutput output;

    @Before public void setup() throws Exception {
        assumeTrue("Emulator-only fixture", Build.HARDWARE.contains("ranchu")
                || Build.HARDWARE.contains("goldfish"));
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        originalPreferences = new HashMap<>(AutomationPrefs.get(context).getAll());
        originalRuntime = field("instance").get(null);
        if (originalRuntime != null) {
            Handler previousWorker = (Handler) field("worker").get(originalRuntime);
            run(previousWorker, () -> { });
        }
        config = PixelLightConfig.defaults().put("enabled", true).put("cameraMode", "ignore")
                .put("screenOffOnly", false).put("respectDnd", false).put("pauseBatterySaver", false)
                .put("batteryDim", false).put("minBattery", 0);
        config.getJSONObject("apps").put(SOURCE, selectedApp());
        PixelLightStore.save(context, config);
        assertTrue(AutomationPrefs.get(context).edit().remove(PixelLightStore.BUDGET).commit());
        Constructor<PixelLightRuntime> constructor = PixelLightRuntime.class.getDeclaredConstructor(Context.class);
        constructor.setAccessible(true);
        runtime = constructor.newInstance(context);
        worker = (Handler) field("worker").get(runtime);
        policy = (PixelLightPolicy) field("policy").get(runtime);
        output = new FakeOutput();
        onWorker(() -> {
            field("output").set(runtime, output);
            field("connected").setBoolean(runtime, true);
            field("session").setBoolean(runtime, true);
            field("service").set(runtime, new PixelLightsService());
            field("generation").setLong(runtime, SESSION);
            field("screenOverride").set(runtime, Boolean.FALSE);
            field("elapsedOverride").set(runtime, ELAPSED_BASE);
            field("idleSinceElapsed").setLong(runtime, -1L);
            field("lastProbe").set(runtime, new JSONObject().put("ok", true).put("periodMs", 33));
        });
        field("instance").set(null, runtime);
    }

    @After public void cleanup() throws Exception {
        if (context == null) return;
        try {
            if (worker != null) onWorker(() -> {
                // No shutdown(): it could try to start/stop a real Android service or provider.
                worker.removeCallbacksAndMessages(null);
                Method cancelAlarm = PixelLightRuntime.class.getDeclaredMethod("armAmbientDeadline", long.class);
                cancelAlarm.setAccessible(true); cancelAlarm.invoke(runtime, 0L);
                android.hardware.SensorManager sensors = (android.hardware.SensorManager) field("sensorManager").get(runtime);
                if (sensors != null) sensors.unregisterListener((android.hardware.SensorEventListener) field("sensorListener").get(runtime));
                policy.clear();
                field("output").set(runtime, null);
                field("service").set(runtime, null);
                field("session").setBoolean(runtime, false);
                field("connected").setBoolean(runtime, false);
            });
        } finally {
            if (worker != null) worker.getLooper().quitSafely();
            try { field("instance").set(null, originalRuntime); }
            finally {
                if (originalPreferences != null) {
                    SharedPreferences.Editor restore = AutomationPrefs.get(context).edit().clear();
                    for (Map.Entry<String, ?> entry : originalPreferences.entrySet()) {
                        String key = entry.getKey(); Object value = entry.getValue();
                        if (value instanceof Boolean) restore.putBoolean(key, (Boolean) value);
                        else if (value instanceof Integer) restore.putInt(key, (Integer) value);
                        else if (value instanceof Long) restore.putLong(key, (Long) value);
                        else if (value instanceof Float) restore.putFloat(key, (Float) value);
                        else if (value instanceof String) restore.putString(key, (String) value);
                        else if (value instanceof Set) restore.putStringSet(key, (Set<String>) value);
                    }
                    assertTrue(restore.commit());
                }
            }
        }
    }

    @Test public void normalPostedNotificationResumesAfterScreenGateAndStop() throws Exception {
        config.put("screenOffOnly", true);
        configure();
        onWorker(() -> field("screenOverride").set(runtime, Boolean.TRUE));
        post();
        assertEquals("Screen-on admission must not dispatch a visible effect", 0, output.effects.size());
        assertEquals(0, output.stops);
        assertTrue(PixelLightStore.status(context).toLowerCase(java.util.Locale.ROOT).contains("screen"));

        screen(false);
        assertEquals("The normal screen-off path must reach the output", 1, output.effects.size());
        assertEquals(SESSION, output.generations.get(0).longValue());

        screen(true);
        assertEquals("The existing session must receive a stop", 1, output.stops);
        assertEquals(1, output.effects.size());

        screen(false);
        assertEquals("Stopping for a gate must not prevent later normal lighting", 2, output.effects.size());
        assertEquals(SESSION, output.generations.get(1).longValue());
        assertTrue("This fixture never installs a real bridge", field("bridge").get(runtime) == null);
    }

    @Test public void masterSwitchAloneDoesNotAdmitUnselectedNotificationApp() throws Exception {
        config.put("apps", new JSONObject());
        configure();
        post();
        assertEquals("An unselected app has no notification-light rule", 0, output.effects.size());

        config.getJSONObject("apps").put(SOURCE, selectedApp());
        configure();
        evaluate();
        assertEquals("Selecting its source app admits the retained normal notification", 1, output.effects.size());
        assertEquals(SESSION, output.generations.get(0).longValue());
    }

    @Test public void unchangedBatteryBroadcastsDoNotReplayOrSpendAnotherLease() throws Exception {
        post();
        assertEquals(1, output.effects.size());
        String reserved = PixelLightStore.object(context, PixelLightStore.BUDGET).toString();
        onWorker(() -> {
            BroadcastReceiver receiver = (BroadcastReceiver) field("receiver").get(runtime);
            Intent unchanged = new Intent(Intent.ACTION_BATTERY_CHANGED)
                    .putExtra(BatteryManager.EXTRA_LEVEL, 100).putExtra(BatteryManager.EXTRA_SCALE, 100)
                    .putExtra(BatteryManager.EXTRA_PLUGGED, 0);
            for (int index = 0; index < 20; index++) receiver.onReceive(context, unchanged);
        });
        assertEquals("Unchanged inputs must retain the current hardware submission", 1, output.effects.size());
        assertEquals("Unchanged input events must not spend another lighting reservation", reserved,
                PixelLightStore.object(context, PixelLightStore.BUDGET).toString());
        assertEquals(0, output.stops);
    }

    @Test public void ambientDispatchesWithoutAnEventAndReturnsAfterNormalNotificationRemoval() throws Exception {
        config.put("screenOffOnly", true);
        ambientEnabled();
        onWorker(() -> field("screenOverride").set(runtime, Boolean.TRUE));
        evaluate();
        assertEquals("Ambient is independent of an incoming event and the normal screen gate", 1, output.ambientEffects.size());
        assertEquals(SESSION, output.ambientGenerations.get(0).longValue());
        assertEquals(0, output.effects.size());

        StatusBarNotification notification = post();
        assertEquals("The screen-on alert gate still applies independently of ambient", 0, output.withAmbientEffects.size());
        screen(false);
        assertEquals("Normal notification preempts using a finite effect with queued fallback", 1, output.withAmbientEffects.size());
        assertEquals(1, output.queuedAmbient.size());
        assertEquals(SESSION, output.withAmbientGenerations.get(0).longValue());
        assertEquals(1, output.ambientEffects.size());

        PixelLightRuntime.removed(context, notification);
        onWorker(() -> { });
        assertEquals("Removing the normal event restores the configured ambient winner", 2, output.ambientEffects.size());
        assertEquals(SESSION, output.ambientGenerations.get(1).longValue());
        assertEquals(1, output.withAmbientEffects.size());
        assertTrue(field("bridge").get(runtime) == null);
    }

    @Test public void steadyAmbientDoesNotRefreshOnBatteryCallbacksOrSpendAlertBudget() throws Exception {
        ambientEnabled();
        evaluate();
        assertEquals(1, output.ambientEffects.size());
        assertFalse("Ambient does not reserve a finite alert lease", AutomationPrefs.get(context).contains(PixelLightStore.BUDGET));
        onWorker(() -> {
            BroadcastReceiver receiver = (BroadcastReceiver) field("receiver").get(runtime);
            Intent unchanged = new Intent(Intent.ACTION_BATTERY_CHANGED)
                    .putExtra(BatteryManager.EXTRA_LEVEL, 100).putExtra(BatteryManager.EXTRA_SCALE, 100)
                    .putExtra(BatteryManager.EXTRA_PLUGGED, 0);
            for (int index = 0; index < 20; index++) receiver.onReceive(context, unchanged);
        });
        assertEquals("A hardware loop is submitted once while its appearance is unchanged", 1, output.ambientEffects.size());
        assertEquals(0, output.effects.size()); assertEquals(0, output.withAmbientEffects.size());
        assertFalse(AutomationPrefs.get(context).contains(PixelLightStore.BUDGET));

        config.getJSONObject("ambient").put("enabled", false);
        configure(); evaluate();
        assertEquals("Clearing ambient must issue an owned-session stop", 1, output.stops);
        assertEquals(1, output.ambientEffects.size());
    }

    @Test public void ambientDimsAtHourlyBoundariesCatchesUpAndResetsWhenPhoneIsUsed() throws Exception {
        brightAmbientEnabled();
        evaluate();
        assertEquals(230, firstRed(last(output.ambientEffects)));

        elapsed(ELAPSED_BASE + HOUR - 1);
        evaluate();
        assertEquals("A partial idle hour must not resubmit or dim the native loop", 1, output.ambientEffects.size());
        elapsed(ELAPSED_BASE + HOUR);
        evaluate();
        assertEquals(204, firstRed(last(output.ambientEffects)));

        elapsed(ELAPSED_BASE + 4 * HOUR + 500);
        evaluate();
        assertEquals("A late callback must catch up all completed idle hours", 128, firstRed(last(output.ambientEffects)));
        elapsed(ELAPSED_BASE + 7 * HOUR);
        evaluate();
        assertEquals(64, firstRed(last(output.ambientEffects)));
        int atFloor = output.ambientEffects.size();
        elapsed(ELAPSED_BASE + 20 * HOUR);
        evaluate();
        assertEquals("The 25% floor must not keep resubmitting the same ambient loop", atFloor, output.ambientEffects.size());

        screen(true);
        assertEquals("Using the phone restores its selected starting brightness", 230, firstRed(last(output.ambientEffects)));
        assertEquals(-1L, field("idleSinceElapsed").getLong(runtime));
        assertFalse("Hourly ambient dimming must not consume the finite-alert budget",
                AutomationPrefs.get(context).contains(PixelLightStore.BUDGET));
    }

    @Test public void notificationPreemptionDoesNotRestartAmbientIdleAge() throws Exception {
        brightAmbientEnabled();
        config.getJSONObject("apps").getJSONObject(SOURCE).put("pattern", "solid")
                .put("color", 0xffffff).put("brightness", 90);
        configure();
        evaluate();
        elapsed(ELAPSED_BASE + 2 * HOUR);
        evaluate();
        assertEquals(179, firstRed(last(output.ambientEffects)));
        long idleStart = field("idleSinceElapsed").getLong(runtime);

        StatusBarNotification notification = post();
        assertEquals("The queued baseline retains its current idle brightness", 179, firstRed(last(output.queuedAmbient)));
        elapsed(ELAPSED_BASE + 3 * HOUR);
        PixelLightRuntime.removed(context, notification);
        onWorker(() -> { });
        assertEquals("Returning from an alert continues the existing idle fade", 153, firstRed(last(output.ambientEffects)));
        assertEquals(idleStart, field("idleSinceElapsed").getLong(runtime));
    }

    @Test public void notificationDimsToTwentyFiveWithoutCallbacksResettingItsAgeAndFreshAlertRestartsIt() throws Exception {
        config.getJSONObject("apps").getJSONObject(SOURCE).put("pattern", "solid")
                .put("color", 0xffffff).put("brightness", 90);
        configure();
        post();
        assertEquals(230, firstRed(last(output.effects)));
        elapsed(ELAPSED_BASE + 10_000L);
        evaluate();
        assertEquals(204, firstRed(last(output.effects)));
        elapsed(ELAPSED_BASE + 70_000L);
        evaluate();
        assertEquals(64, firstRed(last(output.effects)));

        String budgetAtFloor = PixelLightStore.object(context, PixelLightStore.BUDGET).toString();
        int submissionsAtFloor = output.effects.size();
        evaluate();
        assertEquals(submissionsAtFloor, output.effects.size());
        assertEquals(budgetAtFloor, PixelLightStore.object(context, PixelLightStore.BUDGET).toString());
        post(72, System.currentTimeMillis() + 1L);
        assertEquals("A distinct fresh alert starts at its selected brightness", 230, firstRed(last(output.effects)));
    }

    @Test public void hourlyFadeNeverRaisesAnExplicitAmbientLevelBelowTwentyFive() throws Exception {
        brightAmbientEnabled();
        config.getJSONObject("ambient").put("brightness", 10);
        configure(); evaluate();
        assertEquals(26, firstRed(last(output.ambientEffects)));
        elapsed(ELAPSED_BASE + 12 * HOUR);
        evaluate();
        assertEquals(1, output.ambientEffects.size());
        assertEquals(26, firstRed(last(output.ambientEffects)));
    }

    @Test public void freshRuntimeStartsAtNinetyRatherThanInferringUnobservedIdleTime() throws Exception {
        brightAmbientEnabled(); evaluate();
        elapsed(ELAPSED_BASE + 4 * HOUR); evaluate();
        assertEquals(128, firstRed(last(output.ambientEffects)));

        Constructor<PixelLightRuntime> constructor = PixelLightRuntime.class.getDeclaredConstructor(Context.class);
        constructor.setAccessible(true);
        PixelLightRuntime fresh = constructor.newInstance(context);
        Handler freshWorker = (Handler) field("worker").get(fresh);
        try {
            run(freshWorker, () -> {
                assertEquals("A new process cannot know whether the phone was used while it was absent",
                        -1L, field("idleSinceElapsed").getLong(fresh));
                field("screenOverride").set(fresh, Boolean.FALSE);
                long nowElapsed = ELAPSED_BASE + 4 * HOUR;
                Method updateIdle = PixelLightRuntime.class.getDeclaredMethod("updateIdleDimmingState", long.class);
                updateIdle.setAccessible(true); updateIdle.invoke(fresh, nowElapsed);
                PixelLightPolicy freshPolicy = (PixelLightPolicy) field("policy").get(fresh);
                long wallNow = System.currentTimeMillis();
                PixelLightPolicy.Decision ambient = freshPolicy.ambientDecision(wallNow, new PixelLightPolicy.Inputs());
                Method adjust = PixelLightRuntime.class.getDeclaredMethod("adjustedAmbient",
                        PixelLightPolicy.Decision.class, long.class, long.class);
                adjust.setAccessible(true);
                PixelLightPolicy.Decision result = (PixelLightPolicy.Decision) adjust.invoke(fresh, ambient, wallNow, nowElapsed);
                assertEquals(90, result.brightness);
                assertEquals(nowElapsed, field("idleSinceElapsed").getLong(fresh));
                assertFalse("This new runtime never starts a real helper", field("connected").getBoolean(fresh));
            });
        } finally { freshWorker.getLooper().quitSafely(); }
    }

    @Test public void explicitMasterStopClearsObservedIdleAgeAndStopsOnlyTheFakeOutput() throws Exception {
        brightAmbientEnabled(); evaluate();
        elapsed(ELAPSED_BASE + 4 * HOUR); evaluate();
        assertEquals(128, firstRed(last(output.ambientEffects)));
        config.put("enabled", false); configure();
        onWorker(() -> {
            // Removing the unattached service prevents stopSelf or any Android service operation.
            field("service").set(runtime, null);
            Method shutdown = PixelLightRuntime.class.getDeclaredMethod("shutdown", boolean.class);
            shutdown.setAccessible(true); shutdown.invoke(runtime, false);
        });
        assertEquals(-1L, field("idleSinceElapsed").getLong(runtime));
        assertEquals(0L, field("ambientAlarmAt").getLong(runtime));
        assertEquals(1, output.stops);
        assertFalse(field("connected").getBoolean(runtime));
        assertTrue(field("bridge").get(runtime) == null);
    }

    private void brightAmbientEnabled() throws Exception {
        config.getJSONObject("ambient").put("enabled", true).put("brightness", 90)
                .put("color", 0xffffff).put("pattern", "solid").put("screenOffOnly", false);
        configure();
    }

    private void elapsed(long millis) throws Exception {
        onWorker(() -> field("elapsedOverride").set(runtime, millis));
    }

    private static JSONObject last(List<JSONObject> effects) {
        assertFalse("Expected a submitted effect", effects.isEmpty());
        return effects.get(effects.size() - 1);
    }

    private static int firstRed(JSONObject effect) {
        return (effect.optJSONArray("leds").optJSONObject(0).optJSONArray("colors").optInt(0) >>> 16) & 255;
    }

    private void ambientEnabled() throws Exception {
        config.getJSONObject("ambient").put("enabled", true).put("brightness", 10)
                .put("pattern", "solid").put("screenOffOnly", false);
        configure();
    }

    @Test public void unknownCameraGuardStopsAnExistingInfiniteAmbientLoop() throws Exception {
        ambientEnabled(); evaluate();
        assertTrue(field("ambientActive").getBoolean(runtime));
        assertEquals(0, field("effectUntil").getLong(runtime));
        config.put("cameraMode", "suppress_rear"); configure(); evaluate();
        assertEquals(1, output.stops);
        assertFalse(field("ambientActive").getBoolean(runtime));
        assertTrue(PixelLightStore.status(context).contains("camera guard"));
    }

    @Test public void ambientOnlyFaceDownRegistersItsPostureSensor() throws Exception {
        android.hardware.SensorManager sensors = (android.hardware.SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        assumeTrue(sensors.getDefaultSensor(android.hardware.Sensor.TYPE_GRAVITY) != null
                || sensors.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER) != null);
        ambientEnabled(); config.put("faceDownOnly", true); configure();
        onWorker(() -> field("sensorManager").set(runtime, sensors));
        evaluate();
        assertFalse(policy.hasEvents());
        assertTrue("Ambient-only operation still needs the selected posture sensor", field("sensors").getBoolean(runtime));
    }

    @Test public void rejectedAmbientStopIsUncertainInsteadOfReportingDark() throws Exception {
        ambientEnabled(); evaluate(); output.failStop = true;
        config.getJSONObject("ambient").put("enabled", false); configure(); evaluate();
        assertTrue(field("hardwareStopUncertain").getBoolean(runtime));
        assertFalse(field("connected").getBoolean(runtime));
        assertTrue(PixelLightStore.status(context).contains("stop is unconfirmed"));
    }

    private static JSONObject selectedApp() throws Exception {
        return new JSONObject().put("enabled", true).put("pattern", "pulse")
                .put("colorMode", "custom").put("color", 0x336699).put("brightness", 50);
    }

    private void configure() throws Exception {
        PixelLightStore.save(context, config);
        onWorker(() -> {
            JSONObject normalized = PixelLightStore.load(context);
            field("config").set(runtime, normalized);
            policy.setConfig(normalized);
        });
    }

    private StatusBarNotification post() throws Exception {
        return post(71, System.currentTimeMillis());
    }

    private StatusBarNotification post(int id, long postedAt) throws Exception {
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, "pixel-runtime-fixture") : new Notification.Builder(context);
        Notification notification = builder.setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle("Synthetic fixture").setContentText("Normal notification callback")
                .build();
        StatusBarNotification posted = new StatusBarNotification(SOURCE, SOURCE, id, null,
                Process.myUid(), 0, 0, notification, Process.myUserHandle(), postedAt);
        PixelLightRuntime.posted(context, posted, true, null);
        onWorker(() -> { });
        return posted;
    }

    private void screen(boolean on) throws Exception {
        onWorker(() -> {
            field("screenOverride").set(runtime, on);
            invokeEvaluate();
        });
    }

    private void evaluate() throws Exception { onWorker(this::invokeEvaluate); }

    private void invokeEvaluate() throws Exception {
        Method method = PixelLightRuntime.class.getDeclaredMethod("evaluate");
        method.setAccessible(true); method.invoke(runtime);
    }

    private static Field field(String name) throws Exception {
        Field field = PixelLightRuntime.class.getDeclaredField(name);
        field.setAccessible(true); return field;
    }

    private interface Action { void run() throws Exception; }
    private void onWorker(Action action) throws Exception { run(worker, action); }
    private static void run(Handler handler, Action action) throws Exception {
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        assertNotNull(handler);
        assertTrue(handler.post(() -> {
            try { action.run(); } catch (Throwable error) { failure.set(error); }
            finally { finished.countDown(); }
        }));
        assertTrue("Pixel worker did not finish", finished.await(10, TimeUnit.SECONDS));
        if (failure.get() != null) throw new AssertionError("Pixel worker failed", failure.get());
    }

    private static final class FakeOutput implements PixelLightOutput {
        final List<JSONObject> effects = new ArrayList<>();
        final List<Long> generations = new ArrayList<>();
        final List<JSONObject> ambientEffects = new ArrayList<>(), withAmbientEffects = new ArrayList<>(), queuedAmbient = new ArrayList<>();
        final List<Long> ambientGenerations = new ArrayList<>(), withAmbientGenerations = new ArrayList<>();
        int stops;
        boolean failStop;
        @Override public JSONObject apply(long generation, JSONObject effect) {
            PixelLightBackend.EffectSpec.parse(effect.toString(), 8, 33);
            try {
                effects.add(new JSONObject(effect.toString())); generations.add(generation);
                return new JSONObject().put("ok", true).put("status", "submitted");
            } catch (Exception invalid) { throw new AssertionError(invalid); }
        }
        @Override public JSONObject stop(long generation) {
            assertEquals(SESSION, generation);
            stops++;
            try { return new JSONObject().put("ok", !failStop).put("status", failStop ? "stop_failed" : "black_submitted"); }
            catch (Exception invalid) { throw new AssertionError(invalid); }
        }
        @Override public JSONObject applyAmbient(long generation, JSONObject effect) {
            assertEquals(SESSION, generation);
            PixelLightBackend.EffectSpec.parseAmbient(effect.toString(), 8, 33);
            try {
                ambientEffects.add(new JSONObject(effect.toString())); ambientGenerations.add(generation);
                return new JSONObject().put("ok", true).put("status", "ambient_submitted");
            } catch (Exception invalid) { throw new AssertionError(invalid); }
        }
        @Override public JSONObject applyWithAmbient(long generation, JSONObject effect, JSONObject ambient) {
            assertEquals(SESSION, generation);
            PixelLightBackend.EffectSpec.parse(effect.toString(), 8, 33);
            PixelLightBackend.EffectSpec.parseAmbient(ambient.toString(), 8, 33);
            try {
                withAmbientEffects.add(new JSONObject(effect.toString())); queuedAmbient.add(new JSONObject(ambient.toString()));
                withAmbientGenerations.add(generation);
                return new JSONObject().put("ok", true).put("status", "submitted_with_ambient_fallback");
            } catch (Exception invalid) { throw new AssertionError(invalid); }
        }
    }
}

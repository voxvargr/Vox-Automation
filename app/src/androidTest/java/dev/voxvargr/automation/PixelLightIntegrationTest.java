package dev.voxvargr.automation;

import android.app.Activity;
import android.app.Notification;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.service.notification.StatusBarNotification;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Emulator-only framework/storage integration; never contacts a light service or requests root. */
@RunWith(AndroidJUnit4.class)
public final class PixelLightIntegrationTest {
    private Context context;
    private Map<String, ?> original;
    private Activity activity;
    private Object runtime;
    private Handler worker;
    private PixelLightPolicy policy;

    @Before public void setup() throws Exception {
        assumeTrue("Emulator-only fixture", Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish"));
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        original = new HashMap<>(AutomationPrefs.get(context).getAll());
        JSONObject config = PixelLightConfig.defaults(); config.put("enabled", true).put("cameraMode", "ignore").put("screenOffOnly", false);
        config.optJSONObject("apps").put("fixture.chat", new JSONObject().put("enabled", true).put("colorMode", "custom").put("color", 0x123456));
        PixelLightStore.save(context, config);
        Method get = PixelLightRuntime.class.getDeclaredMethod("get", Context.class); get.setAccessible(true); runtime = get.invoke(null, context);
        Field w = PixelLightRuntime.class.getDeclaredField("worker"); w.setAccessible(true); worker = (Handler) w.get(runtime);
        Field p = PixelLightRuntime.class.getDeclaredField("policy"); p.setAccessible(true); policy = (PixelLightPolicy) p.get(runtime);
        onWorker(() -> { policy.clear(); policy.setConfig(PixelLightStore.load(context)); });
    }
    @After public void cleanup() throws Exception {
        if (activity != null) InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> activity.finish());
        if (context == null) return;
        onWorker(() -> policy.clear());
        SharedPreferences.Editor edit = AutomationPrefs.get(context).edit().clear();
        for (Map.Entry<String, ?> row : original.entrySet()) {
            Object value = row.getValue(); String key = row.getKey();
            if (value instanceof Boolean) edit.putBoolean(key, (Boolean) value);
            else if (value instanceof Integer) edit.putInt(key, (Integer) value);
            else if (value instanceof Long) edit.putLong(key, (Long) value);
            else if (value instanceof Float) edit.putFloat(key, (Float) value);
            else if (value instanceof String) edit.putString(key, (String) value);
            else if (value instanceof Set) edit.putStringSet(key, (Set<String>) value);
        }
        assertTrue(edit.commit());
    }
    @Test public void forwardedPostUsesSourceAppAndExactRemovalWithoutStatusCard() throws Exception {
        long now = System.currentTimeMillis();
        JSONObject event = envelope(now);
        PixelLightRuntime.forwarded(context, event, true); flush();
        PixelLightPolicy.Decision[] decision = new PixelLightPolicy.Decision[1];
        onWorker(() -> decision[0] = policy.decide(now + 1, new PixelLightPolicy.Inputs()));
        assertTrue(decision[0].active); assertEquals(0x123456, decision[0].color);
        PixelLightRuntime.forwarded(context, event, true); flush();
        assertTrue(policy.hasEvents());
        PixelLightRuntime.removeForwarded(context, event); flush();
        assertFalse(policy.hasEvents());
    }
    @Test public void quietForwardingAndLocalBaselineDoNotInventNewForwardedAlerts() throws Exception {
        JSONObject event = envelope(System.currentTimeMillis());
        PixelLightRuntime.forwarded(context, event, false); flush(); assertFalse(policy.hasEvents());
        PixelLightRuntime.forwarded(context, event, true); flush();
        PixelLightRuntime.baseline(context, new StatusBarNotification[0], null); flush();
        assertTrue("Local listener reconciliation must retain explicit forwarded events", policy.hasEvents());
        PixelLightRuntime.listenerLost(context); flush();
        assertTrue("Listener loss cannot erase independent forwarded alerts", policy.hasEvents());
    }
    @Test public void currentSchemaExportExcludesAuthorityAndImportForcesOff() throws Exception {
        JSONObject backup = backup();
        assertEquals(6, backup.getInt("schemaVersion"));
        JSONObject portable = backup.getJSONObject("pixelLights");
        assertFalse(portable.getBoolean("enabled"));
        assertFalse(backup.toString().contains(PixelLightStore.ACCEPTED));
        JSONObject recovery = new JSONObject().put("profile", "isolated-fixture")
                .put("values", new JSONObject().put("secure:light_animation_feedback_enabled", "1"));
        assertTrue(PixelLightStore.put(context, PixelLightStore.STOCK, recovery));
        portable.put("enabled", true).put("brightness", 37);
        SettingsTransfer.ImportResult result = importFile(backup);
        assertTrue(result.message, result.success);
        assertFalse(PixelLightStore.enabled(context)); assertEquals(37, PixelLightStore.load(context).getInt("brightness"));
        assertEquals("Import must preserve local stock recovery", recovery.toString(), PixelLightStore.object(context, PixelLightStore.STOCK).toString());
    }
    @Test public void oldSchemaFourImportsDefaultOffWithoutLosingOlderSettings() throws Exception {
        JSONObject backup = backup(); backup.put("schemaVersion", 4); backup.remove("pixelLights");
        SettingsTransfer.ImportResult result = importFile(backup);
        assertTrue(result.message, result.success);
        assertFalse(PixelLightStore.enabled(context)); assertEquals(90, PixelLightStore.load(context).getInt("brightness"));
    }
    @Test public void storedBrightnessUpgradeIsAtomicOnceAndPreservesPrivateAuthority() throws Exception {
        SharedPreferences preferences = AutomationPrefs.get(context);
        JSONObject old = PixelLightConfig.defaults().put("enabled", true).put("brightness", 50).put("splitBrightness", 42);
        old.getJSONObject("ambient").put("enabled", false).put("brightness", 25);
        old.getJSONObject("apps").put("fixture.chat", new JSONObject().put("enabled", false).put("brightness", 12).put("color", 0x123456));
        old.getJSONArray("rules").put(new JSONObject().put("id", "fixture-rule").put("kind", "contact")
                .put("userId", 10).put("identity", "content://contacts/lookup/exact").put("brightness", 0));
        old.getJSONObject("calls").put("brightness", 19);
        old.getJSONObject("dndIndicator").put("brightness", 23);
        String privateProfile = "{\"profile\":\"untouched-emulator-fixture\"}";
        assertTrue(preferences.edit().putString(PixelLightStore.CONFIG, old.toString())
                .remove(PixelLightStore.BRIGHTNESS_90_MIGRATED).putString(PixelLightStore.ACCEPTED, privateProfile)
                .putString(PixelLightStore.STOCK, privateProfile).putString(PixelLightStore.BUDGET, privateProfile).commit());
        JSONObject migrated = PixelLightStore.load(context);
        assertTrue(preferences.getBoolean(PixelLightStore.BRIGHTNESS_90_MIGRATED, false));
        assertEquals(90, migrated.getInt("brightness")); assertEquals(90, migrated.getInt("splitBrightness"));
        assertEquals(90, migrated.getJSONObject("ambient").getInt("brightness"));
        assertEquals(90, migrated.getJSONObject("apps").getJSONObject("fixture.chat").getInt("brightness"));
        assertEquals(90, migrated.getJSONArray("rules").getJSONObject(0).getInt("brightness"));
        assertEquals(90, migrated.getJSONObject("calls").getInt("brightness"));
        assertEquals(90, migrated.getJSONObject("dndIndicator").getInt("brightness"));
        assertTrue(migrated.getBoolean("enabled")); assertFalse(migrated.getJSONObject("ambient").getBoolean("enabled"));
        assertFalse(migrated.getJSONObject("apps").getJSONObject("fixture.chat").getBoolean("enabled"));
        assertEquals("content://contacts/lookup/exact", migrated.getJSONArray("rules").getJSONObject(0).getString("identity"));
        assertEquals(10, migrated.getJSONArray("rules").getJSONObject(0).getInt("userId"));
        for (String key : new String[]{PixelLightStore.ACCEPTED, PixelLightStore.STOCK, PixelLightStore.BUDGET})
            assertEquals(privateProfile, preferences.getString(key, ""));
        String after = preferences.getString(PixelLightStore.CONFIG, "");
        PixelLightStore.load(context);
        assertEquals(after, preferences.getString(PixelLightStore.CONFIG, ""));
        migrated.put("brightness", 37); migrated.getJSONObject("ambient").put("brightness", 18);
        PixelLightStore.save(context, migrated);
        assertEquals(37, PixelLightStore.load(context).getInt("brightness"));
        assertEquals(18, PixelLightStore.load(context).getJSONObject("ambient").getInt("brightness"));
    }
    @Test public void malformedStoredChoicesArePreservedAndNotMarkedMigrated() throws Exception {
        SharedPreferences preferences = AutomationPrefs.get(context);
        for (String malformed : new String[]{"{broken", "{\"enabled\":true,\"brightness\":\"bad\"}"}) {
            assertTrue(preferences.edit().putString(PixelLightStore.CONFIG, malformed)
                    .remove(PixelLightStore.BRIGHTNESS_90_MIGRATED).commit());
            assertFalse(PixelLightStore.load(context).getBoolean("enabled"));
            assertEquals(malformed, preferences.getString(PixelLightStore.CONFIG, ""));
            assertFalse(preferences.contains(PixelLightStore.BRIGHTNESS_90_MIGRATED));
            assertTrue(PixelLightStore.status(context).contains("preserved"));
        }
    }
    @Test public void explicitSaveAndImportKeepChosenBrightnessWithoutRunningTheUpgrade() throws Exception {
        SharedPreferences preferences = AutomationPrefs.get(context);
        assertTrue(preferences.edit().remove(PixelLightStore.BRIGHTNESS_90_MIGRATED).commit());
        JSONObject chosen = PixelLightConfig.defaults().put("brightness", 31);
        chosen.getJSONObject("ambient").put("brightness", 17);
        PixelLightStore.save(context, chosen);
        assertTrue(preferences.getBoolean(PixelLightStore.BRIGHTNESS_90_MIGRATED, false));
        assertEquals(31, PixelLightStore.load(context).getInt("brightness"));
        JSONObject backup = backup();
        backup.getJSONObject("pixelLights").put("brightness", 39).getJSONObject("ambient").put("brightness", 22);
        assertTrue(preferences.edit().remove(PixelLightStore.BRIGHTNESS_90_MIGRATED).commit());
        SettingsTransfer.ImportResult imported = importFile(backup);
        assertTrue(imported.message, imported.success);
        assertTrue(preferences.getBoolean(PixelLightStore.BRIGHTNESS_90_MIGRATED, false));
        assertEquals(39, PixelLightStore.load(context).getInt("brightness"));
        assertEquals(22, PixelLightStore.load(context).getJSONObject("ambient").getInt("brightness"));
    }
    @Test public void invalidImportedLightRuleRejectsBeforeChangingPreferences() throws Exception {
        JSONObject backup = backup(); backup.getJSONObject("pixelLights").put("access", "untrusted-command");
        String before = AutomationPrefs.get(context).getString(PixelLightStore.CONFIG, "");
        SettingsTransfer.ImportResult result = importFile(backup);
        assertFalse(result.success); assertEquals(before, AutomationPrefs.get(context).getString(PixelLightStore.CONFIG, ""));
    }
    @Test public void olderAndroidRejectsHardwareInspectionWithoutStartingService() throws Exception {
        assumeTrue(Build.VERSION.SDK_INT < 37);
        PixelLightRuntime.inspect(context); flush();
        assertTrue(PixelLightStore.status(context).contains("Android 17"));
        Field field = PixelLightRuntime.class.getDeclaredField("bridge"); field.setAccessible(true);
        assertNull(field.get(runtime));
    }
    @Test public void optionalPanelBuildsWithNamedControlsAndNoPermissionSideEffects() throws Exception {
        activity = InstrumentationRegistry.getInstrumentation().startActivitySync(new Intent(context, NotificationFixtureActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            PixelLightPanel panel = new PixelLightPanel(activity);
            assertTrue(hasText(panel.view(), "Enable Pixel light controls"));
            assertTrue(hasText(panel.view(), "Check support"));
            assertTrue(hasText(panel.view(), "Accept tested hardware"));
            panel.close();
        });
    }
    @Test public void everyCompiledLookIsAcceptedByTheIndependentHelperValidator() throws Exception {
        for (String pattern : PixelLightEffects.ids()) {
            JSONObject effect = PixelLightEffects.compile(pattern, 0xabcdef, 50, 1.0, 8, 20, 5000, null);
            PixelLightBackend.EffectSpec parsed = PixelLightBackend.EffectSpec.parse(effect.toString(), 8, 20);
            assertTrue(parsed.durationMs * parsed.iterations <= 5000);
        }
    }
    private JSONObject envelope(long now) throws Exception {
        return new JSONObject().put("eventId", "fixture-event").put("sourceInstallationId", "fixture-install").put("instanceId", "fixture-instance")
                .put("observedMs", now).put("content", new JSONObject().put("package", "fixture.chat").put("title", "fixture").put("text", "Synthetic local fixture"));
    }
    private JSONObject backup() throws Exception {
        PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
        Method method = SettingsTransfer.class.getDeclaredMethod("createBackupJson", Context.class, PackageInfo.class, long.class, String.class, long.class);
        method.setAccessible(true);
        return (JSONObject) method.invoke(null, context, info, 18L, "0".repeat(64), System.currentTimeMillis());
    }
    private SettingsTransfer.ImportResult importFile(JSONObject backup) throws Exception {
        File folder = new File(context.getCacheDir(), "transfer"); assertTrue(folder.isDirectory() || folder.mkdirs());
        File file = new File(folder, "pixel-fixture.voxsettings.json");
        try (FileOutputStream out = new FileOutputStream(file)) { out.write(backup.toString().getBytes(StandardCharsets.UTF_8)); }
        try { return SettingsTransfer.importSettings(context, new Uri.Builder().scheme("content").authority(context.getPackageName() + ".transfer").appendPath(file.getName()).build()); }
        finally { assertTrue(file.delete()); }
    }
    private void flush() throws Exception { onWorker(() -> { }); }
    private void onWorker(Runnable run) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        worker.post(() -> { try { run.run(); } finally { latch.countDown(); } });
        assertTrue("Pixel event worker did not finish", latch.await(10, TimeUnit.SECONDS));
    }
    private boolean hasText(View view, String wanted) {
        if (view instanceof TextView && wanted.contentEquals(((TextView) view).getText())) return true;
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) if (hasText(((ViewGroup) view).getChildAt(i), wanted)) return true;
        return false;
    }
}

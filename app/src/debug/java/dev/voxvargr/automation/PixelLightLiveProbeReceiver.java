package dev.voxvargr.automation;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;
import java.util.Iterator;
import java.util.UUID;

/** Debug-only, DUMP-protected fixtures. All output still passes through the normal runtime. */
public final class PixelLightLiveProbeReceiver extends BroadcastReceiver {
    private static final String ACTION = "dev.voxvargr.automation.PIXEL_LIGHT_LIVE_PROBE";
    private static final String JOURNAL = "pixel_live_probe_restore";
    private static final String SOURCE = "com.android.shell";
    private static final Handler TIMER = new Handler(Looper.getMainLooper());

    @Override public void onReceive(Context context, Intent intent) {
        String status = "invalid_request";
        try {
            String nonce = intent == null ? "" : intent.getStringExtra("nonce");
            String operation = intent == null ? "" : intent.getStringExtra("operation");
            if (intent != null && ACTION.equals(intent.getAction()) && nonce != null
                    && UUID.fromString(nonce).toString().equals(nonce)) {
                synchronized (PixelLightLiveProbeReceiver.class) {
                    if ("begin".equals(operation)) status = begin(context, nonce);
                    else if ("end".equals(operation)) status = end(context, nonce);
                    else if ("dismiss_notification".equals(operation)) {
                        RedMagicNotificationListener.dismissPixelLiveProbeNotification();
                        status = "dismiss_requested";
                    }
                    else if ("ambient_begin".equals(operation)) status = ambientBegin(context, nonce);
                    else if ("ambient_end".equals(operation)) status = ambientEnd(context, nonce);
                    else if ("stop_helper_for_test".equals(operation)) {
                        JSONObject journal = new JSONObject(PixelLightStore.prefs(context).getString(JOURNAL, "{}"));
                        if ("ambient".equals(journal.optString("kind")) && nonce.equals(journal.optString("nonce"))
                                && same(PixelLightStore.load(context).optJSONObject("ambient"), journal.optJSONObject("owned"))) {
                            PixelLightRuntime.debugExitHelper(context);
                            status = "helper_exit_requested";
                        } else status = "ambient_probe_required";
                    }
                    else if ("status".equals(operation)) {
                        setResultCode(Activity.RESULT_OK);
                        setResultData(new JSONObject().put("status", "snapshot")
                                .put("runtime", PixelLightRuntime.diagnostics(context)).toString());
                        return;
                    }
                }
            }
        } catch (Exception invalid) { status = "invalid_or_storage_failed"; }
        try {
            setResultCode("active".equals(status) || "restored".equals(status) || "helper_exit_requested".equals(status)
                    ? Activity.RESULT_OK : Activity.RESULT_CANCELED);
            setResultData(new JSONObject().put("status", status)
                    .put("appCount", PixelLightStore.load(context).getJSONObject("apps").length()).toString());
        } catch (Exception invalid) { setResultData("{\"status\":\"result_unavailable\"}"); }
    }

    private static String begin(Context context, String nonce) throws Exception {
        if (Build.VERSION.SDK_INT < 37) return "unsupported_api";
        JSONObject config = PixelLightStore.load(context);
        if (!config.optBoolean("enabled")) return "disabled";
        SharedPreferences prefs = PixelLightStore.prefs(context);
        if (prefs.contains(JOURNAL)) return "recovery_pending";
        JSONObject apps = config.getJSONObject("apps"), previous = apps.optJSONObject(SOURCE);
        JSONObject owned = new JSONObject().put("enabled", true).put("colorMode", "custom")
                .put("pattern", config.getString("defaultPattern")).put("color", config.getInt("defaultColor"));
        JSONObject journal = new JSONObject().put("kind", "source").put("nonce", nonce).put("hadEntry", previous != null)
                .put("owned", owned).put("previous", previous == null ? JSONObject.NULL : previous);
        if (!prefs.edit().putString(JOURNAL, journal.toString()).commit()) return "storage_failed";
        try { apps.put(SOURCE, owned); PixelLightStore.save(context, config); }
        catch (Exception failed) {
            // Saving never succeeded; retain recovery unless the entry is definitely untouched.
            JSONObject current = PixelLightStore.load(context).getJSONObject("apps").optJSONObject(SOURCE);
            if (same(current, previous)) prefs.edit().remove(JOURNAL).commit();
            return "storage_failed";
        }
        Context app = context.getApplicationContext();
        TIMER.postDelayed(() -> {
            synchronized (PixelLightLiveProbeReceiver.class) {
                try { end(app, nonce); } catch (Exception ignored) { /* Journal remains for manual end. */ }
            }
        }, 30_000);
        PixelLightRuntime.reconcile(context);
        return "active";
    }

    private static String end(Context context, String nonce) throws Exception {
        SharedPreferences prefs = PixelLightStore.prefs(context);
        if (!prefs.contains(JOURNAL)) return "no_probe";
        JSONObject journal = new JSONObject(prefs.getString(JOURNAL, "{}"));
        if (!nonce.equals(journal.optString("nonce"))) return "nonce_mismatch";
        if (!"source".equals(journal.optString("kind", "source"))) return "probe_kind_mismatch";
        JSONObject config = PixelLightStore.load(context), apps = config.getJSONObject("apps");
        if (!same(apps.optJSONObject(SOURCE), journal.optJSONObject("owned"))) return "restore_conflict";
        if (journal.getBoolean("hadEntry")) apps.put(SOURCE, journal.getJSONObject("previous"));
        else apps.remove(SOURCE);
        PixelLightStore.save(context, config);
        PixelLightRuntime.reconcile(context);
        if (!prefs.edit().remove(JOURNAL).commit()) return "storage_failed";
        return "restored";
    }

    private static String ambientBegin(Context context, String nonce) throws Exception {
        if (Build.VERSION.SDK_INT < 37) return "unsupported_api";
        JSONObject config = PixelLightStore.load(context);
        if (!config.optBoolean("enabled")) return "disabled";
        SharedPreferences prefs = PixelLightStore.prefs(context);
        if (prefs.contains(JOURNAL)) return "recovery_pending";
        JSONObject previous = config.getJSONObject("ambient");
        JSONObject apps = config.getJSONObject("apps"), priorSource = apps.optJSONObject(SOURCE);
        JSONObject ownedSource = new JSONObject().put("enabled", true).put("colorMode", "custom")
                .put("pattern", config.getString("defaultPattern")).put("color", config.getInt("defaultColor"));
        JSONObject owned = new JSONObject().put("enabled", true).put("pattern", "solid")
                .put("color", 0x80bfff).put("brightness", 10).put("speed", 1.0)
                .put("colorMode", "custom").put("screenOffOnly", false)
                .put("respectQuiet", true).put("respectDnd", false);
        JSONObject proposed = new JSONObject(config.toString()).put("ambient", owned);
        owned = PixelLightConfig.normalize(proposed).getJSONObject("ambient");
        JSONObject journal = new JSONObject().put("kind", "ambient").put("nonce", nonce)
                .put("owned", owned).put("previous", previous).put("hadSource", priorSource != null)
                .put("priorSource", priorSource == null ? JSONObject.NULL : priorSource).put("ownedSource", ownedSource);
        if (!prefs.edit().putString(JOURNAL, journal.toString()).commit()) return "storage_failed";
        try { config.put("ambient", owned); apps.put(SOURCE, ownedSource); PixelLightStore.save(context, config); }
        catch (Exception failed) {
            JSONObject current = PixelLightStore.load(context);
            if (same(current.optJSONObject("ambient"), previous)
                    && same(current.getJSONObject("apps").optJSONObject(SOURCE), priorSource)) prefs.edit().remove(JOURNAL).commit();
            return "storage_failed";
        }
        Context app = context.getApplicationContext();
        TIMER.postDelayed(() -> {
            synchronized (PixelLightLiveProbeReceiver.class) {
                try { ambientEnd(app, nonce); } catch (Exception ignored) { /* Keep the recovery journal. */ }
            }
        }, 120_000);
        PixelLightRuntime.reconcile(context);
        return "active";
    }

    private static String ambientEnd(Context context, String nonce) throws Exception {
        SharedPreferences prefs = PixelLightStore.prefs(context);
        if (!prefs.contains(JOURNAL)) return "no_probe";
        JSONObject journal = new JSONObject(prefs.getString(JOURNAL, "{}"));
        if (!nonce.equals(journal.optString("nonce"))) return "nonce_mismatch";
        if (!"ambient".equals(journal.optString("kind"))) return "probe_kind_mismatch";
        JSONObject config = PixelLightStore.load(context);
        if (!same(config.optJSONObject("ambient"), journal.optJSONObject("owned"))) return "restore_conflict";
        JSONObject apps = config.getJSONObject("apps");
        if (journal.has("ownedSource") && !same(apps.optJSONObject(SOURCE), journal.optJSONObject("ownedSource"))) return "restore_conflict";
        config.put("ambient", journal.getJSONObject("previous"));
        if (journal.has("ownedSource")) {
            if (journal.getBoolean("hadSource")) apps.put(SOURCE, journal.getJSONObject("priorSource"));
            else apps.remove(SOURCE);
        }
        PixelLightStore.save(context, config);
        PixelLightRuntime.reconcile(context);
        if (!prefs.edit().remove(JOURNAL).commit()) return "storage_failed";
        return "restored";
    }

    private static boolean same(JSONObject first, JSONObject second) throws Exception {
        if (first == null || second == null) return first == second;
        if (first.length() != second.length()) return false;
        for (Iterator<String> keys = first.keys(); keys.hasNext();) {
            String key = keys.next();
            if (!second.has(key)) return false;
            Object left = first.get(key), right = second.get(key);
            if (left instanceof Number && right instanceof Number) {
                if (Double.compare(((Number) left).doubleValue(), ((Number) right).doubleValue()) != 0) return false;
            } else if (!left.toString().equals(right.toString())) return false;
        }
        return true;
    }
}

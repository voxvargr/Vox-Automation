package dev.voxvargr.automation;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Map;
import java.util.Set;

/** Upgrade is fail-closed and keeps the SMS archive separate from the replacement outbox. */
final class ForwardMigration {
    private ForwardMigration() { }

    static void run(Context context, ForwardStore store) throws Exception {
        store.transaction(() -> {
            if (store.meta("migration_v1") != null) return null;
            archive(context, store, "legacy_sms_archive");
            SharedPreferences prefs = AutomationPrefs.get(context);
            SharedPreferences.Editor editor = prefs.edit()
                    .putBoolean(AutomationPrefs.ENABLED_DEVICE_WORK_PHONE, false)
                    .putBoolean(Forwarding.ENABLED, false);
            if (!prefs.contains(Forwarding.PACKAGES)) {
                Set<String> packages = prefs.getStringSet(
                        AutomationPrefs.WORK_FORWARD_NOTIFICATION_PACKAGES, null);
                if (packages != null) editor.putStringSet(Forwarding.PACKAGES,
                        new java.util.HashSet<>(packages));
            }
            if (!prefs.contains("vox_taildrop_receive")) {
                editor.putBoolean("vox_taildrop_receive", false);
            }
            if (!editor.commit()) throw new IllegalStateException("Migration settings not saved");
            store.meta("migration_v1", new JSONObject().put("version", 1)
                    .put("completedMs", System.currentTimeMillis()));
            return null;
        });
    }

    static void archive(Context context, ForwardStore store, String name) throws Exception {
        JSONObject values = new JSONObject();
        for (Map.Entry<String, ?> entry : AutomationPrefs.get(context).getAll().entrySet()) {
            String key = entry.getKey();
            if (!key.startsWith("work_forward_")
                    && !AutomationPrefs.ENABLED_DEVICE_WORK_PHONE.equals(key)) continue;
            Object value = entry.getValue();
            if (value instanceof Set) {
                JSONArray list = new JSONArray();
                for (Object item : (Set<?>) value) list.put(String.valueOf(item));
                values.put(key, list);
            } else values.put(key, value);
        }
        store.meta(name, new JSONObject().put("state", "retired")
                .put("reason", "SMS transport replaced; never replayed")
                .put("retiredMs", System.currentTimeMillis()).put("values", values));
    }
}

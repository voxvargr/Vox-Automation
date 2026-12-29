package dev.voxvargr.automation;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONObject;

/** Portable choices and nonportable ownership evidence use different preference keys. */
final class PixelLightStore {
    static final String CONFIG = "pixel_light_config_v1";
    static final String BRIGHTNESS_90_MIGRATED = "pixel_light_brightness_90_migrated_v1";
    static final String EXPANDED = AutomationPrefs.PIXEL_LIGHT_SECTION_EXPANDED;
    static final String ACCEPTED = "pixel_light_accepted_profile";
    static final String STOCK = "pixel_light_owned_stock";
    static final String BUDGET = "pixel_light_budget";
    static final String PROBE = "pixel_light_probe";
    private static final String STATUS = "pixel_light_status";
    private PixelLightStore() { }

    static synchronized JSONObject load(Context context) {
        try {
            SharedPreferences preferences = prefs(context);
            JSONObject stored = new JSONObject(preferences.getString(CONFIG, "{}"));
            JSONObject normalized = PixelLightConfig.normalize(stored);
            if (!preferences.getBoolean(BRIGHTNESS_90_MIGRATED, false)) {
                JSONObject migrated = PixelLightConfig.migrateBrightness90(stored);
                normalized = PixelLightConfig.normalize(migrated);
                if (!preferences.edit().putString(CONFIG, migrated.toString())
                        .putBoolean(BRIGHTNESS_90_MIGRATED, true).commit())
                    throw new IllegalStateException("Pixel light brightness upgrade could not be saved");
            }
            return normalized;
        } catch (Exception bad) {
            // Preserve malformed bytes and the absent marker so no failed upgrade can erase choices.
            setStatus(context, "Saved Pixel light settings could not be loaded. They were preserved; lighting is off.");
            return PixelLightConfig.defaults();
        }
    }
    static synchronized void save(Context context, JSONObject config) {
        String error = PixelLightConfig.validate(config);
        if (!error.isEmpty()) throw new IllegalArgumentException(error);
        if (!prefs(context).edit().putString(CONFIG, PixelLightConfig.normalize(config).toString())
                .putBoolean(BRIGHTNESS_90_MIGRATED, true).commit())
            throw new IllegalStateException("Pixel light settings could not be saved");
    }
    static boolean enabled(Context context) { return load(context).optBoolean("enabled"); }
    static SharedPreferences prefs(Context context) { return AutomationPrefs.get(context); }
    static String status(Context context) {
        return prefs(context).getString(STATUS, "Off. Check support to inspect the selected access method.");
    }
    static void setStatus(Context context, String value) {
        prefs(context).edit().putString(STATUS, value == null ? "Unavailable" : value).apply();
    }
    static JSONObject probe(Context context) { return object(context, PROBE); }
    static JSONObject object(Context context, String key) {
        try { return new JSONObject(prefs(context).getString(key, "{}")); }
        catch (Exception bad) { return new JSONObject(); }
    }
    static boolean put(Context context, String key, JSONObject value) {
        return prefs(context).edit().putString(key, value.toString()).commit();
    }
    static JSONObject portable(Context context) {
        JSONObject result = load(context);
        try { result.put("enabled", false).put("pauseUntil", 0L); }
        catch (Exception impossible) { throw new IllegalStateException(impossible); }
        return result;
    }
}

package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/** Bounded, device-independent settings validation shared by the UI, import and runtime. */
final class PixelLightConfig {
    static final int DEFAULT_BRIGHTNESS = 90;
    static final int AMBIENT_MAX_BRIGHTNESS = 90;
    static final String[] CATEGORIES = {"calls", "gemini", "camera", "microphone", "notifications",
            "low_battery", "dnd", "charging"};
    private static final String[] BOOLEANS = {"enabled", "screenOffOnly", "respectDnd", "pauseBatterySaver",
            "faceDownOnly", "pocket", "camera", "gemini", "microphone", "batteryDim", "announce"};
    private static final String[] LOOK_PATTERNS = {"defaultPattern", "cameraPattern", "microphonePattern"};
    private static final String[] LOOK_COLORS = {"defaultColor", "cameraColor", "microphoneColor", "geminiColor"};
    private static final Set<String> TOP_KEYS = new HashSet<>(Arrays.asList("enabled", "access", "brightness", "speed",
            "screenOffOnly", "respectDnd", "pauseBatterySaver", "minBattery", "faceDownOnly", "pocket", "cameraMode",
            "camera", "gemini", "microphone", "batteryDim", "notificationMode", "announce", "heartbeatSeconds",
            "alertSeconds", "autoDismissSeconds", "quiet", "pauseUntil", "priority", "apps", "rules", "calls", "battery",
            "dndIndicator", "defaultPattern", "defaultColorMode", "defaultColor", "cameraPattern", "cameraColor",
            "microphonePattern", "microphoneColor", "geminiPattern", "geminiColor", "pausedCategories",
            "splitPattern", "splitBrightness", "splitSpeed", "ambient"));
    private PixelLightConfig() { }

    static JSONObject defaults() {
        JSONObject result = new JSONObject();
        for (String key : BOOLEANS) put(result, key, false);
        for (String key : new String[]{"screenOffOnly", "respectDnd", "pauseBatterySaver", "batteryDim"}) put(result, key, true);
        put(result, "access", "root"); put(result, "brightness", DEFAULT_BRIGHTNESS); put(result, "speed", 1.0);
        put(result, "minBattery", 15); put(result, "cameraMode", "suppress_rear");
        put(result, "notificationMode", "newest"); put(result, "heartbeatSeconds", 6);
        put(result, "splitPattern", "breathe"); put(result, "splitBrightness", DEFAULT_BRIGHTNESS); put(result, "splitSpeed", 1.0);
        put(result, "alertSeconds", 10); put(result, "autoDismissSeconds", 7_200);
        put(result, "pauseUntil", 0L); put(result, "quiet", quietDefaults());
        put(result, "priority", array("notifications", "low_battery", "dnd", "charging"));
        put(result, "pausedCategories", new JSONArray()); put(result, "apps", new JSONObject());
        put(result, "rules", new JSONArray());
        put(result, "defaultPattern", "pulse"); put(result, "defaultColorMode", "icon"); put(result, "defaultColor", 0x80bfff);
        put(result, "cameraPattern", "breathe"); put(result, "cameraColor", 0x33cc66);
        put(result, "microphonePattern", "breathe"); put(result, "microphoneColor", 0xffaa33);
        put(result, "geminiPattern", ""); put(result, "geminiColor", 0x80bfff);
        JSONObject calls = new JSONObject(); put(calls, "enabled", true); put(calls, "pattern", "pulse");
        put(calls, "color", 0x66ccff);
        put(calls, "savedPattern", "pulse"); put(calls, "savedColor", 0x66ccff);
        put(calls, "unknownPattern", "pulse"); put(calls, "unknownColor", 0x66ccff);
        put(result, "calls", calls);
        JSONObject battery = new JSONObject(); put(battery, "mode", "off"); put(battery, "pattern", "fill");
        put(battery, "display", "gauge");
        put(battery, "fullTimeoutSeconds", 60); put(battery, "lowEnabled", false); put(battery, "lowThreshold", 20);
        put(result, "battery", battery);
        JSONObject dnd = new JSONObject(); put(dnd, "enabled", false); put(dnd, "pattern", "dnd_minus");
        put(dnd, "color", 0x9966cc); put(dnd, "durationSeconds", 0); put(dnd, "sweeps", false);
        put(result, "dndIndicator", dnd);
        JSONObject ambient = new JSONObject(); put(ambient, "enabled", false); put(ambient, "pattern", "solid");
        put(ambient, "color", 0x80bfff); put(ambient, "brightness", DEFAULT_BRIGHTNESS); put(ambient, "speed", 1.0);
        put(ambient, "colorMode", "custom"); put(ambient, "screenOffOnly", false);
        put(ambient, "respectQuiet", true); put(ambient, "respectDnd", false); put(result, "ambient", ambient);
        return result;
    }

    static JSONObject quietDefaults() {
        JSONObject quiet = new JSONObject(); put(quiet, "enabled", false);
        JSONArray days = new JSONArray(); for (int day = 1; day <= 7; day++) days.put(day);
        put(quiet, "days", days); put(quiet, "start", "22:00"); put(quiet, "end", "07:00");
        return quiet;
    }

    /** Unknown fields are removed; recognized malformed fields are rejected rather than silently enabled. */
    static JSONObject normalize(JSONObject input) {
        if (input == null) return defaults();
        String error = validate(input);
        if (!error.isEmpty()) throw new IllegalArgumentException(error);
        JSONObject out = defaults();
        for (Iterator<String> it = input.keys(); it.hasNext(); ) {
            String key = it.next(); if (TOP_KEYS.contains(key)) put(out, key, copy(input.opt(key)));
        }
        for (String key : new String[]{"quiet", "calls", "battery", "dndIndicator", "ambient"}) {
            JSONObject base = defaults().optJSONObject(key);
            JSONObject raw = input.optJSONObject(key);
            mergeKnown(base, raw);
            if (("calls".equals(key) || "dndIndicator".equals(key)) && raw != null) {
                JSONObject look = normalizeLook(raw);
                for (Iterator<String> it = look.keys(); it.hasNext(); ) {
                    String field = it.next(); put(base, field, copy(look.opt(field)));
                }
            }
            if ("calls".equals(key) && raw != null) {
                for (String prefix : new String[]{"saved", "unknown"}) {
                    if (!raw.has(prefix + "Pattern")) put(base, prefix + "Pattern", base.optString("pattern"));
                    if (!raw.has(prefix + "Color")) put(base, prefix + "Color", base.optInt("color"));
                }
            }
            put(out, key, base);
        }
        JSONObject apps = new JSONObject(); JSONObject rawApps = input.optJSONObject("apps");
        if (rawApps != null) for (Iterator<String> it = rawApps.keys(); it.hasNext(); ) {
            String pkg = it.next(); JSONObject app = normalizeLook(rawApps.optJSONObject(pkg));
            if (!app.has("enabled")) put(app, "enabled", true);
            put(apps, pkg, app);
        }
        put(out, "apps", apps);
        JSONArray rules = new JSONArray(); JSONArray rawRules = input.optJSONArray("rules");
        if (rawRules != null) for (int i = 0; i < rawRules.length(); i++) {
            JSONObject raw = rawRules.optJSONObject(i); JSONObject rule = normalizeLook(raw);
            for (String key : new String[]{"id", "kind", "pkg", "userId", "identity", "match", "operator", "value"})
                if (raw.has(key)) put(rule, key, copy(raw.opt(key)));
            if (!rule.has("enabled")) put(rule, "enabled", true);
            put(rules, i, rule);
        }
        put(out, "rules", rules);
        for (String key : LOOK_COLORS) put(out, key, out.optInt(key) & 0xffffff);
        String mode = out.optString("notificationMode");
        if ("per_app".equals(mode)) put(out, "notificationMode", "cycle");
        if ("per_led".equals(mode) || "one_per_app".equals(mode)) put(out, "notificationMode", "one_led");
        return out;
    }

    /** One-time local upgrade; validate before changing anything and retain all other raw fields. */
    static JSONObject migrateBrightness90(JSONObject input) {
        String error = validate(input);
        if (!error.isEmpty()) throw new IllegalArgumentException(error);
        JSONObject migrated = (JSONObject) copy(input);
        put(migrated, "brightness", DEFAULT_BRIGHTNESS);
        put(migrated, "splitBrightness", DEFAULT_BRIGHTNESS);
        JSONObject ambient = migrated.optJSONObject("ambient");
        if (ambient == null) { ambient = new JSONObject(); put(migrated, "ambient", ambient); }
        put(ambient, "brightness", DEFAULT_BRIGHTNESS);
        JSONObject apps = migrated.optJSONObject("apps");
        if (apps != null) for (Iterator<String> it = apps.keys(); it.hasNext(); )
            migrateLookBrightness(apps.optJSONObject(it.next()));
        JSONArray rules = migrated.optJSONArray("rules");
        if (rules != null) for (int i = 0; i < rules.length(); i++) migrateLookBrightness(rules.optJSONObject(i));
        migrateLookBrightness(migrated.optJSONObject("calls"));
        migrateLookBrightness(migrated.optJSONObject("dndIndicator"));
        return migrated;
    }

    private static void migrateLookBrightness(JSONObject look) {
        if (look != null && look.has("brightness")) put(look, "brightness", DEFAULT_BRIGHTNESS);
    }

    static String validate(JSONObject input) {
        if (input == null) return "Light settings are missing";
        try {
            for (String key : BOOLEANS) bool(input, key);
            option(input, "access", "root", "shizuku"); integer(input, "brightness", 0, 100);
            number(input, "speed", 0.25, 4); integer(input, "minBattery", 0, 95);
            option(input, "cameraMode", "suppress_rear", "suppress_all", "ignore", "indicator");
            option(input, "notificationMode", "newest", "cycle", "split", "one_led", "per_led", "per_app", "one_per_app");
            option(input, "splitPattern", "solid", "breathe", "spotlight", "rotate");
            integer(input, "splitBrightness", 0, 100); number(input, "splitSpeed", 0.25, 4);
            option(input, "defaultColorMode", "icon", "wallpaper", "custom", "rainbow");
            integer(input, "heartbeatSeconds", 2, 60); integer(input, "alertSeconds", 1, 60);
            integer(input, "autoDismissSeconds", 0, 7_200); integer(input, "pauseUntil", 0, Long.MAX_VALUE);
            for (String key : LOOK_PATTERNS) pattern(input, key);
            for (String key : LOOK_COLORS) color(input, key);
            if (input.has("geminiPattern") && !input.optString("geminiPattern").isEmpty()) pattern(input, "geminiPattern");
            if (input.has("quiet")) quiet(object(input, "quiet"));
            if (input.has("priority")) {
                JSONArray priority = array(input, "priority", 4); Set<String> seen = new HashSet<>();
                for (int i = 0; i < priority.length(); i++) {
                    Object value = priority.opt(i);
                    if (!(value instanceof String) || !Arrays.asList("notifications", "low_battery", "dnd", "charging").contains(value)
                            || !seen.add((String) value)) bad("priority", "must contain unique lower-priority categories");
                }
                if (priority.length() != 4) bad("priority", "must include all four lower-priority categories");
            }
            if (input.has("pausedCategories")) {
                JSONArray paused = array(input, "pausedCategories", 8); Set<String> seen = new HashSet<>();
                for (int i = 0; i < paused.length(); i++) {
                    Object value = paused.opt(i);
                    if (!(value instanceof String) || !Arrays.asList(CATEGORIES).contains(value) || !seen.add((String) value))
                        bad("pausedCategories", "contains an invalid or duplicate category");
                }
            }
            if (input.has("apps")) {
                JSONObject apps = object(input, "apps"); if (apps.length() > 300) bad("apps", "has too many apps");
                for (Iterator<String> it = apps.keys(); it.hasNext(); ) {
                    String pkg = it.next(); if (!pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")) bad("apps", "contains an invalid package");
                    look(object(apps, pkg));
                }
            }
            if (input.has("rules")) {
                JSONArray rules = array(input, "rules", 200); Set<String> ids = new HashSet<>();
                for (int i = 0; i < rules.length(); i++) {
                    JSONObject rule = rules.optJSONObject(i); if (rule == null) bad("rules", "contains a non-object rule");
                    look(rule); text(rule, "id", 80); text(rule, "pkg", 200); text(rule, "identity", 1_024);
                    text(rule, "value", 500); integer(rule, "userId", 0, 100_000);
                    option(rule, "kind", "text", "person", "contact", "favourite", "call_default");
                    option(rule, "match", "title", "text"); option(rule, "operator", "exact", "contains");
                    String id = rule.optString("id"); if (id.isEmpty() || !ids.add(id)) bad("rules", "needs unique nonempty IDs");
                    String kind = rule.optString("kind"); if (kind.isEmpty()) bad("rules", "needs a rule kind");
                    if (("person".equals(kind) || "contact".equals(kind)) && rule.optString("identity").isEmpty()) bad("rules", "needs an exact identity");
                    if ("person".equals(kind) && (rule.optString("pkg").isEmpty() || !rule.has("userId"))) bad("rules", "person rules need package and profile");
                    if ("contact".equals(kind) && !rule.has("userId")) bad("rules", "contact rules need an explicit profile");
                    if ("text".equals(kind) && rule.optString("value").isEmpty()) bad("rules", "needs nonempty text to match");
                }
            }
            if (input.has("calls")) {
                JSONObject calls = object(input, "calls"); look(calls);
                for (String prefix : new String[]{"saved", "unknown"}) {
                    pattern(calls, prefix + "Pattern"); color(calls, prefix + "Color");
                }
            }
            if (input.has("battery")) {
                JSONObject battery = object(input, "battery"); option(battery, "mode", "off", "plug", "charging");
                option(battery, "display", "gauge", "gradient");
                pattern(battery, "pattern"); integer(battery, "fullTimeoutSeconds", 0, 1_800);
                bool(battery, "lowEnabled"); integer(battery, "lowThreshold", 1, 50);
            }
            if (input.has("dndIndicator")) {
                JSONObject dnd = object(input, "dndIndicator"); look(dnd); bool(dnd, "sweeps");
                integer(dnd, "durationSeconds", 0, 300);
            }
            if (input.has("ambient")) {
                JSONObject ambient = object(input, "ambient");
                for (String key : new String[]{"enabled", "screenOffOnly", "respectQuiet", "respectDnd"}) bool(ambient, key);
                pattern(ambient, "pattern"); color(ambient, "color");
                integer(ambient, "brightness", 0, AMBIENT_MAX_BRIGHTNESS); number(ambient, "speed", 0.25, 4);
                option(ambient, "colorMode", "custom", "rainbow");
            }
            return "";
        } catch (IllegalArgumentException invalid) { return invalid.getMessage(); }
    }

    private static JSONObject normalizeLook(JSONObject source) {
        JSONObject result = new JSONObject();
        for (String key : new String[]{"enabled", "off", "pattern", "color", "colorMode", "brightness", "speed",
                "announce", "respectQuiet", "respectDnd", "faceDownOnly", "quiet"}) if (source.has(key)) put(result, key, copy(source.opt(key)));
        if (result.has("color")) put(result, "color", result.optInt("color") & 0xffffff);
        if (result.has("quiet")) { JSONObject base = quietDefaults(); mergeKnown(base, result.optJSONObject("quiet")); put(result, "quiet", base); }
        return result;
    }

    private static void look(JSONObject value) {
        for (String key : new String[]{"enabled", "off", "announce", "respectQuiet", "respectDnd", "faceDownOnly"}) bool(value, key);
        pattern(value, "pattern"); color(value, "color"); integer(value, "brightness", 0, 100); number(value, "speed", 0.25, 4);
        option(value, "colorMode", "icon", "wallpaper", "custom", "rainbow");
        if (value.has("quiet")) quiet(object(value, "quiet"));
    }

    private static void quiet(JSONObject q) {
        bool(q, "enabled");
        for (String key : new String[]{"start", "end"}) if (q.has(key)) {
            Object raw = q.opt(key);
            if (!(raw instanceof String) || !((String) raw).matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")) bad(key, "must be HH:mm");
        }
        if (q.optBoolean("enabled") && q.optString("start", "22:00").equals(q.optString("end", "07:00"))) bad("quiet", "start and end must differ");
        if (q.has("days")) {
            JSONArray days = array(q, "days", 7); Set<Integer> seen = new HashSet<>();
            for (int i = 0; i < days.length(); i++) {
                Object value = days.opt(i);
                if (!(value instanceof Number) || ((Number) value).doubleValue() != ((Number) value).intValue()
                        || ((Number) value).intValue() < 1 || ((Number) value).intValue() > 7 || !seen.add(((Number) value).intValue()))
                    bad("days", "must contain unique ISO weekdays 1 through 7");
            }
            if (q.optBoolean("enabled") && days.length() == 0) bad("days", "choose at least one quiet day");
        }
    }

    private static void mergeKnown(JSONObject base, JSONObject source) {
        if (source == null) return;
        Set<String> keys = new HashSet<>(); for (Iterator<String> it = base.keys(); it.hasNext(); ) keys.add(it.next());
        for (String key : keys) if (source.has(key)) put(base, key, copy(source.opt(key)));
    }

    private static JSONObject object(JSONObject source, String key) {
        JSONObject value = source.optJSONObject(key); if (value == null) bad(key, "must be an object"); return value;
    }
    private static JSONArray array(JSONObject source, String key, int max) {
        JSONArray value = source.optJSONArray(key); if (value == null || value.length() > max) bad(key, "must be a bounded array"); return value;
    }
    private static void bool(JSONObject source, String key) { if (source.has(key) && !(source.opt(key) instanceof Boolean)) bad(key, "must be true or false"); }
    private static void text(JSONObject source, String key, int max) {
        if (source.has(key) && (!(source.opt(key) instanceof String) || source.optString(key).length() > max)) bad(key, "must be bounded text");
    }
    private static void number(JSONObject source, String key, double min, double max) {
        if (!source.has(key)) return; Object value = source.opt(key);
        if (!(value instanceof Number) || !Double.isFinite(((Number) value).doubleValue())
                || ((Number) value).doubleValue() < min || ((Number) value).doubleValue() > max) bad(key, "is outside its allowed range");
    }
    private static void integer(JSONObject source, String key, long min, long max) {
        number(source, key, min, max);
        if (source.has(key) && ((Number) source.opt(key)).doubleValue() != ((Number) source.opt(key)).longValue()) bad(key, "must be a whole number");
    }
    private static void color(JSONObject source, String key) { integer(source, key, Integer.MIN_VALUE, 0xffffffffL); }
    private static void pattern(JSONObject source, String key) {
        if (source.has(key) && (!(source.opt(key) instanceof String) || !PixelLightEffects.contains(source.optString(key)))) bad(key, "is an unknown pattern");
    }
    private static void option(JSONObject source, String key, String... choices) {
        if (source.has(key) && (!(source.opt(key) instanceof String) || !Arrays.asList(choices).contains(source.optString(key)))) bad(key, "has an unknown value");
    }
    private static void bad(String key, String message) { throw new IllegalArgumentException(key + " " + message); }
    private static Object copy(Object value) {
        try {
            if (value instanceof JSONObject) return new JSONObject(value.toString());
            if (value instanceof JSONArray) return new JSONArray(value.toString());
            return value;
        } catch (Exception invalid) { throw new IllegalArgumentException(invalid); }
    }
    private static JSONArray array(String... values) { JSONArray a = new JSONArray(); for (String v : values) a.put(v); return a; }
    private static void put(JSONArray array, int index, Object value) { try { array.put(index, value); } catch (Exception e) { throw new IllegalArgumentException(e); } }
    private static void put(JSONObject object, String key, Object value) { try { object.put(key, value); } catch (Exception e) { throw new IllegalArgumentException(e); } }
}

package dev.voxvargr.automation;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/** Versioned semantic backup of the explicitly supported AOSP configuration shape. */
final class BrightnessConfigurationCodec {
    private static final Set<String> FIELDS = new HashSet<>(Arrays.asList("mLux", "mNits",
            "mCorrectionsByPackageName", "mCorrectionsByCategory", "mDescription",
            "mShouldCollectColorSamples", "mShortTermModelTimeout",
            "mShortTermModelLowerLuxMultiplier", "mShortTermModelUpperLuxMultiplier"));
    private static final Set<String> KEYS = new HashSet<>(Arrays.asList("codecVersion", "lux", "nits",
            "description", "collectColor", "modelTimeout", "lowerLuxMultiplier",
            "upperLuxMultiplier", "packageCorrections", "categoryCorrections"));
    private BrightnessConfigurationCodec() { }

    static JSONObject capture(Object config) throws Exception {
        requireShape(config.getClass(), FIELDS);
        JSONObject out = new JSONObject().put("codecVersion", 1)
                .put("lux", floats((float[]) field(config, "mLux")))
                .put("nits", floats((float[]) field(config, "mNits")))
                .put("description", nullable(field(config, "mDescription")))
                .put("collectColor", field(config, "mShouldCollectColorSamples"))
                .put("modelTimeout", field(config, "mShortTermModelTimeout"))
                .put("lowerLuxMultiplier", Float.toString((Float) field(config, "mShortTermModelLowerLuxMultiplier")))
                .put("upperLuxMultiplier", Float.toString((Float) field(config, "mShortTermModelUpperLuxMultiplier")))
                .put("packageCorrections", corrections((Map<?, ?>) field(config, "mCorrectionsByPackageName")))
                .put("categoryCorrections", corrections((Map<?, ?>) field(config, "mCorrectionsByCategory")));
        Object rebuilt = rebuild(out);
        if (!config.equals(rebuilt)) throw new IllegalStateException("Complete neutral metadata round trip failed");
        return out;
    }

    static Object rebuild(JSONObject data) throws Exception {
        Set<String> keys = new HashSet<>();
        Iterator<String> it = data.keys(); while (it.hasNext()) keys.add(it.next());
        if (!keys.equals(KEYS) || data.getInt("codecVersion") != 1)
            throw new IllegalArgumentException("Unsupported configuration schema");
        float[] lux = array(data.getJSONArray("lux")), nits = array(data.getJSONArray("nits"));
        validate(lux, nits);
        Class<?> type = Class.forName("android.hardware.display.BrightnessConfiguration");
        requireShape(type, FIELDS);
        Class<?> builder = Class.forName(type.getName() + "$Builder");
        Object b = builder.getConstructor(float[].class, float[].class).newInstance(lux, nits);
        Object desc = data.isNull("description") ? null : data.getString("description");
        if (desc != null && ((String) desc).length() > 1024) throw new IllegalArgumentException("Description too large");
        builder.getMethod("setDescription", String.class).invoke(b, desc);
        builder.getMethod("setShouldCollectColorSamples", boolean.class).invoke(b, data.getBoolean("collectColor"));
        builder.getMethod("setShortTermModelTimeoutMillis", long.class).invoke(b, data.getLong("modelTimeout"));
        builder.getMethod("setShortTermModelLowerLuxMultiplier", float.class).invoke(b, multiplier(data.getString("lowerLuxMultiplier")));
        builder.getMethod("setShortTermModelUpperLuxMultiplier", float.class).invoke(b, multiplier(data.getString("upperLuxMultiplier")));
        Class<?> correction = Class.forName("android.hardware.display.BrightnessCorrection");
        for (String collection : new String[]{"packageCorrections", "categoryCorrections"}) {
            JSONObject entries = data.getJSONObject(collection);
            if (entries.length() > 100) throw new IllegalArgumentException("Correction limit exceeded");
            Iterator<String> names = entries.keys();
            while (names.hasNext()) {
                String key = names.next();
                if (key.length() > 512) throw new IllegalArgumentException("Correction key too large");
                JSONObject value = entries.getJSONObject(key);
                float scale = finite(value.getDouble("scale")), translate = finite(value.getDouble("translate"));
                Object c = correction.getMethod("createScaleAndTranslateLog", float.class, float.class)
                        .invoke(null, scale, translate);
                if (collection.equals("packageCorrections")) {
                    builder.getMethod("addCorrectionByPackageName", String.class, correction).invoke(b, key, c);
                } else builder.getMethod("addCorrectionByCategory", int.class, correction).invoke(b, Integer.parseInt(key), c);
            }
        }
        return builder.getMethod("build").invoke(b);
    }

    private static float multiplier(String s) {
        float f = Float.parseFloat(s);
        if (Float.isInfinite(f) || (!Float.isNaN(f) && f < 0)) throw new IllegalArgumentException("Invalid multiplier");
        return f;
    }

    private static JSONObject corrections(Map<?, ?> entries) throws Exception {
        if (entries.size() > 100) throw new IllegalArgumentException("Correction limit exceeded");
        JSONObject out = new JSONObject();
        for (Map.Entry<?, ?> entry : entries.entrySet()) {
            Object c = entry.getValue();
            requireShape(c.getClass(), Collections.singleton("mImplementation"));
            Object impl = field(c, "mImplementation");
            if (!impl.getClass().getName().equals("android.hardware.display.BrightnessCorrection$ScaleAndTranslateLog"))
                throw new IllegalArgumentException("Unknown native correction implementation");
            requireShape(impl.getClass(), new HashSet<>(Arrays.asList("mScale", "mTranslate")));
            out.put(String.valueOf(entry.getKey()), new JSONObject()
                    .put("scale", field(impl, "mScale")).put("translate", field(impl, "mTranslate")));
        }
        return out;
    }

    static Object field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(o);
    }

    static void requireShape(Class<?> type, Set<String> expected) {
        Set<String> actual = new HashSet<>();
        for (Field f : type.getDeclaredFields()) if (!Modifier.isStatic(f.getModifiers()) && !f.isSynthetic()) actual.add(f.getName());
        if (!expected.equals(actual)) throw new IllegalArgumentException("Unsupported native metadata fields in " + type.getSimpleName());
    }

    static String fingerprint(JSONObject configuration) throws Exception {
        byte[] bytes = MessageDigest.getInstance("SHA-256").digest(canonical(configuration).getBytes(StandardCharsets.UTF_8));
        StringBuilder s = new StringBuilder(); for (byte b : bytes) s.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return s.toString();
    }

    static String canonical(Object value) throws Exception {
        if (value == null || value == JSONObject.NULL) return "null";
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value; ArrayList<String> keys = new ArrayList<>();
            Iterator<String> it = object.keys(); while (it.hasNext()) keys.add(it.next()); Collections.sort(keys);
            StringBuilder s = new StringBuilder("{");
            for (String key : keys) { if (s.length() > 1) s.append(','); s.append(JSONObject.quote(key)).append(':').append(canonical(object.get(key))); }
            return s.append('}').toString();
        }
        if (value instanceof JSONArray) {
            JSONArray a = (JSONArray) value; StringBuilder s = new StringBuilder("[");
            for (int i = 0; i < a.length(); i++) { if (i != 0) s.append(','); s.append(canonical(a.get(i))); }
            return s.append(']').toString();
        }
        if (value instanceof Number) return JSONObject.numberToString((Number) value);
        if (value instanceof Boolean) return value.toString();
        return JSONObject.quote(value.toString());
    }

    static JSONArray floats(float[] values) throws Exception {
        JSONArray a = new JSONArray(); for (float f : values) { if (!Float.isFinite(f)) throw new IllegalArgumentException("Nonfinite curve"); a.put((double) f); } return a;
    }
    static float[] array(JSONArray values) throws Exception {
        if (values.length() < 1 || values.length() > 2048) throw new IllegalArgumentException("Curve point limit");
        float[] a = new float[values.length()]; for (int i = 0; i < a.length; i++) a[i] = finite(values.getDouble(i)); return a;
    }
    private static float finite(double d) { float f = (float) d; if (!Double.isFinite(d) || !Float.isFinite(f)) throw new IllegalArgumentException("Nonfinite number"); return f; }
    static void validate(float[] x, float[] y) {
        if (x.length < 1 || x.length != y.length || x[0] != 0) throw new IllegalArgumentException("Invalid curve shape");
        for (int i = 0; i < x.length; i++) if (!Float.isFinite(x[i]) || !Float.isFinite(y[i]) || x[i] < 0 || y[i] < 0
                || (i > 0 && (x[i] <= x[i - 1] || y[i] < y[i - 1]))) throw new IllegalArgumentException("Invalid curve values");
    }
    private static Object nullable(Object o) { return o == null ? JSONObject.NULL : o; }
}

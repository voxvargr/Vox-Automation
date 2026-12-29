package dev.voxvargr.automation;

import android.content.Context;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

/** One bounded, durable, installation-local journal. Never part of portable settings. */
final class BrightnessPreferenceRepository implements BrightnessPreferenceCoordinator.Store {
    static final int MAX_BYTES = 2 * 1024 * 1024;
    private final AtomicFile file;

    BrightnessPreferenceRepository(Context context) {
        file = new AtomicFile(new File(context.getApplicationContext().getNoBackupFilesDir(),
                "brightness-preference-v1.json"));
    }

    @Override public JSONObject load() throws Exception {
        if (!file.getBaseFile().exists()
                && !new File(file.getBaseFile().getPath() + ".bak").exists()) return freshState();
        try (FileInputStream input = file.openRead();
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] block = new byte[8192];
            int count;
            while ((count = input.read(block)) != -1) {
                if (bytes.size() + count > MAX_BYTES) throw new IllegalStateException("Brightness journal is too large");
                bytes.write(block, 0, count);
            }
            return decode(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    @Override public void save(JSONObject state) throws Exception {
        byte[] bytes = encode(state).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IllegalStateException("Brightness journal is full; preserved for recovery");
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            output.write(bytes);
            file.finishWrite(output);
        } catch (Exception failure) {
            if (output != null) file.failWrite(output);
            throw failure;
        }
    }

    static String encode(JSONObject state) throws Exception {
        validateState(state);
        return new JSONObject().put("schemaVersion", 1).put("state", state)
                .put("integrity", hash(canonical(state))).toString();
    }

    static JSONObject decode(String encoded) throws Exception {
        if (encoded == null || encoded.length() > MAX_BYTES) throw new IllegalStateException("Invalid brightness journal");
        JSONObject envelope = new JSONObject(encoded);
        if (envelope.getInt("schemaVersion") != 1) throw new IllegalStateException("Unsupported brightness journal version");
        JSONObject state = envelope.getJSONObject("state");
        if (!hash(canonical(state)).equals(envelope.getString("integrity"))) {
            throw new IllegalStateException("Brightness journal integrity check failed; no system changes allowed");
        }
        validateState(state);
        return state;
    }

    static JSONObject freshState() throws Exception {
        return new JSONObject().put("schemaVersion", 1)
                .put("appInstallationId", UUID.randomUUID().toString())
                .put("enabled", false).put("linked", true).put("weight", 0)
                .put("perDisplayWeights", new JSONObject()).put("records", new JSONObject())
                .put("physicalAdapterProofs", new JSONObject())
                .put("history", new JSONArray()).put("displays", new JSONArray())
                .put("lastStatus", "Disabled; Neutral").put("lastStatusCode", "READABLE")
                .put("transaction", JSONObject.NULL);
    }

    static void validateState(JSONObject state) throws Exception {
        if (state.getInt("schemaVersion") != 1
                || !state.getString("appInstallationId").matches("[a-f0-9-]{36}")) {
            throw new IllegalStateException("Invalid brightness journal identity");
        }
        state.getBoolean("enabled");
        state.getBoolean("linked");
        checkWeight(state.getInt("weight"));
        JSONObject weights = state.getJSONObject("perDisplayWeights");
        if (weights.length() > 16) throw new IllegalStateException("Too many internal displays");
        Iterator<String> weightKeys = weights.keys();
        while (weightKeys.hasNext()) checkWeight(weights.getInt(weightKeys.next()));
        if (state.has("physicalAdapterProofs")) {
            JSONObject proofs = state.getJSONObject("physicalAdapterProofs");
            if (proofs.length() > 16) throw new IllegalStateException("Too many physical display adapter proofs");
            Iterator<String> proofKeys = proofs.keys();
            while (proofKeys.hasNext()) {
                String key = proofKeys.next();
                JSONObject proof = proofs.getJSONObject(key);
                validatePhysicalAdapterProof(proof);
                if (!key.equals(recordKey(proof.getLong("userSerial"), proof.getString("displayId"))))
                    throw new IllegalStateException("Physical display adapter proof identity mismatch");
            }
        }
        JSONObject records = state.getJSONObject("records");
        if (records.length() > 32 || state.getJSONArray("history").length() > 32
                || state.getJSONArray("displays").length() > 16) {
            throw new IllegalStateException("Brightness snapshot limit exceeded");
        }
        Iterator<String> keys = records.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            JSONObject record = records.getJSONObject(key);
            if (!key.equals(recordKey(record.getLong("userSerial"), record.getString("physicalDisplayUniqueId")))) {
                throw new IllegalStateException("Brightness snapshot identity mismatch");
            }
            if (!record.getString("appInstallationId").equals(state.getString("appInstallationId"))) {
                throw new IllegalStateException("Brightness snapshot belongs to another installation");
            }
            record.getInt("userId");
            record.getString("buildFingerprint");
            record.getString("adapterVersion");
            record.getLong("captureTime");
            record.getBoolean("managed");
            checkWeight(record.getInt("requestedWeight"));
            String provenance = record.getString("originalOverrideProvenance");
            if (!("DEFAULT".equals(provenance) || "PER_DISPLAY_OVERRIDE".equals(provenance)
                    || "GLOBAL_FALLBACK".equals(provenance) || "UNKNOWN".equals(provenance))) {
                throw new IllegalStateException("Invalid original brightness provenance");
            }
            JSONObject baseline = record.getJSONObject("unweightedBaseline");
            new CurveWeightEngine.Curve(floats(baseline.getJSONArray("lux")), floats(baseline.getJSONArray("nits")));
            if (!BrightnessConfigurationCodec.fingerprint(baseline)
                    .equals(record.getString("baselineIntegrityFingerprint"))) {
                throw new IllegalStateException("Corrupted unweighted baseline");
            }
            if (!BrightnessConfigurationCodec.fingerprint(record.getJSONObject("originalCompleteConfiguration"))
                    .equals(record.getString("originalFingerprint"))) {
                throw new IllegalStateException("Corrupted original brightness snapshot");
            }
        }
        if (!state.isNull("transaction")) {
            JSONObject transaction = state.getJSONObject("transaction");
            transaction.getString("id");
            JSONArray targets = transaction.getJSONArray("targets");
            if (targets.length() > 16) throw new IllegalStateException("Invalid brightness transaction");
            for (int i = 0; i < targets.length(); i++) {
                JSONObject target = targets.getJSONObject(i);
                if (!records.has(target.getString("recordKey"))) throw new IllegalStateException("Missing transaction snapshot");
                JSONObject before = target.getJSONObject("before");
                if (!BrightnessConfigurationCodec.fingerprint(before.getJSONObject("configuration"))
                        .equals(before.getString("fingerprint"))) throw new IllegalStateException("Corrupted before-write snapshot");
                if (!"DEFAULT".equals(target.getString("targetProvenance"))
                        && !BrightnessConfigurationCodec.fingerprint(target.getJSONObject("candidate"))
                        .equals(target.getString("candidateFingerprint"))) throw new IllegalStateException("Corrupted prepared candidate");
            }
        }
    }

    static void checkWeight(int value) {
        if (value < -100 || value > 100) throw new IllegalArgumentException("Preference weight must be -100 to +100");
    }

    static void validatePhysicalAdapterProof(JSONObject proof) throws Exception {
        java.util.Set<String> expected = new java.util.HashSet<>(java.util.Arrays.asList(
                "buildFingerprint", "adapterVersion", "userId", "userSerial", "displayId",
                "mapperMatched", "configurationFingerprint"));
        java.util.Set<String> actual = new java.util.HashSet<>();
        Iterator<String> keys = proof.keys();
        while (keys.hasNext()) actual.add(keys.next());
        if (!expected.equals(actual) || !Boolean.TRUE.equals(proof.get("mapperMatched"))
                || !proofInteger(proof.get("userId")) || !proofInteger(proof.get("userSerial"))
                || proof.getString("displayId").isEmpty() || proof.getString("displayId").length() > 256
                || proof.getString("buildFingerprint").isEmpty() || proof.getString("buildFingerprint").length() > 512
                || proof.getString("adapterVersion").isEmpty() || proof.getString("adapterVersion").length() > 128
                || !proof.getString("configurationFingerprint").matches("[a-f0-9]{64}"))
            throw new IllegalStateException("Invalid physical display adapter proof");
    }

    private static boolean proofInteger(Object value) {
        if (!(value instanceof Number)) return false;
        Number number = (Number) value;
        long integer = number.longValue();
        return integer >= 0 && integer <= Integer.MAX_VALUE && number.doubleValue() == integer;
    }

    static String recordKey(long serial, String display) throws Exception {
        if (serial < 0 || display.isEmpty() || display.length() > 256) throw new IllegalArgumentException("Invalid display/user identity");
        return hash(serial + "\n" + display);
    }

    static float[] floats(JSONArray array) throws Exception {
        if (array.length() < 1 || array.length() > 4096) throw new IllegalArgumentException("Invalid brightness curve size");
        float[] values = new float[array.length()];
        for (int i = 0; i < values.length; i++) {
            double value = array.getDouble(i);
            if (Double.isNaN(value) || Double.isInfinite(value) || Math.abs(value) > Float.MAX_VALUE) {
                throw new IllegalArgumentException("Invalid brightness curve value");
            }
            values[i] = (float) value;
        }
        return values;
    }

    static JSONObject copy(JSONObject value) throws Exception { return new JSONObject(value.toString()); }

    static String hash(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(64);
        for (byte b : digest) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return hex.toString();
    }

    static String canonical(Object value) throws Exception {
        if (value == null || value == JSONObject.NULL) return "null";
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            List<String> keys = new ArrayList<>();
            Iterator<String> iterator = object.keys();
            while (iterator.hasNext()) keys.add(iterator.next());
            Collections.sort(keys);
            StringBuilder result = new StringBuilder("{");
            for (String key : keys) {
                if (result.length() > 1) result.append(',');
                result.append(JSONObject.quote(key)).append(':').append(canonical(object.get(key)));
            }
            return result.append('}').toString();
        }
        if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            StringBuilder result = new StringBuilder("[");
            for (int i = 0; i < array.length(); i++) {
                if (i != 0) result.append(',');
                result.append(canonical(array.get(i)));
            }
            return result.append(']').toString();
        }
        if (value instanceof Number) return JSONObject.numberToString((Number) value);
        if (value instanceof Boolean) return value.toString();
        if (value instanceof String) return JSONObject.quote((String) value);
        throw new IllegalArgumentException("Unsupported journal value");
    }
}

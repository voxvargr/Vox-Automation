package vox.brightness;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only, one-request Android root capability probe.
 *
 * This file has no Android compile-time dependencies. It must be DEX-compiled
 * before app_process can execute it on Android; a host .class file is not a
 * deployable Android helper. Keep this entry point when enabling R8.
 *
 * No settings, permissions, display configuration, files, or system properties
 * are written. API presence and successful configuration reads are diagnostics,
 * not proof that applying a brightness policy is supported or reversible.
 */
public final class AndroidBrightnessProbe {
    private static final int MAX_DISPLAYS = 128;
    private static final int MAX_CURVE_POINTS = 8192;
    private static final int MAX_TOTAL_CURVE_POINTS = 8192;
    private static final int MAX_JSON_CHARACTERS = 1024 * 1024;
    private static final int TYPE_INTERNAL = 1;
    private static final String DISPLAY_INTERFACE =
            "android.hardware.display.IDisplayManager";

    private AndroidBrightnessProbe() { }

    public static void main(String[] args) {
        ProbeResult result = collect(args);
        String output;
        try {
            output = toJson(result.document);
        } catch (Throwable failure) {
            output = "{\"schemaVersion\":1,\"readOnly\":true,\"ok\":false,"
                    + "\"status\":\"OUTPUT_ERROR\","
                    + "\"mutationReadiness\":\"NOT_ESTABLISHED\"}";
            result = new ProbeResult(result.document, 2);
        }
        System.out.println(output);
        System.out.flush();
        if (result.exitCode != 0) {
            System.exit(result.exitCode);
        }
    }

    static ProbeResult collect(String[] args) {
        Map<String, Object> report = object();
        report.put("schemaVersion", 1);
        report.put("tool", "vox.native-brightness-probe");
        report.put("readOnly", true);
        report.put("ok", false);
        report.put("mutationReadiness", "NOT_ESTABLISHED");
        report.put("autoBrightnessWeightSupport", "NOT_TESTED");
        report.put("snapshotSemantics", "EFFECTIVE_ONLY");
        report.put("provenance", "UNKNOWN");
        report.put("completeConfigurationSnapshot", false);
        Map<String, Object> limits = object();
        limits.put("displays", MAX_DISPLAYS);
        limits.put("pointsPerCurve", MAX_CURVE_POINTS);
        limits.put("totalCurvePoints", MAX_TOTAL_CURVE_POINTS);
        limits.put("jsonCharacters", MAX_JSON_CHARACTERS);
        report.put("limits", limits);

        try {
            int userId = parseUser(args);
            report.put("requestedUserId", userId);
            report.put("userValidation", "EXPLICIT_ARGUMENT_NOT_INDEPENDENTLY_VALIDATED");

            Class<?> processClass;
            Class<?> versionClass;
            try {
                processClass = Class.forName("android.os.Process");
                versionClass = Class.forName("android.os.Build$VERSION");
            } catch (ClassNotFoundException notAndroid) {
                throw new ProbeFailure("NOT_ANDROID",
                        "Android runtime classes are unavailable; run a DEX build through app_process.");
            }
            int uid = number(processClass.getMethod("myUid").invoke(null), "Process.myUid");
            report.put("uid", uid);
            report.put("sdkInt", number(versionClass.getField("SDK_INT").get(null), "SDK_INT"));
            if (uid != 0) {
                throw new ProbeFailure("ROOT_REQUIRED", "This probe requires actual UID 0.");
            }

            Class<?> binderClass = Class.forName("android.os.IBinder");
            Class<?> serviceManagerClass = Class.forName("android.os.ServiceManager");
            Object binder = serviceManagerClass.getDeclaredMethod("getService", String.class)
                    .invoke(null, "display");
            if (binder == null || !binderClass.isInstance(binder)) {
                throw new ProbeFailure("DISPLAY_SERVICE_UNAVAILABLE", "No display Binder was returned.");
            }
            Object descriptor = binderClass.getMethod("getInterfaceDescriptor").invoke(binder);
            report.put("binderDescriptor", shortText(descriptor, 160));
            if (!DISPLAY_INTERFACE.equals(descriptor)) {
                throw new ProbeFailure("UNEXPECTED_BINDER_INTERFACE", "Display Binder descriptor did not match.");
            }
            Class<?> apiClass = Class.forName(DISPLAY_INTERFACE);
            Class<?> stubClass = Class.forName(DISPLAY_INTERFACE + "$Stub");
            Object displayManager = stubClass.getMethod("asInterface", binderClass).invoke(null, binder);
            if (displayManager == null || !apiClass.isInstance(displayManager)) {
                throw new ProbeFailure("DISPLAY_PROXY_UNAVAILABLE", "Runtime Stub.asInterface did not return IDisplayManager.");
            }

            // Methods are resolved on the device's interface, not a private Proxy
            // implementation. No Binder transaction numbers or bundled AIDL stubs.
            List<Object> methods = new ArrayList<Object>();
            report.put("methods", methods);
            ApiMethod idsIncludingDisabled = discover(methods, apiClass, true,
                    "getDisplayIds", boolean.class);
            ApiMethod idsLegacy = discover(methods, apiClass, true, "getDisplayIds");
            ApiMethod infoReader = discover(methods, apiClass, true, "getDisplayInfo", int.class);
            ApiMethod perDisplayReader = discover(methods, apiClass, true,
                    "getBrightnessConfigurationForDisplay", String.class, int.class);
            ApiMethod perUserReader = discover(methods, apiClass, true,
                    "getBrightnessConfigurationForUser", int.class);
            discover(methods, apiClass, true, "getDefaultBrightnessConfiguration");
            ApiMethod minimumReader = discover(methods, apiClass, true, "getMinimumBrightnessCurve");
            discover(methods, apiClass, true, "getBrightnessInfo", int.class);
            Class<?> configurationClass = optionalClass("android.hardware.display.BrightnessConfiguration");
            if (configurationClass != null) {
                discover(methods, apiClass, false, "setBrightnessConfigurationForDisplay",
                        configurationClass, String.class, int.class, String.class);
                discover(methods, apiClass, false, "setBrightnessConfigurationForUser",
                        configurationClass, int.class, String.class);
            }

            ApiMethod idsReader = idsIncludingDisabled.present() ? idsIncludingDisabled : idsLegacy;
            if (!idsReader.present() || !infoReader.present()) {
                throw new ProbeFailure("ENUMERATION_API_UNAVAILABLE", "Required display enumeration methods are unavailable.");
            }
            boolean includesDisabled = idsReader == idsIncludingDisabled;
            Object rawIds = includesDisabled
                    ? idsReader.read(displayManager, Boolean.TRUE)
                    : idsReader.read(displayManager);
            if (!(rawIds instanceof int[])) {
                throw new ProbeFailure("UNEXPECTED_DISPLAY_IDS", "Display IDs were not an int array.");
            }
            int[] ids = (int[]) rawIds;
            if (ids.length > MAX_DISPLAYS) {
                throw new ProbeFailure("DISPLAY_LIMIT_EXCEEDED", "Display count exceeds the bounded probe limit.");
            }
            report.put("enumerationIncludesDisabledRequested", includesDisabled);
            report.put("physicalPanelCoverage", "NOT_PROVEN_BY_LOGICAL_DISPLAY_ENUMERATION");
            List<DisplayRecord> records = new ArrayList<DisplayRecord>();
            List<Object> displays = new ArrayList<Object>();
            report.put("displays", displays);
            int internalCount = 0;
            boolean completeDiscovery = true;
            int errorCount = 0;
            for (int id : ids) {
                DisplayRecord record = new DisplayRecord(id);
                records.add(record);
                displays.add(record.document);
                try {
                    Object info = infoReader.read(displayManager, id);
                    if (info == null) {
                        throw new ProbeFailure("DISPLAY_INFO_NULL", "Display may have changed during enumeration.");
                    }
                    record.type = number(readField(info, "type"), "DisplayInfo.type");
                    record.document.put("type", record.type);
                    record.document.put("internal", record.type == TYPE_INTERNAL);
                    record.document.put("state", number(readField(info, "state"), "DisplayInfo.state"));
                    record.document.put("name", shortText(readField(info, "name"), 256));
                    Object uniqueId = readField(info, "uniqueId");
                    if (uniqueId != null && !(uniqueId instanceof String)) {
                        throw new ProbeFailure("UNEXPECTED_DISPLAY_IDENTITY", "DisplayInfo.uniqueId is not a string.");
                    }
                    record.uniqueId = (String) uniqueId;
                    if (record.uniqueId != null && record.uniqueId.length() > 1024) {
                        throw new ProbeFailure("DISPLAY_IDENTITY_LIMIT_EXCEEDED", "Unique display identifier is unexpectedly long.");
                    }
                    record.document.put("uniqueId", record.uniqueId);
                    record.document.put("infoStatus", "READ");
                    record.infoRead = true;
                    if (record.type == TYPE_INTERNAL) {
                        internalCount++;
                    }
                } catch (Throwable failure) {
                    record.document.put("infoStatus", "FAILED");
                    record.document.put("error", error(failure));
                    completeDiscovery = false;
                    errorCount++;
                }
            }
            report.put("visibleInternalDisplayCount", internalCount);
            report.put("displayDiscoveryComplete", completeDiscovery);

            int remainingPoints = MAX_TOTAL_CURVE_POINTS;
            if (minimumReader.present()) {
                try {
                    Object minimum = minimumReader.read(displayManager);
                    if (minimum == null) {
                        report.put("minimumCurveReadStatus", "NO_CURVE_RETURNED");
                    } else {
                        Class<?> curveClass = Class.forName("android.hardware.display.Curve");
                        if (!curveClass.isInstance(minimum)) {
                            throw new ProbeFailure("UNEXPECTED_MINIMUM_CURVE_TYPE", "Minimum curve is not an Android Curve.");
                        }
                        Map<String, Object> minimumValues = readCurveValues(
                                curveClass.getMethod("getX").invoke(minimum),
                                curveClass.getMethod("getY").invoke(minimum), remainingPoints);
                        minimumValues.put("scope", "FRAMEWORK_GLOBAL_VALIDATION_FLOOR");
                        remainingPoints -= ((Number) minimumValues.get("pointCount")).intValue();
                        report.put("minimumBrightnessCurve", minimumValues);
                        report.put("minimumCurveReadStatus", "READ");
                        if (!Boolean.TRUE.equals(minimumValues.get("curveValid"))) {
                            errorCount++;
                        }
                    }
                } catch (Throwable failure) {
                    report.put("minimumCurveReadStatus", "FAILED");
                    report.put("minimumCurveError", error(failure));
                    errorCount++;
                }
            } else {
                report.put("minimumCurveReadStatus", "API_UNAVAILABLE");
            }
            for (DisplayRecord record : records) {
                if (!record.infoRead || record.type != TYPE_INTERNAL) {
                    record.document.put("curveReadStatus", "NOT_ATTEMPTED");
                    continue;
                }
                try {
                    Object configuration;
                    if (perDisplayReader.present()) {
                        if (record.uniqueId == null || record.uniqueId.length() == 0) {
                            throw new ProbeFailure("DISPLAY_IDENTITY_UNAVAILABLE", "Per-display reads require a nonempty uniqueId.");
                        }
                        record.document.put("configurationReadScope", "PER_DISPLAY_UNIQUE_ID");
                        configuration = perDisplayReader.read(displayManager, record.uniqueId, userId);
                    } else if (perUserReader.present() && completeDiscovery && internalCount == 1) {
                        record.document.put("configurationReadScope", "LEGACY_USER_SCOPE_SINGLE_VISIBLE_INTERNAL_DISPLAY");
                        record.document.put("legacyScopeLimited", true);
                        configuration = perUserReader.read(displayManager, userId);
                    } else {
                        throw new ProbeFailure("CONFIGURATION_READ_UNSUPPORTED",
                                "No safe per-display read adapter; legacy reads require one fully enumerated visible internal display.");
                    }
                    if (configuration == null) {
                        record.document.put("curveReadStatus", "NO_EFFECTIVE_CONFIGURATION");
                        continue;
                    }
                    if (configurationClass == null || !configurationClass.isInstance(configuration)) {
                        throw new ProbeFailure("UNEXPECTED_CONFIGURATION_TYPE", "Returned configuration has an unsupported type.");
                    }
                    Map<String, Object> snapshot = readCurve(configuration, configurationClass, remainingPoints);
                    remainingPoints -= ((Number) snapshot.get("pointCount")).intValue();
                    record.document.put("effectiveConfiguration", snapshot);
                    record.document.put("curveReadStatus", "READ");
                    if (!Boolean.TRUE.equals(snapshot.get("curveValid"))) {
                        errorCount++;
                    }
                } catch (Throwable failure) {
                    record.document.put("curveReadStatus", "FAILED");
                    record.document.put("curveError", error(failure));
                    errorCount++;
                }
            }
            report.put("totalCurvePointsRead", MAX_TOTAL_CURVE_POINTS - remainingPoints);
            report.put("readErrorCount", errorCount);
            report.put("ok", errorCount == 0);
            report.put("status", errorCount == 0 ? "READ_ONLY_PROBE_COMPLETE" : "READ_ONLY_PROBE_PARTIAL");
            return new ProbeResult(report, errorCount == 0 ? 0 : 2);
        } catch (Throwable failure) {
            Throwable cause = unwrap(failure);
            report.put("status", cause instanceof ProbeFailure
                    ? ((ProbeFailure) cause).code : "PROBE_FAILED");
            report.put("error", error(cause));
            return new ProbeResult(report, 2);
        }
    }

    private static int parseUser(String[] args) throws ProbeFailure {
        if (args == null || args.length != 2 || !"--user".equals(args[0])
                || args[1] == null || args[1].length() == 0 || args[1].length() > 10) {
            throw new ProbeFailure("INVALID_ARGUMENTS", "Usage: AndroidBrightnessProbe --user N (explicit nonnegative Android user ID).");
        }
        for (int i = 0; i < args[1].length(); i++) {
            if (args[1].charAt(i) < '0' || args[1].charAt(i) > '9') {
                throw new ProbeFailure("INVALID_ARGUMENTS", "User ID must contain only decimal digits.");
            }
        }
        try {
            return Integer.parseInt(args[1]);
        } catch (NumberFormatException failure) {
            throw new ProbeFailure("INVALID_ARGUMENTS", "User ID is outside the supported integer range.");
        }
    }

    private static Map<String, Object> readCurve(Object configuration, Class<?> configurationClass,
                                                int remainingPoints) throws Exception {
        Object pair = configurationClass.getMethod("getCurve").invoke(configuration);
        if (pair == null) {
            throw new ProbeFailure("CURVE_UNAVAILABLE", "Configuration returned no curve.");
        }
        Map<String, Object> result = object();
        result.put("snapshotSemantics", "EFFECTIVE_ONLY");
        result.put("provenance", "UNKNOWN");
        result.put("explicitOverrideExists", null);
        result.put("completeConfigurationSnapshot", false);
        result.putAll(readCurveValues(readField(pair, "first"), readField(pair, "second"), remainingPoints));
        try {
            Object description = configurationClass.getMethod("getDescription").invoke(configuration);
            result.put("description", shortText(description, 512));
            result.put("descriptionStatus", "READ");
        } catch (Throwable failure) {
            result.put("description", null);
            result.put("descriptionStatus", "UNAVAILABLE");
            result.put("descriptionError", error(failure));
        }
        return result;
    }

    private static Map<String, Object> readCurveValues(Object first, Object second,
                                                      int remainingPoints) throws ProbeFailure {
        if (!(first instanceof float[]) || !(second instanceof float[])) {
            throw new ProbeFailure("UNEXPECTED_CURVE_TYPE", "Expected float arrays for both lux and nits.");
        }
        float[] lux = (float[]) first;
        float[] nits = (float[]) second;
        if (lux.length == 0 || lux.length != nits.length) {
            throw new ProbeFailure("INVALID_CURVE_LENGTH", "Curve arrays must be nonempty and equal in length.");
        }
        if (lux.length > MAX_CURVE_POINTS || lux.length > remainingPoints) {
            throw new ProbeFailure("CURVE_LIMIT_EXCEEDED", "Curve exceeds the per-curve or aggregate bounded probe limit.");
        }
        boolean valid = lux[0] == 0f;
        for (int i = 0; i < lux.length; i++) {
            if (!finite(lux[i]) || !finite(nits[i]) || lux[i] < 0f || nits[i] < 0f
                    || (i > 0 && (lux[i] <= lux[i - 1] || nits[i] < nits[i - 1]))) {
                valid = false;
            }
        }
        Map<String, Object> result = object();
        result.put("pointCount", lux.length);
        result.put("lux", lux);
        result.put("nits", nits);
        result.put("curveValid", valid);
        result.put("nonFiniteNumberEncoding", "NULL");
        return result;
    }

    private static ApiMethod discover(List<Object> output, Class<?> api, boolean readOnly,
                                      String name, Class<?>... parameters) {
        ApiMethod result = new ApiMethod(name, parameters, readOnly);
        output.add(result.document);
        try {
            result.method = api.getMethod(name, parameters);
            result.document.put("present", true);
        } catch (NoSuchMethodException absent) {
            result.document.put("present", false);
        } catch (Throwable failure) {
            result.document.put("present", false);
            result.document.put("discoveryError", error(failure));
        }
        return result;
    }

    private static Class<?> optionalClass(String name) throws Exception {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException absent) {
            return null;
        }
    }

    private static Object readField(Object target, String name) throws Exception {
        Field field = target.getClass().getField(name);
        return field.get(target);
    }

    private static int number(Object value, String name) throws ProbeFailure {
        if (!(value instanceof Integer)) {
            throw new ProbeFailure("UNEXPECTED_VALUE_TYPE", name + " was not an integer.");
        }
        return ((Integer) value).intValue();
    }

    private static boolean finite(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }

    private static String shortText(Object value, int maximum) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.length() <= maximum ? text : text.substring(0, maximum) + "[truncated]";
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; depth < 8 && current instanceof InvocationTargetException; depth++) {
            Throwable cause = ((InvocationTargetException) current).getTargetException();
            if (cause == null || cause == current) {
                break;
            }
            current = cause;
        }
        return current;
    }

    private static Map<String, Object> error(Throwable failure) {
        Throwable cause = unwrap(failure);
        Map<String, Object> result = object();
        result.put("code", cause instanceof ProbeFailure ? ((ProbeFailure) cause).code : "REFLECTION_OR_REMOTE_FAILURE");
        result.put("exception", shortText(cause.getClass().getName(), 160));
        result.put("message", shortText(cause.getMessage(), 512));
        return result;
    }

    private static Map<String, Object> object() {
        return new LinkedHashMap<String, Object>();
    }

    static String toJson(Object value) {
        StringBuilder builder = new StringBuilder();
        writeJson(builder, value, 0);
        return builder.toString();
    }

    private static void writeJson(StringBuilder out, Object value, int depth) {
        if (depth > 32) {
            throw new IllegalArgumentException("JSON nesting exceeds limit");
        }
        if (value == null) {
            out.append("null");
        } else if (value instanceof String || value instanceof Character) {
            quoteJson(out, String.valueOf(value));
        } else if (value instanceof Boolean) {
            out.append(value);
        } else if (value instanceof Number) {
            if ((value instanceof Float && (!finite(((Float) value).floatValue())))
                    || (value instanceof Double && (Double.isNaN(((Double) value).doubleValue())
                    || Double.isInfinite(((Double) value).doubleValue())))) {
                out.append("null");
            } else if (value instanceof Byte || value instanceof Short || value instanceof Integer
                    || value instanceof Long || value instanceof Float || value instanceof Double) {
                out.append(value.toString());
            } else {
                throw new IllegalArgumentException("Unsupported numeric JSON type");
            }
        } else if (value instanceof Map<?, ?>) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                if (!(entry.getKey() instanceof String)) {
                    throw new IllegalArgumentException("JSON object key must be a string");
                }
                if (!first) { out.append(','); }
                first = false;
                quoteJson(out, (String) entry.getKey());
                out.append(':');
                writeJson(out, entry.getValue(), depth + 1);
            }
            out.append('}');
        } else if (value instanceof Iterable<?>) {
            out.append('[');
            boolean first = true;
            for (Object item : (Iterable<?>) value) {
                if (!first) { out.append(','); }
                first = false;
                writeJson(out, item, depth + 1);
            }
            out.append(']');
        } else if (value.getClass().isArray()) {
            out.append('[');
            int length = Array.getLength(value);
            for (int i = 0; i < length; i++) {
                if (i != 0) { out.append(','); }
                writeJson(out, Array.get(value, i), depth + 1);
            }
            out.append(']');
        } else {
            throw new IllegalArgumentException("Unsupported JSON value type");
        }
        checkOutputBudget(out);
    }

    private static void quoteJson(StringBuilder out, String value) {
        final char[] hex = "0123456789abcdef".toCharArray();
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default:
                    if (c < 0x20 || (c >= 0xd800 && c <= 0xdfff) || c == 0x2028 || c == 0x2029) {
                        out.append("\\u");
                        out.append(hex[(c >>> 12) & 15]);
                        out.append(hex[(c >>> 8) & 15]);
                        out.append(hex[(c >>> 4) & 15]);
                        out.append(hex[c & 15]);
                    } else {
                        out.append(c);
                    }
            }
            checkOutputBudget(out);
        }
        out.append('"');
        checkOutputBudget(out);
    }

    private static void checkOutputBudget(StringBuilder output) {
        if (output.length() > MAX_JSON_CHARACTERS) {
            throw new IllegalArgumentException("JSON output exceeds limit");
        }
    }

    static final class ProbeResult {
        final Map<String, Object> document;
        final int exitCode;

        ProbeResult(Map<String, Object> document, int exitCode) {
            this.document = document;
            this.exitCode = exitCode;
        }
    }

    private static final class DisplayRecord {
        final Map<String, Object> document = object();
        int type;
        String uniqueId;
        boolean infoRead;

        DisplayRecord(int id) {
            document.put("logicalDisplayId", id);
        }
    }

    private static final class ApiMethod {
        final Map<String, Object> document = object();
        final boolean readOnly;
        Method method;
        int successes;
        int failures;

        ApiMethod(String name, Class<?>[] parameters, boolean readOnly) {
            this.readOnly = readOnly;
            StringBuilder signature = new StringBuilder(name).append('(');
            for (int i = 0; i < parameters.length; i++) {
                if (i != 0) { signature.append(','); }
                signature.append(parameters[i].getName());
            }
            signature.append(')');
            document.put("signature", signature.toString());
            document.put("role", readOnly ? "READ" : "WRITE_PRESENCE_ONLY");
            document.put("invocation", "NOT_ATTEMPTED");
            document.put("callsSucceeded", 0);
            document.put("callsFailed", 0);
        }

        boolean present() { return method != null; }

        Object read(Object target, Object... args) throws Exception {
            if (!readOnly || method == null) {
                throw new ProbeFailure("READ_ADAPTER_UNAVAILABLE", "Probe forbids invoking write methods or missing APIs.");
            }
            try {
                Object result = method.invoke(target, args);
                document.put("callsSucceeded", ++successes);
                document.put("invocation", failures == 0 ? "SUCCEEDED" : "MIXED");
                return result;
            } catch (Exception failure) {
                document.put("callsFailed", ++failures);
                document.put("invocation", successes == 0 ? "FAILED" : "MIXED");
                document.put("lastError", error(failure));
                throw failure;
            }
        }
    }

    private static final class ProbeFailure extends Exception {
        private static final long serialVersionUID = 1L;
        final String code;

        ProbeFailure(String code, String message) {
            super(message);
            this.code = code;
        }
    }
}

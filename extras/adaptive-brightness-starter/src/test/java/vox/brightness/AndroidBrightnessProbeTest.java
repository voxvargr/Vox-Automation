package vox.brightness;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Host checks only. These do not simulate Android or prove device compatibility. */
public final class AndroidBrightnessProbeTest {
    private AndroidBrightnessProbeTest() { }

    public static void main(String[] args) {
        equal("\"quote \\\" backslash \\\\ newline \\n tab \\t\\u0000\"",
                AndroidBrightnessProbe.toJson("quote \" backslash \\ newline \n tab \t\u0000"));
        equal("\"\\ud83d\\ude00\\ud800\\u2028\"",
                AndroidBrightnessProbe.toJson("\ud83d\ude00\ud800\u2028"));
        equal("[1.0,null,null,null,0.0]", AndroidBrightnessProbe.toJson(
                new float[] {1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f}));
        equal("[null,null,2.5]", AndroidBrightnessProbe.toJson(
                new double[] {Double.NaN, Double.POSITIVE_INFINITY, 2.5}));
        Map<String, Object> nested = new LinkedHashMap<String, Object>();
        nested.put("readOnly", Boolean.TRUE);
        nested.put("values", Arrays.asList(null, Integer.valueOf(1), "two"));
        equal("{\"readOnly\":true,\"values\":[null,1,\"two\"]}", AndroidBrightnessProbe.toJson(nested));
        invalid(new String[0]);
        invalid(new String[] {"--user", "-1"});
        invalid(new String[] {"--user", "current"});
        invalid(new String[] {"--user", "2147483648"});
        invalid(new String[] {"--user", "0", "extra"});
        AndroidBrightnessProbe.ProbeResult result = AndroidBrightnessProbe.collect(new String[] {"--user", "10"});
        equal("NOT_ANDROID", result.document.get("status"));
        equal(Integer.valueOf(10), result.document.get("requestedUserId"));
        equal(Boolean.FALSE, result.document.get("ok"));
        equal(Boolean.TRUE, result.document.get("readOnly"));
        equal("NOT_ESTABLISHED", result.document.get("mutationReadiness"));
        check(result.exitCode != 0, "Host probe must report failure, not Android compatibility");
        boolean exceeded = false;
        try {
            char[] huge = new char[1024 * 1024 + 1];
            Arrays.fill(huge, 'x');
            AndroidBrightnessProbe.toJson(new String(huge));
        } catch (IllegalArgumentException expected) {
            exceeded = true;
        }
        check(exceeded, "Oversized JSON must be refused");
        System.out.println("AndroidBrightnessProbeTest: all host checks passed; no Android compatibility claim.");
    }

    private static void invalid(String[] args) {
        AndroidBrightnessProbe.ProbeResult result = AndroidBrightnessProbe.collect(args);
        equal("INVALID_ARGUMENTS", result.document.get("status"));
        check(result.exitCode != 0, "Invalid arguments must fail");
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("Expected <" + expected + "> but got <" + actual + ">");
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

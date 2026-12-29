package dev.voxvargr.automation;

import android.os.Process;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;

/** Explicit root diagnostic entry in the test artifact; never invokes a setter. */
public final class BrightnessPhysicalReadOnlyProbe {
    private BrightnessPhysicalReadOnlyProbe() { }
    public static void main(String[] args) throws Exception {
        if (args.length != 2 || Process.myUid() != 0) throw new IllegalArgumentException("Root and explicit user identity required");
        Thread watchdog = new Thread(() -> {
            try { Thread.sleep(25000); Runtime.getRuntime().halt(124); }
            catch (InterruptedException done) { Thread.currentThread().interrupt(); }
        });
        watchdog.setDaemon(true); watchdog.start();
        try {
            int user = Integer.parseInt(args[0]); long serial = Long.parseLong(args[1]);
            JSONObject result = new NativeBrightnessBackend().execute(new JSONObject().put("protocol", 1)
                    .put("op", "PROBE").put("userId", user).put("userSerial", serial));
            JSONObject summary = new JSONObject().put("readOnly", true).put("status", result.optString("status"));
            JSONArray evidence = new JSONArray();
            java.lang.Process child = new ProcessBuilder("/system/bin/dumpsys", "-t", "5", "display").start();
            String dump;
            try { dump = new String(BrightnessProvenance.readBounded(child.getInputStream(), 2 * 1024 * 1024), StandardCharsets.UTF_8); }
            finally { child.destroy(); }
            String simulatedClean = dump.replaceAll("(?m)^([ \\t]*mDirty=)true([ \\t]*\\r?)$", "$1false$2");
            JSONArray displays = result.optJSONArray("displays");
            if (displays != null) for (int i = 0; i < displays.length(); i++) {
                JSONObject display = displays.getJSONObject(i);
                JSONObject row = new JSONObject().put("displayId", display.getString("displayId"))
                        .put("status", display.optString("status")).put("message", display.optString("message"));
                if (display.has("memoryComparison")) row.put("memoryComparison", display.getJSONObject("memoryComparison"));
                if (display.has("configuration")) {
                    BrightnessProvenance stored = BrightnessProvenance.read(display.getString("displayId"), serial, display.getJSONObject("configuration"));
                    row.put("storedProvenance", stored.kind).put("originalPredicate", stored.matchesMemory(dump, display.getString("displayId"), serial))
                            .put("sameEntriesWithDirtyFlagNormalizedInMemory", stored.matchesMemory(simulatedClean, display.getString("displayId"), serial));
                }
                evidence.put(row);
            }
            summary.put("displays", evidence);
            System.out.println(summary);
        } finally { watchdog.interrupt(); }
        System.exit(0);
    }
}

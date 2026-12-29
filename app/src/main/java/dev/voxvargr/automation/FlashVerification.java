package dev.voxvargr.automation;

import android.content.Context;
import android.content.pm.*;

import org.json.*;

import java.util.*;

/**
 * Read-only checks. A configured endpoint is never reported as a working model or transcription.
 */
final class FlashVerification {
    static JSONArray run(Context context, JSONObject manifest) throws Exception {
        JSONArray report = new JSONArray();
        report.put(
                check(
                        "Root",
                        new RootShell().isAvailable() ? "verified" : "failed",
                        "Fresh su id probe"));
        JSONObject node = ForwardRuntime.get(context).nodeStatus();
        report.put(
                check(
                        "Embedded Tailscale",
                        node.optBoolean("connected") || "Running".equals(node.optString("state"))
                                ? "verified"
                                : "manual",
                        ForwardRuntime.get(context).status()));
        Set<String> seen = new HashSet<>();
        JSONArray components = manifest.optJSONArray("components");
        if (components != null)
            for (int i = 0; i < components.length(); i++) {
                JSONObject component = components.getJSONObject(i);
                String pkg = component.optString("package");
                if (pkg.isEmpty() || !seen.add(pkg)) continue;
                try {
                    PackageInfo actual =
                            context.getPackageManager()
                                    .getPackageInfo(
                                            FlashPolicy.packageName(pkg),
                                            PackageManager.GET_PERMISSIONS
                                                    | PackageManager.GET_SIGNING_CERTIFICATES);
                    boolean version =
                            actual.getLongVersionCode() == component.optLong("versionCode");
                    report.put(
                            check(
                                    pkg,
                                    version ? "verified" : "mismatch",
                                    "Installed version "
                                            + actual.getLongVersionCode()
                                            + "; backup "
                                            + component.optLong("versionCode")));
                    JSONArray missing = new JSONArray();
                    if (actual.requestedPermissions != null)
                        for (int p = 0; p < actual.requestedPermissions.length; p++)
                            if ((actual.requestedPermissionsFlags[p]
                                            & PackageInfo.REQUESTED_PERMISSION_GRANTED)
                                    == 0) missing.put(actual.requestedPermissions[p]);
                    report.put(
                            check(
                                    pkg + " permissions",
                                    missing.length() == 0 ? "verified" : "manual",
                                    missing.toString()));
                } catch (PackageManager.NameNotFoundException missing) {
                    report.put(check(pkg, "failed", "Not installed"));
                }
            }
        for (String name :
                Arrays.asList(
                        "Desktop AI backend connectivity",
                        "AI chat generation",
                        "Transcription",
                        "Phone+ call screening",
                        "Notification forwarding end-to-end",
                        "Background services after reboot",
                        "Debloater target configuration",
                        "Automation execution",
                        "Root modules after reboot",
                        "Android roles and special access",
                        "Hardware-backed credentials"))
            report.put(
                    check(
                            name,
                            "manual",
                            "Requires explicit functional check / authorization on the destination;"
                                    + " not established by a file restore"));
        return report;
    }

    private static JSONObject check(String name, String status, String detail) throws Exception {
        return new JSONObject().put("check", name).put("status", status).put("detail", detail);
    }
}

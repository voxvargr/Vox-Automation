package dev.voxvargr.automation;

import org.json.JSONObject;

import java.io.IOException;
import java.util.*;

/**
 * Explicit restore authority: a backup manifest can never supply shell commands or destinations.
 */
final class FlashPolicy {
    static final List<String> DATA =
            Arrays.asList("shared_prefs", "databases", "files", "no_backup", "device_protected");
    static final String SAFE = "Safe to restore";
    static final String MIGRATE = "Requires configuration migration";
    static final String MANUAL = "Requires manual authorization";
    static final String RISK = "Potentially incompatible";
    static final String DEVICE = "Device-specific; no automatic restore";

    private FlashPolicy() {}

    static String packageName(String name) throws IOException {
        if (name == null
                || name.length() > 255
                || !name.matches("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+"))
            throw new IOException("Invalid package name");
        return name;
    }

    static String moduleId(String id) throws IOException {
        if (id == null || !id.matches("[a-zA-Z][a-zA-Z0-9_.-]{0,127}"))
            throw new IOException("Invalid module ID");
        return id;
    }

    static boolean sameBuild(JSONObject source, JSONObject target) {
        for (String key : Arrays.asList("fingerprint", "device", "sdk", "abis"))
            if (source.optString(key).isEmpty()
                    || !source.optString(key).equals(target.optString(key))) return false;
        return true;
    }

    static String classification(JSONObject component, JSONObject source, JSONObject target) {
        String kind = component.optString("kind");
        if (kind.equals("portable")) return MIGRATE;
        if (kind.equals("files")
                || kind.equals("app_external")
                || kind.equals("storage_all")
                || kind.equals("vox_files")) return SAFE;
        if (kind.equals("app_raw")) return MIGRATE;
        if (kind.equals("apk")) return MANUAL;
        if (kind.equals("module_zip")) return RISK;
        if (kind.equals("app_data")) {
            if (component.optString("part").equals("no_backup")
                    || component.optString("part").equals("device_protected")
                    || component.optBoolean("systemApp")
                    || component.optString("package").equals("dev.voxvargr.automation")
                    || component.optString("package").equals("com.tailscale.ipn")) return DEVICE;
            if (component.optBoolean("requiresMigrationAdapter")) return MIGRATE;
            return sameBuild(source, target) ? MANUAL : MIGRATE;
        }
        return DEVICE;
    }

    static boolean canRestore(JSONObject component, JSONObject source, JSONObject target) {
        String kind = component.optString("kind");
        if (kind.equals("portable")
                || kind.equals("files")
                || kind.equals("app_external")
                || kind.equals("storage_all")
                || kind.equals("vox_files")) return true;
        if (kind.equals("apk"))
            return !component.optString("package").equals("dev.voxvargr.automation");
        return kind.equals("app_data") && classification(component, source, target).equals(MANUAL);
    }
}

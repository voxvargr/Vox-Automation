package dev.voxvargr.automation;

import android.content.Context;
import android.content.pm.*;
import android.os.Build;

import org.json.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class FlashInventory {
    interface RootRunner {
        RootShell.ShellResult run(String command, long timeout);
    }

    static final class RootCommandException extends IOException {
        final boolean uncertain;

        RootCommandException(boolean uncertain) {
            super(
                    uncertain
                            ? "Root command timed out or was interrupted; its final outcome is"
                                  + " uncertain"
                            : "Root command failed or its output could not be validated");
            this.uncertain = uncertain;
        }
    }

    // Thread-confined injection for disposable-emulator shell tests; no exported entry point.
    static final ThreadLocal<RootRunner> fixtureRoot = new ThreadLocal<>();
    static final Map<String, String> SNAPSHOTS = new LinkedHashMap<>();

    static {
        SNAPSHOTS.put("root_policies", "/data/adb/magisk.db");
        SNAPSHOTS.put("kernelsu_state", "/data/adb/ksu");
        SNAPSHOTS.put("apatch_state", "/data/adb/ap");
        SNAPSHOTS.put("lsposed", "/data/adb/lspd");
        SNAPSHOTS.put("boot_scripts", "/data/adb/service.d");
        SNAPSHOTS.put("post_fs_scripts", "/data/adb/post-fs-data.d");
        SNAPSHOTS.put("acc", "/data/adb/vr25/acc-data");
        SNAPSHOTS.put("module_shared_config", "/data/adb/config");
        SNAPSHOTS.put("complete_root_state", "/data/adb");
        SNAPSHOTS.put("hosts", "/system/etc/hosts");
        SNAPSHOTS.put("wifi_apex_configuration", "/data/misc/apexdata/com.android.wifi");
        SNAPSHOTS.put("wifi_legacy_configuration", "/data/misc/wifi");
        SNAPSHOTS.put("bluetooth_configuration", "/data/misc/bluedroid");
        SNAPSHOTS.put("bluetooth_alternate_configuration", "/data/misc/bluetooth");
        SNAPSHOTS.put("system_fonts", "/system/fonts");
        SNAPSHOTS.put("system_boot_animation", "/system/media/bootanimation.zip");
        SNAPSHOTS.put("product_boot_animation", "/product/media/bootanimation.zip");
        SNAPSHOTS.put("custom_boot_animation", "/data/local/bootanimation.zip");
    }

    static final Map<String, String> REPORTS = new LinkedHashMap<>();

    static {
        REPORTS.put("secure_settings", "settings list secure");
        REPORTS.put("global_settings", "settings list global");
        REPORTS.put("system_settings", "settings list system");
        REPORTS.put("permissions_appops", "dumpsys package; dumpsys appops");
        REPORTS.put("roles", "dumpsys role");
        REPORTS.put("battery_exemptions", "dumpsys deviceidle whitelist");
        REPORTS.put("package_states", "pm list packages -d; dumpsys package");
        REPORTS.put(
                "firewall_dns",
                "iptables-save; ip6tables-save; settings get global private_dns_mode; settings get"
                        + " global private_dns_specifier");
        REPORTS.put("input_methods", "ime list -s; settings get secure default_input_method");
    }

    static final class Item {
        final String id, label, category, kind, pkg, part, source;
        final JSONObject metadata;
        final long estimate;

        Item(
                String id,
                String label,
                String category,
                String kind,
                String pkg,
                String part,
                String source,
                long estimate,
                JSONObject metadata) {
            this.id = id;
            this.label = label;
            this.category = category;
            this.kind = kind;
            this.pkg = pkg;
            this.part = part;
            this.source = source;
            this.estimate = estimate;
            this.metadata = metadata;
        }
    }

    final List<Item> items = new ArrayList<>();
    final List<JSONObject> modules = new ArrayList<>();
    final JSONArray issues = new JSONArray();
    JSONObject device;
    boolean root;
    String rootDescription = "Not probed";

    static JSONObject device(Context context) throws Exception {
        return new JSONObject()
                .put("fingerprint", Build.FINGERPRINT)
                .put("device", Build.DEVICE)
                .put("model", Build.MODEL)
                .put("sdk", Build.VERSION.SDK_INT)
                .put("release", Build.VERSION.RELEASE)
                .put("abis", String.join(",", Build.SUPPORTED_ABIS))
                .put("kernel", System.getProperty("os.version", "unknown"));
    }

    static String root(String command, long timeout) throws IOException {
        String marker = "VOX_FLASH_" + UUID.randomUUID().toString().replace("-", "");
        String script = "set -e\n" + command + "\nprintf '\\n" + marker + "\\n'";
        RootRunner runner = fixtureRoot.get();
        RootShell.ShellResult result =
                runner == null ? new RootShell().run(script, timeout) : runner.run(script, timeout);
        if (!result.success || !result.output.trim().endsWith(marker))
            throw new RootCommandException(result.exitCode < 0);
        return result.output.substring(0, result.output.lastIndexOf(marker)).trim();
    }

    static String captureText(Context context, String command, long timeout, long limit)
            throws Exception {
        File file =
                new File(context.getCacheDir(), "flash-inventory-" + UUID.randomUUID() + ".txt");
        try {
            FlashEngine.rootOutput("( " + command + "\nprintf '\\n' )", file, timeout);
            if (file.length() > limit)
                throw new IOException("Inventory exceeds the supported metadata limit");
            return new String(
                            java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)
                    .trim();
        } finally {
            java.nio.file.Files.deleteIfExists(file.toPath());
        }
    }

    static FlashInventory scan(Context context, boolean probeRoot) throws Exception {
        FlashInventory result = new FlashInventory();
        result.device = device(context);
        PackageManager manager = context.getPackageManager();
        List<PackageInfo> packages =
                manager.getInstalledPackages(
                        PackageManager.GET_SIGNING_CERTIFICATES
                                | PackageManager.GET_DISABLED_COMPONENTS);
        packages.sort(
                Comparator.comparing(
                        p -> String.valueOf(p.applicationInfo.loadLabel(manager)),
                        String.CASE_INSENSITIVE_ORDER));
        for (PackageInfo info : packages) {
            FlashArchive.cancelled();
            ApplicationInfo app = info.applicationInfo;
            if (app == null) continue;
            String pkg = info.packageName;
            String label = String.valueOf(app.loadLabel(manager));
            String ecosystem = ecosystem(pkg, label);
            boolean system = (app.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            if (system && ecosystem == null) continue;
            FlashPolicy.packageName(pkg);
            JSONObject metadata = packageMetadata(info);
            metadata.put("displayLabel", label);
            if (ecosystem != null && ecosystem.contains("label match"))
                metadata.put("requiresMigrationAdapter", true);
            String category = ecosystem == null ? "Applications & Data" : "Vox Ecosystem";
            String title = (ecosystem == null ? label : ecosystem + " · " + label) + "\n" + pkg;
            long apkBytes = new File(app.sourceDir).length();
            if (app.splitSourceDirs != null)
                for (String split : app.splitSourceDirs) apkBytes += new File(split).length();
            result.items.add(
                    new Item(
                            "app:" + pkg + ":apk",
                            title + " — APKs + splits",
                            category,
                            "apk",
                            pkg,
                            "apk",
                            "",
                            apkBytes,
                            metadata));
            if (pkg.equals(context.getPackageName())) {
                result.items.add(
                        new Item(
                                "vox:portable",
                                "Vox Automation — portable settings, places and rules",
                                category,
                                "portable",
                                pkg,
                                "portable",
                                "",
                                -1,
                                metadata));
                for (String folder : Arrays.asList("files", "shared_prefs"))
                    result.items.add(
                            new Item(
                                    "vox:raw:" + folder,
                                    "Vox Automation — "
                                            + folder
                                            + " (ordinary files / unknown settings; live recovery"
                                            + " snapshot)",
                                    category,
                                    "vox_files",
                                    pkg,
                                    folder,
                                    new File(app.dataDir, folder).getAbsolutePath(),
                                    -1,
                                    metadata));
                result.items.add(
                        new Item(
                                "vox:received-files",
                                "Vox Automation — received / transfer files (live recovery"
                                        + " snapshot)",
                                category,
                                "vox_files",
                                pkg,
                                "taildrop",
                                new File(context.getNoBackupFilesDir(), "taildrop")
                                        .getAbsolutePath(),
                                -1,
                                metadata));
                // Own live encrypted stores need coordinated exports; never snapshot them as
                // portable data.
                continue;
            }
            result.items.add(
                    new Item(
                            "app:" + pkg + ":whole-private",
                            title
                                    + " — whole private directory (unknown files included; recovery"
                                    + " snapshot)",
                            category,
                            "app_raw",
                            pkg,
                            "whole_private",
                            app.dataDir,
                            -1,
                            metadata));
            for (String part : FlashPolicy.DATA) {
                String source =
                        part.equals("device_protected")
                                ? app.deviceProtectedDataDir
                                : app.dataDir + "/" + part;
                result.items.add(
                        new Item(
                                "app:" + pkg + ":" + part,
                                title
                                        + " — "
                                        + part
                                        + (part.equals("no_backup")
                                                ? " (recovery only; keys may not migrate)"
                                                : " (root; stops app)"),
                                category,
                                "app_data",
                                pkg,
                                part,
                                source,
                                -1,
                                metadata));
            }
            for (android.os.storage.StorageVolume volume :
                    context.getSystemService(android.os.storage.StorageManager.class)
                            .getStorageVolumes()) {
                File storage = volume.getDirectory();
                if (storage == null
                        || !volume.getState().equals(android.os.Environment.MEDIA_MOUNTED))
                    continue;
                for (String tree : Arrays.asList("data", "obb", "media")) {
                    String path =
                            new File(storage, "Android/" + tree + "/" + pkg).getAbsolutePath();
                    result.items.add(
                            new Item(
                                    "app:" + pkg + ":external:" + path,
                                    title
                                            + " — external "
                                            + tree
                                            + " (whole directory; unknown files included)\n"
                                            + path,
                                    category,
                                    "app_external",
                                    pkg,
                                    tree,
                                    path,
                                    -1,
                                    new JSONObject(metadata.toString())
                                            .put("volumeRoot", storage.getAbsolutePath())));
                }
            }
        }
        for (android.os.storage.StorageVolume volume :
                context.getSystemService(android.os.storage.StorageManager.class)
                        .getStorageVolumes()) {
            File storage = volume.getDirectory();
            if (storage != null && volume.getState().equals(android.os.Environment.MEDIA_MOUNTED))
                result.items.add(
                        new Item(
                                "storage:" + storage.getAbsolutePath(),
                                "Whole shared storage — "
                                        + volume.getDescription(context)
                                        + "\n"
                                        + storage.getAbsolutePath()
                                        + "\n"
                                        + "Includes Downloads, recordings, models and Android app"
                                        + " storage; live snapshot",
                                "Files & Storage",
                                "storage_all",
                                "",
                                "whole_storage",
                                storage.getAbsolutePath(),
                                -1,
                                new JSONObject()));
        }
        if (probeRoot) {
            result.root = new RootShell().isAvailable();
            if (result.root) {
                result.rootDescription =
                        "Root granted. Exact module ZIP matching does not require identifying the"
                                + " root framework.";
                result.device.put("root", result.rootDescription);
                String listing = "";
                try {
                    listing =
                            captureText(
                                    context,
                                    "for d in /data/adb/modules/*; do if [ -f \"$d/module.prop\" ];"
                                        + " then basename \"$d\"; base64 -w 0 \"$d/module.prop\";"
                                        + " printf '\\n"
                                        + "'; if [ -f \"$d/disable\" ]; then echo disabled; else"
                                        + " echo enabled; fi; fi; done",
                                    30000,
                                    16L * 1024 * 1024);
                } catch (Exception unavailable) {
                    FlashArchive.cancelled();
                    result.issues.put(
                            "Root module inventory is incomplete: "
                                    + FlashEngine.failure(unavailable));
                }
                String[] lines = listing.isEmpty() ? new String[0] : listing.split("\\r?\\n");
                if (lines.length % 3 != 0) {
                    result.issues.put(
                            "Root module listing is incomplete; installer coverage cannot be"
                                    + " confirmed");
                    lines = new String[0];
                }
                for (int i = 0; i < lines.length; i += 3) {
                    try {
                        JSONObject module =
                                FlashModules.properties(Base64.getDecoder().decode(lines[i + 1]));
                        if (!module.getString("id").equals(FlashPolicy.moduleId(lines[i])))
                            throw new IOException("Module directory ID mismatch");
                        module.put("enabled", lines[i + 2].equals("enabled"));
                        result.modules.add(module);
                        String id = module.getString("id");
                        result.items.add(
                                new Item(
                                        "module:" + id,
                                        module.getString("name")
                                                + " ["
                                                + id
                                                + "] "
                                                + module.getString("version")
                                                + " / "
                                                + module.getString("versionCode")
                                                + " · "
                                                + lines[i + 2]
                                                + "\nUpdate URL: "
                                                + module.optString("updateJson", "")
                                                + "\n"
                                                + "Module backup: exact original ZIP first;"
                                                + " installed-files recovery only if no original"
                                                + " can be verified",
                                        "Root Modules",
                                        "module_snapshot",
                                        "",
                                        id,
                                        "/data/adb/modules/" + id,
                                        -1,
                                        module));
                    } catch (Exception invalid) {
                        FlashArchive.cancelled();
                        result.issues.put(
                                "Module metadata could not be validated for "
                                        + lines[i]
                                        + "; no installer is claimed for it");
                    }
                }
            } else result.rootDescription = "Root unavailable or denied";
        }
        String[][] providers={{"contacts","Contacts provider data","com.android.contacts"},{"sms_mms","SMS / MMS provider data","sms"},{"call_history","Call-history provider data","call_log"}};
        for(String[] provider:providers){
            android.content.pm.ProviderInfo authority=manager.resolveContentProvider(provider[2],0);
            if(authority==null)continue;
            try{
                PackageInfo owner=manager.getPackageInfo(authority.packageName,PackageManager.GET_SIGNING_CERTIFICATES);
                JSONObject metadata=packageMetadata(owner).put("authority",provider[2]).put("credentialRoot",owner.applicationInfo.dataDir).put("deviceRoot",owner.applicationInfo.deviceProtectedDataDir);
                result.items.add(new Item("provider:"+provider[0],provider[1]+"\n"+authority.packageName+" — whole CE/DE roots; live recovery snapshot, manual restoration",
                        "Root & System Settings","system_provider",authority.packageName,provider[0],owner.applicationInfo.dataDir,-1,metadata));
            }catch(PackageManager.NameNotFoundException unavailable){/* A disappearing provider is not invented; refresh inventory. */}
        }
        for (Map.Entry<String, String> entry : SNAPSHOTS.entrySet())
            result.items.add(
                    new Item(
                            "snapshot:" + entry.getKey(),
                            entry.getKey().replace('_', ' ')
                                    + " — recovery snapshot, manual migration",
                            "Root & System Settings",
                            "system_snapshot",
                            "",
                            entry.getKey(),
                            entry.getValue(),
                            -1,
                            new JSONObject()));
        for (Map.Entry<String, String> entry : REPORTS.entrySet())
            result.items.add(
                    new Item(
                            "report:" + entry.getKey(),
                            entry.getKey().replace('_', ' ')
                                    + " — reference report, no automatic replay",
                            "Root & System Settings",
                            "system_report",
                            "",
                            entry.getKey(),
                            "",
                            -1,
                            new JSONObject()));
        if (result.issues.length() > 0)
            result.rootDescription +=
                    "\nInventory has "
                            + result.issues.length()
                            + " unresolved module entries; review the inventory report. Other"
                            + " application/file selections remain available.";
        return result;
    }

    static JSONObject packageMetadata(PackageInfo info) throws Exception {
        JSONArray signatures = new JSONArray();
        if (info.signingInfo != null)
            for (Signature sig : info.signingInfo.getApkContentsSigners()) {
                byte[] hash =
                        java.security.MessageDigest.getInstance("SHA-256")
                                .digest(sig.toByteArray());
                StringBuilder hex = new StringBuilder();
                for (byte b : hash) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
                signatures.put(hex.toString());
            }
        return new JSONObject()
                .put("version", info.versionName)
                .put("versionCode", info.getLongVersionCode())
                .put("signatures", signatures)
                .put("systemApp", (info.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0)
                .put("uid", info.applicationInfo.uid)
                .put("minSdk", info.applicationInfo.minSdkVersion);
    }

    static String ecosystem(String pkg, String label) {
        if (pkg.equals("dev.voxvargr.automation")) return "Vox Automation";
        if (pkg.equals("org.vox.vad")) return "Vox Advanced Debloater";
        if (pkg.equals("dev.voxvargr.bcrgui")) return "Phone+ companion / Vox Call Library";
        String normalized = label.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9+]", "");
        if (normalized.equals("voxplusai")) return "Vox Plus AI (label match; review package)";
        if (normalized.equals("phone+")) return "Phone+ (label match; review package)";
        if (normalized.contains("phone+")
                && (normalized.contains("transcri") || normalized.contains("companion")))
            return "Phone+ companion (label match; review package)";
        return null;
    }
}

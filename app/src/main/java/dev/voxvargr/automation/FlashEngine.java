package dev.voxvargr.automation;

import android.content.Context;
import android.content.pm.*;
import android.os.Process;

import org.json.*;

import java.io.*;
import java.nio.file.Files;
import java.util.*;

final class FlashEngine {
    private FlashEngine() {}

    static File create(
            Context context,
            List<FlashInventory.Item> selected,
            char[] password,
            boolean compress,
            FlashArchive.Progress progress)
            throws Exception {
        return create(context, selected, password, compress, progress, new JSONArray());
    }

    static File create(
            Context context,
            List<FlashInventory.Item> selected,
            char[] password,
            boolean compress,
            FlashArchive.Progress progress,
            JSONArray preparationFailures)
            throws Exception {
        if (!context.getSystemService(android.os.UserManager.class).isUserUnlocked())
            throw new IOException(
                    "Unlock the Android user before backing up credential-protected data");
        if (selected.isEmpty()) throw new IOException("Select at least one component");
        FlashStore store = new FlashStore(context);
        if (store.read("restore-journal.json").optBoolean("pending"))
            throw new IOException(
                    "Resolve the interrupted private-data restore before starting another backup");
        String id = UUID.randomUUID().toString();
        File work = new File(store.staging, id), payload = new File(work, "payload");
        FlashArchive.mkdir(payload);
        File part = new File(store.backups, id + ".partial"),
                output = new File(store.backups, id + ".vfa");
        JSONObject manifest =
                new JSONObject()
                        .put("id", id)
                        .put("created", System.currentTimeMillis())
                        .put("device", FlashInventory.device(context))
                        .put("components", new JSONArray())
                        .put("failures", new JSONArray(preparationFailures.toString()))
                        .put("notApplicable", new JSONArray())
                        .put(
                                "consistency",
                                "Other selected apps force-stopped and checked; files/system"
                                    + " snapshots are live; Vox uses its settings export adapter");
        try {
            String rootInfo;
            try {
                rootInfo =
                        FlashInventory.root("id -u", 10000).equals("0")
                                ? "Root access granted; framework identification not required"
                                : "Root unavailable";
            } catch (IOException denied) {
                rootInfo = "Root unavailable";
            }
            manifest.getJSONObject("device").put("root", rootInfo);
            int index = 0;
            for (FlashInventory.Item item : selected) {
                FlashArchive.cancelled();
                progress.update("Backing up " + item.label);
                String componentId = String.format(Locale.ROOT, "c%06d", index++);
                File folder = new File(payload, componentId);
                FlashArchive.mkdir(folder);
                try {
                    JSONObject component =
                            new JSONObject(item.metadata.toString())
                                    .put("id", componentId)
                                    .put("selection", item.id)
                                    .put("label", item.label)
                                    .put("kind", item.kind)
                                    .put("package", item.pkg)
                                    .put("part", item.part)
                                    .put("sourceRoot",item.source)
                                    .put("path", "payload/" + componentId);
                    if (item.kind.equals("portable"))
                        SettingsTransfer.createPortableBackup(
                                context, new File(folder, "settings.voxsettings.json"));
                    else if (item.kind.equals("apk")) {
                        assertCurrent(context, item);
                        captureApks(context, item.pkg, folder);
                    } else if (item.kind.equals("app_data")) {
                        PackageInfo info = installed(context, item.pkg);
                        protectBackup(context, info);
                        if (!FlashInventory.packageMetadata(info)
                                        .getJSONArray("signatures")
                                        .toString()
                                        .equals(item.metadata.getJSONArray("signatures").toString())
                                || info.getLongVersionCode()
                                        != item.metadata.getLong("versionCode"))
                            throw new IOException("App changed since inventory; scan again");
                        stopBackup(context, info);
                        String source = dataPath(info, item.part);
                        requireSource(source);
                        snapshot(source, new File(folder, "data.tar"), false);
                        stopped(info);
                        assertCurrent(context, item);
                    } else if (item.kind.equals("app_raw") || item.kind.equals("app_external")) {
                        PackageInfo info = assertCurrent(context, item);
                        protectBackup(context, info);
                        stopBackup(context, info);
                        if (item.kind.equals("app_external") && item.metadata.has("volumeRoot"))
                            requireMounted(context, item.metadata.getString("volumeRoot"));
                        String source =
                                item.kind.equals("app_raw")
                                        ? info.applicationInfo.dataDir
                                        : item.source;
                        requireSource(source);
                        List<String> exclusions = new ArrayList<>();
                        if (item.kind.equals("app_raw"))
                            for (FlashInventory.Item other : selected)
                                if (other.pkg.equals(item.pkg)
                                        && other.kind.equals("app_data")
                                        && FlashPolicy.DATA.contains(other.part)
                                        && !other.part.equals("device_protected"))
                                    exclusions.add(other.part);
                        component
                                .put("sourceRoot", source)
                                .put("subdirectoriesBackedUpSeparately", new JSONArray(exclusions));
                        snapshotExcluding(
                                source,
                                new File(
                                        folder,
                                        item.kind.equals("app_raw") ? "data.tar" : "files.tar"),
                                exclusions);
                        stopped(info);
                        assertCurrent(context, item);
                    } else if (item.kind.equals("module_snapshot")) {
                        String source = "/data/adb/modules/" + FlashPolicy.moduleId(item.part);
                        boolean enabled = moduleEnabled(item.part);
                        component.put("enabled", enabled);
                        JSONObject before =
                                FlashModules.properties(
                                        Base64.getDecoder()
                                                .decode(
                                                        FlashInventory.root(
                                                                "base64 -w 0 "
                                                                        + q(
                                                                                source
                                                                                        + "/module.prop"),
                                                                10000)));
                        if (!FlashModules.matches(item.metadata, before))
                            throw new IOException("Installed module changed; scan again");
                        snapshot(source, new File(folder, "recovery.tar"), false);
                        JSONObject after =
                                FlashModules.properties(
                                        Base64.getDecoder()
                                                .decode(
                                                        FlashInventory.root(
                                                                "base64 -w 0 "
                                                                        + q(
                                                                                source
                                                                                        + "/module.prop"),
                                                                10000)));
                        if (!FlashModules.matches(before, after))
                            throw new IOException("Module changed during backup");
                        if (enabled != moduleEnabled(item.part))
                            throw new IOException("Module enable state changed during backup");
                    } else if (item.kind.equals("module_zip")) {
                        File source = new File(item.source);
                        if (!FlashModules.matches(item.metadata, FlashModules.inspect(source)))
                            throw new IOException("ZIP differs from the installed version");
                        JSONObject installedModule =
                                FlashModules.properties(
                                        Base64.getDecoder()
                                                .decode(
                                                        FlashInventory.root(
                                                                "base64 -w 0 "
                                                                        + q(
                                                                                "/data/adb/modules/"
                                                                                        + FlashPolicy
                                                                                                .moduleId(
                                                                                                        item.part)
                                                                                        + "/module.prop"),
                                                                10000)));
                        if (!FlashModules.matches(item.metadata, installedModule))
                            throw new IOException(
                                    "Installed module changed; scan and match originals again");
                        component
                                .put("enabled", moduleEnabled(item.part))
                                .put("installedModule", installedModule);
                        copy(source, new File(folder, "original.zip"));
                        if (!FlashModules.matches(
                                item.metadata,
                                FlashModules.inspect(new File(folder, "original.zip"))))
                            throw new IOException("Original ZIP changed while copying");
                        FlashModules.verifyPayload(new File(folder, "original.zip"));
                        component.put(
                                "sha256", FlashArchive.hash(new File(folder, "original.zip")));
                    } else if (item.kind.equals("storage_all") || item.kind.equals("vox_files")) {
                        if (item.kind.equals("storage_all")) {
                            requireMounted(context, item.source);
                        }
                        requireSource(item.source);
                        snapshot(item.source, new File(folder, "files.tar"), false);
                    } else if (item.kind.equals("root_custom")) {
                        String source = customRootPath(item.source);
                        if (store.root
                                .getCanonicalPath()
                                .startsWith(new File(source).getCanonicalPath() + File.separator))
                            throw new IOException(
                                    "This root contains Vox's active backup staging. Select its"
                                            + " individual child directories instead");
                        try {
                            requireSource(source);
                        } catch (AbsentComponent absent) {
                            throw new IOException(
                                    "Configured root source does not exist; it was not backed up");
                        }
                        snapshot(source, new File(folder, "recovery.tar"), true);
                    } else if (item.kind.equals("files"))
                        snapshot(storagePath(item.source), new File(folder, "files.tar"), false);
                    else if (item.kind.equals("system_snapshot")) {
                        String source = FlashInventory.SNAPSHOTS.get(item.part);
                        if (source == null) throw new IOException("Unknown snapshot");
                        requireSource(source);
                        snapshot(source, new File(folder, "recovery.tar"), true);
                    } else if(item.kind.equals("system_provider")){
                        JSONArray captured=new JSONArray(),absent=new JSONArray();
                        String[][] roots={{"credentialRoot","credential-protected.tar"},{"deviceRoot","device-protected.tar"}};
                        for(String[] root:roots){String path=item.metadata.optString(root[0]);if(path.isEmpty())continue;
                            try{requireSource(path);snapshot(path,new File(folder,root[1]),false);captured.put(path);}catch(AbsentComponent missing){absent.put(path);}}
                        if(captured.length()==0)throw new IOException("No readable provider data roots were captured");
                        component.put("capturedRoots",captured).put("absentRoots",absent).put("consistency","Live provider filesystem recovery; no automatic database transplant");
                    } else if (item.kind.equals("system_report")) {
                        String command = FlashInventory.REPORTS.get(item.part);
                        if (command == null) throw new IOException("Unknown report");
                        File report = new File(folder, "reference.txt");
                        // Redirect to disk: do not truncate large permission/AppOps dumps in
                        // RootShell.
                        rootOutput("( " + command + " )", report, 120000);
                    } else throw new IOException("Unsupported component");
                    manifest.getJSONArray("components").put(component);
                } catch (AbsentComponent absent) {
                    FlashArchive.remove(folder);
                    manifest.getJSONArray("notApplicable")
                            .put(
                                    new JSONObject()
                                            .put("selection", item.id)
                                            .put("label", item.label)
                                            .put("reason", absent.getMessage()));
                } catch (InterruptedIOException interrupted) {
                    throw interrupted;
                } catch (Exception failed) {
                    FlashArchive.remove(folder);
                    manifest.getJSONArray("failures")
                            .put(
                                    new JSONObject()
                                            .put("selection", item.id)
                                            .put("label", item.label)
                                            .put("reason", failure(failed)));
                }
            }
            if (manifest.getJSONArray("components").length() == 0) {
                store.write("last-report.json", manifest);
                throw new IOException("No components were captured; see compatibility report");
            }
            FlashArchive.write(part, payload, manifest, password, compress, progress);
            // Reopen with the actual password and verify every entry before publishing a completed
            // backup.
            File verification = new File(work, "verify");
            FlashArchive.read(part, verification, password, progress);
            FlashArchive.remove(verification);
            try (RandomAccessFile sync = new RandomAccessFile(part, "rw")) {
                sync.getFD().sync();
            }
            Files.move(part.toPath(), output.toPath());
            JSONObject history =
                    new JSONObject()
                            .put("file", output.getName())
                            .put("sha256", FlashArchive.hash(output))
                            .put("size", output.length())
                            .put("created", System.currentTimeMillis())
                            .put("components", manifest.getJSONArray("components").length())
                            .put("failures", manifest.getJSONArray("failures"))
                            .put("notApplicable", manifest.getJSONArray("notApplicable"))
                            .put("remote", "Destination required; remote integrity unverified");
            store.write(output.getName() + ".json", history);
            store.write("pending-destination.json", new JSONObject().put("file", output.getName()));
            store.write("last-report.json", manifest);
            FlashNotices.destination(context, output.getName());
            return output;
        } finally {
            Arrays.fill(password, '\0');
            Files.deleteIfExists(part.toPath());
            FlashArchive.remove(work);
        }
    }

    private static boolean moduleEnabled(String id) throws Exception {
        return FlashInventory.root(
                        "if [ -f "
                                + q("/data/adb/modules/" + FlashPolicy.moduleId(id) + "/disable")
                                + " ]; then echo disabled; else echo enabled; fi",
                        10000)
                .equals("enabled");
    }

    private static void requireMounted(Context context, String source) throws Exception {
        for (android.os.storage.StorageVolume volume :
                context.getSystemService(android.os.storage.StorageManager.class)
                        .getStorageVolumes())
            if (volume.getDirectory() != null
                    && volume.getState().equals(android.os.Environment.MEDIA_MOUNTED)
                    && volume.getDirectory()
                            .getCanonicalPath()
                            .equals(new File(source).getCanonicalPath())) return;
        throw new IOException(
                "Selected storage volume is not mounted; selected files were not backed up");
    }

    private static PackageInfo assertCurrent(Context context, FlashInventory.Item item)
            throws Exception {
        PackageInfo info = installed(context, item.pkg);
        if (info.getLongVersionCode() != item.metadata.getLong("versionCode")
                || !FlashInventory.packageMetadata(info)
                        .getJSONArray("signatures")
                        .toString()
                        .equals(item.metadata.getJSONArray("signatures").toString()))
            throw new IOException("Application changed since inventory; scan again before backup");
        return info;
    }

    static void captureApks(Context context, String pkg, File folder) throws Exception {
        PackageInfo before = installed(context, pkg);
        List<String> paths = new ArrayList<>();
        paths.add(before.applicationInfo.sourceDir);
        if (before.applicationInfo.splitSourceDirs != null)
            paths.addAll(Arrays.asList(before.applicationInfo.splitSourceDirs));
        int i = 0;
        for (String path : paths) {
            File destination = new File(folder, i == 0 ? "base.apk" : "split-" + i + ".apk");
            if (new File(path).canRead()) copy(new File(path), destination);
            else rootOutput("cat " + q(path), destination, 120000);
            i++;
        }
        PackageInfo after = installed(context, pkg);
        if (before.getLongVersionCode() != after.getLongVersionCode()
                || !Arrays.equals(
                        before.applicationInfo.splitSourceDirs,
                        after.applicationInfo.splitSourceDirs)
                || !before.applicationInfo.sourceDir.equals(after.applicationInfo.sourceDir))
            throw new IOException("Application updated during APK capture");
    }

    static void snapshot(String path, File destination, boolean allowFile) throws Exception {
        preventRecursiveSnapshot(path, destination);
        String measured = FlashInventory.root("du -sk " + q(path), 30000).split("\\s+", 2)[0];
        FlashArchive.space(
                destination.getParentFile(), Math.multiplyExact(Long.parseLong(measured), 1024L));
        File source = new File(path);
        String command;
        if (allowFile) {
            StringBuilder fileArgs = new StringBuilder("set -- " + q(source.getName()));
            if (source.getName().endsWith(".db")
                    || source.getName().endsWith(".sqlite")
                    || source.getName().endsWith(".sqlite3"))
                for (String suffix : Arrays.asList("-wal", "-shm", "-journal"))
                    fileArgs.append("\nif [ -f ")
                            .append(q(path + suffix))
                            .append(" ]; then set -- \"$@\" ")
                            .append(q(source.getName() + suffix))
                            .append("; fi");
            command =
                    "if [ -d "
                            + q(path)
                            + " ]; then tar -cf "
                            + q(destination.getAbsolutePath())
                            + " -C "
                            + q(path)
                            + " .; else test -f "
                            + q(path)
                            + "\n"
                            + fileArgs
                            + "\ntar -cf "
                            + q(destination.getAbsolutePath())
                            + " -C "
                            + q(source.getParent())
                            + " \"$@\"; fi";
        } else
            command =
                    "test -d "
                            + q(path)
                            + "\ntar -cf "
                            + q(destination.getAbsolutePath())
                            + " -C "
                            + q(path)
                            + " .";
        rootOutputCommand(command, destination, 300000);
    }

    static void snapshotExcluding(String path, File destination, List<String> excluded)
            throws Exception {
        preventRecursiveSnapshot(path, destination);
        if (excluded.isEmpty()) {
            snapshot(path, destination, false);
            return;
        }
        String measured = FlashInventory.root("du -sk " + q(path), 30000).split("\\s+", 2)[0];
        FlashArchive.space(
                destination.getParentFile(), Math.multiplyExact(Long.parseLong(measured), 1024L));
        StringBuilder command =
                new StringBuilder(
                        "test -d " + q(path) + "\ntar -cf " + q(destination.getAbsolutePath()));
        for (String part : excluded) {
            if (!FlashPolicy.DATA.contains(part) || part.equals("device_protected"))
                throw new IOException("Invalid private-directory exclusion");
            command.append(' ').append(q("--exclude=./" + part));
        }
        command.append(" -C ").append(q(path)).append(" .");
        rootOutputCommand(command.toString(), destination, 300000);
    }

    private static final class AbsentComponent extends IOException {
        AbsentComponent() {
            super(
                    "Directory/file is not present; not applicable for this installed app or"
                            + " configuration");
        }
    }

    private static void preventRecursiveSnapshot(String path, File destination) throws Exception {
        String real = FlashInventory.root("readlink -f " + q(path), 15000),
                output = destination.getCanonicalPath();
        if (real.isEmpty() || output.equals(real) || output.startsWith(real + File.separator))
            throw new IOException(
                    "Source contains the active backup output; choose individual directories"
                            + " outside backup staging");
    }

    private static void requireSource(String path) throws Exception {
        String result =
                FlashInventory.root(
                        "if [ -e "
                                + q(path)
                                + " ]; then echo present; else p="
                                + q(new File(path).getParent())
                                + "; while [ ! -e \"$p\" ] && [ \"$p\" != / ]; do p=$(dirname"
                                + " \"$p\"); done; if [ -r \"$p\" ] && [ -x \"$p\" ]; then echo"
                                + " absent; else echo inaccessible; fi; fi",
                        15000);
        if (result.equals("absent")) throw new AbsentComponent();
        if (!result.equals("present"))
            throw new IOException("Selected source cannot be accessed; it was not backed up");
    }

    static String customRootPath(String raw) throws IOException {
        if (raw == null || raw.chars().anyMatch(c -> c < 32 || c == 127))
            throw new IOException("Invalid root source path");
        String path = new File(raw).getCanonicalPath();
        boolean permitted = false;
        for (String root :
                Arrays.asList(
                        "/data/",
                        "/system/",
                        "/vendor/",
                        "/product/",
                        "/system_ext/",
                        "/odm/",
                        "/mnt/media_rw/"))
            if (path.startsWith(root) || path.equals(root.substring(0, root.length() - 1)))
                permitted = true;
        if (!permitted)
            throw new IOException(
                    "Choose an ordinary filesystem path under /data, /system, /vendor, /product,"
                            + " /system_ext, /odm or mounted media; virtual filesystems and block"
                            + " devices are not supported");
        return path;
    }

    static void rootOutput(String command, File destination, long timeout) throws Exception {
        rootOutputCommand(command + " > " + q(destination.getAbsolutePath()), destination, timeout);
    }

    private static void rootOutputCommand(String command, File destination, long timeout)
            throws Exception {
        FlashArchive.space(destination.getParentFile(), 65536);
        // The file lives in the app's private 0700 directory, never /sdcard or a shared /tmp path.
        FlashInventory.root(
                command
                        + "\nchown "
                        + Process.myUid()
                        + ":"
                        + Process.myUid()
                        + " "
                        + q(destination.getAbsolutePath())
                        + "\nchmod 600 "
                        + q(destination.getAbsolutePath()),
                timeout);
        if (!destination.isFile() || destination.length() == 0)
            throw new IOException("Snapshot is empty or unreadable");
        FlashArchive.space(destination.getParentFile(), 0);
    }

    static PackageInfo installed(Context context, String pkg) throws Exception {
        return context.getPackageManager()
                .getPackageInfo(
                        FlashPolicy.packageName(pkg), PackageManager.GET_SIGNING_CERTIFICATES);
    }

    static String dataPath(PackageInfo info, String part) throws IOException {
        if (!FlashPolicy.DATA.contains(part))
            throw new IOException("Unknown private data component");
        return part.equals("device_protected")
                ? info.applicationInfo.deviceProtectedDataDir
                : info.applicationInfo.dataDir + "/" + part;
    }

    static void protect(Context context, PackageInfo info) throws Exception {
        protectBackup(context, info);
        String[] same = context.getPackageManager().getPackagesForUid(info.applicationInfo.uid);
        if (info.sharedUserId != null || same == null || same.length != 1)
            throw new IOException(
                    "Shared-UID data is preserved for manual migration; automatic overwrite is"
                            + " refused");
        android.content.pm.ResolveInfo homeInfo =
                context.getPackageManager()
                        .resolveActivity(
                                new android.content.Intent(android.content.Intent.ACTION_MAIN)
                                        .addCategory(android.content.Intent.CATEGORY_HOME),
                                0);
        if (homeInfo != null
                && homeInfo.activityInfo != null
                && info.packageName.equals(homeInfo.activityInfo.packageName))
            throw new IOException(
                    "Active launcher data cannot be overwritten; select another launcher before"
                            + " restoring");
    }

    static void protectBackup(Context context, PackageInfo info) throws Exception {
        if (info.packageName.equals(context.getPackageName())
                || (info.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                || info.applicationInfo.uid < 10000
                || info.applicationInfo.uid == Process.myUid())
            throw new IOException(
                    "Live Vox, system or shared-UID data requires an application-specific"
                            + " exporter");
        String[] same = context.getPackageManager().getPackagesForUid(info.applicationInfo.uid);
        if (same == null || same.length == 0)
            throw new IOException("Unknown UID is not safe to stop");
        for (String pkg : same) {
            PackageInfo peer = installed(context, pkg);
            if (peer.applicationInfo.uid != info.applicationInfo.uid
                    || (peer.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    || peer.packageName.equals(context.getPackageName()))
                throw new IOException(
                        "This UID includes a protected app; a live recovery snapshot can be"
                                + " selected through custom root files instead");
        }
    }

    static void stopBackup(Context context, PackageInfo info) throws Exception {
        protectBackup(context, info);
        String[] packages = context.getPackageManager().getPackagesForUid(info.applicationInfo.uid);
        if (packages == null)
            throw new IOException("Cannot resolve all applications sharing the source UID");
        for (String pkg : packages)
            FlashInventory.root(
                    "am force-stop --user "
                            + (Process.myUid() / 100000)
                            + " "
                            + q(FlashPolicy.packageName(pkg)),
                    15000);
        stopped(info);
    }

    static void stop(PackageInfo info) throws Exception {
        int user = Process.myUid() / 100000;
        FlashInventory.root("am force-stop --user " + user + " " + q(info.packageName), 15000);
        stopped(info);
    }

    static void stopped(PackageInfo info) throws Exception {
        String status =
                FlashInventory.root(
                        "uids=$(ps -A -o UID)\n"
                                + "state=stopped\n"
                                + "for value in $uids; do if [ \"$value\" = "
                                + q(String.valueOf(info.applicationInfo.uid))
                                + " ]; then state=running; break; fi; done\necho \"$state\"",
                        15000);
        if (!status.equals("stopped"))
            throw new IOException(
                    "App is still running or process state is uncertain; consistent snapshot"
                            + " refused");
    }

    static String storagePath(String raw) throws IOException {
        if (raw == null || raw.contains("\n") || raw.contains("\r"))
            throw new IOException("Invalid storage path");
        String path = new File(raw).getCanonicalPath();
        String base = android.os.Environment.getExternalStorageDirectory().getCanonicalPath();
        if (!path.startsWith(base + "/")
                || path.equals(base + "/Android")
                || path.startsWith(base + "/Android/"))
            throw new IOException(
                    "Choose a directory below shared internal storage, outside Android app"
                            + " storage");
        return path;
    }

    static void copy(File source, File destination) throws Exception {
        FlashArchive.space(destination.getParentFile(), source.length());
        try (InputStream in = new FileInputStream(source);
                OutputStream out = new FileOutputStream(destination)) {
            FlashArchive.copy(in, out, source.length(), destination.getParentFile());
        }
        if (source.length() != destination.length())
            throw new IOException("Source changed during copy");
    }

    static String failure(Exception e) {
        if (e instanceof IOException) return e.getMessage() == null ? "I/O failed" : e.getMessage();
        if (e instanceof PackageManager.NameNotFoundException)
            return "Application is no longer installed";
        return "Component could not be captured or validated ("
                + e.getClass().getSimpleName()
                + ")";
    }

    static String q(String value) {
        return RootShell.quote(value);
    }
}

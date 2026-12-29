package dev.voxvargr.automation;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.ParcelFileDescriptor;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/**
 * Real Android filesystem/UID/restorecon commands through the isolated emulator's shell root. Does
 * not establish any production su/root-framework or physical-ROM acceptance.
 */
@RunWith(AndroidJUnit4.class)
public final class FlashRootFixtureTest {
    private final Context context = ApplicationProvider.getApplicationContext();
    private static final String PACKAGE = "dev.voxvargr.flashfixture";
    private PackageInfo info;
    private final char[] password = "isolated root fixture backup password".toCharArray();

    @Before
    public void setup() throws Exception {
        Assume.assumeTrue(
                "true"
                        .equals(
                                InstrumentationRegistry.getArguments()
                                        .getString("flash_rootfixture")));
        FlashInventory.fixtureRoot.set(this::shell);
        info = FlashEngine.installed(context, PACKAGE);
        new FlashStore(context).write("restore-journal.json", new JSONObject());
        for (String part : Arrays.asList("shared_prefs", "databases", "files")) {
            String path = FlashEngine.dataPath(info, part);
            FlashInventory.root(
                    "mkdir -p "
                            + FlashEngine.q(path)
                            + "\nprintf original > "
                            + FlashEngine.q(path + "/fixture")
                            + "\nchown -R "
                            + info.applicationInfo.uid
                            + ":"
                            + info.applicationInfo.uid
                            + " "
                            + FlashEngine.q(info.applicationInfo.dataDir)
                            + "\nrestorecon -RF "
                            + FlashEngine.q(info.applicationInfo.dataDir),
                    30000);
        }
        File sqlite =
                new File(
                        context.getCacheDir(), "flash-sqlite-fixture-" + UUID.randomUUID() + ".db");
        android.database.sqlite.SQLiteDatabase database =
                android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(sqlite, null);
        try {
            database.enableWriteAheadLogging();
            database.execSQL("CREATE TABLE fixture(value TEXT)");
            database.execSQL("INSERT INTO fixture VALUES ('original SQLite row')");
            String destination = FlashEngine.dataPath(info, "databases") + "/actual.db";
            FlashInventory.root(
                    "cp "
                            + FlashEngine.q(sqlite.getAbsolutePath())
                            + " "
                            + FlashEngine.q(destination)
                            + "\nif [ -f "
                            + FlashEngine.q(sqlite.getAbsolutePath() + "-wal")
                            + " ]; then cp "
                            + FlashEngine.q(sqlite.getAbsolutePath() + "-wal")
                            + " "
                            + FlashEngine.q(destination + "-wal")
                            + "; fi"
                            + "\nchown -R "
                            + info.applicationInfo.uid
                            + ":"
                            + info.applicationInfo.uid
                            + " "
                            + FlashEngine.q(FlashEngine.dataPath(info, "databases")),
                    30000);
        } finally {
            database.close();
            Files.deleteIfExists(sqlite.toPath());
        }
    }

    @After
    public void cleanup() {
        FlashInventory.fixtureRoot.remove();
    }

    @Test
    public void sameRomPrivateDataSelectiveRestoreOwnershipAndCrossRomRefusal() throws Exception {
        List<FlashInventory.Item> items = new ArrayList<>();
        for (String part : Arrays.asList("shared_prefs", "databases", "files"))
            items.add(
                    new FlashInventory.Item(
                            "app:" + PACKAGE + ":" + part,
                            part,
                            "Applications & Data",
                            "app_data",
                            PACKAGE,
                            part,
                            FlashEngine.dataPath(info, part),
                            -1,
                            FlashInventory.packageMetadata(info)));
        File backup = FlashEngine.create(context, items, password.clone(), true, p -> {});
        File imported =
                new File(new FlashStore(context).staging, "root-import-" + UUID.randomUUID());
        try {
            JSONObject manifest = FlashArchive.read(backup, imported, password, p -> {});
            assertEquals(0, manifest.getJSONArray("failures").length());
            assertEquals(3, manifest.getJSONArray("components").length());
            for (String part : Arrays.asList("shared_prefs", "databases", "files"))
                write(part, "changed");
            JSONObject report =
                    FlashRestore.restore(
                            context, imported, manifest, Collections.singleton("c000000"), p -> {});
            assertEquals(
                    "restored",
                    report.getJSONArray("results").getJSONObject(0).getString("status"));
            assertEquals("original", read("shared_prefs"));
            assertEquals("changed", read("files"));
            assertEquals("changed", read("databases"));
            assertEquals(
                    String.valueOf(info.applicationInfo.uid),
                    FlashInventory.root(
                            "stat -c %u "
                                    + FlashEngine.q(FlashEngine.dataPath(info, "shared_prefs")),
                            15000));
            assertTrue(
                    FlashInventory.root(
                                    "ls -Zd "
                                            + FlashEngine.q(
                                                    FlashEngine.dataPath(info, "shared_prefs")),
                                    15000)
                            .contains("app_data_file"));
            JSONObject otherRom = new JSONObject(manifest.toString());
            otherRom.getJSONObject("device").put("fingerprint", "different-rom/build");
            JSONObject rejected =
                    FlashRestore.restore(
                            context, imported, otherRom, Collections.singleton("c000002"), p -> {});
            assertEquals(
                    "failed",
                    rejected.getJSONArray("results").getJSONObject(2).getString("status"));
            assertEquals("changed", read("files"));
            JSONObject all =
                    FlashRestore.restore(
                            context,
                            imported,
                            manifest,
                            new HashSet<>(Arrays.asList("c000000", "c000001", "c000002")),
                            p -> {});
            for (int i = 0; i < 3; i++)
                assertEquals(
                        "restored",
                        all.getJSONArray("results").getJSONObject(i).getString("status"));
            for (String part : Arrays.asList("shared_prefs", "databases", "files"))
                assertEquals("original", read(part));
            File checked =
                    new File(
                            context.getCacheDir(),
                            "flash-sqlite-check-" + UUID.randomUUID() + ".db");
            String restored = FlashEngine.dataPath(info, "databases") + "/actual.db";
            FlashInventory.root(
                    "cp "
                            + FlashEngine.q(restored)
                            + " "
                            + FlashEngine.q(checked.getAbsolutePath())
                            + "\nif [ -f "
                            + FlashEngine.q(restored + "-wal")
                            + " ]; then cp "
                            + FlashEngine.q(restored + "-wal")
                            + " "
                            + FlashEngine.q(checked.getAbsolutePath() + "-wal")
                            + "; fi"
                            + "\nchown "
                            + android.os.Process.myUid()
                            + ":"
                            + android.os.Process.myUid()
                            + " "
                            + FlashEngine.q(checked.getAbsolutePath())
                            + "\nif [ -f "
                            + FlashEngine.q(checked.getAbsolutePath() + "-wal")
                            + " ]; then chown "
                            + android.os.Process.myUid()
                            + ":"
                            + android.os.Process.myUid()
                            + " "
                            + FlashEngine.q(checked.getAbsolutePath() + "-wal")
                            + "; fi",
                    30000);
            android.database.sqlite.SQLiteDatabase db =
                    android.database.sqlite.SQLiteDatabase.openDatabase(
                            checked.getAbsolutePath(),
                            null,
                            android.database.sqlite.SQLiteDatabase.OPEN_READWRITE);
            try (android.database.Cursor rows = db.rawQuery("SELECT value FROM fixture", null);
                    android.database.Cursor integrity =
                            db.rawQuery("PRAGMA integrity_check", null)) {
                assertTrue(rows.moveToFirst());
                assertEquals("original SQLite row", rows.getString(0));
                assertTrue(integrity.moveToFirst());
                assertEquals("ok", integrity.getString(0));
            } finally {
                db.close();
                Files.deleteIfExists(checked.toPath());
            }
        } finally {
            FlashArchive.remove(imported);
            Files.deleteIfExists(backup.toPath());
        }
    }

    @Test
    public void interruptedSwapBlocksFurtherRestoresAndRollsBackBeforeImage() throws Exception {
        String part = "shared_prefs";
        FlashInventory.Item item =
                new FlashInventory.Item(
                        "app:" + PACKAGE + ":" + part,
                        part,
                        "Applications & Data",
                        "app_data",
                        PACKAGE,
                        part,
                        FlashEngine.dataPath(info, part),
                        -1,
                        FlashInventory.packageMetadata(info));
        File backup =
                FlashEngine.create(
                        context, Collections.singletonList(item), password.clone(), true, p -> {});
        File imported =
                new File(new FlashStore(context).staging, "root-import-" + UUID.randomUUID());
        try {
            JSONObject manifest = FlashArchive.read(backup, imported, password, p -> {});
            write(part, "before-restore");
            FlashInventory.fixtureRoot.set(
                    (command, timeout) ->
                            shell(
                                    command.contains(".voxflash-new-")
                                            ? command.replace(
                                                    "\nrestorecon -RF ", "\nfalse\nrestorecon -RF ")
                                            : command,
                                    timeout));
            JSONObject result =
                    FlashRestore.restore(
                            context, imported, manifest, Collections.singleton("c000000"), p -> {});
            assertEquals(
                    "failed", result.getJSONArray("results").getJSONObject(0).getString("status"));
            assertTrue(new FlashStore(context).read("restore-journal.json").getBoolean("pending"));
            FlashInventory.fixtureRoot.set(this::shell);
            FlashRestore.rollback(context);
            assertEquals("before-restore", read(part));
            assertFalse(new FlashStore(context).read("restore-journal.json").getBoolean("pending"));
        } finally {
            FlashInventory.fixtureRoot.set(this::shell);
            FlashArchive.remove(imported);
            Files.deleteIfExists(backup.toPath());
        }
    }

    @Test
    public void exactApkAndSplitSetReinstallsThroughPackageManager() throws Exception {
        assertNotNull(info.applicationInfo.splitSourceDirs);
        assertEquals(1, info.applicationInfo.splitSourceDirs.length);
        FlashInventory.Item apk =
                new FlashInventory.Item(
                        "app:" + PACKAGE + ":apk",
                        "Split fixture",
                        "Applications & Data",
                        "apk",
                        PACKAGE,
                        "apk",
                        "",
                        -1,
                        FlashInventory.packageMetadata(info));
        File backup =
                FlashEngine.create(
                        context, Collections.singletonList(apk), password.clone(), false, p -> {});
        File imported =
                new File(new FlashStore(context).staging, "apk-import-" + UUID.randomUUID());
        try {
            JSONObject manifest = FlashArchive.read(backup, imported, password, p -> {});
            assertEquals(0, manifest.getJSONArray("failures").length());
            assertTrue(new File(imported, "payload/c000000/base.apk").isFile());
            assertTrue(new File(imported, "payload/c000000/split-1.apk").isFile());
            JSONObject result =
                    FlashRestore.restore(
                            context, imported, manifest, Collections.singleton("c000000"), p -> {});
            assertEquals(
                    "restored",
                    result.getJSONArray("results").getJSONObject(0).getString("status"));
            PackageInfo actual = FlashEngine.installed(context, PACKAGE);
            assertEquals(7, actual.getLongVersionCode());
            assertEquals(1, actual.applicationInfo.splitSourceDirs.length);
        } finally {
            FlashArchive.remove(imported);
            Files.deleteIfExists(backup.toPath());
        }
    }

    @Test
    public void wholePrivateSnapshotPreservesUnknownFilesWithoutDuplicatingSelectedComponents()
            throws Exception {
        String unknown = info.applicationInfo.dataDir + "/unfamiliar/subtree/weights.bin";
        FlashInventory.root(
                "mkdir -p "
                        + FlashEngine.q(new File(unknown).getParent())
                        + "\nprintf 'opaque unknown model bytes' > "
                        + FlashEngine.q(unknown),
                15000);
        JSONObject metadata = FlashInventory.packageMetadata(info);
        FlashInventory.Item whole =
                new FlashInventory.Item(
                        "whole",
                        "Whole unknown private directory",
                        "Applications & Data",
                        "app_raw",
                        PACKAGE,
                        "whole_private",
                        info.applicationInfo.dataDir,
                        -1,
                        metadata);
        FlashInventory.Item files =
                new FlashInventory.Item(
                        "files",
                        "Files",
                        "Applications & Data",
                        "app_data",
                        PACKAGE,
                        "files",
                        FlashEngine.dataPath(info, "files"),
                        -1,
                        metadata);
        File
                backup =
                        FlashEngine.create(
                                context,
                                Arrays.asList(whole, files),
                                password.clone(),
                                true,
                                p -> {}),
                imported =
                        new File(
                                new FlashStore(context).staging,
                                "whole-import-" + UUID.randomUUID());
        try {
            JSONObject manifest = FlashArchive.read(backup, imported, password, p -> {});
            assertEquals(0, manifest.getJSONArray("failures").length());
            assertEquals(2, manifest.getJSONArray("components").length());
            File raw = new File(imported, "payload/c000000/data.tar"),
                    granular = new File(imported, "payload/c000001/data.tar");
            String rawListing =
                    FlashInventory.root("tar -tf " + FlashEngine.q(raw.getAbsolutePath()), 15000);
            assertTrue(rawListing.contains("unfamiliar/subtree/weights.bin"));
            assertFalse(rawListing.contains("./files/fixture"));
            assertEquals(
                    "opaque unknown model bytes",
                    FlashInventory.root(
                            "tar -xOf "
                                    + FlashEngine.q(raw.getAbsolutePath())
                                    + " ./unfamiliar/subtree/weights.bin",
                            15000));
            assertTrue(
                    FlashInventory.root(
                                    "tar -tf " + FlashEngine.q(granular.getAbsolutePath()), 15000)
                            .contains("fixture"));
        } finally {
            FlashArchive.remove(imported);
            Files.deleteIfExists(backup.toPath());
        }
    }

    @Test
    public void exactInstallerIsBackedUpWithoutFrameworkDetectionAndMissingVersionIsNotSubstituted()
            throws Exception {
        String module = "vox_flash_fixture", directory = "/data/adb/modules/" + module;
        File cache = new File(new FlashStore(context).root, "module-sources");
        FlashArchive.mkdir(cache);
        File zip = new File(cache, "fixture-" + UUID.randomUUID() + ".zip");
        String props = "id=" + module + "\nname=Fixture installer\nversion=1.0\nversionCode=1\n";
        try (java.util.zip.ZipOutputStream out =
                new java.util.zip.ZipOutputStream(new FileOutputStream(zip))) {
            out.putNextEntry(new java.util.zip.ZipEntry("module.prop"));
            out.write(props.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new java.util.zip.ZipEntry("service.sh"));
            out.write(
                    "#!/system/bin/sh\n# fixture only; never executed\n"
                            .getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        File backup = null,
                imported =
                        new File(
                                new FlashStore(context).staging,
                                "module-import-" + UUID.randomUUID());
        try {
            FlashInventory.root(
                    "mkdir -p "
                            + FlashEngine.q(directory)
                            + "\nprintf %s "
                            + FlashEngine.q(props)
                            + " > "
                            + FlashEngine.q(directory + "/module.prop"),
                    15000);
            JSONObject metadata = FlashModules.properties(props.getBytes(StandardCharsets.UTF_8));
            FlashInventory.Item selected =
                    new FlashInventory.Item(
                            "module:" + module,
                            "Fixture module",
                            "Root Modules",
                            "module_snapshot",
                            "",
                            module,
                            directory,
                            -1,
                            metadata);
            FlashPreparation.Plan plan =
                    FlashPreparation.modules(context, Collections.singletonList(selected), p -> {});
            assertEquals(0, plan.failures.length());
            assertEquals(1, plan.items.size());
            assertEquals("module_zip", plan.items.get(0).kind);
            backup =
                    FlashEngine.create(
                            context, plan.items, password.clone(), true, p -> {}, plan.failures);
            JSONObject manifest = FlashArchive.read(backup, imported, password, p -> {});
            assertEquals(
                    "module_zip",
                    manifest.getJSONArray("components").getJSONObject(0).getString("kind"));
            assertEquals(
                    FlashArchive.hash(zip),
                    FlashArchive.hash(new File(imported, "payload/c000000/original.zip")));
            String newer =
                    props.replace("version=1.0", "version=1.1")
                            .replace("versionCode=1", "versionCode=2");
            FlashInventory.root(
                    "printf %s "
                            + FlashEngine.q(newer)
                            + " > "
                            + FlashEngine.q(directory + "/module.prop"),
                    15000);
            JSONObject newerMetadata =
                    FlashModules.properties(newer.getBytes(StandardCharsets.UTF_8));
            FlashInventory.Item missing =
                    new FlashInventory.Item(
                            "module:" + module,
                            "Fixture module newer",
                            "Root Modules",
                            "module_snapshot",
                            "",
                            module,
                            directory,
                            -1,
                            newerMetadata);
            FlashPreparation.Plan fallback =
                    FlashPreparation.modules(context, Collections.singletonList(missing), p -> {});
            assertEquals(1, fallback.failures.length());
            assertEquals("module_snapshot", fallback.items.get(0).kind);
        } finally {
            FlashArchive.remove(imported);
            if (backup != null) Files.deleteIfExists(backup.toPath());
            Files.deleteIfExists(zip.toPath());
            FlashInventory.root("rm -rf " + FlashEngine.q(directory), 15000);
        }
    }

    private void write(String part, String value) throws Exception {
        FlashInventory.root(
                "printf "
                        + FlashEngine.q(value)
                        + " > "
                        + FlashEngine.q(FlashEngine.dataPath(info, part) + "/fixture"),
                15000);
    }

    private String read(String part) throws Exception {
        return FlashInventory.root(
                "cat " + FlashEngine.q(FlashEngine.dataPath(info, part) + "/fixture"), 15000);
    }

    private RootShell.ShellResult shell(String command, long timeout) {
        try {
            ParcelFileDescriptor[] pipes =
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .executeShellCommandRw("su 0 timeout 120 sh");
            try (OutputStream input = new ParcelFileDescriptor.AutoCloseOutputStream(pipes[1])) {
                input.write(
                        ("exec 2>&1\n(\n"
                                        + command
                                        + "\n"
                                        + ")\n"
                                        + "status=$?\n"
                                        + "printf '\\n"
                                        + "__VOX_FIXTURE_EXIT_%s\\n"
                                        + "' \"$status\"\n")
                                .getBytes(StandardCharsets.UTF_8));
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream output = new ParcelFileDescriptor.AutoCloseInputStream(pipes[0])) {
                byte[] buffer = new byte[4096];
                int n;
                while ((n = output.read(buffer)) != -1) {
                    if (bytes.size() + n > 256 * 1024)
                        throw new IOException("Fixture output limit");
                    bytes.write(buffer, 0, n);
                }
            }
            String output = bytes.toString("UTF-8");
            int split = output.lastIndexOf("__VOX_FIXTURE_EXIT_");
            if (split < 0) return RootShell.ShellResult.failure("Fixture shell failed");
            int code = Integer.parseInt(output.substring(split + 19).trim());
            return new RootShell.ShellResult(code == 0, code, output.substring(0, split));
        } catch (Exception error) {
            return RootShell.ShellResult.failure(
                    "Fixture shell failed: " + error.getClass().getSimpleName());
        }
    }
}

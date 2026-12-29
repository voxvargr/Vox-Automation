package dev.voxvargr.automation;

import static org.junit.Assert.*;

import android.content.Context;
import android.net.Uri;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

@RunWith(AndroidJUnit4.class)
public final class FlashAndroidTest {
    private static final char[] PASSWORD = "isolated emulator backup password".toCharArray();
    private final Context context = ApplicationProvider.getApplicationContext();

    private FlashInventory.Item portable() throws Exception {
        return new FlashInventory.Item(
                "vox:portable",
                "Portable Vox settings",
                "Vox Ecosystem",
                "portable",
                context.getPackageName(),
                "portable",
                "",
                -1,
                FlashInventory.packageMetadata(
                        FlashEngine.installed(context, context.getPackageName())));
    }

    @Test
    public void encryptedPortableBackupRestoresOnlySelectedSettings() throws Exception {
        boolean prior =
                AutomationPrefs.get(context).getBoolean(AutomationPrefs.ENABLED_TRUCK, true);
        File archive = null,
                imported = new File(new FlashStore(context).staging, "test-" + UUID.randomUUID());
        try {
            AutomationPrefs.get(context)
                    .edit()
                    .putBoolean(AutomationPrefs.ENABLED_TRUCK, false)
                    .commit();
            archive =
                    FlashEngine.create(
                            context,
                            Collections.singletonList(portable()),
                            PASSWORD.clone(),
                            true,
                            p -> {});
            AutomationPrefs.get(context)
                    .edit()
                    .putBoolean(AutomationPrefs.ENABLED_TRUCK, true)
                    .commit();
            JSONObject manifest = FlashArchive.read(archive, imported, PASSWORD, p -> {});
            JSONObject report =
                    FlashRestore.restore(
                            context, imported, manifest, Collections.singleton("c000000"), p -> {});
            assertEquals(
                    "restored",
                    report.getJSONArray("results").getJSONObject(0).getString("status"));
            assertFalse(
                    AutomationPrefs.get(context).getBoolean(AutomationPrefs.ENABLED_TRUCK, true));
            assertFalse(AutomationPrefs.get(context).getBoolean(Forwarding.ENABLED, true));
            assertFalse(AutomationPrefs.get(context).getBoolean(FileTransfers.PREF_RECEIVE, true));
            assertTrue(
                    new FlashStore(context)
                            .read(archive.getName() + ".json")
                            .getString("remote")
                            .contains("unverified"));
        } finally {
            AutomationPrefs.get(context)
                    .edit()
                    .putBoolean(AutomationPrefs.ENABLED_TRUCK, prior)
                    .commit();
            FlashArchive.remove(imported);
            if (archive != null) Files.deleteIfExists(archive.toPath());
        }
    }

    @Test
    public void installedApkAndItsSignerAreCapturedExactly() throws Exception {
        File folder = new File(new FlashStore(context).staging, "apk-" + UUID.randomUUID());
        FlashArchive.mkdir(folder);
        try {
            FlashEngine.captureApks(context, context.getPackageName(), folder);
            assertEquals(
                    FlashArchive.hash(new File(context.getApplicationInfo().sourceDir)),
                    FlashArchive.hash(new File(folder, "base.apk")));
            assertTrue(new File(folder, "base.apk").length() > 0);
        } finally {
            FlashArchive.remove(folder);
        }
    }

    @Test
    public void backupProviderIsReadOnlyAndRejectsEscapingPaths() throws Exception {
        FlashStore store = new FlashStore(context);
        File file = new File(store.backups, UUID.randomUUID() + ".vfa");
        Files.write(file.toPath(), new byte[] {1, 2, 3});
        try {
            Uri uri = FlashBackupProvider.uri(context, file);
            try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                assertEquals(1, in.read());
            }
            try {
                context.getContentResolver().openOutputStream(uri, "w");
                fail();
            } catch (Exception expected) {
            }
            for (String path :
                    new String[] {
                        "../secure/key-established", "%2E%2E%2Fsecret", "wrong.vfa", "a/b.vfa"
                    }) {
                try {
                    context.getContentResolver()
                            .openInputStream(
                                    Uri.parse(
                                            "content://"
                                                    + context.getPackageName()
                                                    + ".flashbackup/"
                                                    + path));
                    fail(path);
                } catch (Exception expected) {
                }
            }
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    @Test
    public void packageDetectionUsesInstalledPackageAndLabelReview() throws Exception {
        FlashInventory inventory = FlashInventory.scan(context, false);
        assertFalse(inventory.root);
        assertTrue(
                inventory.items.stream()
                        .anyMatch(
                                item ->
                                        item.pkg.equals(context.getPackageName())
                                                && item.kind.equals("portable")));
        assertFalse(
                inventory.items.stream()
                        .anyMatch(
                                item ->
                                        item.pkg.equals(context.getPackageName())
                                                && item.kind.equals("app_data")));
        assertTrue(FlashInventory.ecosystem("org.foreign.name", "Phone+").contains("label match"));
        assertTrue(
                FlashInventory.ecosystem("org.actual.ai", "Vox Plus AI").contains("label match"));
        assertNull(FlashInventory.ecosystem("org.not.vox", "Random App"));
        android.content.pm.ProviderInfo contacts=context.getPackageManager().resolveContentProvider("com.android.contacts",0);
        if(contacts!=null)assertTrue(inventory.items.stream().anyMatch(item->item.kind.equals("system_provider")&&item.pkg.equals(contacts.packageName)));
    }

    @Test
    public void scheduleStoresOnlyLocallyWrappedPasswordAndCanBeDisabled() throws Exception {
        try {
            FlashSchedule.enable(
                    context, Collections.singletonList(portable()), PASSWORD.clone(), true);
            assertTrue(new FlashStore(context).read("schedule.json").getBoolean("enabled"));
            byte[] wrapped =
                    Files.readAllBytes(
                            new File(
                                            context.getNoBackupFilesDir(),
                                            "secure/flash-schedule-password")
                                    .toPath());
            assertFalse(
                    new String(wrapped, StandardCharsets.ISO_8859_1)
                            .contains(new String(PASSWORD)));
            assertArrayEquals(
                    new String(PASSWORD).getBytes(StandardCharsets.UTF_8),
                    new SecureVault(context).read("flash-schedule-password"));
        } finally {
            FlashSchedule.disable(context);
            assertFalse(new FlashStore(context).read("schedule.json").getBoolean("enabled"));
            assertNull(new SecureVault(context).read("flash-schedule-password"));
        }
    }

    @Test
    public void interruptedOperationIsReportedWithoutImplicitRestore() throws Exception {
        FlashStore store = new FlashStore(context);
        JSONObject original = store.read("restore-journal.json");
        try {
            store.write("restore-journal.json", new JSONObject().put("pending", true));
            try {
                FlashRestore.restore(
                        context, store.staging, new JSONObject(), Collections.emptySet(), p -> {});
                fail();
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("interrupted"));
            }
        } finally {
            store.write("restore-journal.json", original);
        }
    }

    @Test
    public void staleImportedBackupCannotAuthorizeRestoreOrModuleExport() throws Exception {
        FlashManager manager = FlashManager.get(context);
        long prior = manager.importRevision;
        File original = manager.imported;
        JSONObject originalManifest = manager.manifest;
        try {
            manager.importRevision = prior + 1;
            manager.imported = context.getCacheDir();
            manager.manifest = new JSONObject();
            try {
                manager.restore(Collections.singleton("c000000"), prior);
                fail();
            } catch (IOException expected) {
                assertFalse(manager.busy());
            }
            try {
                manager.exportModule(Uri.EMPTY, "payload/c000000/original.zip", prior);
                fail();
            } catch (IOException expected) {
                assertFalse(manager.busy());
            }
        } finally {
            manager.importRevision = prior;
            manager.imported = original;
            manager.manifest = originalManifest;
        }
    }
}

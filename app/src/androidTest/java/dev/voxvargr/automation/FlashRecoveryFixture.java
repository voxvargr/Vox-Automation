package dev.voxvargr.automation;

import static org.junit.Assert.*;

import android.content.Context;
import android.os.ParcelFileDescriptor;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/** Run prepare and recover as SEPARATE invocations around an isolated emulator's pm clear. */
@RunWith(AndroidJUnit4.class)
public final class FlashRecoveryFixture {
    private final Context context = ApplicationProvider.getApplicationContext();
    private static final char[] PASSWORD = "isolated emulator backup password".toCharArray();

    @Test
    public void prepare() throws Exception {
        org.junit.Assume.assumeTrue(
                "prepare"
                        .equals(InstrumentationRegistry.getArguments().getString("flash_fixture")));
        AutomationPrefs.get(context)
                .edit()
                .putBoolean(AutomationPrefs.ENABLED_TRUCK, false)
                .commit();
        new SecureVault(context)
                .write(
                        "flash-source-fixture",
                        "old keystore must be absent after reset".getBytes(StandardCharsets.UTF_8));
        FlashInventory.Item item =
                new FlashInventory.Item(
                        "vox:portable",
                        "Portable settings",
                        "Vox Ecosystem",
                        "portable",
                        context.getPackageName(),
                        "portable",
                        "",
                        -1,
                        FlashInventory.packageMetadata(
                                FlashEngine.installed(context, context.getPackageName())));
        File backup =
                FlashEngine.create(
                        context, Collections.singletonList(item), PASSWORD.clone(), true, p -> {});
        Files.copy(
                backup.toPath(),
                new File(context.getFilesDir(), "factory-fixture.vfa").toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertTrue(backup.length() > 0);
    }

    @Test
    public void recover() throws Exception {
        org.junit.Assume.assumeTrue(
                "recover"
                        .equals(InstrumentationRegistry.getArguments().getString("flash_fixture")));
        assertNull(new SecureVault(context).read("flash-source-fixture"));
        AutomationPrefs.get(context)
                .edit()
                .putBoolean(AutomationPrefs.ENABLED_TRUCK, true)
                .commit();
        File archive = new File(context.getCacheDir(), "factory-fixture.vfa");
        try (ParcelFileDescriptor pipe =
                        InstrumentationRegistry.getInstrumentation()
                                .getUiAutomation()
                                .executeShellCommand(
                                        "cat /data/local/tmp/flash-factory-fixture.vfa");
                InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pipe);
                OutputStream out = new FileOutputStream(archive)) {
            FlashArchive.copy(in, out, 16L * 1024 * 1024, context.getCacheDir());
        }
        File extracted = new File(context.getCacheDir(), "factory-import-" + UUID.randomUUID());
        try {
            JSONObject manifest = FlashArchive.read(archive, extracted, PASSWORD, p -> {});
            JSONObject report =
                    FlashRestore.restore(
                            context,
                            extracted,
                            manifest,
                            Collections.singleton("c000000"),
                            p -> {});
            assertEquals(
                    "restored",
                    report.getJSONArray("results").getJSONObject(0).getString("status"));
            assertFalse(
                    AutomationPrefs.get(context).getBoolean(AutomationPrefs.ENABLED_TRUCK, true));
            assertNull(new SecureVault(context).read("flash-source-fixture"));
        } finally {
            FlashArchive.remove(extracted);
            Files.deleteIfExists(archive.toPath());
        }
    }
}

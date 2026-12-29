package dev.voxvargr.automation;

import android.content.Context;
import android.content.ContextWrapper;
import android.util.AtomicFile;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** Real Android AtomicFile persistence; synthetic state, no native display mutation. */
@RunWith(AndroidJUnit4.class)
public final class BrightnessPreferenceStorageTest {
    private File directory;
    private File journal;
    private BrightnessPreferenceRepository repository;

    @Before public void setup() {
        Context base = InstrumentationRegistry.getInstrumentation().getTargetContext();
        directory = new File(base.getNoBackupFilesDir(), "brightness-test-" + UUID.randomUUID());
        assertTrue(directory.mkdirs());
        Context isolated = new ContextWrapper(base) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getNoBackupFilesDir() { return directory; }
        };
        journal = new File(directory, "brightness-preference-v1.json");
        repository = new BrightnessPreferenceRepository(isolated);
    }

    @After public void cleanup() {
        File[] files = directory.listFiles();
        if (files != null) for (File file : files) assertTrue(file.delete());
        assertTrue(directory.delete());
    }

    @Test public void privateDurableRoundTripKeepsInstallationIdentity() throws Exception {
        JSONObject state = repository.load();
        assertFalse(state.getBoolean("enabled"));
        assertEquals(0, state.getInt("weight"));
        state.put("weight", 20);
        repository.save(state);
        JSONObject loaded = repository.load();
        assertEquals(state.getString("appInstallationId"), loaded.getString("appInstallationId"));
        assertEquals(20, loaded.getInt("weight"));
        assertEquals(directory.getCanonicalFile(), journal.getParentFile().getCanonicalFile());
    }

    @Test public void interruptedAtomicWriteRetainsCommittedState() throws Exception {
        JSONObject committed = repository.load().put("weight", -10);
        repository.save(committed);
        AtomicFile atomic = new AtomicFile(journal);
        FileOutputStream interrupted = atomic.startWrite();
        interrupted.write("{incomplete".getBytes(StandardCharsets.UTF_8));
        interrupted.getFD().sync();
        interrupted.close(); // Simulate process death before finishWrite/failWrite.
        JSONObject recovered = repository.load();
        assertEquals(-10, recovered.getInt("weight"));
        assertEquals(committed.getString("appInstallationId"), recovered.getString("appInstallationId"));
    }

    @Test public void corruptJournalIsPreservedAndBlocksNativeCalls() throws Exception {
        byte[] corrupt = "{\"schemaVersion\":1,\"integrity\":\"wrong\"}".getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream output = new FileOutputStream(journal)) { output.write(corrupt); }
        AtomicInteger calls = new AtomicInteger();
        BrightnessPreferenceCoordinator coordinator = new BrightnessPreferenceCoordinator(repository, request -> {
            calls.incrementAndGet();
            throw new AssertionError("Corrupt state must block native calls");
        });
        JSONObject result = coordinator.apply(true, true, 10, Collections.emptyMap());
        assertEquals("ERROR", result.getString("status"));
        assertTrue(result.getBoolean("recoveryPending"));
        assertEquals(0, calls.get());
        byte[] actual = new byte[(int) journal.length()];
        try (DataInputStream input = new DataInputStream(new FileInputStream(journal))) { input.readFully(actual); }
        assertArrayEquals(corrupt, actual);
    }
}

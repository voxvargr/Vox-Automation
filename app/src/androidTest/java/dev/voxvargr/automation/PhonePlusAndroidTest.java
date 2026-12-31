package dev.voxvargr.automation;

import static org.junit.Assert.*;

import android.app.job.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import androidx.test.core.app.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.File;
import java.nio.file.Files;

/** Isolated AVD only. No production grant or module action. */
@RunWith(AndroidJUnit4.class)
public class PhonePlusAndroidTest {
    private Context context;
    private SharedPreferences prefs;
    private JobScheduler jobs;

    @Before public void prepare() {
        context = ApplicationProvider.getApplicationContext();
        Assume.assumeTrue(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk")
                || Build.HARDWARE.startsWith("ranchu"));
        prefs = PhonePlusMonitor.prefs(context);
        jobs = context.getSystemService(JobScheduler.class);
        prefs.edit().clear().commit();
    }

    @After public void finish() {
        if (prefs != null) {
            PhonePlusMonitor.enabled(context, false);
            prefs.edit().clear().commit();
        }
    }

    @Test public void defaultOffIgnoresBootAndRefresh() {
        PhonePlusMonitor.event(context, Intent.ACTION_BOOT_COMPLETED);
        PhonePlusMonitor.resume(context);
        assertTrue(prefs.getAll().isEmpty());
        assertNull(jobs.getPendingJob(PhonePlusMonitor.JOB));
        assertFalse(PlusAiService.running());
    }

    @Test public void coalesceBootUnlockAndResumeAndCancel() {
        prefs.edit().putBoolean("enabled", true).commit();
        PhonePlusMonitor.event(context, Intent.ACTION_LOCKED_BOOT_COMPLETED);
        assertNull(jobs.getPendingJob(PhonePlusMonitor.JOB));
        PhonePlusMonitor.event(context, Intent.ACTION_BOOT_COMPLETED);
        PhonePlusMonitor.event(context, Intent.ACTION_USER_UNLOCKED);
        PhonePlusMonitor.event(context, Intent.ACTION_MY_PACKAGE_REPLACED);
        PhonePlusMonitor.resume(context);
        JobInfo job = jobs.getPendingJob(PhonePlusMonitor.JOB);
        assertNotNull(job);
        assertFalse(job.isPeriodic());
        assertFalse(job.isPersisted());
        assertEquals(45000, job.getMinLatencyMillis());
        assertEquals(75000, job.getMaxExecutionDelayMillis());
        assertEquals(PhonePlusMonitor.boot(context), prefs.getInt("received", -1));
        assertNull(jobs.getPendingJob(PhonePlusMonitor.JOB + 1));
        PhonePlusMonitor.enabled(context, false);
        assertNull(jobs.getPendingJob(PhonePlusMonitor.JOB));
        assertFalse(prefs.getBoolean("auto", true));
    }

    @Test public void noRootMissingAppsAndDisabledAlerts() throws Exception {
        prefs.edit().putBoolean("enabled", true).putBoolean("rootAllowed", false).commit();
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        assertNotNull(PhonePlusMonitor.begin(context, 0, done::countDown));
        assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS));
        assertFalse(prefs.getBoolean("canRepair", true));
        assertFalse(prefs.contains("attempt"));
        assertTrue(prefs.getString("report", "").contains("automatic requests paused"));
        assertTrue(prefs.getString("report", "").contains("unknown or restricted"));
        assertFalse(PlusAiService.running());
        if (!PhonePlusMonitor.blocked(context).isEmpty()) assertFalse(prefs.contains("alert"));
    }

    @Test public void notificationIsDeduplicatedAndDisableCancelsIt() throws Exception {
        android.app.NotificationManager manager = context.getSystemService(android.app.NotificationManager.class);
        prefs.edit().putBoolean("enabled", true).putBoolean("rootAllowed", false).commit();
        long first = -1;
        for (int i = 0; i < 2; i++) {
            java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
            assertNotNull(PhonePlusMonitor.begin(context, 2, done::countDown));
            assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS));
            Thread.sleep(350);
            int count = 0;
            for (android.service.notification.StatusBarNotification n : manager.getActiveNotifications()) {
                if (n.getId() != PhonePlusMonitor.JOB) continue;
                if (first == -1) first = n.getPostTime();
                assertEquals(first, n.getPostTime());
                count++;
            }
            assertEquals(PhonePlusMonitor.blocked(context).isEmpty() ? 1 : 0, count);
        }
        PhonePlusMonitor.enabled(context, false);
        Thread.sleep(350);
        for (android.service.notification.StatusBarNotification n : manager.getActiveNotifications())
            assertNotEquals(PhonePlusMonitor.JOB, n.getId());
    }

    @Test public void prepareForIsolatedReboot() {
        Assume.assumeTrue("prepare".equals(InstrumentationRegistry.getArguments().getString("phoneplus_reboot")));
        assertTrue(prefs.edit().putBoolean("enabled", true).putBoolean("rootAllowed", false).commit());
        prefs = null; // Explicit disposable-AVD stage. Do not clean up until after the reboot.
    }

    @Test public void manualCheckAndRecreationLeaveMonitorAndAdapterOff() throws Exception {
        try (ActivityScenario<PhonePlusActivity> ui = ActivityScenario.launch(PhonePlusActivity.class)) {
            ui.onActivity(a -> {
                View page = a.getWindow().getDecorView();
                assertFalse(((Switch) find(page, "Monitor after boot and on resume")).isChecked());
                assertFalse(find(page, "Restore missing call permissions automatically").isEnabled());
                assertTrue(find(page, "Check now").performClick());
            });
            long end = SystemClock.elapsedRealtime() + 30000;
            while (PhonePlusMonitor.running() && SystemClock.elapsedRealtime() < end) Thread.sleep(80);
            assertFalse(PhonePlusMonitor.running());
            assertTrue(prefs.contains("status"));
            ui.recreate();
            ui.onActivity(a -> {
                View page = a.getWindow().getDecorView();
                assertNotNull(find(page, prefs.getString("status", "")));
                assertNotNull(find(page, "Open Flash-a-holic"));
                assertNotNull(find(page, "Export original ZIP"));
                assertEquals(View.GONE, find(page, "Restore missing call permissions").getVisibility());
                assertFalse(((Switch) find(page, "Monitor after boot and on resume")).isChecked());
            });
        }
        assertFalse(prefs.contains("attempt"));
        assertFalse(PlusAiService.running());
    }

    @Test public void originalAndCorruptionFixture() throws Exception {
        Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("phoneplus_fixture")));
        File supplied = new File(context.getFilesDir(), "phoneplus-fixture.zip");
        assertTrue(PhonePlusInstaller.exact(supplied));
        PhonePlusInstaller.retain(context, Uri.fromFile(supplied));
        PhonePlusInstaller.retain(context, Uri.fromFile(supplied));
        assertTrue(PhonePlusInstaller.available(context));
        File exported = new File(context.getCacheDir(), "phoneplus-fixture-copy.zip");
        PhonePlusInstaller.export(context, Uri.fromFile(exported));
        assertTrue(PhonePlusInstaller.exact(exported));
        try (java.io.RandomAccessFile change = new java.io.RandomAccessFile(exported, "rw")) {
            change.seek(5000);
            int saved = change.read();
            change.seek(5000);
            change.write(saved ^ 1);
        }
        try {
            PhonePlusInstaller.retain(context, Uri.fromFile(exported));
            fail("Modified archive accepted");
        } catch (java.io.IOException expected) { /* original must remain available */ }
        assertTrue(PhonePlusInstaller.available(context));
        Files.delete(exported.toPath());
        assertEquals(PhonePlusHealth.App.USER, PhonePlusProbe.read(context, false).transcriber);
        assertFalse(PlusAiService.running());
    }

    private static TextView find(View view, String label) {
        if (view instanceof TextView v && label.contentEquals(v.getText())) return v;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = find(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }
}

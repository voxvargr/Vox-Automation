package dev.voxvargr.automation;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.Service;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Real framework shared-ID ownership, aggregate content, and foreground teardown checks. */
@RunWith(AndroidJUnit4.class)
public final class OngoingNotificationTest {
    private Context context;
    private NotificationManager manager;
    private Activity visibleActivity;
    private static final int FIRST_JOB = 9761001;
    private static final int SECOND_JOB = 9761002;
    private final Class<?>[] fixtures = {
            NotificationFixtureService.First.class,
            NotificationFixtureService.Second.class,
            NotificationFixtureService.Third.class
    };

    @Before public void setup() throws Exception {
        assumeTrue(Build.VERSION.SDK_INT >= 26);
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        manager = context.getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 33) {
            String output = shell("pm grant " + context.getPackageName() + " "
                    + Manifest.permission.POST_NOTIFICATIONS);
            assertEquals("Notification permission must be grantable on the isolated emulator", "", output.trim());
        }
        // Keep the real target UID visible for FGS and user-initiated job eligibility.
        // Adopting the shell's identity would replace the app's RUN_USER_INITIATED_JOBS grant.
        visibleActivity = InstrumentationRegistry.getInstrumentation().startActivitySync(
                new Intent(context, NotificationFixtureActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        for (Class<?> fixture : fixtures) context.stopService(new Intent(context, fixture));
        await(() -> status() == null, "Previous fixture status did not clear");
    }

    @After public void cleanup() {
        if (context != null) {
            if (Build.VERSION.SDK_INT >= 34) {
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                    NotificationFixtureJobService.finish(FIRST_JOB);
                    NotificationFixtureJobService.finish(SECOND_JOB);
                });
                context.getSystemService(JobScheduler.class).cancel(FIRST_JOB);
                context.getSystemService(JobScheduler.class).cancel(SECOND_JOB);
            }
            for (Class<?> fixture : fixtures) context.stopService(new Intent(context, fixture));
            await(() -> status() == null, "Last fixture left an ongoing notification behind");
        }
        if (visibleActivity != null) InstrumentationRegistry.getInstrumentation()
                .runOnMainSync(() -> visibleActivity.finish());
    }

    @Test public void stoppingFirstOwnerKeepsSecondOwnerVisible() {
        start(0, "Fixture connection");
        expect("Fixture connection");
        start(1, "Fixture DNS monitor");
        expect("Fixture connection", "Fixture DNS monitor");
        context.stopService(new Intent(context, fixtures[0]));
        expectWithout("Fixture connection", "Fixture DNS monitor");
    }

    @Test public void transcriptTransferStatusKeepsBadgeUntilItsOwnerStops() {
        start(0, "Fixture connection");
        expect("Fixture connection");
        assertIcon(R.drawable.ic_stat_vox);
        command(1, NotificationFixtureService.TRANSFER_STATUS, "Checking call recordings");
        expect("Fixture connection", "Checking call recordings");
        assertIcon(R.drawable.ic_stat_vox_transfer);
        command(1, NotificationFixtureService.UPDATE, "Receiving transcript results");
        expectWithout("Checking call recordings", "Fixture connection", "Receiving transcript results");
        assertIcon(R.drawable.ic_stat_vox_transfer);
        context.stopService(new Intent(context, fixtures[1]));
        expectWithout("Receiving transcript results", "Fixture connection");
        assertIcon(R.drawable.ic_stat_vox);
    }

    @Test public void transferIconDoesNotDependOnStatusWording() {
        command(0, NotificationFixtureService.TRANSFER_STATUS, "Fixture connected");
        expect("Fixture connected");
        assertIcon(R.drawable.ic_stat_vox_transfer);
        start(0, "Fixture connected");
        expect("Fixture connected");
        assertIcon(R.drawable.ic_stat_vox);
    }

    @Test public void stoppingNewestOwnerKeepsOriginalOwnerVisible() {
        start(0, "Fixture cooling");
        start(1, "Fixture lights");
        expect("Fixture cooling", "Fixture lights");
        command(1, NotificationFixtureService.STOP, "");
        expectWithout("Fixture lights", "Fixture cooling");
    }

    @Test public void updatesAndRepeatedStartsKeepOneNotification() {
        start(0, "Fixture old status");
        start(1, "Fixture DNS monitor");
        expect("Fixture old status", "Fixture DNS monitor");
        command(0, NotificationFixtureService.UPDATE, "Fixture connected");
        expectWithout("Fixture old status", "Fixture connected", "Fixture DNS monitor");
        start(0, "Fixture restarted status");
        expectWithout("Fixture connected", "Fixture restarted status", "Fixture DNS monitor");
    }

    @Test public void unchangedOwnerStatusDoesNotRepostButImportantChangeDoes() {
        start(0, "Fixture connected");
        expect("Fixture connected");
        SystemClock.sleep(650);
        long postedAt = statusEntry().getPostTime();
        Service owner = fixtureOwner(0);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (int callback = 0; callback < 25; callback++)
                OngoingNotification.update(owner, "Fixture connected");
        });
        SystemClock.sleep(650);
        assertEquals("Unchanged status must not resubmit the Android notification",
                postedAt, statusEntry().getPostTime());

        command(0, NotificationFixtureService.UPDATE, "Fixture disconnected");
        expectWithout("Fixture connected", "Fixture disconnected");
        assertTrue("A real status change must still reach Android promptly",
                statusEntry().getPostTime() > postedAt);
    }

    @Test public void rapidStatusChangeBackToPublishedStateDoesNotRepost() {
        start(0, "Fixture connected");
        expect("Fixture connected");
        SystemClock.sleep(650);
        long postedAt = statusEntry().getPostTime();
        Service owner = fixtureOwner(0);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            OngoingNotification.update(owner, "Fixture reconnecting");
            OngoingNotification.update(owner, "Fixture connected");
        });
        SystemClock.sleep(650);
        expectWithout("Fixture reconnecting", "Fixture connected");
        assertEquals("The coalesced final content already matches the posted content",
                postedAt, statusEntry().getPostTime());
    }

    @Test public void unchangedOwnerRetriesAfterPublishedStateWasInvalidated() throws Exception {
        start(0, "Fixture connected");
        expect("Fixture connected");
        SystemClock.sleep(650);
        long postedAt = statusEntry().getPostTime();
        Service owner = fixtureOwner(0);
        java.lang.reflect.Field policyField = OngoingNotification.class.getDeclaredField("statusPolicy");
        policyField.setAccessible(true);
        Object policy = policyField.get(null);
        java.lang.reflect.Method invalidate = policy.getClass().getDeclaredMethod("invalidate");
        invalidate.setAccessible(true);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            try {
                // Simulate an unknown/failed previous submission without changing device permissions.
                synchronized (OngoingNotification.class) { invalidate.invoke(policy); }
            } catch (Exception failure) { throw new AssertionError(failure); }
            OngoingNotification.update(owner, "Fixture connected");
        });
        await(() -> statusEntry() != null && statusEntry().getPostTime() > postedAt,
                "An unchanged owner must retry when prior Android publication is unknown");
        expect("Fixture connected");
    }

    @Test public void repeatedForegroundAttachStillSubmitsRequiredNotification() {
        start(0, "Fixture connected");
        expect("Fixture connected");
        SystemClock.sleep(650);
        long postedAt = statusEntry().getPostTime();
        start(0, "Fixture connected");
        await(() -> statusEntry() != null && statusEntry().getPostTime() > postedAt,
                "Every foreground-service attachment must still call startForeground");
        expect("Fixture connected");
    }

    @Test public void ongoingChannelUnblockRefreshesUnchangedStatus() {
        start(0, "Fixture connected");
        expect("Fixture connected");
        SystemClock.sleep(650);
        long postedAt = statusEntry().getPostTime();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                OngoingNotification.notificationSettingsChanged(context,
                        new Intent(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED)
                                .putExtra(NotificationManager.EXTRA_NOTIFICATION_CHANNEL_ID, OngoingNotification.CHANNEL)
                                .putExtra(NotificationManager.EXTRA_BLOCKED_STATE, false)));
        await(() -> statusEntry() != null && statusEntry().getPostTime() > postedAt,
                "Unblocking ongoing status must refresh even when content has not changed");
    }

    @Test public void unrelatedOrBlockedNotificationSettingsDoNotRepostStatus() {
        start(0, "Fixture connected");
        expect("Fixture connected");
        SystemClock.sleep(650);
        long postedAt = statusEntry().getPostTime();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            OngoingNotification.notificationSettingsChanged(context,
                    new Intent(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED)
                            .putExtra(NotificationManager.EXTRA_NOTIFICATION_CHANNEL_ID, "another_channel"));
            OngoingNotification.notificationSettingsChanged(context,
                    new Intent(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED)
                            .putExtra(NotificationManager.EXTRA_BLOCKED_STATE, true));
        });
        SystemClock.sleep(650);
        assertEquals(postedAt, statusEntry().getPostTime());
    }

    /** Run this same fixture against original and optimized source; it measures Android post times. */
    @Test public void unchangedStatusPostingBenchmark() {
        boolean baseline = "true".equals(InstrumentationRegistry.getArguments().getString("batteryBaseline"));
        start(0, "Fixture benchmark connected");
        expect("Fixture benchmark connected");
        SystemClock.sleep(650);
        Service owner = fixtureOwner(0);
        int callbacks = 12;
        int posts = 0;
        long previousPost = statusEntry().getPostTime();
        long startedAt = SystemClock.elapsedRealtime();
        for (int callback = 0; callback < callbacks; callback++) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    OngoingNotification.update(owner, "Fixture benchmark connected"));
            SystemClock.sleep(650);
            StatusBarNotification current = statusEntry();
            assertNotNull("Foreground notification must remain present", current);
            if (current.getPostTime() != previousPost) posts++;
            previousPost = current.getPostTime();
        }
        Log.i("VoxBatteryBenchmark", "baseline=" + baseline + " callbacks=" + callbacks
                + " androidPosts=" + posts + " durationMs=" + (SystemClock.elapsedRealtime() - startedAt));
        assertEquals("Repeated unchanged callbacks must match the explicitly selected source baseline",
                baseline ? callbacks : 0, posts);
    }

    @Test public void threeOwnersSurviveMixedStopOrderAndLastOwnerClears() {
        start(0, "Fixture connection");
        start(1, "Fixture cooling");
        start(2, "Fixture updating places");
        expect("Fixture connection", "Fixture cooling", "Fixture updating places");
        command(1, NotificationFixtureService.STOP, "");
        expectWithout("Fixture cooling", "Fixture connection", "Fixture updating places");
        context.stopService(new Intent(context, fixtures[0]));
        expectWithout("Fixture connection", "Fixture updating places");
        command(2, NotificationFixtureService.STOP, "");
        await(() -> status() == null, "Last owner did not remove the notification");
        start(1, "Fixture new session");
        expectWithout("Fixture updating places", "Fixture new session");
    }

    @Test public void finishedJobLeavesForegroundServiceNotificationVisible() {
        assumeTrue(Build.VERSION.SDK_INT >= 34);
        start(0, "Fixture connection");
        startJob(FIRST_JOB, "Fixture transfer first");
        expect("Fixture connection", "Fixture transfer first");
        assertIcon(R.drawable.ic_stat_vox_transfer);
        finishJob(FIRST_JOB);
        expectWithout("Fixture transfer first", "Fixture connection");
        assertIcon(R.drawable.ic_stat_vox);
        SystemClock.sleep(1200); // Let JobScheduler process its asynchronous detach.
        expectWithout("Fixture transfer first", "Fixture connection");
    }

    @Test public void stoppedServiceLeavesJobVisibleAndLastJobClears() {
        assumeTrue(Build.VERSION.SDK_INT >= 34);
        start(0, "Fixture connection");
        startJob(FIRST_JOB, "Fixture transfer first");
        expect("Fixture connection", "Fixture transfer first");
        context.stopService(new Intent(context, fixtures[0]));
        expectWithout("Fixture connection", "Fixture transfer first");
        SystemClock.sleep(1200);
        expectWithout("Fixture connection", "Fixture transfer first");
        finishJob(FIRST_JOB);
        await(() -> status() == null, "Last UIDT job left an ongoing notification behind");
    }

    @Test public void concurrentJobsShareOneNotificationAndFinishIndependently() {
        assumeTrue(Build.VERSION.SDK_INT >= 34);
        startJob(FIRST_JOB, "Fixture transfer first");
        startJob(SECOND_JOB, "Fixture transfer second");
        expect("Fixture transfer first", "Fixture transfer second");
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                NotificationFixtureJobService.update(FIRST_JOB, "Fixture transfer updated"));
        expectWithout("Fixture transfer first", "Fixture transfer updated", "Fixture transfer second");
        finishJob(FIRST_JOB);
        expectWithout("Fixture transfer updated", "Fixture transfer second");
        finishJob(SECOND_JOB);
        await(() -> status() == null, "Last of concurrent jobs left an ongoing notification behind");
    }

    @Test public void canceledJobDoesNotRemoveOtherJobOrForegroundService() {
        assumeTrue(Build.VERSION.SDK_INT >= 34);
        start(0, "Fixture connection");
        startJob(FIRST_JOB, "Fixture transfer first");
        startJob(SECOND_JOB, "Fixture transfer second");
        expect("Fixture connection", "Fixture transfer first", "Fixture transfer second");
        context.getSystemService(JobScheduler.class).cancel(FIRST_JOB);
        await(() -> !NotificationFixtureJobService.isRunning(FIRST_JOB), "Canceled fixture job did not stop");
        expectWithout("Fixture transfer first", "Fixture connection", "Fixture transfer second");
        SystemClock.sleep(1200);
        expectWithout("Fixture transfer first", "Fixture connection", "Fixture transfer second");
    }

    @Test public void canceledLastJobClearsNotification() {
        assumeTrue(Build.VERSION.SDK_INT >= 34);
        startJob(FIRST_JOB, "Fixture transfer first");
        expect("Fixture transfer first");
        context.getSystemService(JobScheduler.class).cancel(FIRST_JOB);
        await(() -> !NotificationFixtureJobService.isRunning(FIRST_JOB), "Canceled last fixture job did not stop");
        await(() -> status() == null, "Canceled last UIDT job left an ongoing notification behind");
    }

    @Test public void queuedProgressImmediatelyBeforeFinishDoesNotResurrectNotification() {
        assumeTrue(Build.VERSION.SDK_INT >= 34);
        startJob(FIRST_JOB, "Fixture transfer first");
        expect("Fixture transfer first");
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            NotificationFixtureJobService.update(FIRST_JOB, "Fixture queued progress");
            NotificationFixtureJobService.finish(FIRST_JOB);
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        await(() -> status() == null, "A queued progress snapshot recreated a finished job's card");
        SystemClock.sleep(1200);
        assertNull("A finished job notification reappeared after queued messages", status());
    }

    @Test public void staleWorkerCallbacksCannotFinishReplacementJob() {
        assumeTrue(Build.VERSION.SDK_INT >= 34);
        startJob(FIRST_JOB, "Fixture old transfer");
        startJob(SECOND_JOB, "Fixture surviving transfer");
        expect("Fixture old transfer", "Fixture surviving transfer");
        Runnable stale = NotificationFixtureJobService.lateCallbacks(FIRST_JOB, "Fixture stale update");
        assertNotNull(stale);
        finishJob(FIRST_JOB);
        await(() -> context.getSystemService(JobScheduler.class).getPendingJob(FIRST_JOB) == null,
                "Original UIDT job did not finish before replacement");
        startJob(FIRST_JOB, "Fixture replacement transfer");
        expect("Fixture replacement transfer", "Fixture surviving transfer");
        InstrumentationRegistry.getInstrumentation().runOnMainSync(stale);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        expectWithout("Fixture stale update", "Fixture replacement transfer", "Fixture surviving transfer");
        SystemClock.sleep(1200);
        expectWithout("Fixture stale update", "Fixture replacement transfer", "Fixture surviving transfer");
    }

    private void startJob(int id, String label) {
        PersistableBundle extras = new PersistableBundle();
        extras.putString("label", label);
        JobInfo job = new JobInfo.Builder(id, new ComponentName(context, NotificationFixtureJobService.class))
                .setUserInitiated(true).setRequiredNetwork(new NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build())
                .setExtras(extras).build();
        assertEquals(JobScheduler.RESULT_SUCCESS, context.getSystemService(JobScheduler.class).schedule(job));
        await(() -> NotificationFixtureJobService.isRunning(id), "UIDT fixture job did not start");
    }

    private static void finishJob(int id) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> NotificationFixtureJobService.finish(id));
    }

    private void start(int fixture, String label) {
        Intent intent = new Intent(context, fixtures[fixture]).putExtra(NotificationFixtureService.LABEL, label);
        context.startForegroundService(intent);
    }

    private void command(int fixture, String action, String label) {
        context.startService(new Intent(context, fixtures[fixture])
                .setAction(action).putExtra(NotificationFixtureService.LABEL, label));
    }

    private void expect(String... labels) { expectWithout(null, labels); }

    private void assertIcon(int resource) {
        await(() -> status() != null && status().getSmallIcon() != null
                && status().getSmallIcon().getResId() == resource,
                "Shared notification did not switch to the expected icon");
    }

    private void expectWithout(String absent, String... labels) {
        await(() -> {
            Notification notification = status();
            if (notification == null) return false;
            String text = content(notification);
            if (absent != null && text.contains(absent)) return false;
            for (String label : labels) if (!text.contains(label)) return false;
            return true;
        }, "Expected one aggregate notification containing " + String.join(", ", labels));
        assertTrue((status().flags & Notification.FLAG_ONGOING_EVENT) != 0);
    }

    private Notification status() {
        StatusBarNotification entry = statusEntry();
        return entry == null ? null : entry.getNotification();
    }

    private StatusBarNotification statusEntry() {
        StatusBarNotification found = null;
        for (StatusBarNotification entry : manager.getActiveNotifications()) {
            if (!OngoingNotification.CHANNEL.equals(entry.getNotification().getChannelId())) continue;
            // Android 16 may attach its own autogroup summary to the first child's channel.
            // That OS summary is not another app-owned ongoing card; still validate every child.
            if ((entry.getNotification().flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
            assertEquals(OngoingNotification.ID, entry.getId());
            assertNull("More than one ongoing status notification", found);
            found = entry;
        }
        return found;
    }

    private Service fixtureOwner(int fixture) {
        try {
            java.lang.reflect.Field ownersField = OngoingNotification.class.getDeclaredField("owners");
            ownersField.setAccessible(true);
            synchronized (OngoingNotification.class) {
                Map<?, ?> owners = (Map<?, ?>) ownersField.get(null);
                for (Object owner : owners.keySet())
                    if (fixtures[fixture].isInstance(owner)) return (Service) owner;
            }
        } catch (Exception failure) { throw new AssertionError(failure); }
        throw new AssertionError("Fixture service did not attach an ongoing notification owner");
    }

    private static String content(Notification notification) {
        StringBuilder text = new StringBuilder();
        text.append(notification.extras.getCharSequence(Notification.EXTRA_TEXT, ""));
        text.append('\n').append(notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT, ""));
        CharSequence[] lines = notification.extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (lines != null) for (CharSequence line : lines) text.append('\n').append(line);
        return text.toString();
    }

    private static void await(BooleanSupplier condition, String message) {
        long deadline = SystemClock.elapsedRealtime() + 8000;
        do {
            if (condition.getAsBoolean()) return;
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail(message);
    }

    private static String shell(String command) throws Exception {
        try (InputStream stream = new ParcelFileDescriptor.AutoCloseInputStream(
                InstrumentationRegistry.getInstrumentation().getUiAutomation().executeShellCommand(command))) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int count;
            while ((count = stream.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }
}

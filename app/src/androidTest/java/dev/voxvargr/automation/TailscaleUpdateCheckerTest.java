package dev.voxvargr.automation;

import android.Manifest;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Local emulator state/framework tests; release sources are injected and do not contact a tailnet. */
@RunWith(AndroidJUnit4.class)
public final class TailscaleUpdateCheckerTest {
    private Context context;
    private SharedPreferences state;
    private NotificationManager manager;
    private static final long NOW = 1_800_000_000_000L;

    @Before public void setup() throws Exception {
        assumeTrue(Build.VERSION.SDK_INT >= 26);
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        state = context.getSharedPreferences("tailscale_update_checker_fixture", Context.MODE_PRIVATE);
        assertTrue(state.edit().clear().commit());
        manager = context.getSystemService(NotificationManager.class);
        manager.cancel(TailscaleUpdateChecker.NOTICE_ID);
        if (Build.VERSION.SDK_INT >= 33) shell("pm grant " + context.getPackageName() + " " + Manifest.permission.POST_NOTIFICATIONS);
    }

    @After public void cleanup() throws Exception {
        if (state != null) state.edit().clear().commit();
        if (manager != null) manager.cancel(TailscaleUpdateChecker.NOTICE_ID);
        if (context != null && Build.VERSION.SDK_INT >= 33) {
            shell("pm grant " + context.getPackageName() + " " + Manifest.permission.POST_NOTIFICATIONS);
        }
    }

    @Test public void dailyCheckAndNoticeSurviveReopeningPreferences() throws Exception {
        AtomicInteger requests = new AtomicInteger(), notices = new AtomicInteger();
        TailscaleUpdateChecker.ReleaseSource source = () -> { requests.incrementAndGet(); return release("1.104.4"); };
        TailscaleUpdateChecker.NoticeSink sink = (bundled, latest) -> { notices.incrementAndGet(); return true; };
        TailscaleUpdateChecker.check(state, NOW, "1.104.2", true, source, sink);
        SharedPreferences reopened = context.getSharedPreferences("tailscale_update_checker_fixture", Context.MODE_PRIVATE);
        TailscaleUpdateChecker.check(reopened, NOW + 1000, "1.104.2", true, source, sink);
        TailscaleUpdateChecker.check(reopened, NOW + TailscaleUpdatePolicy.DAY_MS, "1.104.2", true, source, sink);
        assertEquals(2, requests.get());
        assertEquals(1, notices.get());
        assertEquals("1.104.4", reopened.getString(TailscaleUpdateChecker.NOTIFIED, ""));
    }

    @Test public void offlineDoesNotConsumeAnAttemptAndFailedHttpStaysQuietForTheDay() throws Exception {
        AtomicInteger requests = new AtomicInteger(), notices = new AtomicInteger();
        TailscaleUpdateChecker.ReleaseSource source = () -> { requests.incrementAndGet(); throw new IOException("fixture offline"); };
        TailscaleUpdateChecker.NoticeSink sink = (bundled, latest) -> { notices.incrementAndGet(); return true; };
        TailscaleUpdateChecker.check(state, NOW, "1.104.2", false, source, sink);
        assertEquals(0, state.getLong(TailscaleUpdateChecker.LAST_ATTEMPT, 0));
        try { TailscaleUpdateChecker.check(state, NOW, "1.104.2", true, source, sink); fail(); }
        catch (IOException expected) { }
        TailscaleUpdateChecker.check(state, NOW + 1000, "1.104.2", true, source, sink);
        assertEquals(1, requests.get());
        assertEquals(0, notices.get());
    }

    @Test public void upToDateAndInvalidMetadataNeverNotify() throws Exception {
        AtomicInteger notices = new AtomicInteger();
        TailscaleUpdateChecker.NoticeSink sink = (bundled, latest) -> { notices.incrementAndGet(); return true; };
        TailscaleUpdateChecker.check(state, NOW, "1.104.4", true, () -> release("1.104.4"), sink);
        try {
            TailscaleUpdateChecker.check(state, NOW + TailscaleUpdatePolicy.DAY_MS, "1.104.4", true, () -> release("1.105.0"), sink);
            fail("Development version must fail closed");
        } catch (IOException expected) { }
        assertEquals(0, notices.get());
    }

    @Test public void concurrentOpportunitiesClaimOnlyOneRequest() throws Exception {
        AtomicInteger requests = new AtomicInteger(), notices = new AtomicInteger(), failures = new AtomicInteger();
        Runnable opportunity = () -> {
            try {
                TailscaleUpdateChecker.check(state, NOW, "1.104.2", true,
                        () -> { requests.incrementAndGet(); SystemClock.sleep(100); return release("1.104.4"); },
                        (bundled, latest) -> { notices.incrementAndGet(); return true; });
            } catch (Exception exception) { failures.incrementAndGet(); }
        };
        Thread first = new Thread(opportunity), second = new Thread(opportunity);
        first.start(); second.start(); first.join(3000); second.join(3000);
        assertFalse(first.isAlive()); assertFalse(second.isAlive());
        assertEquals(0, failures.get());
        assertEquals(1, requests.get());
        assertEquals(1, notices.get());
    }

    @Test public void releaseAdvisoryAndPairingApprovalKeepIndependentIdentities() throws Exception {
        assertNotEquals(PairingNotifications.ID, TailscaleUpdateChecker.NOTICE_ID);
        PairingNotifications.clear(context);
        try {
            assertTrue(TailscaleUpdateChecker.postNotice(context, "1.104.2", "1.104.4"));
            awaitNotice(TailscaleUpdateChecker.NOTICE_ID, TailscaleUpdateChecker.CHANNEL);
            JSONObject pending = new JSONObject().put("requestId", "component-advisory-coexistence")
                    .put("peerName", "Fixture peer")
                    .put("expiresMs", System.currentTimeMillis() + 60_000L);
            PairingNotifications.show(context, pending);
            awaitNotice(PairingNotifications.ID, PairingNotifications.CHANNEL);
            awaitNotice(TailscaleUpdateChecker.NOTICE_ID, TailscaleUpdateChecker.CHANNEL);

            // Replacing the advisory must not replace a live approval, either.
            assertTrue(TailscaleUpdateChecker.postNotice(context, "1.104.2", "1.104.6"));
            awaitNotice(TailscaleUpdateChecker.NOTICE_ID, TailscaleUpdateChecker.CHANNEL);
            awaitNotice(PairingNotifications.ID, PairingNotifications.CHANNEL);
            PairingNotifications.clear(context);
            awaitNotice(TailscaleUpdateChecker.NOTICE_ID, TailscaleUpdateChecker.CHANNEL);
            long deadline = SystemClock.elapsedRealtime() + 3000L;
            while (findNotice(PairingNotifications.ID) != null && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(50L);
            }
            assertNull("Pairing clear must remove only its approval", findNotice(PairingNotifications.ID));
        } finally {
            PairingNotifications.clear(context);
        }
    }

    @Test public void blockedNotificationsCacheReleaseUntilPostingIsAllowedWithoutRefetching() throws Exception {
        assumeTrue("Permission Binder fixture is pinned to the isolated AOSP API36 image",
                Build.VERSION.SDK_INT == 36 && "ranchu".equals(Build.HARDWARE)
                        && "BE2A.250530.026.D1".equals(Build.ID));
        // Android 16's CTS/local-test API revokes POST_NOTIFICATIONS without killing
        // this instrumentation UID. Its verified IPermissionManager transaction is 17:
        // revokePostNotificationPermissionWithoutKillForTest(String package, int user).
        // AOSP contract: platform/frameworks/base android16-release,
        // core/java/android/permission/IPermissionManager.aidl (17th method).
        // Ordinary `pm revoke` kills instrumentation; POST_NOTIFICATION appops no
        // longer controls NotificationManager.areNotificationsEnabled on Android 16.
        int user = Integer.parseInt(shell("am get-current-user").trim());
        assertEquals("Fixture expects the primary isolated emulator user", 0, user);
        assertTrue("Target UID must belong to the primary user", android.os.Process.myUid() < 100_000);
        String denied = shell("service call permissionmgr 17 s16 " + context.getPackageName() + " i32 " + user);
        assertTrue(denied, denied.contains("00000000"));
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS));
        assertFalse(manager.areNotificationsEnabled());
        AtomicInteger requests = new AtomicInteger();
        TailscaleUpdateChecker.ReleaseSource source = () -> { requests.incrementAndGet(); return release("1.104.4"); };
        TailscaleUpdateChecker.NoticeSink sink = (bundled, latest) -> TailscaleUpdateChecker.postNotice(context, bundled, latest);
        TailscaleUpdateChecker.check(state, NOW, "1.104.2", true, source, sink);
        assertEquals("", state.getString(TailscaleUpdateChecker.NOTIFIED, ""));
        assertEquals("1.104.4", state.getString(TailscaleUpdateChecker.LATEST, ""));
        shell("pm grant " + context.getPackageName() + " " + Manifest.permission.POST_NOTIFICATIONS);
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS));
        assertTrue(manager.areNotificationsEnabled());
        TailscaleUpdateChecker.check(state, NOW + 1000, "1.104.2", true, source, sink);
        assertEquals(1, requests.get());
        assertEquals("1.104.4", state.getString(TailscaleUpdateChecker.NOTIFIED, ""));
        StatusBarNotification notice = null;
        long deadline = SystemClock.elapsedRealtime() + 3000;
        do {
            for (StatusBarNotification item : manager.getActiveNotifications()) {
                if (item.getId() == TailscaleUpdateChecker.NOTICE_ID) notice = item;
            }
            if (notice == null) SystemClock.sleep(50);
        } while (notice == null && SystemClock.elapsedRealtime() < deadline);
        assertNotNull(notice);
        assertEquals(TailscaleUpdateChecker.CHANNEL, notice.getNotification().getChannelId());
        assertFalse((notice.getNotification().flags & android.app.Notification.FLAG_ONGOING_EVENT) != 0);
    }

    @Test public void alarmIsNonWakeupAndReceiverIsPrivate() throws Exception {
        TailscaleUpdateChecker.initialize(context);
        ActivityInfo receiver = context.getPackageManager().getReceiverInfo(
                new ComponentName(context, TailscaleUpdateReceiver.class), 0);
        assertFalse(receiver.exported);
        String alarms = shell("dumpsys alarm");
        int position = alarms.indexOf("tag=*alarm*:" + TailscaleUpdateChecker.ACTION);
        assertTrue("Checker alarm not registered: " + alarms, position >= 0);
        // Scope to this tag's immediate type line; newer dumpsys uses symbolic ELAPSED.
        String[] entry = alarms.substring(position).split("\\R", 3);
        assertTrue("Expected non-wakeup ELAPSED_REALTIME: " + entry[1],
                entry[1].matches("\\s*type=(?:ELAPSED|3)\\s.*"));
        assertTrue("Expected daily repeat: " + entry[1], entry[1].contains("repeatInterval=86400000"));
    }

    @Test public void bundledVersionComesFromPackagedSourceBuildMetadata() throws Exception {
        String bundled = TailscaleUpdateChecker.bundledVersion(context);
        assertFalse(bundled.isEmpty());
        assertTrue(TailscaleUpdatePolicy.isStable(bundled));
        assertEquals(bundled, TailscaleUpdatePolicy.normalize(bundled));
    }

    private static String release(String version) { return "{\"Version\":\"" + version + "\"}"; }

    private StatusBarNotification findNotice(int id) {
        for (StatusBarNotification notice : manager.getActiveNotifications()) {
            if (notice.getId() == id && notice.getTag() == null) {
                assertEquals(R.drawable.ic_stat_vox, notice.getNotification().getSmallIcon().getResId());
                return notice;
            }
        }
        return null;
    }

    private void awaitNotice(int id, String channel) {
        long deadline = SystemClock.elapsedRealtime() + 3000L;
        StatusBarNotification notice;
        do {
            notice = findNotice(id);
            if (notice != null && channel.equals(notice.getNotification().getChannelId())) return;
            SystemClock.sleep(50L);
        } while (SystemClock.elapsedRealtime() < deadline);
        assertNotNull("Expected notification " + id, notice);
        assertEquals(channel, notice.getNotification().getChannelId());
    }

    private static String shell(String command) throws Exception {
        try (ParcelFileDescriptor descriptor = InstrumentationRegistry.getInstrumentation().getUiAutomation().executeShellCommand(command);
             InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] bytes = new byte[4096];
            int count;
            while ((count = input.read(bytes)) != -1) output.write(bytes, 0, count);
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }
}

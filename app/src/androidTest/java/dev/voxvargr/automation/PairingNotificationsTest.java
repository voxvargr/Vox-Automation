package dev.voxvargr.automation;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Real framework alert/intent checks. Run only on an isolated emulator, never a phone. */
@RunWith(AndroidJUnit4.class)
public final class PairingNotificationsTest {
    private Context context;
    private NotificationManager manager;
    private boolean ongoingFixture;

    @Before public void setup() throws Exception {
        assumeTrue(Build.VERSION.SDK_INT >= 31);
        assumeTrue("Notification fixtures require an isolated Android emulator",
                "ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE));
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        manager = context.getSystemService(NotificationManager.class);
        assertNotNull(manager);
        if (Build.VERSION.SDK_INT >= 33) {
            String output = shell("pm grant " + context.getPackageName() + " "
                    + Manifest.permission.POST_NOTIFICATIONS);
            assertEquals("Posting permission must be grantable on the emulator", "", output.trim());
        }
        PairingNotifications.clear(context);
        await(() -> notice(PairingNotifications.ID) == null, "Previous pairing notice did not clear");
        assertTrue("Pairing category must be enabled on the isolated emulator",
                PairingNotifications.available(context));
    }

    @After public void cleanup() {
        if (context == null) return;
        PairingNotifications.clear(context);
        if (ongoingFixture) manager.cancel(OngoingNotification.ID);
        await(() -> notice(PairingNotifications.ID) == null, "Pairing notice survived cleanup");
    }

    @Test public void approvalAlertUsesSeparateCategoryAndClearPreservesOngoingCard() throws Exception {
        assertNotEquals(OngoingNotification.ID, PairingNotifications.ID);
        assertNotEquals(OngoingNotification.CHANNEL, PairingNotifications.CHANNEL);
        assertNull("An isolated fixture must not replace a running service card", notice(OngoingNotification.ID));
        manager.createNotificationChannel(new NotificationChannel(OngoingNotification.CHANNEL,
                "Ongoing activity", NotificationManager.IMPORTANCE_LOW));
        ongoingFixture = true;
        manager.notify(OngoingNotification.ID, new Notification.Builder(context, OngoingNotification.CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_vox).setContentTitle("Pairing test ongoing fixture")
                .setOngoing(true).build());
        await(() -> notice(OngoingNotification.ID) != null, "Ongoing fixture did not post");

        PairingNotifications.show(context, pending("Verified fixture phone"));
        StatusBarNotification item = awaitPairing();
        Notification alert = item.getNotification();
        assertEquals(PairingNotifications.CHANNEL, alert.getChannelId());
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT,
                manager.getNotificationChannel(PairingNotifications.CHANNEL).getImportance());
        assertEquals(Notification.VISIBILITY_PRIVATE, alert.visibility);
        assertEquals(0, alert.flags & Notification.FLAG_ONGOING_EVENT);
        assertTrue((alert.flags & Notification.FLAG_AUTO_CANCEL) != 0);
        assertTrue(alert.getTimeoutAfter() > 0 && alert.getTimeoutAfter() <= 60_000);
        assertTrue(alert.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
                .contains("Verified fixture phone"));
        assertNotNull(alert.contentIntent);
        assertNotNull(alert.actions);
        assertEquals(1, alert.actions.length);
        assertEquals(alert.contentIntent, alert.actions[0].actionIntent);
        assertNotNull("Pairing alert replaced the ongoing card", notice(OngoingNotification.ID));

        PairingNotifications.clear(context);
        await(() -> notice(PairingNotifications.ID) == null, "Clear left the approval alert visible");
        assertNotNull("Clearing pairing removed the independent ongoing card", notice(OngoingNotification.ID));
    }

    @Test public void privateReviewActivityHasImmutableRequestSpecificPendingIntents() throws Exception {
        ActivityInfo activity = context.getPackageManager().getActivityInfo(
                new ComponentName(context, PairingApprovalActivity.class), 0);
        assertFalse("External activities must not bypass pairing review", activity.exported);
        JSONObject first = pending("First fixture phone");
        PairingNotifications.show(context, first);
        PendingIntent firstReview = awaitPairing().getNotification().contentIntent;
        assertTrue(firstReview.isActivity());
        assertTrue("Fill-in intents must not change the reviewed request", firstReview.isImmutable());
        assertEquals(context.getPackageName(), firstReview.getCreatorPackage());
        assertEquals("Review must target the explicit activity and exact request URI",
                firstReview, existingReview(first.getString("requestId")));
        assertNull("An unrelated request must not alias the review intent", existingReview(UUID.randomUUID().toString()));

        JSONObject second = pending("Second fixture phone");
        PairingNotifications.show(context, second);
        await(() -> {
                    StatusBarNotification current = notice(PairingNotifications.ID);
                    return current != null && !firstReview.equals(current.getNotification().contentIntent);
                },
                "A new request reused the previous approval intent");
        PendingIntent secondReview = notice(PairingNotifications.ID).getNotification().contentIntent;
        assertNotEquals(firstReview, secondReview);
        assertTrue(secondReview.isImmutable());
        assertEquals(secondReview, existingReview(second.getString("requestId")));
        assertEquals("A newer request must not mutate an older intent identity",
                firstReview, existingReview(first.getString("requestId")));
    }

    @Test public void dismissedRequestStaysDismissedAndNewRequestCanNotify() throws Exception {
        JSONObject first = pending("Dismissed fixture phone");
        PairingNotifications.show(context, first);
        awaitPairing();
        // Framework cancellation models the card being removed without clearing
        // Vox's pending approval; normal reconciliation must respect that removal.
        manager.cancel(PairingNotifications.ID);
        await(() -> notice(PairingNotifications.ID) == null, "Dismissal did not remove the alert");
        for (int repeat = 0; repeat < 4; repeat++) PairingNotifications.show(context, first);
        assertAbsentFor(700);

        PairingNotifications.show(context, pending("New fixture phone"));
        StatusBarNotification replacement = awaitPairing();
        assertTrue(replacement.getNotification().extras.getCharSequence(Notification.EXTRA_TEXT)
                .toString().contains("New fixture phone"));
    }

    @Test public void expiredOrUnidentifiedRequestNeverAlertsAndClearRemovesNotice() throws Exception {
        JSONObject expired = pending("Expired fixture phone")
                .put("expiresMs", System.currentTimeMillis() - 1);
        PairingNotifications.show(context, expired);
        PairingNotifications.show(context, new JSONObject().put("expiresMs", System.currentTimeMillis() + 60_000));
        assertAbsentFor(500);

        PairingNotifications.show(context, pending("Current fixture phone"));
        awaitPairing();
        PairingNotifications.clear(context);
        await(() -> notice(PairingNotifications.ID) == null, "Clear did not remove the pending approval notice");
        assertAbsentFor(300);
    }

    private static JSONObject pending(String peerName) throws Exception {
        return new JSONObject().put("requestId", UUID.randomUUID().toString())
                .put("peerId", "fixture-stable-peer").put("peerName", peerName)
                .put("localRole", "receiver").put("remoteRole", "sender")
                .put("expiresMs", System.currentTimeMillis() + 60_000);
    }

    private PendingIntent existingReview(String requestId) {
        Intent intent = new Intent(context, PairingApprovalActivity.class)
                .setData(Uri.parse("voxautomation://pairing/" + Uri.encode(requestId)));
        return PendingIntent.getActivity(context, 0, intent,
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
    }

    private StatusBarNotification awaitPairing() {
        await(() -> notice(PairingNotifications.ID) != null, "Pairing approval alert did not post");
        return notice(PairingNotifications.ID);
    }

    private StatusBarNotification notice(int id) {
        for (StatusBarNotification item : manager.getActiveNotifications()) {
            if (item.getId() == id) {
                assertEquals(R.drawable.ic_stat_vox, item.getNotification().getSmallIcon().getResId());
                return item;
            }
        }
        return null;
    }

    private void assertAbsentFor(long durationMs) {
        long deadline = SystemClock.elapsedRealtime() + durationMs;
        do {
            assertNull("A dismissed or invalid request posted an approval alert", notice(PairingNotifications.ID));
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
    }

    private static void await(BooleanSupplier condition, String message) {
        long deadline = SystemClock.elapsedRealtime() + 4000;
        while (!condition.getAsBoolean() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50);
        assertTrue(message, condition.getAsBoolean());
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
